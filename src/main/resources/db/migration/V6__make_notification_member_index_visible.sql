-- V6: V5 에서 INVISIBLE 로 만든 idx_notifications_member 를 옵티마이저가 쓰게 한다 (이슈 #87).
-- 인덱스를 다시 쌓지 않는 메타데이터 변경이라 바로 끝난다.
-- 되돌릴 때도 인덱스를 지우지 말고 새 마이그레이션에서 ALTER INDEX ... INVISIBLE 로 숨긴다.
ALTER TABLE notifications ALTER INDEX idx_notifications_member VISIBLE;
