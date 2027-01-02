package com.shelfeed.backend.domain.notification.repository;

import com.shelfeed.backend.domain.notification.entity.Notification;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

    // actor는 더 이상 연관관계가 아니므로 JOIN FETCH할 수 없다.
    // 호출측(NotificationService)이 actorId를 모아 한 번의 IN 쿼리로 조회해 조립한다.
    @Query("""
            SELECT n FROM Notification n
            WHERE n.receiverId = :receiverId
              AND n.isDeleted = false
              AND (:cursor IS NULL OR n.notificationId < :cursor)
            ORDER BY n.notificationId DESC
            """)
    List<Notification> findMyNotifications(@Param("receiverId") Long receiverId,
                                           @Param("cursor") Long cursor,
                                           Pageable pageable);

    // 안 읽은 알림 = 기준 번호보다 큰 알림(#88). 배지는 최대 limit 건까지만 센다(화면에서 99+).
    // 기준 번호를 하위 쿼리가 아니라 값으로 받아야 idx_notifications_member(= member_id, notification_id)로
    // 그 뒤 구간만 범위 탐색한다. 하위 쿼리로 넣으면 실행 계획을 짤 때 값을 몰라 그 회원 알림 전부를 읽을 수 있다.
    @Query(value = """
            SELECT COUNT(*) FROM (
                SELECT 1 FROM notifications
                WHERE member_id = :receiverId
                  AND is_deleted = 0
                  AND notification_id > :readCursor
                LIMIT :limit
            ) unread
            """, nativeQuery = true)
    long countUnread(@Param("receiverId") Long receiverId,
                     @Param("readCursor") long readCursor,
                     @Param("limit") int limit);

    // 모두 읽음이 기준 번호를 이 값보다 크게 옮기지 않게 자르는 데 쓴다.
    @Query("SELECT MAX(n.notificationId) FROM Notification n WHERE n.receiverId = :receiverId")
    Long findLatestNotificationId(@Param("receiverId") Long receiverId);
}
