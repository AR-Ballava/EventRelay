import http from 'k6/http'
import { check, sleep } from 'k6'
import exec from 'k6/execution'

const rate = Number(__ENV.RATE || 250)
const duration = __ENV.DURATION || '30s'
const paced = __ENV.MODE === 'paced'
const users = 100

export const options = {
  scenarios: {
    ingress: paced ? {
      executor: 'constant-vus', vus: users, duration,
    } : {
      executor: 'constant-arrival-rate', rate, timeUnit: '1s', duration,
      preAllocatedVUs: users, maxVUs: users,
    },
  },
  thresholds: {
    'http_req_duration{route:events}': ['p(95)<200'],
    checks: ['rate==1'],
    ...(paced ? {} : { dropped_iterations: ['count==0'] }),
    http_req_failed: ['rate==0'],
  },
}

const base = 'http://web:8080/api'
const headers = { Authorization: 'Bearer ' + __ENV.RELAY_API_KEY, 'Content-Type': 'application/json' }

export function setup() {
  const res = http.post(base + '/endpoints', JSON.stringify({ name: 'k6', url: 'http://receiver:8080/load' }), { headers })
  if (res.status !== 201) throw Error('Cannot create benchmark endpoint: ' + res.status)
  return res.json('endpoint.id')
}

export default function (endpointId) {
  // In closed mode every user loops for the whole test. Space initial sends
  // across the period and include response time in each user's pacing.
  const scheduled = exec.scenario.startTime + (__ITER * users + __VU - 1) * 1000 / rate
  if (paced && __ITER === 0) sleep(Math.max(0, (scheduled - Date.now()) / 1000))
  const n = exec.scenario.iterationInTest
  const result = http.post(base + '/events', JSON.stringify({
    endpointId, type: 'load.test', data: { sequence: n, amount: 1250 },
  }), {
    headers: { ...headers, 'Idempotency-Key': endpointId + '.' + n },
    tags: { route: 'events' },
  })
  check(result, { accepted: r => r.status === 202 })
  if (paced) sleep(Math.max(0, users / rate + (scheduled - Date.now()) / 1000))
}
