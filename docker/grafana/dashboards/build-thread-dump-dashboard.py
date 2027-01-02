#!/usr/bin/env python3
"""[#91] 조회수 행 락 실험 thread dump 대시보드 두 개를 만든다.

- shelfeed-td-before : 고치기 전(72328bb) 폭풍 구간. 덤프에서 센 숫자 + 같은 시각 Prometheus 지표
- shelfeed-td-after  : 고친 뒤(main) 폭풍 구간. 전/후 비교 + offset 37m 으로 고치기 전 실행을 겹쳐 그림

덤프 숫자는 k6/thread-dump-summary.py 결과를 TestData CSV로 넣는다(Prometheus에 없는 값).
실행: python3 docker/grafana/dashboards/build-thread-dump-dashboard.py
"""
import json
from pathlib import Path

HERE = Path(__file__).parent
PROM = {"type": "prometheus", "uid": "prometheus"}
TD = {"type": "grafana-testdata-datasource", "uid": "testdata"}
RED, GREEN, BLUE, GRAY, ORANGE = "#F2495C", "#73BF69", "#5794F2", "#8E8E8E", "#FF9830"
# 고친 뒤 실행은 고치기 전 실행보다 37분 늦게 시작했다(17:29:05 → 18:06:07)
OFFSET = "37m"


def csv(ref, content):
    return {"refId": ref, "datasource": TD, "scenarioId": "csv_content", "csvContent": content}


def prom(ref, expr, legend):
    return {"refId": ref, "datasource": PROM, "expr": expr, "legendFormat": legend, "range": True}


def stat(pid, title, x, y, w, h, target, color, unit="none", desc=""):
    return {
        "id": pid, "type": "stat", "title": title, "description": desc,
        "gridPos": {"x": x, "y": y, "w": w, "h": h},
        "datasource": target["datasource"], "targets": [target],
        "fieldConfig": {"defaults": {"unit": unit, "color": {"mode": "fixed", "fixedColor": color},
                                     "decimals": 0}, "overrides": []},
        "options": {"colorMode": "value", "graphMode": "none", "textMode": "value", "justifyMode": "center",
                    "reduceOptions": {"calcs": ["lastNotNull"], "fields": "", "values": False}},
    }


def bars(pid, title, x, y, w, h, content, color, desc=""):
    return {
        "id": pid, "type": "bargauge", "title": title, "description": desc,
        "gridPos": {"x": x, "y": y, "w": w, "h": h},
        "datasource": TD, "targets": [csv("A", content)],
        "fieldConfig": {"defaults": {"color": {"mode": "fixed", "fixedColor": color}, "min": 0, "decimals": 0},
                        "overrides": []},
        "options": {"orientation": "horizontal", "displayMode": "basic", "showUnfilled": True,
                    "valueMode": "color", "namePlacement": "top", "sizing": "manual", "minVizHeight": 44, "maxVizHeight": 44, "text": {"titleSize": 14, "valueSize": 20},
                    "reduceOptions": {"calcs": [], "fields": "", "values": True}},
    }


def series(pid, title, x, y, w, h, targets, overrides=(), unit="none", desc=""):
    return {
        "id": pid, "type": "timeseries", "title": title, "description": desc,
        "gridPos": {"x": x, "y": y, "w": w, "h": h},
        "datasource": PROM, "targets": list(targets),
        "fieldConfig": {"defaults": {"unit": unit, "custom": {"lineWidth": 2, "fillOpacity": 10, "showPoints": "never"}},
                        "overrides": list(overrides)},
        "options": {"legend": {"displayMode": "list", "placement": "bottom"}, "tooltip": {"mode": "multi"}},
    }


def color(name, c):
    return {"matcher": {"id": "byName", "options": name},
            "properties": [{"id": "color", "value": {"mode": "fixed", "fixedColor": c}}]}


