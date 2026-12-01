// 조회 API 1종을 정해진 시간 동안 반복 호출한다. 데이터는 loadtest/seed-scale.sql의 분포를 전제로 한다.
import http from 'k6/http';
import { Counter } from 'k6/metrics';
import { BASE_URL, env, authParams } from './lib.js';

const failed = new Counter('app_errored');

const API = __ENV.API;

// 1 이상 max 이하의 정수
const pick = (max) => 1 + Math.floor(Math.random() * max);

// 이름: () => [사용자 id, 역할, 경로]
const requests = {
  slots: () => [500 + pick(99500), 'USER', '/slots?limit=50'],
  slot: () => [500 + pick(99500), 'USER', `/slots/${45000 + pick(5000)}`],
  // 1..500은 예약이 200건인 사용자
  myReservations: () => [pick(500), 'USER', '/me/reservations'],
  // 4의 배수는 대기 이력이 200건(대기 중 20건)인 사용자
  myWaitlist: () => [4 * pick(125), 'USER', '/me/waitlist'],
  myNotifications: () => [4 * pick(125), 'USER', '/me/notifications'],
  // 100001은 회차가 1,000개인 운영자
  operatorSlots: () => [100001, 'OPERATOR', '/operator/slots'],
};

if (!requests[API]) {
  throw new Error(`API는 ${Object.keys(requests).join(', ')} 중 하나입니다: ${API}`);
}

export const options = {
  scenarios: {
    main: { executor: 'constant-vus', vus: env('VUS'), duration: `${env('DURATION')}s`, gracefulStop: '30s' },
  },
  summaryTrendStats: ['med', 'p(95)', 'p(99)', 'max'],
};

export default function () {
  const [userId, role, path] = requests[API]();
  const response = http.get(`${BASE_URL}${path}`, { ...authParams(userId, role), tags: { name: API } });
  if (response.status !== 200) {
    failed.add(1);
  }
}

// 완료|처리량|p50|p95|p99|max|응답 평균 크기(KB)|오류
export function handleSummary(data) {
  const count = (name) => (data.metrics[name] ? data.metrics[name].values.count : 0);
  const duration = data.metrics.http_req_duration.values;
  const requestsDone = count('http_reqs');
  const line = [
    requestsDone,
    data.metrics.http_reqs.values.rate.toFixed(1),
    duration.med.toFixed(1),
    duration['p(95)'].toFixed(1),
    duration['p(99)'].toFixed(1),
    duration.max.toFixed(1),
    (count('data_received') / requestsDone / 1024).toFixed(1),
    count('app_errored'),
  ].join('|');

  const output = { stdout: `${line}\n` };
  if (__ENV.SUMMARY) {
    output[__ENV.SUMMARY] = `${line}\n`;
  }
  return output;
}
