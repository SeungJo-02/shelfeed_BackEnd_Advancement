package com.shelfeed.backend.domain.member.entity;

import com.shelfeed.backend.domain.member.converter.NotificationPreferencesConverter;
import com.shelfeed.backend.domain.member.enums.LibraryVisibility;
import com.shelfeed.backend.domain.member.enums.MemberRole;
import com.shelfeed.backend.domain.member.enums.MemberStatus;
import com.shelfeed.backend.domain.member.vo.NotificationPreferences;
import com.shelfeed.backend.global.common.entity.BaseTimeEntity;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Entity
@Table(name = "members")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Member extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column
    private Long memberId;

    @Column(nullable = false, unique = true)
    private Long memberUserId;

    @Column(nullable = false, unique = true)
    private String email;

    private String password; // 구글 로그인 Null로

    @Column(nullable = false, length = 50)
    private String nickname;

    @Column(length = 500)
    private String profileImageUrl;

    @Column(nullable = false)
    private boolean emailVerified;

    @Column(nullable = false)
    private boolean onboardingCompleted;

    @Column(length = 300)
    private String bio;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private LibraryVisibility libraryVisibility = LibraryVisibility.PUBLIC;

    @Convert(converter = NotificationPreferencesConverter.class)
    @Column(nullable = false, columnDefinition = "JSON")
    private NotificationPreferences notificationPreferences = new NotificationPreferences();

    @Column(nullable = false)
    private int followerCount = 0;

    @Column(nullable = false)
    private int followingCount = 0;

    @Column(nullable = false)
    private int reviewCount = 0;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private MemberRole role = MemberRole.USER;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private MemberStatus status = MemberStatus.ACTIVE;

    private LocalDateTime lastLoginAt;
    private LocalDateTime withdrawnAt;

    // 알림 읽음 기준 번호(#88). 이 번호 이하의 알림은 읽음이다.
    // 엔티티 저장으로는 절대 쓰지 않는다. Member 는 @DynamicUpdate 가 없어 프로필 수정 같은 저장이 모든 칸을 다시 쓰는데,
    // 그때 읽어 둔 옛 값으로 덮어쓰지 않게 insertable/updatable = false 로 막는다. 바꾸는 것은
    // MemberRepository.advanceNotificationReadCursor 뿐이다. 새 회원은 DB 기본값 0 이라 모든 알림이 안 읽음이다.
    @Column(name = "notification_read_cursor", nullable = false, insertable = false, updatable = false)
    private long notificationReadCursor;

    // 계정 생성하고 수정 안되는 것들
    public static Member createLocal(Long memberUserId, String email, String encodedPassword, String nickname, String bio) {
        Member member = new Member();
        member.memberUserId = memberUserId;
        member.email = email;
        member.password = encodedPassword;
        member.nickname = nickname;
        member.bio = bio;
        member.emailVerified = false;
        member.onboardingCompleted = false;
        return member;
    }

    // Google OAuth 신규 회원 생성
    public static Member createOAuth(Long memberUserId, String email,
                                     String nickname, String profileImageUrl) {
        Member member = new Member();
        member.memberUserId = memberUserId;
        member.email = email;
        member.nickname = nickname;
        member.profileImageUrl = profileImageUrl;
        member.emailVerified = true;   // 소셜 로그인은 이메일 인증 생략
        member.onboardingCompleted = false;
        return member;
    }

    // 비즈니스 메서드
    // 온보딩 전용: nickname은 필수라 덮어쓰고, bio/이미지는 null이면 기존값 유지.
    // (가입 시 입력한 소개글이 온보딩에서 bio 미전달(null)로 덮어써져 사라지던 문제 방지)
    public void onboard(String nickname, String bio, String profileImageUrl) {
        this.nickname = nickname;
        if (bio != null) this.bio = bio;
        if (profileImageUrl != null) this.profileImageUrl = profileImageUrl; // OAuth 기본 이미지 보호
    }
    // 프로필 수정 전용: null이면 기존 값 유지 (PATCH 의미)
    public void updateProfile(String nickname, String bio, String profileImageUrl) {
        if (nickname != null) this.nickname = nickname;
        if (bio != null) this.bio = bio;
        if (profileImageUrl != null) this.profileImageUrl = profileImageUrl;
    }
    public void completeOnboarding() { this.onboardingCompleted = true; }
    public void recordLogin() { this.lastLoginAt = LocalDateTime.now(); }
    public void changePassword(String encodedPassword) {this.password = encodedPassword;}
    public void withdraw() {
        this.status = MemberStatus.WITHDRAWN;
        this.withdrawnAt = LocalDateTime.now();
    }
    public void verifyEmail(){this.emailVerified = true;}

    public void updateLibraryVisibility(LibraryVisibility visibility) {
        this.libraryVisibility = visibility;
    }

    public void updateNotificationPreferences(NotificationPreferences prefs) {
        this.notificationPreferences = prefs;
    }

    public void promoteToAdmin() {
        this.role = MemberRole.ADMIN;
    }

    public void maskUserInfo() {
        this.email = "withdrawn_" + this.memberUserId + "@deleted.com";
        this.nickname = "탈퇴한 사용자";
        this.profileImageUrl = null;
        this.bio = null;
        this.status = MemberStatus.WITHDRAWN;
        this.withdrawnAt = LocalDateTime.now();
    }
}

