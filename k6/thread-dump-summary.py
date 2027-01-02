#!/usr/bin/env python3
"""[#91] thread dump를 멈춘 자리별로 묶어 센다.

사용: python3 k6/thread-dump-summary.py k6/results/thread-dump/<라벨> [<라벨2> ...]

Tomcat 요청 스레드(http-nio-8080-exec-*)만 센다. 분류 규칙(위에서부터 먼저 맞는 것):
  커넥션 대기      스택에 HikariPool.getConnection
  MySQL 응답 대기  com.mysql 드라이버가 소켓 읽기 중 (쿼리를 보내고 결과를 기다림 = 락 대기 포함)
  Redis 대기       io.lettuce 가 결과를 기다림
  놀고 있음        TaskQueue.take 등 일감 대기
  일하는 중        그 밖의 RUNNABLE
  그 밖의 대기     그 밖의 WAITING / TIMED_WAITING / BLOCKED
MySQL 응답 대기는 스택에서 가장 가까운 com.shelfeed 프레임(어느 코드 줄의 쿼리인지)도 함께 센다.
"""
import re
import sys
from collections import Counter
from pathlib import Path

CATS = ["커넥션 대기", "MySQL 응답 대기", "Redis 대기", "일하는 중", "그 밖의 대기", "놀고 있음"]


def parse(path):
    text = Path(path).read_text(errors="replace")
    for block in re.split(r"\n(?=\")", text):
        m = re.match(r'"([^"]+)"', block)
        if not m or not m.group(1).startswith("http-nio-8080-exec-"):
            continue
        sm = re.search(r"java\.lang\.Thread\.State: (\w+)", block)
        yield m.group(1), (sm.group(1) if sm else "?"), block


def classify(state, block):
    if "HikariPool.getConnection" in block:
        return "커넥션 대기"
    if "com.mysql.cj" in block and re.search(r"(socketRead|NioSocketImpl\.read|SocketDispatcher\.read|NioSocketImpl\.park|SocketInputStream\.read)", block):
        return "MySQL 응답 대기"
    if "io.lettuce" in block and state != "RUNNABLE":
        return "Redis 대기"
    if re.search(r"(TaskQueue\.take|TaskQueue\.poll|LinkedBlockingQueue\.(take|poll))", block):
        return "놀고 있음"
    if state == "RUNNABLE":
        return "일하는 중"
    return "그 밖의 대기"


def app_frame(block):
    for line in block.splitlines():
        m = re.search(r"at (com\.shelfeed\.[\w.$]+)\((\w+\.java:\d+)\)", line)
        if m and "$$" not in m.group(1):
            cls_method = m.group(1).rsplit(".", 2)
            return f"{cls_method[-2]}.{cls_method[-1]} ({m.group(2)})"
    return "(앱 프레임 없음)"


def summarize(d):
    d = Path(d)
    dumps = sorted(d.glob("dump-*.txt"), key=lambda p: int(p.stem.split("-")[1]))
    per_dump, per_thread, frames = [], {}, Counter()
    for p in dumps:
        c = Counter()
        for name, state, block in parse(p):
            cat = classify(state, block)
            c[cat] += 1
            per_thread.setdefault(name, []).append(cat)
            if cat == "MySQL 응답 대기":
                frames[app_frame(block)] += 1
        per_dump.append(c)
    n = len(per_dump)
    print(f"\n## {d.name}  (덤프 {n}장)")
    totals = [sum(c.values()) for c in per_dump]
    print("| 멈춘 자리 | " + " | ".join(f"#{i+1}" for i in range(n)) + " | 평균 | 평균 비율 | 모든 장에서 같은 자리 |")
    print("|---|" + "---|" * (n + 3))
    for cat in CATS:
        vals = [c[cat] for c in per_dump]
        avg = sum(vals) / n
        share = avg / (sum(totals) / n) * 100 if sum(totals) else 0
        sticky = sum(1 for cats in per_thread.values() if len(cats) == n and all(x == cat for x in cats))
        print(f"| {cat} | " + " | ".join(str(v) for v in vals) + f" | {avg:.0f} | {share:.1f}% | {sticky} |")
    print("| **합계** | " + " | ".join(str(t) for t in totals) + f" | {sum(totals)/n:.0f} | 100% | |")
    if frames:
        print("\nMySQL 응답 대기 스레드가 서 있던 코드 줄 (전 장 합계):")
        for f, k in frames.most_common(6):
            print(f"- {f}: {k}")
    lock_files = sorted(d.glob("locks-*.txt"), key=lambda p: int(p.stem.split("-")[1]))
    if lock_files:
        counts = []
        for f in lock_files:
            lines = f.read_text().splitlines()
            counts.append(lines[0] if lines else "?")
        print("\n같은 순간 sys.innodb_lock_waits 행 수: " + ", ".join(counts))
    metric_files = sorted(d.glob("metrics-*.txt"), key=lambda p: int(p.stem.split("-")[1]))
    if metric_files:
        labels = {"hikaricp_connections_active": "Hikari active",
                  "hikaricp_connections_pending": "Hikari pending",
                  "tomcat_threads_busy_threads": "Tomcat busy"}
        for key, label in labels.items():
            vals = []
            for f in metric_files:
                m = re.search(rf"^{key}\{{.*\}} ([\d.]+)", f.read_text(), re.M)
                vals.append(str(int(float(m.group(1)))) if m else "?")
            print(f"같은 순간 {label}: " + ", ".join(vals))

if __name__ == "__main__":
    for arg in sys.argv[1:]:
        summarize(arg)
