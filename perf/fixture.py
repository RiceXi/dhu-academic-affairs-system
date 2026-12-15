"""Seed or audit a disposable T21 database and Redis mirror."""
import argparse
import json
import os
import re
import sys
import time
from collections import Counter
from itertools import batched

import pymysql
import redis


class Fixture:
    def __init__(self, args):
        self.args = args
        self.run = args.run
        self.version = f"t21-{self.run}"
        self.prefix = f"dhu:rt:v:{self.version}:"
        self.hot = max(1, args.classes // 20)
        self.r = redis.Redis(host=args.redis_host, port=args.redis_port, db=args.redis_db,
                             password=os.environ.get("T21_REDIS_PASSWORD"), decode_responses=True)
        self.db = pymysql.connect(host=args.mysql_host, port=args.mysql_port, user="t21",
                                  password=os.environ.get("T21_MYSQL_PASSWORD", ""),
                                  database=args.mysql_db, charset="utf8mb4")

    def student(self, i):
        return f"t21-{self.run}-s-{i % self.args.students}"

    def teaching_class(self, i, offset=0):
        student = i % self.args.students
        slot = i // self.args.students + offset
        block, residue = divmod(student, 10)
        if residue < 3:
            pos = (block * 3 + residue + slot) % self.hot
        else:
            pos = self.hot + (block * 7 + residue - 3 + slot) % (self.args.classes - self.hot)
        return self.run * 100000 + pos

    def enrollments(self):
        if self.args.scenario == "withdrawal":
            for i in range(self.args.cases):
                yield i, self.teaching_class(i)
        else:
            slots = (self.args.cases + self.args.students - 1) // self.args.students
            for i in range(self.args.baseline * self.args.students):
                yield i, self.teaching_class(i, offset=slots)

    def seed(self):
        a = self.args
        if self.r.get(self.prefix + "ready") or self.r.scard("dhu:rt:unsettled"):
            raise SystemExit("Use a fresh run number and drain existing reservations before publishing.")
        previous = self.r.get("dhu:rt:active")
        if previous and not previous.startswith("t21-"):
            raise SystemExit("Active snapshot belongs to another fixture.")
        existing = Counter(c for _, c in self.enrollments())
        requests = Counter(self.teaching_class(i) for i in range(a.cases))
        pipe = self.r.pipeline(transaction=False)
        with self.db.cursor() as sql:
            sql.execute("SELECT COUNT(*) FROM rt_class WHERE round_id=%s", (self.run,))
            if sql.fetchone()[0]:
                raise SystemExit("Round already exists. Select a fresh run number.")
            if not self.r.set(self.prefix + "building", "1", nx=True):
                raise SystemExit("Partially prepared Redis namespace exists. Choose a fresh run number.")
            for n in range(a.classes):
                c = self.run * 100000 + n
                # Reserve fewer seats than applicants in popular classes at registration opening.
                free = (max(1, requests[c] * 3 // 4) if n < self.hot else requests[c]) if a.scenario == "registration" else 0
                sql.execute("INSERT INTO rt_class(class_id,round_id,capacity,occupied) VALUES(%s,%s,%s,%s)",
                            (c, self.run, existing[c] + free, existing[c]))
                pipe.sadd(self.prefix + f"classes:{self.run}", c)
                pipe.hset(self.prefix + f"class:{c}", mapping={"cost": 0, "tokens": ""})
                pipe.hset(self.prefix + "available", c, free)
            pipe.execute()
            for chunk in batched(range(a.students), 1000):
                sql.executemany("INSERT INTO rt_student(student_id,max_credits,used_credits) VALUES(%s,9999,0)",
                                [(self.student(i),) for i in chunk])
                for i in chunk:
                    pipe.hset(self.prefix + "student:" + self.student(i), mapping={"max": 9999, "used": 0})
                pipe.execute()
            for chunk in batched(range(a.cases), 1000):
                # PyMySQL only batches VALUES tuples made entirely of placeholders.
                grants = [(self.student(i), self.teaching_class(i)) for i in chunk]
                sql.executemany("INSERT INTO rt_permission(student_id,class_id,can_register,can_withdraw) VALUES(%s,%s,%s,%s)",
                                [(student, c, True, True) for student, c in grants])
                for student, c in grants:
                    pipe.hset(self.prefix + f"allow:{c}", student, "RW")
                pipe.execute()
            for chunk in batched(self.enrollments(), 1000):
                rows = [(f"t21-{self.run}-e-{i}", self.student(i), self.run, c) for i, c in chunk]
                sql.executemany("INSERT INTO rt_enrollment(enrollment_id,student_id,round_id,class_id,active) VALUES(%s,%s,%s,%s,%s)",
                                [(*row, True) for row in rows])
                for enrollment, student, _, c in rows:
                    pipe.hset(self.prefix + f"enrollment:{enrollment}", mapping={"student": student, "class": c})
                    pipe.hset(self.prefix + f"active:{student}", c, enrollment)
                pipe.execute()
            self.db.commit()
        now = int(time.time() * 1000)
        self.r.hset(self.prefix + f"round:{self.run}", mapping={
            "phase": "SECOND" if a.scenario == "registration" else "ADJUST", "opens": now - 60000,
            "closes": now + 86400000, "withdraw": "DIRECT", "waitlist": 0})
        self.r.set(self.prefix + "ready", 1)
        self.r.set("dhu:rt:active", self.version)
        return {"run": self.run, "classes": a.classes, "students": a.students, "cases": a.cases,
                "initial_active": sum(existing.values()), "hot_classes": self.hot, "scenario": a.scenario}

    def audit(self):
        start = time.monotonic()
        if self.r.get("dhu:rt:active") != self.version:
            raise SystemExit("Audit the active run before activating the next fixture.")
        deadline = time.monotonic() + self.args.drain
        while self.r.scard("dhu:rt:unsettled") and time.monotonic() < deadline:
            time.sleep(.5)
        operation = "REGISTER" if self.args.scenario == "registration" else "WITHDRAW"
        accepted = set()
        for chunk in batched(range(self.args.students), 500):
            pipe = self.r.pipeline(transaction=False)
            for i in chunk:
                pipe.hvals(f"dhu:rt:idem:{operation}:{self.student(i)}")
            for ids in pipe.execute():
                accepted.update(ids)
        with self.db.cursor() as sql:
            sql.execute("SELECT event_id,redis_synced FROM rt_event WHERE student_id LIKE %s", (f"t21-{self.run}-s-%",))
            events = dict(sql.fetchall())
            sql.execute("""SELECT TIMESTAMPDIFF(MICROSECOND,MIN(committed_at),MAX(committed_at))/1000000
                FROM rt_event WHERE student_id LIKE %s""", (f"t21-{self.run}-s-%",))
            span = float(sql.fetchone()[0] or 0)
            sql.execute("""SELECT c.class_id,c.capacity,c.occupied,COUNT(e.enrollment_id)
                FROM rt_class c LEFT JOIN rt_enrollment e ON e.class_id=c.class_id AND e.active=TRUE
                WHERE c.round_id=%s GROUP BY c.class_id,c.capacity,c.occupied ORDER BY c.class_id""", (self.run,))
            classes = sql.fetchall()
        free = self.r.hgetall(self.prefix + "available")
        mismatches = sum(1 for c, cap, occupied, rows in classes if
                         occupied != rows or not 0 <= occupied <= cap or free.get(str(c)) != str(cap - occupied))
        initial = self.args.students * self.args.baseline if operation == "REGISTER" else self.args.cases
        expected = initial + (len(events) if operation == "REGISTER" else -len(events))
        actual = sum(row[2] for row in classes)
        result = {"run": self.run, "redis_distinct_accepted": len(accepted), "db_events": len(events),
                  "missing_in_db": len(accepted - events.keys()), "missing_in_redis": len(events.keys() - accepted),
                  "unsynced_db_events": sum(not v for v in events.values()),
                  "remaining_unsettled": self.r.scard("dhu:rt:unsettled"), "classes": len(classes),
                  "class_accounting_mismatches": mismatches, "expected_active": expected, "actual_active": actual,
                  "audit_elapsed_s": round(time.monotonic() - start, 2), "db_commit_span_s": span,
                  "db_events_per_commit_span_second": round((len(events)-1) / span, 2) if span else None}
        result["passed"] = (accepted == events.keys() and all(events.values()) and not result["remaining_unsettled"]
                            and len(classes) == self.args.classes and actual == expected and not mismatches)
        return result


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("action", choices=("seed", "audit"))
    p.add_argument("scenario", choices=("registration", "withdrawal"))
    p.add_argument("--run", required=True, type=int)
    p.add_argument("--students", type=int, default=30000)
    p.add_argument("--classes", type=int, default=1500)
    p.add_argument("--cases", type=int, default=150000)
    p.add_argument("--baseline", type=int, default=5)
    p.add_argument("--drain", type=int, default=180)
    p.add_argument("--redis-host", default="127.0.0.1")
    p.add_argument("--redis-port", type=int, default=16379)
    p.add_argument("--redis-db", type=int, default=0)
    p.add_argument("--mysql-host", default="127.0.0.1")
    p.add_argument("--mysql-port", type=int, default=19306)
    p.add_argument("--mysql-db", default="t21_perf")
    a = p.parse_args()
    if not re.fullmatch(r"t21_perf(?:_[a-z0-9]+)?", a.mysql_db):
        p.error("Select a disposable t21_perf schema.")
    hot = a.classes // 20
    slots = (a.cases + max(a.students, 1) - 1) // max(a.students, 1)
    if not (0 < a.run < 1000000000 and 0 < a.students and 20 <= a.classes < 100000 and a.cases > 0
            and a.baseline >= 0 and slots + (a.baseline if a.scenario == "registration" else 0) <= hot):
        p.error("Choose positive sizes with enough distinct hot classes per student, or reduce --baseline.")
    fixture = Fixture(a)
    try:
        result = fixture.seed() if a.action == "seed" else fixture.audit()
        print(json.dumps(result, sort_keys=True))
        return 0 if result.get("passed", True) else 1
    finally:
        fixture.db.close()
        fixture.r.close()


if __name__ == "__main__":
    sys.exit(main())
