-- 알림을 1,000만 건으로 늘리고 일부 회원에게 몰아 준다 (이슈 #87, 인덱스 실험 2단계).
-- scale-seed 로 기본 시드(알림 약 15만 건)를 넣은 뒤, 1,000만 건용 볼륨에서만 root 로 실행한다.
--   INDEX_DB_VOLUME=shelfeed-index_mysql-index-10m docker compose -f docker-compose.index.yml up -d
--   docker exec -i shelfeed-index-mysql-index-1 mysql -uroot -proot1234 shelfeed < docker/mysql-index/notifications-10m.sql
--
-- 규칙
--   - 새로 넣는 행의 절반: 몰린 회원 50명(member_id 끝 두 자리가 37)에게 번갈아. 한 명당 약 10만 건
--   - 나머지 절반: 일반 시드 회원 4,949명에게 고르게. 한 명당 약 1,000건
--   - 행 순서는 두 묶음이 번갈아 나오게 넣는다. 실제처럼 여러 회원의 알림이 시간순으로 섞인다
--   - 삭제 0%. 나머지 컬럼은 기존 시드 알림을 돌려 가며 복사한다
--   - 읽음 상태는 알림 행에 없다(#88, V8 에서 is_read 삭제). 측정용 읽음 상태는 k6/notification-read-cursor-reset.sql 이 만든다
-- 결정적이다. 같은 기본 시드에서 돌리면 같은 데이터가 나온다.

SET @target_total = 10000000;

DROP TABLE IF EXISTS gen_seq, gen_src, gen_hub, gen_normal;
CREATE TABLE gen_seq (n INT PRIMARY KEY);
INSERT INTO gen_seq
WITH RECURSIVE d(x) AS (SELECT 0 UNION ALL SELECT x + 1 FROM d WHERE x < 9)
SELECT a.x + b.x * 10 + c.x * 100 + e.x * 1000 + f.x * 10000 + g.x * 100000
FROM d a, d b, d c, d e, d f, (SELECT x FROM d WHERE x < 5) g;          -- 0 ~ 499,999

CREATE TABLE gen_src (k INT PRIMARY KEY) AS
SELECT ROW_NUMBER() OVER (ORDER BY notification_id) - 1 AS k,
       actor_member_id, comment_id, comment_like_id, follow_id, review_id, review_like_id, message, type
FROM notifications;
CREATE TABLE gen_hub (k INT PRIMARY KEY) AS
SELECT ROW_NUMBER() OVER (ORDER BY member_id) - 1 AS k, member_id FROM members WHERE member_id >= 2 AND member_id % 100 = 37;
CREATE TABLE gen_normal (k INT PRIMARY KEY) AS
SELECT ROW_NUMBER() OVER (ORDER BY member_id) - 1 AS k, member_id FROM members WHERE member_id >= 2 AND member_id % 100 <> 37;

SET @src_n = (SELECT COUNT(*) FROM gen_src);
SET @hub_n = (SELECT COUNT(*) FROM gen_hub);
SET @normal_n = (SELECT COUNT(*) FROM gen_normal);
SET @to_add = @target_total - (SELECT COUNT(*) FROM notifications);
SELECT @src_n AS src_rows, @hub_n AS hub_members, @normal_n AS normal_members, @to_add AS rows_to_add;

DROP PROCEDURE IF EXISTS gen_notifications;
DELIMITER //
CREATE PROCEDURE gen_notifications()
BEGIN
  DECLARE v_off INT DEFAULT 0;
  WHILE v_off < @to_add DO
    INSERT INTO notifications (is_deleted, actor_member_id, comment_id, comment_like_id, created_at,
                               follow_id, member_id, review_id, review_like_id, message, type)
    SELECT 0,
           src.actor_member_id, src.comment_id, src.comment_like_id,
           TIMESTAMP('2026-09-01') + INTERVAL (v_off + s.n) SECOND,
           src.follow_id,
           IF((v_off + s.n) % 2 = 0, h.member_id, nm.member_id),
           src.review_id, src.review_like_id, src.message, src.type
    FROM gen_seq s
    JOIN gen_src src   ON src.k = (v_off + s.n) % @src_n
    JOIN gen_hub h     ON h.k   = ((v_off + s.n) DIV 2) % @hub_n
    JOIN gen_normal nm ON nm.k  = ((v_off + s.n) * 7919) % @normal_n
    WHERE v_off + s.n < @to_add
    ORDER BY s.n;
    SET v_off = v_off + 500000;
    SELECT CONCAT(NOW(), '  inserted up to ', LEAST(v_off, @to_add)) AS progress;
  END WHILE;
END //
DELIMITER ;

CALL gen_notifications();
DROP PROCEDURE gen_notifications;
DROP TABLE gen_seq, gen_src, gen_hub, gen_normal;
ANALYZE TABLE notifications;
SELECT COUNT(*) AS notifications FROM notifications;
