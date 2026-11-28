"""Compare the two Redis download-count paths on the same private server."""

import argparse
import json
import math
from pathlib import Path
import statistics
import time

from bench_download_hash import execute, isolated_redis


SCRIPT_PATH = (Path(__file__).resolve().parents[2]
               / "campus-resource-platform/src/main/resources/lua/download-count.lua")


def measure(count, redis, profile, namespace, operations):
    live = f"{namespace}:live"
    if profile == "repeat":
        redis("SET", f"{namespace}:0", "1", "EX", 600)

    elapsed = []
    confirmed = 0
    start = time.perf_counter_ns()
    for index in range(operations):
        marker = f"{namespace}:{index if profile == 'first' else 0}"
        sample_start = time.perf_counter_ns()
        confirmed += count(marker, live)
        elapsed.append((time.perf_counter_ns() - sample_start) / 1_000)
    wall_seconds = (time.perf_counter_ns() - start) / 1_000_000_000

    expected = operations if profile == "first" else 0
    delta = redis("HGET", live, 100)
    if confirmed != expected or int(delta or 0) != expected:
        raise AssertionError("Download count differs from the expected total")
    marker_count = operations if profile == "first" else 1
    for start in range(0, marker_count, 500):
        redis("DEL", *(f"{namespace}:{index}" for index in range(start, min(start + 500, marker_count))))
    redis("DEL", live)

    ordered = sorted(elapsed)
    return {
        "p50Us": statistics.median(elapsed),
        "p95Us": ordered[math.ceil(len(elapsed) * 0.95) - 1],
        "operationsPerSecond": operations / wall_seconds,
    }


def benchmark(connection, stream, operations, runs):
    def redis(*args):
        return execute(connection, stream, *args)[0]

    sha = redis("SCRIPT", "LOAD", SCRIPT_PATH.read_text()).decode()

    def separate(marker, live):
        if redis("SET", marker, "1", "NX", "EX", 600) is None:
            return 0
        redis("HINCRBY", live, 100, 1)
        return 1

    def scripted(marker, live):
        return int(redis("EVALSHA", sha, 2, marker, live, 600, 100))

    methods = (("separate", separate), ("lua", scripted))
    results = {}
    for profile in ("first", "repeat"):
        samples = {name: [] for name, _ in methods}
        for name, count in methods:
            measure(count, redis, profile, f"warm:{profile}:{name}", 100)
        for index in range(runs):
            order = methods if index % 2 == 0 else reversed(methods)
            for name, count in order:
                samples[name].append(measure(count, redis, profile, f"{profile}:{name}:{index}", operations))
        results[profile] = {
            name: {metric: round(statistics.median(sample[metric] for sample in values), 2)
                   for metric in values[0]}
            for name, values in samples.items()
        }
    return results


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--redis-server", default="redis-server")
    parser.add_argument("--operations", type=int, default=2_000)
    parser.add_argument("--runs", type=int, default=5)
    args = parser.parse_args()
    if not 1 <= args.operations <= 10_000 or not 1 <= args.runs <= 20:
        parser.error("Use 1–10000 operations and 1–20 runs")
    with isolated_redis(args.redis_server) as connection, connection.makefile("rb") as stream:
        results = benchmark(connection, stream, args.operations, args.runs)
    print(json.dumps({"operationsPerRun": args.operations, "runs": args.runs, "results": results}, indent=2))


if __name__ == "__main__":
    main()
