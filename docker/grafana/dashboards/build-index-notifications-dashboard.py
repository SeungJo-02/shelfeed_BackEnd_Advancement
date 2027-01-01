"""알림 인덱스 실험 대시보드(shelfeed-index-notifications.json)를 만든다.

    python3 docker/grafana/dashboards/build-index-notifications-dashboard.py

데이터소스
  - Prometheus  : 3309 DB 의 mysqld-exporter-index(job) 시계열, 앱의 http_server_requests
  - MySQL-index : 3309 DB 에 직접 SQL (performance_schema digest, information_schema 크기, mysql.slow_log)
"""
import json
import pathlib

PROM = {"type": "prometheus", "uid": "prometheus"}
SQL = {"type": "mysql", "uid": "mysql-index"}
JOB = 'job="mysqld-exporter-index"'
NOTI_URI = 'uri=~"/api/v1/notifications.*"'

panels = []
_id = 0
_y = 0


def nid():
    global _id
    _id += 1
    return _id


def row(title):
    global _y
    panels.append({"type": "row", "id": nid(), "title": title, "collapsed": False,
                   "gridPos": {"h": 1, "w": 24, "x": 0, "y": _y}})
    _y += 1


def ts(title, desc, targets, unit="short", x=0, w=12, h=8):
    return {"type": "timeseries", "id": nid(), "title": title, "description": desc, "datasource": PROM,
            "gridPos": {"h": h, "w": w, "x": x, "y": _y},
            "fieldConfig": {"defaults": {"unit": unit, "custom": {"lineWidth": 2, "fillOpacity": 10}}, "overrides": []},
            "options": {"legend": {"displayMode": "list", "placement": "bottom"}, "tooltip": {"mode": "multi"}},
            "targets": [dict(t, datasource=PROM, refId=chr(65 + i)) for i, t in enumerate(targets)]}


def sql_table(title, desc, sql, x=0, w=24, h=8):
    return {"type": "table", "id": nid(), "title": title, "description": desc, "datasource": SQL,
            "gridPos": {"h": h, "w": w, "x": x, "y": _y},
            "fieldConfig": {"defaults": {"custom": {"align": "auto"}}, "overrides": []},
            "options": {"showHeader": True, "cellHeight": "sm"},
            "targets": [{"datasource": SQL, "refId": "A", "format": "table", "rawQuery": True,
                         "editorMode": "code", "rawSql": sql}]}


def sql_stat(title, desc, sql, unit="short", x=0, w=4, h=4):
    return {"type": "stat", "id": nid(), "title": title, "description": desc, "datasource": SQL,
            "gridPos": {"h": h, "w": w, "x": x, "y": _y},
            "fieldConfig": {"defaults": {"unit": unit, "decimals": 1}, "overrides": []},
            "options": {"reduceOptions": {"calcs": ["lastNotNull"], "fields": "", "values": False},
                        "colorMode": "none", "graphMode": "none", "textMode": "value"},
            "targets": [{"datasource": SQL, "refId": "A", "format": "table", "rawQuery": True,
                         "editorMode": "code", "rawSql": sql}]}


def add(*ps, h=8):
    global _y
    panels.extend(ps)
    _y += h


# ── 0. 측정 절차 ────────────────────────────────────────────
PROCEDURE = """**측정할 때마다 (인덱스 전·후 각각)**

1. 부하 없이 5분 둔다. "행 읽기 방식"과 "슬로우 쿼리"의 **바닥값**(exporter·Grafana 자체 조회분)을 적는다
2. root 로 초기화한다 — `TRUNCATE TABLE performance_schema.events_statements_summary_by_digest; TRUNCATE TABLE mysql.slow_log;`
3. 같은 k6 시나리오를 돌린다
4. 시계열은 바닥값을 뺀 차이로, 쿼리별 표는 누적값 그대로 읽는다

로컬 전용 DB다. 운영 수치가 아니다. 디스크 속도·t3 CPU 크레딧·네트워크 지연은 운영과 다르다."""
panels.append({"type": "text", "id": nid(), "title": "측정 절차",
               "gridPos": {"h": 7, "w": 24, "x": 0, "y": _y},
               "options": {"mode": "markdown", "content": PROCEDURE}})
_y += 7

