package com.shelfeed.backend.domain.notification;

import com.shelfeed.backend.domain.member.entity.Member;
import com.shelfeed.backend.domain.member.repository.MemberRepository;
import com.shelfeed.backend.domain.notification.dto.response.NotificationItemResponse;
import com.shelfeed.backend.domain.notification.entity.Notification;
import com.shelfeed.backend.domain.notification.enums.NotificationType;
import com.shelfeed.backend.domain.notification.repository.NotificationRepository;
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
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

/**
 * 알림 읽음 기준 번호(#88)를 실제 MySQL 에서 검증한다.
 *
 * <p>규칙: 알림 번호 &lt;= members.notification_read_cursor 면 읽음. 모두 읽음은 기준 번호만 앞으로 옮긴다.
 *
 * <p>{@code @Transactional(NOT_SUPPORTED)}: 서비스 트랜잭션이 운영처럼 따로 커밋돼야
 * UPDATE 쿼리와 엔티티 저장이 섞이는 덮어쓰기 경우를 재현할 수 있다.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({NotificationService.class, JpaConfig.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("알림 읽음 기준 번호 통합 테스트 (#88)")
class NotificationReadCursorIntegrationTest extends TestContainerSupport {

    @Autowired NotificationService notificationService;
    @Autowired NotificationRepository notificationRepository;
    @Autowired MemberRepository memberRepository;
    @Autowired JdbcTemplate jdbc;

    // 목록의 페이지 커서 인코딩만 쓴다. 첫 페이지(cursor=null)만 보므로 mock 으로 충분하다.
    // Mockito 는 Long 반환의 기본값으로 0 을 주므로, 첫 페이지가 null 이 되게 직접 정한다(0 이면 '번호 < 0' 으로 0건이 된다)
    @MockBean CursorUtils cursorUtils;

    private Member me;
    private Member other;

    @BeforeEach
    void setUp() {
        given(cursorUtils.decode(null)).willReturn(null);
        me = memberRepository.save(Member.createLocal(1L, "me@test.com", "encoded", "나", "bio"));
        other = memberRepository.save(Member.createLocal(2L, "other@test.com", "encoded", "다른회원", "bio"));
    }

    private Long notify(Member receiver) {
        return notificationRepository.save(Notification.createUserNotification(
                receiver.getMemberId(), other.getMemberId(), NotificationType.FOLLOW, null)).getNotificationId();
    }

    private long unread() {
        return notificationService.getUnreadCount(me.getMemberUserId()).getUnreadCount();
    }

    private long cursorInDb() {
        return jdbc.queryForObject("SELECT notification_read_cursor FROM members WHERE member_id = ?", Long.class, me.getMemberId());
    }

    private List<Boolean> readFlags() {
        List<Boolean> flags = new ArrayList<>();
        for (NotificationItemResponse item : notificationService.getMyNotifications(me.getMemberUserId(), null, 20).getContent()) {
            flags.add(item.isRead());
        }
        return flags;   // 최신순
    }

    @Test
    @DisplayName("새 회원은 기준 번호 0 이라 모든 알림이 안 읽음이다")
    void newMemberSeesEverythingUnread() {
        notify(me); notify(me); notify(me);

        assertThat(cursorInDb()).isZero();
        assertThat(unread()).isEqualTo(3);
        assertThat(readFlags()).containsExactly(false, false, false);
    }

    @Test
    @DisplayName("모두 읽음 뒤에는 전부 읽음이고, 그 뒤에 온 알림만 안 읽음이다")
    void onlyNotificationsAfterReadAllAreUnread() {
        notify(me); Long last = notify(me);

        notificationService.markAllAsRead(me.getMemberUserId(), null);
        assertThat(cursorInDb()).isEqualTo(last);
        assertThat(unread()).isZero();

        notify(me);
        assertThat(unread()).isEqualTo(1);
        assertThat(readFlags()).containsExactly(false, true, true);
    }

    @Test
    @DisplayName("화면에 보인 번호까지만 읽음이 된다 — 보는 사이 온 알림은 안 읽음으로 남는다")
    void notificationsArrivedWhileViewingStayUnread() {
        notify(me); Long shown = notify(me); notify(me);   // 세 번째는 페이지를 보는 사이 왔다

        notificationService.markAllAsRead(me.getMemberUserId(), shown);

        assertThat(cursorInDb()).isEqualTo(shown);
        assertThat(unread()).isEqualTo(1);
        assertThat(readFlags()).containsExactly(false, true, true);
    }

    @Test
    @DisplayName("기준 번호는 줄지 않는다 — 더 작은 번호로 다시 불러도 그대로다")
    void cursorNeverMovesBackward() {
        Long first = notify(me); Long last = notify(me);

        notificationService.markAllAsRead(me.getMemberUserId(), last);
        notificationService.markAllAsRead(me.getMemberUserId(), first);

        assertThat(cursorInDb()).isEqualTo(last);
    }

    @Test
    @DisplayName("내 최신 알림보다 큰 번호(다른 회원의 알림 번호 등)를 보내면 내 최신 알림까지로 자른다")
    void upToBeyondMyLatestIsClamped() {
        Long myLatest = notify(me);
        Long othersId = notify(other);   // 내 것보다 큰 번호

        notificationService.markAllAsRead(me.getMemberUserId(), othersId + 1000);
        assertThat(cursorInDb()).isEqualTo(myLatest);

        notify(me);   // 잘라 두지 않았다면 이 알림이 처음부터 읽음으로 잡힌다
        assertThat(unread()).isEqualTo(1);
    }

    @Test
    @DisplayName("받은 알림이 없으면 모두 읽음은 아무것도 바꾸지 않는다")
    void readAllWithoutNotificationsIsNoop() {
        notificationService.markAllAsRead(me.getMemberUserId(), 500L);

        assertThat(cursorInDb()).isZero();
        notify(me);
        assertThat(unread()).isEqualTo(1);
    }

    @Test
    @DisplayName("안 읽은 개수는 최대 100 까지만 센다 (화면에서 99+)")
    void unreadCountIsCappedAt100() {
        List<Notification> many = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            many.add(Notification.createUserNotification(me.getMemberId(), other.getMemberId(), NotificationType.FOLLOW, null));
        }
        notificationRepository.saveAll(many);

        assertThat(unread()).isEqualTo(100);
    }

    @Test
    @DisplayName("삭제된 알림은 안 읽은 개수에서 빠진다")
    void deletedNotificationsAreNotCounted() {
        notify(me);
        Notification deleted = Notification.createUserNotification(me.getMemberId(), other.getMemberId(), NotificationType.FOLLOW, null);
        deleted.delete();
        notificationRepository.save(deleted);

        assertThat(unread()).isEqualTo(1);
    }

    @Test
    @DisplayName("읽음 처리 전에 읽어 둔 회원 정보로 프로필을 저장해도 기준 번호를 덮어쓰지 않는다")
    void entitySaveDoesNotOverwriteCursor() {
        Long last = notify(me);
        Member stale = memberRepository.findById(me.getMemberId()).orElseThrow();   // 기준 번호 0 인 채로 들고 있다
        assertThat(stale.getNotificationReadCursor()).isZero();

        notificationService.markAllAsRead(me.getMemberUserId(), null);   // DB 는 last 로
        stale.updateProfile("새닉네임", "새 소개", null);
        memberRepository.save(stale);                                    // 모든 칸을 다시 쓰는 저장

        assertThat(cursorInDb()).isEqualTo(last);
        assertThat(jdbc.queryForObject("SELECT nickname FROM members WHERE member_id = ?", String.class, me.getMemberId()))
                .isEqualTo("새닉네임");
    }
}
