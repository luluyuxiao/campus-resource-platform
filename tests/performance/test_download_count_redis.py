"""Exercise the deployed download counter against an isolated Redis process."""

from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack
import os
import shutil
import socket
import threading
import unittest

from bench_download_count import SCRIPT_PATH
from bench_download_hash import execute, isolated_redis


REDIS_SERVER = shutil.which("redis-server")


@unittest.skipUnless(REDIS_SERVER and os.name != "nt", "Requires redis-server with a Unix socket")
class DownloadCountRedisTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        resources = ExitStack()
        cls.addClassCleanup(resources.close)
        cls.connection = resources.enter_context(isolated_redis(REDIS_SERVER))
        cls.stream = resources.enter_context(cls.connection.makefile("rb"))
        cls.endpoint = cls.connection.getpeername()
        cls.script_sha = cls.redis("SCRIPT", "LOAD", SCRIPT_PATH.read_text()).decode()

    @classmethod
    def redis(cls, *args):
        return execute(cls.connection, cls.stream, *args)[0]

    def count_args(self, marker, live):
        return ("EVALSHA", self.script_sha, 2, marker, live, 600, 100)

    def test_existing_marker_is_preserved_with_its_original_ttl(self):
        marker, live = "legacy:marker", "legacy:live"
        self.redis("SET", marker, "1", "EX", 120)

        self.assertEqual(self.redis(*self.count_args(marker, live)), b"0")

        self.assertEqual(self.redis("GET", marker), b"1")
        self.assertIn(int(self.redis("TTL", marker)), range(115, 121))
        self.assertEqual(self.redis("EXISTS", live), b"0")

    def test_invalid_hash_or_overflow_clears_the_new_marker_and_keeps_data(self):
        for value, wrong_type in [("wrong-type", True), (str(2**63 - 1), False)]:
            with self.subTest(wrong_type=wrong_type):
                marker, live = f"failure:marker:{wrong_type}", f"failure:live:{wrong_type}"
                if wrong_type:
                    self.redis("SET", live, value)
                else:
                    self.redis("HSET", live, 100, value)

                with self.assertRaises(RuntimeError):
                    self.redis(*self.count_args(marker, live))

                self.assertEqual(self.redis("EXISTS", marker), b"0")
                stored = self.redis("GET", live) if wrong_type else self.redis("HGET", live, 100)
                self.assertEqual(stored, value.encode())
                self.redis("DEL", live)
                self.assertEqual(self.redis(*self.count_args(marker, live)), b"1")
                self.assertEqual(self.redis("HGET", live, 100), b"1")

    def test_retry_after_discarded_success_response_does_not_count_again(self):
        marker, live = "unknown:marker", "unknown:live"
        # The first operation ran on Redis. The caller retries without using its response.
        self.redis(*self.count_args(marker, live))
        self.assertEqual(self.redis(*self.count_args(marker, live)), b"0")
        self.assertEqual(self.redis("HGET", live, 100), b"1")
        self.assertIn(int(self.redis("TTL", marker)), range(595, 601))

    def test_concurrent_same_marker_and_batch_cutover_account_for_one_increment(self):
        marker, live, syncing = "concurrent:marker", "concurrent:live", "concurrent:syncing"
        workers = 16
        start = threading.Barrier(workers + 1, timeout=8)
        self.redis("HSET", live, 100, "2")

        def race(command):
            with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as connection:
                connection.settimeout(8)
                connection.connect(self.endpoint)
                with connection.makefile("rb") as stream:
                    start.wait()
                    return execute(connection, stream, *command)[0]

        with ThreadPoolExecutor(max_workers=workers + 1) as pool:
            results = [pool.submit(race, self.count_args(marker, live)) for _ in range(workers)]
            shift = pool.submit(race, ("RENAME", live, syncing))
            self.assertEqual(shift.result(timeout=10), b"OK")
            self.assertCountEqual([result.result(timeout=10) for result in results], [b"1"] + [b"0"] * (workers - 1))

        self.assertEqual(int(self.redis("HGET", live, 100) or 0) + int(self.redis("HGET", syncing, 100)), 3)