# ── 1. 실험 조건 ────────────────────────────────────────────────
row("실험 조건 — 전용 DB 3309 (운영 RDS db.t3.micro 맞춤, 로컬 전용)")
add(
    sql_stat("버퍼 풀", "innodb_buffer_pool_size. 운영 db.t3.micro 추정값(약 549~558 MiB)에 맞춘 값",
             "SELECT @@innodb_buffer_pool_size AS v", unit="bytes", x=0),
    sql_stat("notifications 행 수 (추정)", "information_schema.TABLES.TABLE_ROWS — InnoDB 추정치라 정확한 값은 COUNT(*)로 확인한다",
             "SELECT TABLE_ROWS AS v FROM information_schema.TABLES WHERE TABLE_SCHEMA='shelfeed' AND TABLE_NAME='notifications'", x=4),
    sql_stat("notifications 데이터", "DATA_LENGTH(PK 클러스터드 인덱스 포함). information_schema_stats_expiry=0 이라 캐시 없이 바로 반영된다",
             "SELECT DATA_LENGTH AS v FROM information_schema.TABLES WHERE TABLE_SCHEMA='shelfeed' AND TABLE_NAME='notifications'", unit="bytes", x=8),
    sql_stat("notifications 인덱스", "INDEX_LENGTH. 보조 인덱스 크기 합. PK(클러스터드)는 DATA_LENGTH 에 들어간다",
             "SELECT INDEX_LENGTH AS v FROM information_schema.TABLES WHERE TABLE_SCHEMA='shelfeed' AND TABLE_NAME='notifications'", unit="bytes", x=12),
    sql_stat("notifications 인덱스 개수", "PK 포함. 인덱스 넣기 전에는 1(PK)이어야 한다",
             "SELECT COUNT(DISTINCT INDEX_NAME) AS v FROM information_schema.STATISTICS WHERE TABLE_SCHEMA='shelfeed' AND TABLE_NAME='notifications'", x=16),
    sql_stat("(데이터+인덱스) ÷ 버퍼 풀", "100%를 넘으면 테이블과 인덱스가 메모리에 다 못 들어간다. 다른 테이블도 버퍼 풀을 나눠 쓰므로 실제로는 더 빨리 넘친다. 15만 건과 1,000만 건을 가르는 값",
             "SELECT (DATA_LENGTH+INDEX_LENGTH)/@@innodb_buffer_pool_size AS v FROM information_schema.TABLES WHERE TABLE_SCHEMA='shelfeed' AND TABLE_NAME='notifications'", unit="percentunit", x=20),
    h=4)

# ── 2. 풀 스캔과 정렬 ──────────────────────────────────────────
row("풀 스캔과 정렬 — 인덱스가 없으면 여기가 튄다")
add(
    ts("행 읽기 방식 (초당)",
       "read_rnd_next: 테이블을 처음부터 순서대로 읽음, 주로 풀 스캔(임시 테이블·exporter 자체 조회도 섞인다). 부하가 없을 때의 바닥값을 먼저 적고 그 차이로 본다. read_key/read_next/read_prev: 인덱스로 찾고 이어 읽음. 인덱스를 넣으면 rnd_next 가 줄고 key/prev 가 늘어야 한다",
       [{"expr": f'rate(mysql_global_status_handlers_total{{{JOB},handler=~"read_rnd_next|read_key|read_next|read_prev|read_first"}}[1m])',
         "legendFormat": "{{handler}}"}], unit="ops", x=0),
    ts("풀 스캔 쿼리와 정렬 (초당)",
       "select_scan: 첫 테이블을 풀 스캔한 쿼리 수. sort_scan: 풀 스캔 결과를 정렬한 횟수. sort_range: 범위 조회 결과를 정렬한 횟수. sort_merge_passes: 정렬 버퍼가 모자라 나눠 정렬한 뒤 합친 횟수",
       [{"expr": f'rate(mysql_global_status_select_scan{{{JOB}}}[1m])', "legendFormat": "select_scan"},
        {"expr": f'rate(mysql_global_status_sort_scan{{{JOB}}}[1m])', "legendFormat": "sort_scan"},
        {"expr": f'rate(mysql_global_status_sort_range{{{JOB}}}[1m])', "legendFormat": "sort_range"},
        {"expr": f'rate(mysql_global_status_sort_merge_passes{{{JOB}}}[1m])', "legendFormat": "sort_merge_passes"}],
       unit="ops", x=12))
add(
    ts("InnoDB 행 작업 (초당)", "InnoDB 가 실제로 읽고 고친 행 수. 보낸 행 수에 비해 read 가 크면 인덱스가 없다는 뜻이다",
       [{"expr": f'rate(mysql_global_status_innodb_row_ops_total{{{JOB}}}[1m])', "legendFormat": "{{operation}}"}],
       unit="ops", x=0),
    ts("슬로우 쿼리 (초당)", "long_query_time 0.3초 초과 + 인덱스 미사용 기록 수. exporter 자체 조회도 인덱스 미사용으로 잡혀 바닥값이 0이 아니다. 인덱스 미사용은 분당 100건 제한이 걸린 표본이다",
       [{"expr": f'rate(mysql_global_status_slow_queries{{{JOB}}}[1m])', "legendFormat": "slow_queries"}],
       unit="ops", x=12))

