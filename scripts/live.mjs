import { strict as assert } from 'node:assert'
import { randomUUID } from 'node:crypto'
import { once } from 'node:events'
import { loadEnvFile } from 'node:process'

loadEnvFile()
const token = process.env.RELAY_API_KEY
const base = 'http://localhost:8280/api'
async function post(path, payload) {
  const response = await fetch(base + path, {
    method: 'POST',
    headers: { Authorization: 'Bearer ' + token, 'Content-Type': 'application/json', 'Idempotency-Key': randomUUID() },
    body: JSON.stringify(payload),
  })
  assert.ok(response.ok, String(response.status))
  return response.json()
}
const timeout = setTimeout(() => { throw Error('No WebSocket update in 45 seconds') }, 45000)
const ws = new WebSocket('ws://localhost:8280/api/live', ['relay', 'key.' + token])
const ready = once(ws, 'message')
assert.equal(JSON.parse((await ready)[0].data).ready, true)
assert.equal(ws.protocol, 'relay')
const { endpoint } = await post('/endpoints', { name: 'Live check', url: 'http://receiver:8080/ok' })
const type = 'test.' + randomUUID()
const attempt = new Promise(resolve => {
  ws.onmessage = event => {
    const data = JSON.parse(event.data)
    if (data.type === type) resolve(data)
  }
})
const event = await post('/events', { type, endpointId: endpoint.id, data: { test: true } })
const update = await attempt
assert.equal(update.eventId, event.id)
assert.equal(update.status, 'DELIVERED')
ws.close()
clearTimeout(timeout)
console.log('Authenticated WebSocket received a matching delivery update')
