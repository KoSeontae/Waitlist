// 몰린 회차의 영향: 회차 1개(id 1)에 예약이 몰리는 동안, 다른 회차들의 예약이 얼마나 느려지는지 잰다.
// 다른 회차의 요청은 응답이 늦어져도 같은 속도로 계속 보낸다. 그래야 지연이 요청 수 감소에 가려지지 않는다.
import http from 'k6/http';
import exec from 'k6/execution';
import { Counter, Trend } from 'k6/metrics';
import { BASE_URL, env, authParams } from './lib.js';

const HOT_VUS = env('VUS'); // 0이면 몰림 없이 다른 회차의 요청만 보낸다
const DURATION = env('DURATION'); // 초
const RATE = env('RATE'); // 다른 회차에 보내는 초당 요청 수
const OTHER_SLOTS = env('OTHER_SLOTS'); // 회차 id 2..OTHER_SLOTS+1

const HOT_USERS = 9000; // 몰린 회차: 사용자 1..9000
const OTHER_USER_OFFSET = 9000; // 다른 회차: 사용자 9001..10000

function metrics(prefix) {
  return {
    duration: new Trend(`${prefix}_duration`, true),
    succeeded: new Counter(`${prefix}_succeeded`),
    rejected: new Counter(`${prefix}_rejected`),
    errored: new Counter(`${prefix}_errored`),
  };
}

const otherMetrics = metrics('other');
const hotMetrics = metrics('hot');

const scenarios = {
  other: {
    executor: 'constant-arrival-rate',
    exec: 'other',
    rate: RATE,
    timeUnit: '1s',
    duration: `${DURATION}s`,
    // 응답이 수 초 걸려도 바로 보낼 수 있게 미리 만든다. 실행 중에 만들면 그동안의 요청이 누락된다
    preAllocatedVUs: 200,
    maxVUs: 400,
  },
};
if (HOT_VUS > 0) {
  scenarios.hot = { executor: 'constant-vus', exec: 'hot', vus: HOT_VUS, duration: `${DURATION}s` };
}

export const options = { scenarios, summaryTrendStats: ['med', 'p(95)', 'p(99)', 'max'] };

function reserve(slotId, userId, name, target) {
  const response = http.post(`${BASE_URL}/slots/${slotId}/reservations`, null, {
    ...authParams(userId),
    tags: { name },
  });
  target.duration.add(response.timings.duration);
  if (response.status === 201) {
    target.succeeded.add(1);
  } else if (response.status === 409) {
    target.rejected.add(1);
  } else {
    target.errored.add(1);
  }
}

export function other() {
  const i = exec.scenario.iterationInTest;
  reserve(2 + (i % OTHER_SLOTS), OTHER_USER_OFFSET + i + 1, 'other', otherMetrics);
}

export function hot() {
  const i = exec.scenario.iterationInTest;
  reserve(1, (i % HOT_USERS) + 1, 'hot', hotMetrics);
}

// 다른 회차: 완료|p50|p95|p99|max|성공|409|오류|미전송
// 몰린 회차: 완료|처리량|p50|p95|p99|성공|409|오류
export function handleSummary(data) {
  const count = (name) => (data.metrics[name] ? data.metrics[name].values.count : 0);
  const stat = (name, key) => {
    const metric = data.metrics[name];
    return metric && metric.values[key] !== undefined ? metric.values[key].toFixed(1) : '-';
  };
  const done = (prefix) => count(`${prefix}_succeeded`) + count(`${prefix}_rejected`) + count(`${prefix}_errored`);
  const outcomes = (prefix) => [
    count(`${prefix}_succeeded`),
    count(`${prefix}_rejected`),
    count(`${prefix}_errored`),
  ];
  const latency = (prefix, keys) => keys.map((key) => stat(`${prefix}_duration`, key));

  const line = [
    done('other'),
    ...latency('other', ['med', 'p(95)', 'p(99)', 'max']),
    ...outcomes('other'),
    count('dropped_iterations'),
    done('hot'),
    // 측정 시간이 끝난 뒤 마저 처리된 요청이 있으므로, 실제 실행 시간으로 나눈다
    (done('hot') / (data.state.testRunDurationMs / 1000)).toFixed(1),
    ...latency('hot', ['med', 'p(95)', 'p(99)']),
    ...outcomes('hot'),
  ].join('|');

  const output = { stdout: `${line}\n` };
  if (__ENV.SUMMARY) {
    output[__ENV.SUMMARY] = `${line}\n`;
  }
  return output;
}