# ── 3. 버퍼 풀 ─────────────────────────────────────────────────
row("버퍼 풀 — 데이터가 메모리에 있나, 디스크에서 읽나")
add(
    ts("버퍼 풀 적중률", "1 - 디스크 읽기 ÷ 전체 읽기 요청. 15만 건이면 거의 100%, 1,000만 건에서 떨어지는지 본다",
       [{"expr": f'1 - rate(mysql_global_status_innodb_buffer_pool_reads{{{JOB}}}[1m]) / clamp_min(rate(mysql_global_status_innodb_buffer_pool_read_requests{{{JOB}}}[1m]), 1)',
         "legendFormat": "hit ratio"}], unit="percentunit", x=0, w=8),
    ts("디스크 읽기 (초당)", "innodb_buffer_pool_reads: 버퍼 풀에 없어 디스크에서 읽은 페이지 수",
       [{"expr": f'rate(mysql_global_status_innodb_buffer_pool_reads{{{JOB}}}[1m])', "legendFormat": "disk reads"},
        {"expr": f'rate(mysql_global_status_innodb_buffer_pool_read_requests{{{JOB}}}[1m])', "legendFormat": "read requests"}],
       unit="ops", x=8, w=8),
    ts("버퍼 풀 페이지", "data: 데이터가 든 페이지, free: 빈 페이지, misc: 내부용. free 가 0 근처면 버퍼 풀이 꽉 찼다",
       [{"expr": f'mysql_global_status_buffer_pool_pages{{{JOB},state=~"data|free|misc"}}', "legendFormat": "{{state}}"}],
       x=16, w=8))

# ── 4. 락 ──────────────────────────────────────────────────────
row("행 락 — 모두 읽음(UPDATE)이 잠그는 범위")
add(
    ts("행 락 대기 (초당)", "innodb_row_lock_waits 증가율. 모두 읽음이 풀 스캔하면 다른 알림 쓰기가 기다린다",
       [{"expr": f'rate(mysql_global_status_innodb_row_lock_waits{{{JOB}}}[1m])', "legendFormat": "lock waits"},
        {"expr": f'mysql_global_status_innodb_row_lock_current_waits{{{JOB}}}', "legendFormat": "current waits"}],
       unit="ops", x=0),
    ts("행 락 평균 대기", "innodb_row_lock_time(ms) 증가분 ÷ 대기 횟수 증가분",
       [{"expr": f'rate(mysql_global_status_innodb_row_lock_time{{{JOB}}}[1m]) / clamp_min(rate(mysql_global_status_innodb_row_lock_waits{{{JOB}}}[1m]), 0.001)',
         "legendFormat": "avg wait"}], unit="ms", x=12))

# ── 5. 쿼리별 ──────────────────────────────────────────────────
row("쿼리별 — 20행 보내려고 몇 행 읽었나 (performance_schema digest)")
DIGEST = """SELECT
  LEFT(DIGEST_TEXT, 160)                                   AS query,
  COUNT_STAR                                               AS calls,
  ROUND(AVG_TIMER_WAIT/1e9, 3)                             AS avg_ms,
  ROUND(MAX_TIMER_WAIT/1e9, 3)                             AS max_ms,
  SUM_ROWS_EXAMINED                                        AS rows_examined,
  SUM_ROWS_SENT                                            AS rows_sent,
  SUM_ROWS_AFFECTED                                        AS rows_affected,
  ROUND(SUM_ROWS_EXAMINED / NULLIF(SUM_ROWS_SENT + SUM_ROWS_AFFECTED, 0), 1) AS examined_per_row,
  SUM_NO_INDEX_USED                                        AS no_index_used,
  SUM_SELECT_SCAN                                          AS full_scans,
  SUM_SORT_ROWS                                            AS sort_rows,
  ROUND(SUM_LOCK_TIME/1e9, 3)                              AS lock_ms_total
FROM performance_schema.events_statements_summary_by_digest
WHERE SCHEMA_NAME = 'shelfeed' AND DIGEST_TEXT LIKE '%notifications%'
ORDER BY SUM_TIMER_WAIT DESC
LIMIT 15"""
add(sql_table("알림 쿼리 digest",
              "전·후 측정마다 root 로 TRUNCATE TABLE performance_schema.events_statements_summary_by_digest 를 먼저 실행한다. 안 하면 시드 때 쿼리가 섞인다. 누적값이라 시간 범위와 무관하다. examined_per_row 가 핵심 지표다",
              DIGEST, h=9), h=9)

