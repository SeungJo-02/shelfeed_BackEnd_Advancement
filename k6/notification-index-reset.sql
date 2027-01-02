-- 알림 인덱스 실험(#87) 측정 전 초기화 (root 로 실행). 전 · 후 측정마다 같은 상태에서 시작하게 한다.
-- V8(#88) 이전 DB 전용이다. V8 이 notifications.is_read 를 지워서 이후에는 k6/notification-read-cursor-reset.sql 을 쓴다.
--   docker exec -i shelfeed-index-mysql-index-1 mysql -uroot -proot1234 shelfeed < k6/notification-index-reset.sql
--
-- 1) 모두 읽음(read-all)이 바꾼 is_read 를 시드 직후 값으로 되돌린다. 백업 테이블은 처음 한 번만 만든다.
-- PK 를 붙여 둔다. 1,000만 건에서 되돌릴 때 조인이 PK 로 찾게 한다.
CREATE TABLE IF NOT EXISTS notification_is_read_backup (PRIMARY KEY (notification_id)) AS
  SELECT notification_id, is_read FROM notifications;
UPDATE notifications n JOIN notification_is_read_backup b ON b.notification_id = n.notification_id
   SET n.is_read = b.is_read
 WHERE n.is_read <> b.is_read;
-- 2) 누적 통계를 비운다
TRUNCATE TABLE performance_schema.events_statements_summary_by_digest;
TRUNCATE TABLE mysql.slow_log;
SELECT COUNT(*) AS notifications, ROUND(AVG(is_read) * 100, 1) AS read_pct FROM notifications;
