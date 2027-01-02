-- 알림 읽음 기준 번호(#88) 측정 전 초기화 (root 로 실행). V7 이후 DB 에서 쓴다.
--   docker exec -i shelfeed-index-mysql-index-1 mysql -uroot -proot1234 shelfeed < k6/notification-read-cursor-reset.sql
--
-- V7 은 기존 알림을 전부 읽음으로 만든다. 그러면 안 읽은 알림이 없어 #87 측정과 비교할 수 없다.
-- 그래서 회원마다 알림의 최신 40%가 안 읽음이 되도록 기준 번호를 정한다.
--   시드의 읽음 비율이 60% 라 #87 측정과 같은 양이다 (일반 회원 약 410건, 몰린 회원 약 39,400건).
--   #87 에서는 안 읽은 알림이 곳곳에 섞여 있었고, 여기서는 최신 쪽에 몰려 있다. 기준 번호 방식에서는 이게 실제 모양이다.
-- 기준값은 처음 한 번만 계산해 테이블에 둔다. 1,000만 건에서 창 함수 정렬이라 1분 안팎 걸린다.

CREATE TABLE IF NOT EXISTS notification_read_cursor_baseline (PRIMARY KEY (member_id)) AS
WITH ranked AS (
    SELECT member_id, notification_id,
           ROW_NUMBER() OVER (PARTITION BY member_id ORDER BY notification_id DESC) AS rn_from_newest,
           COUNT(*) OVER (PARTITION BY member_id)                                    AS total
    FROM notifications
)
SELECT member_id,
       COALESCE(MAX(CASE WHEN rn_from_newest = ROUND(total * 0.4) + 1 THEN notification_id END), 0) AS read_cursor
FROM ranked
GROUP BY member_id;

UPDATE members m JOIN notification_read_cursor_baseline b ON b.member_id = m.member_id
   SET m.notification_read_cursor = b.read_cursor;

TRUNCATE TABLE performance_schema.events_statements_summary_by_digest;
TRUNCATE TABLE mysql.slow_log;
SELECT IF(m.member_id % 100 = 37, 'hub', 'normal') AS kind, COUNT(*) AS members,
       ROUND(AVG((SELECT COUNT(*) FROM notifications n WHERE n.member_id = m.member_id AND n.notification_id > m.notification_read_cursor))) AS avg_unread
FROM members m WHERE m.member_id IN (2500, 2537, 4999, 37, 4937) GROUP BY kind;
