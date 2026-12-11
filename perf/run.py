"""Run one reproducible, independently seeded T21 arrival-rate stage (Python 3.12+)."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import time
from urllib.parse import urlsplit

import psutil
import redis


def stop_load(process):
    try:
        process.terminate()
        process.wait(timeout=5)
    except (subprocess.TimeoutExpired, OSError, KeyboardInterrupt):
        process.kill()
        process.wait()


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("scenario", choices=("registration", "withdrawal"))
    p.add_argument("--run", type=int, required=True)
    p.add_argument("--rate", type=int, default=1000)
    p.add_argument("--seconds", type=int, default=180)
    p.add_argument("--students", type=int, default=30000)
    p.add_argument("--classes", type=int, default=1500)
    p.add_argument("--baseline", type=int, default=5)
    p.add_argument("--sample-every", type=int, default=997)
    p.add_argument("--start-vus", type=int, default=32)
    p.add_argument("--max-vus", type=int, default=200)
    p.add_argument("--drain", type=int, default=180)
    http = p.add_mutually_exclusive_group()
    http.add_argument("--http-port", type=int, default=18081)
    http.add_argument("--base-url", help="HTTP(S) origin of the test gateway or enrollment service")
    p.add_argument("--redis-host", default="127.0.0.1")
    p.add_argument("--redis-port", type=int, default=16379)
    p.add_argument("--redis-db", type=int, default=0)
    p.add_argument("--mysql-host", default="127.0.0.1")
    p.add_argument("--mysql-db", default="t21_perf")
    p.add_argument("--mysql-port", type=int, default=19306)
    p.add_argument("--out", type=Path, required=True)
    p.add_argument("--key-file", type=Path, required=True)
    p.add_argument("--k6", default="k6")
    a = p.parse_args()
    base_url = a.base_url if a.base_url is not None else f"http://127.0.0.1:{a.http_port}"
    try:
        origin = urlsplit(base_url)
        port = origin.port
    except ValueError:
        p.error("Invalid HTTP(S) origin.")
    if (origin.scheme not in ("http", "https") or not origin.hostname or origin.username is not None
            or origin.path not in ("", "/") or origin.query or origin.fragment or port == 0):
        p.error("Use an HTTP(S) origin without credentials, path, query or fragment.")
    directory = Path(__file__).resolve().parent
    out = a.out.resolve() / str(a.run)
    out.mkdir(parents=True, exist_ok=False)
    cases = a.rate * a.seconds
    fixture = [str(directory / "fixture.py"), a.scenario, "--run", str(a.run), "--students", str(a.students),
               "--classes", str(a.classes), "--cases", str(cases), "--baseline", str(a.baseline),
               "--drain", str(a.drain), "--redis-host", a.redis_host, "--redis-port", str(a.redis_port),
               "--redis-db", str(a.redis_db), "--mysql-host", a.mysql_host, "--mysql-db", a.mysql_db,
               "--mysql-port", str(a.mysql_port)]

    def phase(action):
        result = subprocess.run([sys.executable, "-B", fixture[0], action, *fixture[1:]],
                                capture_output=True, text=True)
        if result.stdout:
            (out / (action + ".json")).write_text(result.stdout, encoding="utf-8")
            print(result.stdout.strip(), flush=True)
        if result.returncode:
            sys.stderr.write(result.stderr)
            raise SystemExit(result.returncode)

    if not a.key_file.is_file() or not a.rate > 0 or not 1 <= a.start_vus <= a.max_vus:
        p.error("An isolated signing-key file, positive rate and valid VU bounds are required.")
    phase("seed")
    variables = dict(RUN=a.run, RATE=a.rate, SECONDS=a.seconds, STUDENTS=a.students, CLASSES=a.classes,
                     CASES=cases, SCENARIO=a.scenario, START_VUS=a.start_vus, MAX_VUS=a.max_vus,
                     SAMPLE_EVERY=a.sample_every, T21_KEY_FILE=a.key_file.resolve(), BASE_URL=base_url.rstrip("/"),
                     RESULT=out / "k6.json")
    command = [a.k6, "run", "--quiet", "--log-output=none"]
    for k, v in variables.items():
        command += ["-e", f"{k}={v}"]
    command.append(str(directory / "peak.js"))
    samples = []
    psutil.cpu_percent()
    start = time.monotonic()
    with (redis.Redis(host=a.redis_host, port=a.redis_port, db=a.redis_db,
                      password=os.environ.get("T21_REDIS_PASSWORD"), socket_timeout=2) as r,
          (out / "k6.stdout").open("w", encoding="utf-8") as console):
        process = subprocess.Popen(command, stdout=console)
        try:
            while process.poll() is None:
                time.sleep(1)
                sample = {"t": round(time.monotonic() - start, 2), "host_cpu_percent": psutil.cpu_percent(),
                          "host_available_bytes": psutil.virtual_memory().available,
                          "redis_unsettled": r.scard("dhu:rt:unsettled"), "redis_outbox": r.zcard("dhu:rt:outbox")}
                samples.append(sample)
        except BaseException as error:
            try:
                stop_load(process)
            except (OSError, KeyboardInterrupt) as cleanup_error:
                error.add_note(f"Failed to stop k6: {cleanup_error}")
            raise
    (out / "resources.json").write_text(json.dumps(samples, indent=2), encoding="utf-8")
    phase("audit")
    if process.returncode:
        return process.returncode
    print(json.dumps(summarize(out)), flush=True)
    return 0


def summarize(out):
    data = json.loads((out / "k6.json").read_text(encoding="utf-8"))
    audit = json.loads((out / "audit.json").read_text(encoding="utf-8"))
    resources = json.loads((out / "resources.json").read_text(encoding="utf-8"))
    seconds = data["seconds"]
    cases = data["rate"] * seconds
    metrics = data["metrics"]

    def count(name):
        return metrics.get(name, {}).get("count", 0)
    remaining = cases - count("t21_posts")
    attempts = count("t21_posts")
    valid_results = count("t21_accepted") + count("t21_full") + count("t21_expected_invalid")
    error_rate = metrics.get("t21_unexpected_error", {}).get("rate")
    latency = metrics.get("t21_accepted_write_ms", {})
    samples = count("t21_visibility_samples")
    fast = metrics.get("t21_sample_within_3s", {}).get("passes", 0)
    criteria = {
        "scheduled_posts_complete": remaining == 0,
        "http_responses_at_offered_rate": attempts - count("t21_transport_errors") == cases,
        "valid_business_result_fraction": valid_results / attempts if attempts else None,
        "unexpected_errors_below_0_1_percent": error_rate is not None and error_rate < 0.001,
        "accepted_p95_below_300_ms": latency.get("p(95)", float("inf")) < 300,
        "accepted_p99_below_800_ms": latency.get("p(99)", float("inf")) < 800,
        "all_sampled_visible_within_3s": samples > 0 and fast == samples,
        "accounting_passed": audit["passed"],
    }
    passed = all(v for k, v in criteria.items() if k != "valid_business_result_fraction")
    report = {"planned": cases, "sent": count("t21_posts"), "unstarted": remaining,
              "post_attempt_rps": attempts / seconds,
              "received_http_rps": (attempts - count("t21_transport_errors")) / seconds,
              "accepted_rps": count("t21_accepted") / seconds,
              "db_events_per_commit_span_second": audit["db_events_per_commit_span_second"],
              "accepted_http": count("t21_accepted"), "distinct_accepted_redis": audit["redis_distinct_accepted"],
              "write_ms": metrics.get("t21_write_ms"), "accepted_write_ms": latency,
              "unexpected_error_rate": error_rate, "criteria": criteria, "target_met": passed,
              "matches_formal_peak_rate_and_duration": data["rate"] == 10000 and 180 <= seconds <= 300,
              "peak_unsettled": max((s["redis_unsettled"] for s in resources), default=None),
              "peak_cpu_percent": max((s["host_cpu_percent"] for s in resources), default=None),
              "min_available_gib": min((s["host_available_bytes"] / 2**30 for s in resources), default=None)}
    (out / "summary.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
    return report


if __name__ == "__main__":
    sys.exit(main())
