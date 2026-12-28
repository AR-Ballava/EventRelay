import React, { useEffect, useRef, useState } from 'react'
import { Activity, ArrowRight, CheckCircle2, CircleX, Copy, Pause, Play, Plus, Radio, RefreshCw, Send, Timer, X } from 'lucide-react'

const errors = {
  400: 'Check your request fields.',
  401: 'The workspace API key is missing or incorrect.',
  409: 'This event or endpoint has changed. Refresh and try again.',
  413: 'Use a smaller JSON payload.',
  429: 'Rate limit reached. Try again in a moment.',
}
export async function request(token, path, method = 'GET', body, key) {
  const headers = { Authorization: 'Bearer ' + token }
  if (body) headers['Content-Type'] = 'application/json'
  if (key) headers['Idempotency-Key'] = key
  const response = await fetch('/api' + path, {
    method, headers, body: JSON.stringify(body), signal: AbortSignal.timeout(10000),
  })
  if (!response.ok) throw Error(errors[response.status] || 'EventRelay is unavailable. Try again shortly.')
  if (response.status === 204) return
  if (!response.headers.get('content-type')?.includes('json')) throw Error('Connect this console to an EventRelay gateway.')
  return response.json()
}

function Modal({ close, children, title }) {
  const ref = useRef(null)
  useEffect(() => { ref.current.showModal() }, [])
  return <dialog ref={ref} onCancel={close} aria-label={title}>
    <div className="bar"><h2>{title}</h2><button className="quiet" aria-label="Close" onClick={close}><X /></button></div>
    {children}
  </dialog>
}

const labels = { PENDING: 'Queued', IN_FLIGHT: 'Sending', DELIVERED: 'Delivered', DEAD: 'Dead letter', RETRY: 'Retrying' }
const format = value => new Date(value).toLocaleString(undefined, { month: 'short', day: 'numeric', timeStyle: undefined, hour: '2-digit', minute: '2-digit', second: '2-digit' })

function Badge({ status }) {
  return <span className={'badge ' + status}>{labels[status]}</span>
}

function CopyValue({ value }) {
  const [label, setLabel] = useState('Copy')
  return <div className="copy"><code>{value}</code><button className="quiet" onClick={async () => {
    try { await navigator.clipboard.writeText(value); setLabel('Copied') } catch { setLabel('Select text') }
  }}><Copy />{label}</button></div>
}

