#!/usr/bin/env bash
# [#91] 부하 중 thread dump와 같은 순간의 MySQL 락 대기·Hikari/Tomcat 지표를 함께 뜬다.
#
# 사용: bash k6/thread-dump.sh <라벨> [장수=5] [간격초=5]
#   예) view-storm.js 폭풍이 정착한 뒤(시작 후 약 6분)에
#       bash k6/thread-dump.sh bad-storm
# 결과: k6/results/thread-dump/<라벨>/
#   dump-N.txt   jcmd Thread.print 원본
#   locks-N.txt  sys.innodb_lock_waits 행 수와 대기 쿼리
#   metrics-N.txt Hikari active/pending/idle, Tomcat busy/current (요약은 앞의 셋만 쓴다)
#   time-N.txt   찍은 시각
#
# 환경변수: APP_PID(기본: 8080을 LISTEN 중인 java), MYSQL_CONTAINER(기본 backend_project-mysql-perf-1)
set -euo pipefail
LABEL=${1:?라벨을 주세요 (예: bad-storm)}
COUNT=${2:-5}
INTERVAL=${3:-5}
PID=${APP_PID:-$(lsof -nP -iTCP:8080 -sTCP:LISTEN -t 2>/dev/null | head -1 || true)}
[ -n "$PID" ] || { echo "8080을 LISTEN 중인 앱이 없습니다 (APP_PID로 지정 가능)"; exit 1; }
C=${MYSQL_CONTAINER:-backend_project-mysql-perf-1}
OUT="$(cd "$(dirname "$0")" && pwd)/results/thread-dump/$LABEL"
mkdir -p "$OUT"
JCMD="${JAVA_HOME:-$(/usr/libexec/java_home -v 21)}/bin/jcmd"

for i in $(seq 1 "$COUNT"); do
  TS=$(date '+%Y-%m-%dT%H:%M:%S')
  # 덤프·락·지표를 같은 순간에 찍으려고 동시에 띄운다
  "$JCMD" "$PID" Thread.print -l > "$OUT/dump-$i.txt" &
  docker exec "$C" mysql -uroot -proot1234 -N -e \
    "SELECT COUNT(*) FROM sys.innodb_lock_waits; SELECT waiting_query, blocking_query FROM sys.innodb_lock_waits LIMIT 5;" \
    > "$OUT/locks-$i.txt" 2>/dev/null &
  curl -s localhost:8080/actuator/prometheus \
    | grep -E '^(hikaricp_connections_(active|pending|idle)|tomcat_threads_(busy|current)_threads)' \
    > "$OUT/metrics-$i.txt" &
  wait
  echo "$TS" > "$OUT/time-$i.txt"
  echo "[$i/$COUNT] $TS  dump $(grep -c '^"' "$OUT/dump-$i.txt") threads · lock waits $(head -1 "$OUT/locks-$i.txt")"
  [ "$i" -lt "$COUNT" ] && sleep "$INTERVAL"
done
echo "→ $OUT"
