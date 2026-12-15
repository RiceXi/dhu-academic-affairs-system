import http from 'k6/http';
import crypto from 'k6/crypto';
import encoding from 'k6/encoding';
import exec from 'k6/execution';
import { Counter, Rate, Trend } from 'k6/metrics';
import { sleep } from 'k6';

function integer(name, fallback) {
  const value = Number(__ENV[name] || fallback);
  if (!Number.isSafeInteger(value) || value < 1) throw new Error('Invalid ' + name);
  return value;
}

const scenario = __ENV.SCENARIO;
const run = integer('RUN', 0);
const students = integer('STUDENTS', 30000);
const classes = integer('CLASSES', 1500);
const cases = integer('CASES', 150000);
const rate = integer('RATE', 1000);
const seconds = integer('SECONDS', 180);
const sampleEvery = integer('SAMPLE_EVERY', 997);
const origin = __ENV.BASE_URL || 'http://127.0.0.1:' + integer('HTTP_PORT', 18081);
const base = origin + '/api/v1/enrollment';
const secret = open(__ENV.T21_KEY_FILE);
if (!['registration', 'withdrawal'].includes(scenario) || rate * seconds > cases ||
    classes < 20 || secret.trim().length < 32) {
  throw new Error('Check scenario, fixture sizes, synthetic signing key and duration.');
}
export const options = {
  scenarios: { peak: { executor: 'constant-arrival-rate', rate, timeUnit: '1s', duration: seconds + 's',
    preAllocatedVUs: integer('START_VUS', 32), maxVUs: integer('MAX_VUS', 200), gracefulStop: '20s' } },
  discardResponseBodies: false,
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
  systemTags: ['method', 'name', 'status', 'expected_response', 'scenario'],
};
const posts = new Counter('t21_posts');
const accepted = new Counter('t21_accepted');
const replays = new Counter('t21_replay_202');
const invalid = new Counter('t21_expected_invalid');
const full = new Counter('t21_full');
const protectedCount = new Counter('t21_backpressure');
const rateLimited = new Counter('t21_http_429');
const unavailable = new Counter('t21_http_503');
const transportErrors = new Counter('t21_transport_errors');
const otherErrors = new Counter('t21_other_http_errors');
const errors = new Rate('t21_unexpected_error');
const latency = new Trend('t21_write_ms', true);
const acceptedLatency = new Trend('t21_accepted_write_ms', true);
const protectionLatency = new Trend('t21_protection_ms', true);
const sampled = new Counter('t21_visibility_samples');
const confirmed = new Counter('t21_sample_confirmed');
const withinThree = new Rate('t21_sample_within_3s');
const visibility = new Trend('t21_visible_ms', true);
const signatureHeader = encoding.b64encode(JSON.stringify({ alg: 'HS256', typ: 'JWT' }), 'rawurl');
function jwt(student) {
  const claims = { sub: student, iss: 't21-local', exp: Math.floor(Date.now() / 1000) + 3600,
    authorities: ['ROLE_STUDENT', 'enrollment:read', 'enrollment:write'] };
  const parts = signatureHeader + '.' + encoding.b64encode(JSON.stringify(claims), 'rawurl');
  return parts + '.' + crypto.hmac('sha256', secret.trim(), parts, 'base64rawurl');
}
function classOf(i) {
  const student = i % students, slot = Math.floor(i / students);
  const hot = Math.max(1, Math.floor(classes / 20)), block = Math.floor(student / 10), residue = student % 10;
  const n = residue < 3 ? (block * 3 + residue + slot) % hot :
    hot + (block * 7 + residue - 3 + slot) % (classes - hot);
  return run * 100000 + n;
}
function poll(id, headers, start) {
  sampled.add(1);
  let elapsed, done = false;
  do {
    const res = http.get(base + '/requests/' + encodeURIComponent(id), {
      headers, tags: { name: 'request-status' }, timeout: '2s', redirects: 0 });
    elapsed = Date.now() - start;
    if (res.status === 200 && res.json('data.status') === 'CONFIRMED') {
      done = true;
      confirmed.add(1);
      visibility.add(elapsed);
      break;
    }
    sleep(0.1);
  } while (elapsed < 6000);
  withinThree.add(done && elapsed <= 3000);
}
export default function () {
  const iter = exec.scenario.iterationInTest;
  if (iter >= rate * seconds) return;
  const withdrawal = scenario === 'withdrawal';
  const replay = withdrawal && iter % 100 === 7;
  const bad = withdrawal && iter % 100 === 11;
  const i = replay ? iter - 1 : iter;
  const student = 't21-' + run + '-s-' + (i % students);
  const key = 't21-' + run + '-' + i;
  const headers = { Authorization: 'Bearer ' + jwt(student), 'Content-Type': 'application/json', 'Idempotency-Key': key };
  const body = withdrawal ? { roundId: run, enrollmentId: 't21-' + run + (bad ? '-absent-' : '-e-') + i } :
    { roundId: run, teachingClassId: classOf(i) };
  const start = Date.now();
  const res = http.post(base + (withdrawal ? '/withdrawals' : '/registrations'), JSON.stringify(body),
    { headers, tags: { name: scenario }, timeout: '10s', redirects: 0 });
  posts.add(1);
  latency.add(res.timings.duration);
  let id = null, code = null;
  try { id = res.json('data.requestId'); code = res.json('code'); } catch (_) { /* Count malformed responses below. */ }
  let expected = false;
  if (res.status === 202 && typeof id === 'string' && id.length && !bad) {
    accepted.add(1);
    acceptedLatency.add(res.timings.duration);
    if (replay) replays.add(1);
    expected = true;
  } else if (bad && res.status === 404 && code === 'COMMON_404') {
    invalid.add(1);
    expected = true;
  } else if (!withdrawal && res.status === 409 && code === 'ENROLLMENT_FULL') {
    full.add(1);
    expected = true;
  } else if ([429, 503].includes(res.status)) {
    protectedCount.add(1);
    if (res.status === 429) rateLimited.add(1);
    else unavailable.add(1);
    protectionLatency.add(res.timings.duration);
  } else if (!res.status) {
    transportErrors.add(1);
  } else {
    otherErrors.add(1);
  }
  errors.add(!expected);
  if (expected && res.status === 202 && !replay && iter % sampleEvery === 0) poll(id, headers, start);
}
export function handleSummary(data) {
  const metrics = {};
  for (const name of Object.keys(data.metrics)) {
    if (name.startsWith('t21_') || ['dropped_iterations', 'iterations', 'vus_max'].includes(name))
      metrics[name] = data.metrics[name].values;
  }
  const report = { scenario, run, students, classes, cases, rate, seconds, sampleEvery, metrics };
  const out = JSON.stringify(report, null, 2) + '\n';
  return __ENV.RESULT ? { stdout: out, [__ENV.RESULT]: out } : { stdout: out };
}
