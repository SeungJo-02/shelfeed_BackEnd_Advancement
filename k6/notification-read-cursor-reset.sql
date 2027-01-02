-- 알림 읽음 기준 번호(#88) 측정 전 초기화 (root 로 실행). V7 이후 DB 에서만 쓴다.
--   docker exec -i shelfeed-index-mysql-index-1 mysql -uroot -proot1234 shelfeed < k6/notification-read-cursor-reset.sql
--
-- V7 은 기존 알림을 전부 읽음으로 만든다. 그러면 안 읽은 알림이 없어 #87 측정과 비교할 수 없다.
-- 그래서 회원마다 "시드 직후 안 읽은 알림 수"만큼 최신 알림이 안 읽음이 되도록 기준 번호를 정한다.
--   (예: 일반 회원 약 410건, 몰린 회원 약 39,400건. 안 읽은 알림은 가장 최신 쪽에 몰린다)
-- 시드 직후 읽음 상태는 k6/notification-index-reset.sql 이 만든 notification_is_read_backup 에 있다.
-- 기준값은 처음 한 번만 계산해 테이블에 둔다. 1,000만 건에서 창 함수 정렬이라 몇 분 걸릴 수 있다.

CREATE TABLE IF NOT EXISTS notification_read_cursor_baseline (PRIMARY KEY (member_id)) AS
WITH ranked AS (
    SELECT n.member_id, n.notification_id,
           ROW_NUMBER() OVER (PARTITION BY n.member_id ORDER BY n.notification_id DESC) AS rn_from_newest,
           SUM(b.is_read = 0) OVER (PARTITION BY n.member_id)                          AS unread
    FROM notifications n
    JOIN notification_is_read_backup b ON b.notification_id = n.notification_id
)
SELECT member_id,
       COALESCE(MAX(CASE WHEN rn_from_newest = unread + 1 THEN notification_id END), 0) AS read_cursor
FROM ranked
GROUP BY member_id;

UPDATE members m JOIN notification_read_cursor_baseline b ON b.member_id = m.member_id
   SET m.notification_read_cursor = b.read_cursor;

TRUNCATE TABLE performance_schema.events_statements_summary_by_digest;
TRUNCATE TABLE mysql.slow_log;
SELECT IF(m.member_id % 100 = 37, 'hub', 'normal') AS kind, COUNT(*) AS members,
       ROUND(AVG((SELECT COUNT(*) FROM notifications n WHERE n.member_id = m.member_id AND n.notification_id > m.notification_read_cursor))) AS avg_unread
FROM members m WHERE m.member_id IN (2500, 2537, 4999, 37, 4937) GROUP BY kind;