# ── 6. 슬로우 로그 ────────────────────────────────────────────
row("슬로우 로그 — 최근 기록 (mysql.slow_log)")
SLOW = """SELECT start_time, ROUND(TIME_TO_SEC(query_time) + MICROSECOND(query_time)/1e6, 3) AS query_sec, rows_examined, rows_sent,
       LEFT(CONVERT(sql_text USING utf8mb4), 200) AS sql_text
FROM mysql.slow_log
WHERE db = 'shelfeed' AND CONVERT(sql_text USING utf8mb4) NOT LIKE '%mysql.slow_log%'
ORDER BY start_time DESC
LIMIT 30"""
add(sql_table("최근 슬로우·인덱스 미사용 쿼리", "0.3초 초과 또는 인덱스 미사용 쿼리. 인덱스 미사용은 분당 100건까지만 남는 표본이다. 건수는 digest 의 no_index_used 로 센다. 측정 전에 root 로 TRUNCATE TABLE mysql.slow_log", SLOW, h=8))

# ── 7. 크기 ────────────────────────────────────────────────────
row("크기 — 인덱스의 비용")
SIZES = """SELECT TABLE_NAME AS table_name, TABLE_ROWS AS rows_est,
       ROUND(DATA_LENGTH/1048576, 1)  AS data_mib,
       ROUND(INDEX_LENGTH/1048576, 1) AS index_mib,
       ROUND(INDEX_LENGTH/NULLIF(DATA_LENGTH,0), 2) AS index_ratio
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = 'shelfeed' AND TABLE_NAME IN ('notifications','reviews','feeds','members')
ORDER BY DATA_LENGTH DESC"""
INDEXES = """SELECT INDEX_NAME AS index_name,
       GROUP_CONCAT(CONCAT(COLUMN_NAME, IF(COLLATION='D',' DESC','')) ORDER BY SEQ_IN_INDEX SEPARATOR ', ') AS columns,
       MAX(IS_VISIBLE) AS visible
FROM information_schema.STATISTICS
WHERE TABLE_SCHEMA = 'shelfeed' AND TABLE_NAME = 'notifications'
GROUP BY INDEX_NAME
ORDER BY INDEX_NAME"""
add(sql_table("테이블 크기", "인덱스를 넣은 뒤 index_mib 가 얼마나 늘었는지가 쓰기 비용의 한 축이다", SIZES, x=0, w=14, h=7),
    sql_table("notifications 인덱스 목록", "INVISIBLE 로 넣은 인덱스는 visible = NO 로 보인다", INDEXES, x=14, w=10, h=7), h=7)

# ── 8. API ─────────────────────────────────────────────────────
row("알림 API — 앱(8080)이 3309 DB 에 붙어 떠 있고 k6 부하가 돌 때만 값이 나온다")
def q(p):
    return f'histogram_quantile({p}, sum by (le, uri, method) (rate(http_server_requests_seconds_bucket{{{NOTI_URI}}}[1m])))'
add(
    ts("알림 API p95", "", [{"expr": q(0.95), "legendFormat": "{{method}} {{uri}}"}], unit="s", x=0, w=8),
    ts("알림 API p99", "", [{"expr": q(0.99), "legendFormat": "{{method}} {{uri}}"}], unit="s", x=8, w=8),
    ts("알림 API 처리량", "",
       [{"expr": f'sum by (uri, method, status) (rate(http_server_requests_seconds_count{{{NOTI_URI}}}[1m]))',
         "legendFormat": "{{method}} {{uri}} {{status}}"}], unit="reqps", x=16, w=8))

dash = {
    "uid": "shelfeed-index-notifications",
    "title": "Shelfeed · 알림 인덱스 실험 (3309)",
    "description": "알림 인덱스 전/후 비교용. 로컬 전용 DB(운영 RDS db.t3.micro 맞춤). 운영 수치가 아니다. 이슈 #87",
    "tags": ["shelfeed", "index", "experiment"],
    "timezone": "browser",
    "schemaVersion": 39,
    "version": 1,
    "refresh": "10s",
    "time": {"from": "now-30m", "to": "now"},
    "editable": True,
    "panels": panels,
}
out = pathlib.Path(__file__).with_name("shelfeed-index-notifications.json")
out.write_text(json.dumps(dash, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print(f"wrote {out} ({len(panels)} panels)")
