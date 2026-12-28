// From the repository root, run node docs/examples/trace.mjs against the local demo.
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { loadEnvFile } from 'node:process'
import { setTimeout as wait } from 'node:timers/promises'

loadEnvFile()
const token = process.env.RELAY_API_KEY
assert(token, 'Set RELAY_API_KEY in .env or run node scripts/start.mjs')
const base = 'http://127.0.0.1:8280/api'

async function request(path, { body, key, expect = 200 } = {}) {
  const headers = { Authorization: 'Bearer ' + token }
  if (key) headers['Idempotency-Key'] = key
  if (body) headers['Content-Type'] = 'application/json'
  const res = await fetch(base + path, {
    method: body ? 'POST' : 'GET', headers,
    body: JSON.stringify(body), redirect: 'error', signal: AbortSignal.timeout(15000),
  })
  if (res.status !== expect) throw Error(`${path} returned HTTP ${res.status}, expected ${expect}`)
  if (res.ok) return res.json()
}

const url = 'http://receiver:8080/retry'
const targets = await request('/endpoints/targets')
assert(targets.includes(url), 'This example needs the default local /retry receiver.')
const key = randomUUID()
// The test receiver only checks for signature headers. Never print the signing secret.
const { endpoint } = await request('/endpoints', {
  body: { name: 'Retry demo ' + key.slice(0, 8), url }, expect: 201,
})
const body = { endpointId: endpoint.id, type: 'payment.created', data: { amount: 1250, currency: 'INR' } }
// Launch all submissions before awaiting any response. The state in the responses
// can differ if a worker claims the event while the other requests are arriving.
const submissions = await Promise.all(Array.from({ length: 8 }, () =>
  request('/events', { body, key, expect: 202 })))
const ids = new Set(submissions.map(row => row.id))
assert.equal(ids.size, 1, 'Concurrent requests created different event IDs')
const [event] = submissions
assert.equal(event.endpointId, endpoint.id)
console.log(`${submissions.length} submissions returned HTTP 202 with one event ID: ${event.id}`)
await request('/events', { body: { ...body, type: 'payment.updated' }, key, expect: 409 })
console.log('Changed request + same key returned HTTP 409')

const deadline = Date.now() + 90000
while (true) {
  const current = await request('/events/' + event.id)
  const attempts = await request('/attempts?eventId=' + event.id)
  if (current.status === 'DEAD') throw Error('Delivery failed. Inspect the event in the console.')
  if (current.status === 'DELIVERED' && attempts.length >= current.attempts) {
    attempts.sort((a, b) => a.number - b.number)
    assert.equal(current.attempts, 2)
    assert.deepEqual(attempts.map(a => [a.eventId, a.number, a.httpCode, a.status]), [
      [event.id, 1, 503, 'RETRY'],
      [event.id, 2, 204, 'DELIVERED'],
    ])
    for (const a of attempts) console.log(`#${a.number}  HTTP ${a.httpCode}  ${a.status}`)
    break
  }
  if (Date.now() >= deadline) throw Error('Timed out waiting for delivery and the MongoDB projection')
  await wait(1000)
}
