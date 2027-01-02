package com.shelfeed.backend.domain.notification.service;

import com.shelfeed.backend.domain.follow.entity.Follow;
import com.shelfeed.backend.domain.follow.repository.FollowRepository;
import com.shelfeed.backend.domain.member.entity.Member;
import com.shelfeed.backend.domain.member.repository.MemberRepository;
import com.shelfeed.backend.domain.notification.dto.response.NotificationItemResponse;
import com.shelfeed.backend.domain.notification.dto.response.NotificationListResponse;
import com.shelfeed.backend.domain.notification.dto.response.UnreadCountResponse;
import com.shelfeed.backend.domain.notification.entity.Notification;
import com.shelfeed.backend.domain.notification.enums.NotificationType;
import com.shelfeed.backend.domain.notification.repository.NotificationRepository;
import com.shelfeed.backend.domain.review.entity.Review;
import com.shelfeed.backend.global.common.exception.BusinessException;
import com.shelfeed.backend.global.common.exception.ErrorCode;
import com.shelfeed.backend.global.common.util.CursorUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class NotificationService {

    // 안 읽은 개수는 여기까지만 센다. 화면은 이 값이면 99+ 로 보여 준다(#88).
    static final int MAX_UNREAD_COUNT = 100;

    private final NotificationRepository notificationRepository;
    private final MemberRepository memberRepository;
    private final FollowRepository followRepository;
    private final CursorUtils cursorUtils;

    /**
     * 새 공개 감상을 작성자의 팔로워들에게 알림한다.
     * (팔로워 중 followingReviewEnabled 설정이 켜진 사람만 대상)
     */
    @Transactional
    public void notifyFollowersOfNewReview(Member reviewer, Review review) {
        List<Notification> notifications = followRepository.findAllFollowersWithMember(reviewer).stream()
                .filter(follow -> follow.getFollower().getNotificationPreferences().isFollowingReviewEnabled())
                .map(follow -> Notification.createUserNotification(
                        follow.getFollower().getMemberId(), reviewer.getMemberId(),
                        NotificationType.FOLLOWING_REVIEW, review.getReviewId()))
                .toList();
        if (!notifications.isEmpty()) notificationRepository.saveAll(notifications);
    }

    /**
     * 감상 좋아요 알림을 작성자에게 보낸다. (작성자의 likeEnabled 설정이 켜진 경우만)
     */
    @Transactional
    public void notifyReviewLike(Member reviewOwner, Member liker, Long reviewId) {
        if (!reviewOwner.getNotificationPreferences().isLikeEnabled()) return;
        notificationRepository.save(Notification.createUserNotification(
                reviewOwner.getMemberId(), liker.getMemberId(), NotificationType.REVIEW_LIKE, reviewId));
    }

    /**
     * 팔로우 알림을 대상(followee)에게 보낸다. (followee의 followEnabled 설정이 켜진 경우만)
     */
    @Transactional
    public void notifyFollow(Member followee, Member follower, Long followId) {
        if (!followee.getNotificationPreferences().isFollowEnabled()) return;
        notificationRepository.save(Notification.createUserNotification(
                followee.getMemberId(), follower.getMemberId(), NotificationType.FOLLOW, followId));
    }

    /**
     * 댓글 알림을 대상에게 보낸다. (본인 알림 제외 + 대상의 commentEnabled 설정이 켜진 경우만)
     */
    @Transactional
    public void notifyComment(Member target, Member actor, Long reviewId, Long commentId) {
        if (target.getMemberUserId().equals(actor.getMemberUserId())) return;
        if (!target.getNotificationPreferences().isCommentEnabled()) return;
        notificationRepository.save(Notification.createCommentNotification(
                target.getMemberId(), actor.getMemberId(), NotificationType.COMMENT, reviewId, commentId));
    }

    /**
     * 댓글 좋아요 알림을 댓글 작성자에게 보낸다. (작성자의 likeEnabled 설정이 켜진 경우만)
     */
    @Transactional
    public void notifyCommentLike(Member commentOwner, Member liker, Long reviewId, Long commentId) {
        if (!commentOwner.getNotificationPreferences().isLikeEnabled()) return;
        notificationRepository.save(Notification.createCommentNotification(
                commentOwner.getMemberId(), liker.getMemberId(), NotificationType.COMMENT_LIKE, reviewId, commentId));
    }

    public NotificationListResponse getMyNotifications(Long memberUserId, String cursor, int limit) {
         if (limit <= 0) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        Member receiver = memberRepository.findByMemberUserId(memberUserId)
                .orElseThrow(() -> new BusinessException(ErrorCode.MEMBER_NOT_FOUND));

        Long cursorId = cursorUtils.decode(cursor);
        long readCursor = receiver.getNotificationReadCursor();
        List<Notification> notifications = notificationRepository.findMyNotifications(
                receiver.getMemberId(),
                cursorId,
                PageRequest.of(0, limit + 1)
        );

        // actor는 연관관계가 아니므로 JOIN FETCH 대신 ID를 모아 IN 쿼리 한 번으로 조회한다.
        // (조인을 애플리케이션 조립으로 대체 — 서비스 분리 후에는 이 조회가 user-service 호출이 된다)
        Map<Long, Member> actors = loadActors(notifications);

        List<NotificationItemResponse> all = notifications.stream()
                .map(n -> NotificationItemResponse.of(n, actors.get(n.getActorId()), readCursor))
                .toList();
        boolean hasNext = all.size() > limit;
        List<NotificationItemResponse> content = hasNext ? all.subList(0, limit) : all;
        String nextCursor = hasNext
                ? cursorUtils.encode(content.get(content.size() - 1).getNotificationId())
                : null;

        return NotificationListResponse.of(content, limit, nextCursor);
    }

    /** 알림 목록의 actorId를 모아 한 번의 IN 쿼리로 조회한다. 탈퇴 등으로 없는 행위자는 결과에서 빠진다. */
    private Map<Long, Member> loadActors(List<Notification> notifications) {
        Set<Long> actorIds = notifications.stream()
                .map(Notification::getActorId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        if (actorIds.isEmpty()) return Map.of();

        return memberRepository.findAllById(actorIds).stream()
                .collect(Collectors.toMap(Member::getMemberId, m -> m));
    }

    /**
     * 알림을 읽음으로 한다(#88). 알림 페이지를 열 때 부른다.
     * 알림 행은 고치지 않고 회원의 기준 번호만 옮긴다 — 안 읽은 알림이 몇 건이든 회원 행 1개 UPDATE 다.
     *
     * @param upToNotificationId 화면에 보인 가장 최신 알림 번호. 없으면 그 회원의 최신 알림까지.
     *                           보는 사이 새로 온 알림이 읽음으로 잡히지 않게 하려는 값이다.
     *                           그 회원의 최신 알림 번호를 넘으면 잘라 낸다. 기준 번호는 줄지 않는다(멱등).
     */
    @Transactional
    public void markAllAsRead(Long memberUserId, Long upToNotificationId) {
        Member receiver = memberRepository.findByMemberUserId(memberUserId)
                .orElseThrow(() -> new BusinessException(ErrorCode.MEMBER_NOT_FOUND));
        Long latest = notificationRepository.findLatestNotificationId(receiver.getMemberId());
        if (latest == null) return;   // 받은 알림이 없다
        long upTo = upToNotificationId == null ? latest : Math.min(upToNotificationId, latest);
        memberRepository.advanceNotificationReadCursor(receiver.getMemberId(), upTo);
    }

    public UnreadCountResponse getUnreadCount(Long memberUserId) {
        Member receiver = memberRepository.findByMemberUserId(memberUserId)
                .orElseThrow(() -> new BusinessException(ErrorCode.MEMBER_NOT_FOUND));

        long unreadCount = notificationRepository.countUnread(
                receiver.getMemberId(), receiver.getNotificationReadCursor(), MAX_UNREAD_COUNT);
        return UnreadCountResponse.of(unreadCount);
    }

}