export default function Console({ token }) {
  const [page, setPage] = useState('Events')
  const [filter, setFilter] = useState('')
  const [offset, setOffset] = useState(0)
  const [modal, setModal] = useState(null)
  const [data, setData] = useState({ events: [], endpoints: [], targets: [], counts: {}, attempts: [] })
  const [error, setError] = useState('')
  const [actionError, setActionError] = useState('')
  const [busy, setBusy] = useState(false)
  const [live, setLive] = useState(false)
  const [revision, refresh] = React.useReducer(n => n + 1, 0)
  const { endpoints, targets, counts, events, attempts } = data
  const enabled = endpoints.filter(e => e.enabled)
  const api = (...args) => request(token, ...args)
  const selected = modal?.event
  function open(value) { setActionError(''); setModal(value) }
  useEffect(() => {
    let stopped = false, reconnect, socket, timer
    function connect() {
      const protocol = location.protocol === 'https:' ? 'wss:' : 'ws:'
      socket = new WebSocket(protocol + '//' + location.host + '/api/live', ['relay', 'key.' + token])
      socket.onmessage = event => {
        if (JSON.parse(event.data).ready) setLive(true)
        if (!timer) timer = setTimeout(() => { timer = null; refresh() }, 600)
      }
      socket.onclose = () => {
        setLive(false)
        if (!stopped) reconnect = setTimeout(connect, 5000)
      }
    }
    connect()
    return () => { stopped = true; clearTimeout(timer); clearTimeout(reconnect); socket.close() }
  }, [token])

  useEffect(() => {
    let stopped = false, timeout
    async function load() {
      try {
        const [events, endpoints, targets, counts, attempts, current] = await Promise.all([
          api('/events?offset=' + offset + (filter ? '&status=' + filter : '')),
          api('/endpoints'), api('/endpoints/targets'), api('/summary'),
          selected ? api('/attempts?eventId=' + selected.id) : [],
          selected ? api('/events/' + selected.id) : null,
        ])
        if (!stopped) {
          setData({ events, endpoints, targets, counts, attempts, current })
          setError('')
        }
      } catch (err) { if (!stopped) setError(err.message) }
      if (!stopped) timeout = setTimeout(load, selected ? 3000 : 15000)
    }
    load()
    return () => { stopped = true; clearTimeout(timeout) }
  }, [revision, filter, offset, selected, token])

  async function act(fn) {
    setBusy(true)
    setActionError('')
    try {
      await fn()
      refresh()
    } catch (err) { setActionError(err.message) }
    finally { setBusy(false) }
  }

  function create(e) {
    e.preventDefault()
    const values = Object.fromEntries(new FormData(e.target))
    act(async () => {
      if (modal.title === 'Add endpoint') {
        const result = await api('/endpoints', 'POST', values)
        open({ title: 'Endpoint created', secret: result.signingSecret })
      } else {
        try { values.data = JSON.parse(values.data) } catch { throw Error('Enter valid JSON.') }
        if (!values.data || Array.isArray(values.data) || typeof values.data !== 'object') throw Error('Enter a JSON object.')
        const event = await api('/events', 'POST', values, modal.key)
        setFilter(''); setOffset(0); setPage('Events')
        open({ title: 'Event details', event })
      }
    })
  }

  const current = data.current?.id === selected?.id ? data.current : selected
  const add = () => open({ title: 'Add endpoint' })
  const send = () => open({ title: 'Send event', key: crypto.randomUUID() })
  const total = Object.values(counts).reduce((a, b) => a + b, 0)
  return <main className="console">
    <div className="bar">
      <div><div className={'status ' + (live ? '' : 'offline')}>{live ? 'Live updates' : 'Polling'}</div>
        <h1>Delivery overview</h1></div>
      <button onClick={enabled.length ? send : add}>{enabled.length ? <><Send /> Send event</> : <><Plus /> Add endpoint</>}</button>
    </div>
    <div className="bar caption"><h2>Delivery attempts</h2>Last 30 days</div>
    <div className="metrics">{[
      [Activity, 'Total', total, ''], [CheckCircle2, 'Delivered', counts.DELIVERED, 'DELIVERED'],
      [Timer, 'Retry scheduled', counts.RETRY, 'RETRY'], [CircleX, 'Dead letters', counts.DEAD, 'DEAD'],
    ].map(([Icon, label, count, style]) => <div key={label} className={style}>
      <span><Icon />{label}</span><strong>{(count || 0).toLocaleString()}</strong>
    </div>)}</div>
    <div className="bar tabs">
      <nav>{['Events', 'Endpoints'].map(tab => <button className="quiet" aria-pressed={page === tab} key={tab}
        onClick={() => { setPage(tab); setActionError('') }}>{tab}</button>)}</nav>
      <nav>{page === 'Events' ? <select aria-label="Filter status" value={filter}
        onChange={e => { setFilter(e.target.value); setOffset(0) }}><option value="">All statuses</option>
        {Object.entries(labels).map(([key, name]) => <option key={key} value={key}>{name}</option>)}</select>
        : <button className="quiet" onClick={add}><Plus /> Add endpoint</button>}
        <button className="quiet" aria-label="Refresh" onClick={refresh}><RefreshCw /></button></nav>
    </div>
    {(error || (!modal && actionError)) && <p role="alert">{error || actionError}</p>}
    <section className="panel">
      {page === 'Events' ? events.map(event => <button key={event.id} className="event" onClick={() => open({ title: 'Event details', event })}>
        <span><code>{event.type}</code><small>{event.id.slice(0, 8)}</small></span>
        <span>{endpoints.find(x => x.id === event.endpointId)?.name || event.endpointId.slice(0, 8)}</span>
        <Badge status={event.status} /><time>{format(event.createdAt)}</time><ArrowRight />
      </button>) : endpoints.map(endpoint => <div key={endpoint.id} className="bar endpoint">
        <div><h2>{endpoint.name}</h2><code>{endpoint.url}</code><CopyValue value={endpoint.id} /></div>
        <button className="quiet" disabled={busy} onClick={() => act(() => api('/endpoints/' + endpoint.id, 'PATCH', { enabled: !endpoint.enabled }))}>
          {endpoint.enabled ? <><Pause /> Pause</> : <><Play /> Resume</>}</button>
      </div>)}
      {!(page === 'Events' ? events : endpoints).length && <div className="empty"><Radio />
        <h2>{page === 'Events' ? 'No matching events' : 'No endpoints yet'}</h2>
        <p>{endpoints.length ? 'Send an event or change your filter to see activity.' : 'Add a destination to start delivering webhooks.'}</p></div>}
    </section>
    {page === 'Events' && (offset > 0 || events.length === 50) && <div className="bar pager">
      <button className="quiet" disabled={!offset} onClick={() => setOffset(offset - 50)}>Newer</button>
      <button className="quiet" disabled={events.length < 50} onClick={() => setOffset(offset + 50)}>Older</button>
    </div>}
    {modal && <Modal title={modal.title} close={() => open(null)}>
      {selected ? <>
        <h3>{selected.type}</h3><CopyValue value={selected.id} />
        <div className="bar"><Badge status={current.status} /><time>{format(selected.createdAt)}</time></div>
        <h3>Attempt history</h3>
        {data.current?.id === selected.id && attempts.length ? attempts.map(a => <div className="attempt" key={a.id}>
          <div className="bar"><Badge status={a.status} /><code>{a.httpCode > 0 ? 'HTTP ' + a.httpCode : a.httpCode === 0 ? 'Network error' : 'Disabled target'}</code></div>
          <time>#{a.number} · {format(a.occurredAt)} · {a.durationMs} ms</time>
        </div>) : <p>Waiting for delivery records…</p>}
        {current.status === 'DEAD' && <button disabled={busy} onClick={() => act(async () => {
          await api('/events/' + selected.id + '/replay', 'POST', {})
          open(null)
        })}><RefreshCw /> Replay event</button>}
      </> : modal.secret ? <>
        <p>Save this signing secret now. You’ll need it to verify incoming webhooks. It won’t be shown again.</p>
        <CopyValue value={modal.secret} />
        <button onClick={() => open(null)}>Done</button>
      </> : <form onSubmit={create}>
        {modal.key ? <>
          <label>Endpoint<select name="endpointId" required>{enabled.map(e => <option key={e.id} value={e.id}>{e.name}</option>)}</select></label>
          <label>Event type<input name="type" required maxLength="100" defaultValue="payment.created" /></label>
          <label>JSON payload<textarea name="data" required defaultValue={'{\n  "amount": 1250,\n  "currency": "INR"\n}'} /></label>
        </> : <>
          <label>Name<input name="name" required maxLength="80" placeholder="Billing service" /></label>
          <label>Approved destination<select name="url" required>{targets.map(t => <option key={t}>{t}</option>)}</select></label>
        </>}
        <button disabled={busy}>{busy ? 'Submitting…' : modal.title}</button>
      </form>}
      {actionError && <p role="alert">{actionError}</p>}
    </Modal>}
  </main>
}
