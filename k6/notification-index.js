/**
 * 알림 인덱스 실험 부하 — 이슈 #87
 *
 * 시드 회원(scale-seed)으로 로그인해서 알림 API 세 개에 일정한 속도로 요청을 보낸다.
 * 새로 가입한 회원은 알림이 0건이라 이 실험에 쓸 수 없다. 그래서 setup-tokens.js 를 쓰지 않는다.
 *
 * 전제
 *   - 앱이 3309 전용 DB(docker-compose.index.yml)에 붙어 8080 에 떠 있다
 *   - 측정 전 상태 복원: k6/notification-index-reset.sql 을 root 로 실행한다
 *
 * 실행
 *   k6 run --out influxdb=http://localhost:8086/k6 \
 *     --summary-export k6/results/notification-index-before.json k6/notification-index.js
 *
 * 옵션 (전 · 후 측정에서 같은 값을 써야 비교된다)
 *   USERS        로그인할 시드 회원 수        (기본 200)
 *   RATE_LIST    알림 목록 요청/초             (기본 40)
 *   RATE_UNREAD  안 읽은 개수 요청/초          (기본 40)
 *   RATE_READALL 모두 읽음 요청/초             (기본 2)
 *   DURATION     측정 시간                      (기본 3m)
 *   HUB_USERS    알림이 몰린 회원 수           (기본 0. 1,000만 건 데이터에서는 50)
 *                몰린 회원은 member_user_id 끝 두 자리가 37 (docker/mysql-index/notifications-10m.sql)
 *                일반 회원과 몰린 회원의 응답 시간을 *_normal_* · *_hub_* 지표로 따로 남긴다
 */
import http from 'k6/http';
import { check } from 'k6';
import { Trend, Counter } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const USERS = parseInt(__ENV.USERS || '200');
const HUB_USERS = parseInt(__ENV.HUB_USERS || '0');
const DURATION = __ENV.DURATION || '3m';
const SEED_PASSWORD = 'Seed1234!';           // ScaleSeeder.java:208 의 시드 전용 값
const FIRST_SEED_USER = 2;                    // 시드 회원 member_user_id 는 2~5000
const LAST_SEED_USER = 5000;

const listDuration = new Trend('noti_list_duration', true);
const unreadDuration = new Trend('noti_unread_duration', true);
const readAllDuration = new Trend('noti_read_all_duration', true);
const byKind = {};
for (const kind of ['normal', 'hub']) {
  byKind[kind] = {
    noti_list: new Trend(`noti_list_${kind}_duration`, true),
    noti_unread: new Trend(`noti_unread_${kind}_duration`, true),
    noti_read_all: new Trend(`noti_read_all_${kind}_duration`, true),
  };
}
const failures = new Counter('noti_failures');

function rate(name, def) {
  return parseInt(__ENV[name] || def);
}

function arrival(exec, r) {
  return {
    executor: 'constant-arrival-rate', exec, rate: r, timeUnit: '1s', duration: DURATION,
    preAllocatedVUs: Math.max(10, r * 2), maxVUs: Math.max(50, r * 10),
  };
}

export const options = {
  setupTimeout: '300s',
  scenarios: {
    list: arrival('list', rate('RATE_LIST', '40')),
    unread: arrival('unread', rate('RATE_UNREAD', '40')),
    readAll: arrival('readAll', rate('RATE_READALL', '2')),
  },
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
};

// 매번 같은 회원을 고르도록 고정 간격으로 뽑는다 (전 · 후 측정이 같은 회원을 친다)
function seedUserIds() {
  const step = Math.floor((LAST_SEED_USER - FIRST_SEED_USER + 1) / USERS);
  const ids = [];
  for (let i = 0; i < USERS; i++) ids.push(FIRST_SEED_USER + i * step);
  return ids;
}

function hubUserIds() {
  const ids = [];
  for (let i = 0; i < HUB_USERS; i++) ids.push(37 + i * 100);
  return ids;
}

export function setup() {
  const tokens = [];
  const users = seedUserIds().map((id) => ({ id, kind: 'normal' }))
    .concat(hubUserIds().map((id) => ({ id, kind: 'hub' })));
  for (let i = 0; i < users.length; i += 20) {
    const chunk = users.slice(i, i + 20);
    const batch = chunk.map(({ id: u }) => [
      'POST', `${BASE_URL}/api/v1/auth/login`,
      JSON.stringify({ email: `seed${u}@seed.shelfeed.test`, password: SEED_PASSWORD }),
      { headers: { 'Content-Type': 'application/json' }, tags: { api: 'setup_login' } },
    ]);
    http.batch(batch).forEach((r, j) => {
      try {
        const t = JSON.parse(r.body)?.data?.accessToken;
        if (r.status === 200 && t) tokens.push({ t, kind: chunk[j].kind });
      } catch (_) { /* 실패한 로그인은 건너뛴다 */ }
    });
  }
  if (tokens.length < users.length * 0.9) throw new Error(`로그인 토큰 ${tokens.length}/${users.length} — 앱과 시드를 확인하라`);
  console.log(`[notification-index] 토큰 ${tokens.length}개 (몰린 회원 ${tokens.filter((x) => x.kind === 'hub').length}명)`);
  return { tokens };
}

function auth(data, api) {
  const { t, kind } = data.tokens[Math.floor(Math.random() * data.tokens.length)];
  return { kind, params: { headers: { Authorization: `Bearer ${t}` }, tags: { api, kind } } };
}

function record(res, trend, api, kind) {
  trend.add(res.timings.duration);
  byKind[kind][api].add(res.timings.duration);
  if (!check(res, { [`${api} 200`]: (r) => r.status === 200 })) failures.add(1, { api, kind });
}

export function list(data) {
  const { kind, params } = auth(data, 'noti_list');
  record(http.get(`${BASE_URL}/api/v1/notifications?limit=20`, params), listDuration, 'noti_list', kind);
}

export function unread(data) {
  const { kind, params } = auth(data, 'noti_unread');
  record(http.get(`${BASE_URL}/api/v1/notifications/unread-count`, params), unreadDuration, 'noti_unread', kind);
}

export function readAll(data) {
  const { kind, params } = auth(data, 'noti_read_all');
  record(http.patch(`${BASE_URL}/api/v1/notifications/read-all`, null, params), readAllDuration, 'noti_read_all', kind);
}