def row(pid, title, y):
    return {"id": pid, "type": "row", "title": title, "collapsed": False, "panels": [],
            "gridPos": {"x": 0, "y": y, "w": 24, "h": 1}}


def dashboard(uid, title, t_from, t_to, panels):
    return {"uid": uid, "title": title, "tags": ["shelfeed", "thread-dump", "#91"], "timezone": "browser",
            "time": {"from": t_from, "to": t_to}, "refresh": "", "schemaVersion": 39, "editable": True,
            "annotations": {"list": [{"builtIn": 1, "datasource": {"type": "grafana", "uid": "-- Grafana --"},
                                      "enable": True, "iconColor": RED, "name": "thread dump", "hide": True,
                                      "type": "dashboard"}]},
            "panels": panels}


APP = 'application="shelfeed"'
BUSY = f'tomcat_threads_busy_threads{{{APP}}}'
PEND = f'hikaricp_connections_pending{{{APP}}}'
ACTIVE = f'hikaricp_connections_active{{{APP}}}'
LOCK = 'rate(mysql_global_status_innodb_row_lock_waits{job="mysqld-exporter"}[1m])'
RPS = f'sum(rate(http_server_requests_seconds_count{{{APP},uri!~"/actuator.*"}}[1m]))'

before = dashboard(
    "shelfeed-td-before", "Shelfeed — thread dump · 고치기 전 (조회수 UPDATE가 트랜잭션 맨 앞)",
    "2027-01-02T08:31:30.000Z", "2027-01-02T08:36:30.000Z",
    [
        row(1, "폭풍 중 thread dump — Tomcat 요청 스레드 2,000개, 5초 간격 5장 평균", 0),
        stat(2, "커넥션 대기 스레드", 0, 1, 6, 4, csv("A", "v\n1960"), RED),
        stat(3, "전체 요청 스레드 중 비율", 6, 1, 6, 4, csv("A", "v\n98.0"), RED, "percent"),
        stat(4, "5장 모두 같은 자리에 선 스레드", 12, 1, 6, 4, csv("A", "v\n1812"), ORANGE),
        stat(5, "MySQL 응답 대기 스레드 (= 풀 크기 8)", 18, 1, 6, 4, csv("A", "v\n8"), BLUE),
        bars(6, "스레드가 멈춘 자리 (5장 평균)", 0, 5, 8, 7,
             "자리,스레드\n커넥션 대기,1960\nMySQL 응답 대기,8\n일하는 중,0\n놀고 있음,32", RED),
        bars(7, "커넥션 대기 스레드는 어디서 왔나 (덤프 #3)", 8, 5, 8, 7,
             "자리,스레드\n감상글 상세 ReviewController,983\nJWT 인증 필터 JwtAuthenticationFilter:41,982\n피드·검색·로그인 등,21", ORANGE,
             "절반은 컨트롤러에 가기 전, 요청자를 DB에서 읽는 인증 단계에서 커넥션을 기다렸다"),
        bars(8, "MySQL 응답 대기 스레드가 서 있던 줄 (5장 합계)", 16, 5, 8, 7,
             "자리,횟수\nReviewService.getReview:98 조회수 UPDATE,32\n그 밖 (인증·태그 조회),7", BLUE),
        row(9, "같은 시각의 지표 (Prometheus) — 덤프는 17:35:01~25에 떴다", 12),
        series(10, "Tomcat 바쁜 스레드 vs Hikari 커넥션 대기", 0, 13, 12, 8,
               [prom("A", BUSY, "Tomcat busy"), prom("B", PEND, "Hikari pending")],
               [color("Tomcat busy", ORANGE), color("Hikari pending", RED)]),
        series(11, "Hikari 활성 커넥션 (풀 8)", 12, 13, 6, 8,
               [prom("A", ACTIVE, "active")], [color("active", BLUE)], desc="풀 최대 8"),
        series(12, "행 락 대기 발생률", 18, 13, 6, 8,
               [prom("A", LOCK, "row lock waits/s")], [color("row lock waits/s", RED)], "ops"),
    ])

