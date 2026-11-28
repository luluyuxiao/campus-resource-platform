"""Compare RESP reply sizes for the old and current download-sync reads."""

import argparse
from contextlib import contextmanager
import json
from pathlib import Path
import socket
import statistics
import subprocess
import tempfile
import time
import uuid


def read_reply(stream):
    header = stream.readline()
    if not header.endswith(b"\r\n"):
        raise ConnectionError("Redis reply truncated")
    payload = header[1:-2]
    if header.startswith(b"$"):
        length = int(payload)
        if length == -1:
            return None, len(header)
        contents = stream.read(length + 2)
        if len(contents) != length + 2 or not contents.endswith(b"\r\n"):
            raise ConnectionError("Incomplete Redis bulk reply")
        return contents[:-2], len(header) + len(contents)
    if header.startswith(b"*"):
        values = []
        wire_size = len(header)
        for _ in range(int(payload)):
            value, size = read_reply(stream)
            values.append(value)
            wire_size += size
        return values, wire_size
    if header.startswith(b"-"):
        raise RuntimeError(payload.decode(errors="replace"))
    return payload, len(header)


def execute(connection, stream, *arguments):
    command = [str(arg).encode() for arg in arguments]
    connection.sendall(
        b"*%d\r\n" % len(command)
        + b"".join(b"$%d\r\n%s\r\n" % (len(part), part) for part in command)
    )
    return read_reply(stream)


def scan_batch(connection, stream, key, batch_size):
    cursor = b"0"
    fields = 0
    wire_size = 0
    commands = 0
    while True:
        (cursor, page), size = execute(connection, stream, "HSCAN", key, cursor.decode(), "COUNT", batch_size)
        fields += len(page) // 2
        wire_size += size
        commands += 1
        if cursor == b"0" or fields >= batch_size:
            return fields, wire_size, commands


def timed_read(read):
    start = time.perf_counter_ns()
    fields, wire_size, commands = read()
    return (time.perf_counter_ns() - start) / 1_000_000, fields, wire_size, commands


def summarize(samples):
    elapsed, fields, wire, commands = zip(*samples)
    return {
        "replyBytesMedian": statistics.median(wire),
        "replyFieldsMedian": statistics.median(fields),
        "commandsMedian": statistics.median(commands),
        "clientElapsedMsMedian": round(statistics.median(elapsed), 3),
    }


def benchmark(connection, stream, field_count, batch_size, runs):
    key = f"crp:bench:download-hash:{uuid.uuid4().hex}"

    def read_all():
        fields, size = execute(connection, stream, "HGETALL", key)
        return len(fields) // 2, size, 1

    def read_batch():
        return scan_batch(connection, stream, key, batch_size)

    try:
        for start in range(1, field_count + 1, 1_000):
            values = [value for field in range(start, min(start + 1_000, field_count + 1))
                      for value in (field, 1)]
            execute(connection, stream, "HSET", key, *values)
            if start == 1:
                execute(connection, stream, "EXPIRE", key, 300)
        if int(execute(connection, stream, "HLEN", key)[0]) != field_count:
            raise RuntimeError("Synthetic Hash has unexpected cardinality")
        read_all()
        read_batch()
        samples = {"HGETALL": [], "HSCAN": []}
        methods = [("HGETALL", read_all), ("HSCAN", read_batch)]
        for index in range(runs):
            for name, read in methods if index % 2 == 0 else reversed(methods):
                samples[name].append(timed_read(read))
        return {"fields": field_count, **{name: summarize(values) for name, values in samples.items()}}
    finally:
        execute(connection, stream, "UNLINK", key)


@contextmanager
def isolated_redis(executable):
    with tempfile.TemporaryDirectory(prefix="crp-hscan-", dir="/tmp") as directory:
        endpoint = Path(directory) / "redis.sock"
        with (Path(directory) / "redis.log").open("wb") as log:
            server = subprocess.Popen(
                [executable, "--port", "0", "--unixsocket", str(endpoint), "--unixsocketperm", "700",
                 "--save", "", "--appendonly", "no", "--dir", directory],
                stdout=log, stderr=subprocess.STDOUT,
            )
            try:
                deadline = time.monotonic() + 5
                while not endpoint.exists() and server.poll() is None and time.monotonic() < deadline:
                    time.sleep(0.025)
                if not endpoint.exists():
                    raise RuntimeError("Isolated Redis did not start")
                with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as connection:
                    connection.settimeout(12)
                    connection.connect(str(endpoint))
                    yield connection
            finally:
                if server.poll() is None:
                    server.terminate()
                try:
                    server.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    server.kill()
                    server.wait()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--redis-server", default="redis-server", help="Redis executable for a private test instance")
    parser.add_argument("--fields", type=int, nargs="+", default=[100, 10_000, 100_000])
    parser.add_argument("--batch-size", type=int, default=500)
    parser.add_argument("--runs", type=int, default=9)
    args = parser.parse_args()
    if not 1 <= args.runs <= 50 or not 1 <= args.batch_size <= 10_000:
        parser.error("Use 1–50 runs and a batch size of 1–10000")
    if any(not 1 <= fields <= 1_000_000 for fields in args.fields):
        parser.error("Use 1–1000000 fields per synthetic Hash")
    with isolated_redis(args.redis_server) as connection:
        with connection.makefile("rb") as stream:
            results = [benchmark(connection, stream, size, args.batch_size, args.runs) for size in args.fields]
    print(json.dumps({"runs": args.runs, "batchSize": args.batch_size, "results": results}, indent=2))


if __name__ == "__main__":
    main()
