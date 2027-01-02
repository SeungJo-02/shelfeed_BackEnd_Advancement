# [#91] 조회수 행 락 실험 thread dump 요약

로컬 재현 실험이다. 운영 수치가 아니다.

| 항목 | 값 |
|---|---|
| 고치기 전 | `repro/view-count-lock`의 `72328bb` (GET 맨 앞에서 조회수 UPDATE) |
| 고친 뒤 | `main` `9a8aec8` (GET 쓰기 제거 + 상세 캐시 + Redis SET NX·INCR 누적 + 분당 배치, `kafka-enabled: false`) |
| 앱 | `local,mock-aladin`, HikariCP 풀 8, Tomcat `threads.max` 2000, `-Xmx1g` |
| DB | mysql-perf(3308). 두 실행 모두 같은 스냅샷(로컬 개발 DB 복사본, 감상글 743건)에서 시작 |
| 부하 | `k6/view-storm.js` `HOT_ID=4 STORM_VUS=2000 RAMP=1m BG_VUS=65` (고친 뒤는 `RECORD_VIEW=1`로 조회 기록도 보냄) |
| 덤프 | 시작 후 약 6분(폭풍 정착 뒤) `k6/thread-dump.sh`로 5초 간격 5장. 같은 순간 `sys.innodb_lock_waits`·Hikari·Tomcat 지표 |
| 분석 | `python3 k6/thread-dump-summary.py k6/results/thread-dump/<라벨>` |
| 대시보드 | Grafana `shelfeed-td-before` · `shelfeed-td-after` (`docker/grafana/dashboards/build-thread-dump-dashboard.py`) |

한계
- 고치기 전 실행 도중(17:36:45) 맥이 잠들어 k6 종합 수치(실패율·p99)는 쓸 수 없다. 덤프(17:35:01~25)는 잠들기 전이다.
- 예전 블로그 실험 DB가 지워져 데이터가 다르다. 덤프 숫자는 이번 전/후끼리만 비교한다.
- 고친 뒤는 조회수 분리와 상세 캐시가 함께 들어간 결과다. 처리량 차이는 둘을 합친 효과다.

## 원본 출력
```

## bad-storm  (덤프 5장)
| 멈춘 자리 | #1 | #2 | #3 | #4 | #5 | 평균 | 평균 비율 | 모든 장에서 같은 자리 |
|---|---|---|---|---|---|---|---|---|
| 커넥션 대기 | 1965 | 1956 | 1986 | 1935 | 1957 | 1960 | 98.0% | 1812 |
| MySQL 응답 대기 | 8 | 8 | 8 | 8 | 7 | 8 | 0.4% | 0 |
| Redis 대기 | 0 | 0 | 1 | 0 | 0 | 0 | 0.0% | 0 |
| 일하는 중 | 0 | 0 | 0 | 0 | 1 | 0 | 0.0% | 0 |
| 그 밖의 대기 | 0 | 0 | 0 | 0 | 0 | 0 | 0.0% | 0 |
| 놀고 있음 | 27 | 36 | 5 | 57 | 35 | 32 | 1.6% | 0 |
| **합계** | 2000 | 2000 | 2000 | 2000 | 2000 | 2000 | 100% | |

MySQL 응답 대기 스레드가 서 있던 코드 줄 (전 장 합계):
- ReviewService.getReview (ReviewService.java:98): 32
- JwtAuthenticationFilter.doFilterInternal (JwtAuthenticationFilter.java:41): 3
- ReviewService.getTagNames (ReviewService.java:259): 2
- ReviewController.getReview (ReviewController.java:43): 2

같은 순간 sys.innodb_lock_waits 행 수: 21, 21, 28, 15, 21
같은 순간 Hikari active: 8, 8, 8, 8, 8
같은 순간 Hikari pending: 1950, 1944, 1971, 1925, 1953
같은 순간 Tomcat busy: 1959, 1954, 1980, 1934, 1962

## main-storm  (덤프 5장)
| 멈춘 자리 | #1 | #2 | #3 | #4 | #5 | 평균 | 평균 비율 | 모든 장에서 같은 자리 |
|---|---|---|---|---|---|---|---|---|
| 커넥션 대기 | 0 | 0 | 0 | 0 | 0 | 0 | 0.0% | 0 |
| MySQL 응답 대기 | 0 | 1 | 0 | 0 | 0 | 0 | 0.0% | 0 |
| Redis 대기 | 1053 | 939 | 1210 | 1129 | 1170 | 1100 | 55.0% | 98 |
| 일하는 중 | 0 | 3 | 21 | 1 | 3 | 6 | 0.3% | 0 |
| 그 밖의 대기 | 0 | 0 | 0 | 1 | 0 | 0 | 0.0% | 0 |
| 놀고 있음 | 947 | 1057 | 769 | 869 | 827 | 894 | 44.7% | 30 |
| **합계** | 2000 | 2000 | 2000 | 2000 | 2000 | 2000 | 100% | |

MySQL 응답 대기 스레드가 서 있던 코드 줄 (전 장 합계):
- MemberController.getUserProfile (MemberController.java:81): 1

같은 순간 sys.innodb_lock_waits 행 수: 0, 0, 0, 0, 0
같은 순간 Hikari active: 4, 0, 4, 4, 6
같은 순간 Hikari pending: 0, 0, 0, 0, 0
같은 순간 Tomcat busy: 1205, 762, 1038, 1289, 1167
```

## 커넥션 대기 스레드의 출처 (고치기 전, 덤프 #3)

| 코드 | 스레드 |
|---|---|
| `ReviewController.getReview` | 983 |
| `JwtAuthenticationFilter.doFilterInternal:41` (요청자를 DB에서 로드) | 982 |
| 피드·검색·프로필·로그인·댓글 | 21 |

## Redis 응답 대기 스레드가 서 있던 줄 (고친 뒤, 5장 합계)

| 코드 | 횟수 |
|---|---|
| `ViewCountService.record:67` (SET NX) + `accumulate:86-87` (INCR·dirty) | 2,615 |
| `MemberRelationCache.contains:73` (차단 관계) | 1,476 |
| `RedisService.isBlacklisted:46` (로그아웃 토큰) | 1,393 |

같은 시각 Redis 컨테이너 CPU 약 1%. 처리량(Prometheus 2분 rate) 357/s → 5,223/s.
