// Exercise the same persisted state a crashed worker leaves behind, without
// stopping services or changing any existing user's events.
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { execFileSync } from 'node:child_process'
import { loadEnvFile } from 'node:process'
import { setTimeout as wait } from 'node:timers/promises'

loadEnvFile()
const headers = { Authorization: 'Bearer ' + process.env.RELAY_API_KEY, 'Content-Type': 'application/json' }
const base = 'http://127.0.0.1:8280/api'
const target = await fetch(base + '/endpoints', {
  method: 'POST', headers,
  body: JSON.stringify({ name: 'Recovery check', url: 'http://receiver:8080/ok' }),
})
assert.equal(target.status, 201)
const { endpoint } = await target.json()
assert.match(endpoint.id, /^[a-f0-9-]{36}$/)
const id = randomUUID()
execFileSync('docker', ['compose', 'exec', '-T', 'mysql', 'sh', '-c',
  'MYSQL_PWD="$MYSQL_PASSWORD" mysql -urelay relay'], {
  input: `INSERT INTO events(id,request_key,endpoint_id,event_type,payload,status,lease,next_at)
    VALUES ('${id}','${id}','${endpoint.id}','worker.recovery','{}','IN_FLIGHT',UUID(),NOW(6) - INTERVAL 1 SECOND);`,
})
for (let i = 0; i < 60; i++) {
  const res = await fetch(base + '/events/' + id, { headers })
  assert.equal(res.status, 200)
  const event = await res.json()
  if (event.status === 'DELIVERED') {
    assert.equal(event.attempts, 1)
    console.log('Recovered expired in-flight event', id)
    break
  }
  if (i === 59) throw Error('Lease recovery timed out')
  await wait(1000)
}
