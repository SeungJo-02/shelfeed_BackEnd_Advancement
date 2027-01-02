-- V7: 알림 읽음 기준 번호 (이슈 #88).
--
-- 읽음 여부를 알림 행마다 is_read 로 두지 않고, 회원마다 "여기까지 읽음" 번호 하나로 판단한다.
--   알림 번호 <= members.notification_read_cursor  → 읽음
-- 모두 읽음이 안 읽은 알림 전부를 UPDATE 하던 것을 회원 행 1개 UPDATE 로 바꾼다.
-- 알림이 몰린 회원(안 읽은 알림 약 4만 건)의 모두 읽음이 인덱스를 넣어도 p99 6.7 s 였던 문제를 없앤다(#87 측정).
--
-- 엔티티(Member)는 이 칸을 읽기만 한다(insertable/updatable = false). 바꾸는 것은 MemberRepository 의 UPDATE 쿼리뿐이다.
-- notifications.is_read 는 더 이상 읽지 않는다. 컬럼 삭제는 새 방식이 안정된 뒤 별도 마이그레이션으로 한다.
ALTER TABLE members ADD COLUMN notification_read_cursor BIGINT NOT NULL DEFAULT 0;

-- 기존 알림은 전환 시점에 전부 읽음으로 본다(기준 번호 = 그 회원의 가장 최신 알림 번호).
-- 기준 번호는 "여기까지 전부"만 표현해서 중간중간 읽은 상태를 옮길 수 없다. 실제 사용자가 없어 전부 읽음으로 정했다.
UPDATE members m
JOIN (SELECT member_id, MAX(notification_id) AS last_id FROM notifications GROUP BY member_id) t
  ON t.member_id = m.member_id
SET m.notification_read_cursor = t.last_id;