after = dashboard(
    "shelfeed-td-after", "Shelfeed — thread dump · 고친 뒤 (GET 쓰기 제거 + 상세 캐시 + Redis 누적·분당 배치)",
    "2027-01-02T09:08:30.000Z", "2027-01-02T09:13:30.000Z",
    [
        row(1, "같은 부하, 다시 뜬 thread dump — 5장 평균", 0),
        stat(2, "커넥션 대기 스레드 · 전 1,960", 0, 1, 6, 4, csv("A", "v\n0"), GREEN),
        stat(3, "MySQL 락 대기 행 · 전 15~28", 6, 1, 6, 4, csv("A", "v\n0"), GREEN),
        stat(4, "Redis 응답 대기 스레드 · 전 0", 12, 1, 6, 4, csv("A", "v\n1100"), ORANGE,
             desc="전체 요청 스레드의 55.0%"),
        stat(5, "놀고 있는 스레드 · 전 32", 18, 1, 6, 4, csv("A", "v\n894"), BLUE),
        {
            "id": 6, "type": "barchart", "title": "스레드가 멈춘 자리 — 고치기 전 vs 고친 뒤",
            "gridPos": {"x": 0, "y": 5, "w": 14, "h": 8}, "datasource": TD,
            "targets": [csv("A", "자리,고치기 전,고친 뒤\n커넥션 대기,1960,0\nMySQL 응답 대기,8,0\nRedis 응답 대기,0,1100\n일하는 중,0,6\n놀고 있음,32,894")],
            "fieldConfig": {"defaults": {"min": 0, "decimals": 0, "custom": {"fillOpacity": 85, "lineWidth": 0}},
                            "overrides": [color("고치기 전", RED), color("고친 뒤", GREEN)]},
            "options": {"orientation": "horizontal", "showValue": "always", "groupWidth": 0.75, "barWidth": 0.9,
                        "xTickLabelRotation": 0, "text": {"valueSize": 14}, "legend": {"displayMode": "list", "placement": "bottom"},
                        "tooltip": {"mode": "multi"}},
        },
        bars(7, "Redis 응답 대기 스레드가 서 있던 줄 (5장 합계) · Redis CPU 1%", 14, 5, 10, 8,
             "자리,횟수\n조회 중복 확인·누적 ViewCountService,2615\n차단 관계 MemberRelationCache,1476\n로그아웃 토큰 RedisService.isBlacklisted,1393", ORANGE,
             "Redis가 느린 게 아니라 요청 하나가 Redis에 여러 번 묻고 그때마다 기다린다"),
        row(8, "같은 부하의 두 실행을 겹쳐 그림 (Prometheus, 고치기 전 = offset 37m) — 덤프는 18:12:02~28", 13),
        series(9, "Hikari 커넥션 대기", 0, 14, 8, 7,
               [prom("A", f"{PEND} offset {OFFSET}", "고치기 전"), prom("B", PEND, "고친 뒤")],
               [color("고치기 전", RED), color("고친 뒤", GREEN)]),
        series(10, "MySQL 행 락 대기 발생률", 8, 14, 8, 7,
               [prom("A", LOCK.replace("[1m])", f"[1m] offset {OFFSET})"), "고치기 전"), prom("B", LOCK, "고친 뒤")],
               [color("고치기 전", RED), color("고친 뒤", GREEN)], "ops"),
        series(11, "처리량 (요청/s)", 16, 14, 8, 7,
               [prom("A", RPS.replace("[1m]))", f"[1m] offset {OFFSET}))"), "고치기 전"), prom("B", RPS, "고친 뒤")],
               [color("고치기 전", RED), color("고친 뒤", GREEN)], "reqps"),
    ])

for d in (before, after):
    (HERE / f"{d['uid']}.json").write_text(json.dumps(d, ensure_ascii=False, indent=2) + "\n")
    print("wrote", d["uid"])
