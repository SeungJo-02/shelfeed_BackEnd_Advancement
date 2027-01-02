package com.shelfeed.backend.domain.notification.service;

import com.shelfeed.backend.domain.notification.repository.NotificationRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 오래된 알림 정리 (이슈 #88 후속).
 *
 * <p>매일 새벽, 보관 기간(기본 90일)이 지난 알림을 지운다. SNS 알림은 오래되면 다시 볼 일이 없고
 * 다른 데이터가 알림을 참조하지 않는다. 테이블과 인덱스가 계속 커지는 것을 막는 것이 목적이다.
 *
 * <p>한 번에 지우지 않는다. 수백만 건을 DELETE 한 번으로 지우면 오래 잠그고 오래 걸린다(모두 읽음에서 본 것과 같다).
 * {@code batchSize} 건씩 따로 커밋하고 사이마다 쉰다.
 *
 * <p>{@code created_at} 에는 인덱스가 없다. 인덱스를 더하면 알림 저장마다 비용이 든다.
 * 대신 알림 번호가 저장 순서대로 커지고 앱이 저장 시각을 {@code created_at} 으로 쓴다는 점을 이용해,
 * "이 번호 앞은 보관 기간이 지났다"는 경계를 PK 이진 탐색으로 찾는다(1,000만 건이면 약 24번 조회).
 * 지울 때는 {@code created_at} 을 한 번 더 확인해서, 경계 앞에 최근 알림이 섞여 있어도 지우지 않는다.
 * 반대로 경계 뒤에 오래된 알림이 섞여 있으면 남는다. 시각이 번호 순서와 어긋난 데이터(시드 등)에서만 생기고 안전한 쪽이다.
 *
 * <p>서버가 한 대라는 전제다. 여러 대로 늘리면 같은 작업이 동시에 돌지 않게 잠금이 필요하다.
 * 회원의 읽음 기준 번호는 지운 알림 번호를 가리켜도 규칙(번호 &lt;= 기준 번호 → 읽음)이 그대로 맞다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationPurgeService {

    private final NotificationRepository notificationRepository;

    @Value("${shelfeed.notification.purge-enabled:true}")
    private boolean enabled;

    @Value("${shelfeed.notification.retention-days:90}")
    private int retentionDays;

    @Value("${shelfeed.notification.purge-batch-size:5000}")
    private int batchSize;

    @Value("${shelfeed.notification.purge-pause-ms:100}")
    private long pauseMs;

    // 하루에 지우는 양의 상한. 남은 것은 다음 날 이어서 지운다.
    @Value("${shelfeed.notification.purge-max-batches:2000}")
    private int maxBatches;

    @Scheduled(cron = "${shelfeed.notification.purge-cron:0 0 4 * * *}", zone = "Asia/Seoul")
    public void purgeExpired() {
        if (!enabled) return;
        purgeOlderThan(LocalDateTime.now().minusDays(retentionDays));
    }

    /** {@code cutoff} 보다 먼저 만든 알림을 지우고, 지운 건수를 돌려준다. */
    public long purgeOlderThan(LocalDateTime cutoff) {
        long started = System.currentTimeMillis();
        Long boundary = findBoundary(cutoff);
        if (boundary == null) return 0;

        long total = 0;
        int batches = 0;
        while (batches < maxBatches) {
            int deleted = notificationRepository.deleteOlderThan(boundary, cutoff, batchSize);   // 한 번마다 따로 커밋
            total += deleted;
            batches++;
            if (deleted < batchSize) break;
            pause();
        }
        log.info("[NotificationPurge] cutoff={} boundaryId={} deleted={} batches={} ({}ms)",
                cutoff, boundary, total, batches, System.currentTimeMillis() - started);
        return total;
    }

    /**
     * 보관 기간이 지난 알림의 번호 경계를 찾는다. 이 번호보다 작은 알림이 정리 대상이다.
     * 알림이 없거나 지울 것이 없으면 null.
     */
    Long findBoundary(LocalDateTime cutoff) {
        Long min = notificationRepository.findMinNotificationId();
        Long max = notificationRepository.findMaxNotificationId();
        if (min == null || max == null) return null;

        long lo = min, hi = max + 1;   // lo 앞은 지났다고 확인된 구간, hi 부터는 안 지난 구간
        while (lo < hi) {
            long mid = lo + (hi - lo) / 2;
            List<LocalDateTime> createdAt = notificationRepository.findCreatedAtFrom(mid, PageRequest.of(0, 1));
            if (!createdAt.isEmpty() && createdAt.get(0).isBefore(cutoff)) lo = mid + 1;
            else hi = mid;
        }
        return lo > min ? lo : null;
    }

    private void pause() {
        if (pauseMs <= 0) return;
        try {
            Thread.sleep(pauseMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
