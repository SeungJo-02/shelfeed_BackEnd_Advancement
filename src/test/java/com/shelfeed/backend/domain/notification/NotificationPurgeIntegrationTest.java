package com.shelfeed.backend.domain.notification;

import com.shelfeed.backend.domain.member.entity.Member;
import com.shelfeed.backend.domain.member.repository.MemberRepository;
import com.shelfeed.backend.domain.notification.entity.Notification;
import com.shelfeed.backend.domain.notification.enums.NotificationType;
import com.shelfeed.backend.domain.notification.repository.NotificationRepository;
import com.shelfeed.backend.domain.notification.service.NotificationPurgeService;
import com.shelfeed.backend.domain.notification.service.NotificationService;
import com.shelfeed.backend.global.common.util.CursorUtils;
import com.shelfeed.backend.global.config.JpaConfig;
import com.shelfeed.backend.support.TestContainerSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 오래된 알림 정리(NotificationPurgeService)를 실제 MySQL 에서 검증한다.
 * 생성 시각은 저장 뒤 JDBC 로 직접 바꿔 "며칠 전 알림"을 만든다.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({NotificationPurgeService.class, NotificationService.class, JpaConfig.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("오래된 알림 정리 통합 테스트")
class NotificationPurgeIntegrationTest extends TestContainerSupport {

    @Autowired NotificationPurgeService purgeService;
    @Autowired NotificationService notificationService;
    @Autowired NotificationRepository notificationRepository;
    @Autowired MemberRepository memberRepository;
    @Autowired JdbcTemplate jdbc;
    @MockBean CursorUtils cursorUtils;

    private static final LocalDateTime NOW = LocalDateTime.of(2027, 1, 1, 4, 0);
    private static final LocalDateTime CUTOFF = NOW.minusDays(90);

    private Member me;
    private Member other;

    @BeforeEach
    void setUp() {
        me = memberRepository.save(Member.createLocal(1L, "me@test.com", "encoded", "나", "bio"));
        other = memberRepository.save(Member.createLocal(2L, "other@test.com", "encoded", "다른회원", "bio"));
        ReflectionTestUtils.setField(purgeService, "pauseMs", 0L);
    }

    /** 생성 시각이 now 기준 daysAgo 일 전인 알림을 만든다. */
    private Long notificationDaysAgo(int daysAgo) {
        Long id = notificationRepository.save(Notification.createUserNotification(
                me.getMemberId(), other.getMemberId(), NotificationType.FOLLOW, null)).getNotificationId();
        jdbc.update("UPDATE notifications SET created_at = ? WHERE notification_id = ?", NOW.minusDays(daysAgo), id);
        return id;
    }

    private List<Long> remainingIds() {
        return jdbc.queryForList("SELECT notification_id FROM notifications ORDER BY notification_id", Long.class);
    }

    @Test
    @DisplayName("보관 기간이 지난 알림만 지우고 최근 알림은 남긴다")
    void deletesOnlyExpired() {
        notificationDaysAgo(200); notificationDaysAgo(120); notificationDaysAgo(91);
        Long recent1 = notificationDaysAgo(89);
        Long recent2 = notificationDaysAgo(1);

        long deleted = purgeService.purgeOlderThan(CUTOFF);

        assertThat(deleted).isEqualTo(3);
        assertThat(remainingIds()).containsExactly(recent1, recent2);
    }

    @Test
    @DisplayName("한 번에 batchSize 건씩 나눠 지우고, 남은 것이 없을 때까지 반복한다")
    void deletesInBatches() {
        ReflectionTestUtils.setField(purgeService, "batchSize", 2);
        for (int i = 0; i < 5; i++) notificationDaysAgo(100);
        Long recent = notificationDaysAgo(10);

        long deleted = purgeService.purgeOlderThan(CUTOFF);

        assertThat(deleted).isEqualTo(5);
        assertThat(remainingIds()).containsExactly(recent);
    }

    @Test
    @DisplayName("하루 상한(maxBatches)을 넘으면 멈추고, 남은 것은 다음 실행에서 지운다")
    void stopsAtMaxBatchesAndResumesNextRun() {
        ReflectionTestUtils.setField(purgeService, "batchSize", 2);
        ReflectionTestUtils.setField(purgeService, "maxBatches", 2);
        for (int i = 0; i < 6; i++) notificationDaysAgo(100);

        assertThat(purgeService.purgeOlderThan(CUTOFF)).isEqualTo(4);
        assertThat(remainingIds()).hasSize(2);
        assertThat(purgeService.purgeOlderThan(CUTOFF)).isEqualTo(2);
        assertThat(remainingIds()).isEmpty();
    }

    @Test
    @DisplayName("번호는 작아도 최근에 만든 알림은 지우지 않는다 (시각과 번호 순서가 어긋난 데이터)")
    void neverDeletesRecentEvenIfIdIsSmall() {
        Long recentButSmallId = notificationDaysAgo(5);
        notificationDaysAgo(100); notificationDaysAgo(100);
        Long recent = notificationDaysAgo(1);

        purgeService.purgeOlderThan(CUTOFF);

        assertThat(remainingIds()).contains(recentButSmallId, recent);
    }

    @Test
    @DisplayName("알림이 없거나 지울 것이 없으면 0 이다")
    void nothingToDelete() {
        assertThat(purgeService.purgeOlderThan(CUTOFF)).isZero();
        notificationDaysAgo(3);
        assertThat(purgeService.purgeOlderThan(CUTOFF)).isZero();
        assertThat(remainingIds()).hasSize(1);
    }

    @Test
    @DisplayName("정리 뒤에도 읽음 기준 번호 규칙이 그대로 맞는다")
    void readCursorStillWorksAfterPurge() {
        given_cursorDecodeReturnsNull();
        notificationDaysAgo(100); notificationDaysAgo(100);
        notificationService.markAllAsRead(me.getMemberUserId(), null);   // 기준 번호 = 두 번째 알림 (곧 지워진다)
        notificationDaysAgo(1);                                          // 새 알림 1건

        purgeService.purgeOlderThan(CUTOFF);

        assertThat(notificationService.getUnreadCount(me.getMemberUserId()).getUnreadCount()).isEqualTo(1);
        assertThat(notificationService.getMyNotifications(me.getMemberUserId(), null, 20).getContent()).hasSize(1);
    }

    private void given_cursorDecodeReturnsNull() {
        org.mockito.BDDMockito.given(cursorUtils.decode(null)).willReturn(null);
    }
}
