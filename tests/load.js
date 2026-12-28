import http from 'k6/http'
import { check } from 'k6'
import exec from 'k6/execution'

export const options = {
  scenarios: {
    ingress: {
      executor: 'constant-arrival-rate',
      rate: Number(__ENV.RATE || 250), timeUnit: '1s', duration: __ENV.DURATION || '30s',
      preAllocatedVUs: 100, maxVUs: 100,
    },
  },
  thresholds: {
    'http_req_duration{route:events}': ['p(95)<200'],
    checks: ['rate==1'],
    dropped_iterations: ['count==0'],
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
  const n = exec.scenario.iterationInTest
  const result = http.post(base + '/events', JSON.stringify({
    endpointId, type: 'load.test', data: { sequence: n, amount: 1250 },
  }), {
    headers: { ...headers, 'Idempotency-Key': endpointId + '.' + n },
    tags: { route: 'events' },
  })
  check(result, { accepted: r => r.status === 202 })
}
