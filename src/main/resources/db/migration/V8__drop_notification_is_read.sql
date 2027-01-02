-- V8: notifications.is_read 삭제 (이슈 #88).
-- V7 부터 읽음 여부는 members.notification_read_cursor 로만 판단한다(알림 번호 <= 기준 번호 → 읽음).
-- 알림 하나만 읽음 API 도 없앴으므로 이 컬럼을 읽거나 쓰는 곳이 없다.
-- MySQL 8.0.29 이상은 컬럼 삭제를 INSTANT 로 처리해 테이블을 다시 쓰지 않는다. 그보다 낮으면 테이블 복사가 일어난다.
ALTER TABLE notifications DROP COLUMN is_read;
