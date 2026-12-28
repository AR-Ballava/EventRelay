import React, { useState } from 'react'
import { createRoot } from 'react-dom/client'
import { ArrowUpRight, Github, LogOut, Webhook, Activity, CheckCircle2, Timer, ArrowRight } from 'lucide-react'
import Console, { request } from './Console'
import '@fontsource-variable/dm-sans'
import './style.css'
import './console.css'

const repository = 'https://github.com/AR-Ballava/EventRelay'

const deliveries = [
  ['payment.created', '124 ms', '200 OK'],
  ['order.shipped', '98 ms', '200 OK'],
  ['invoice.paid', 'Retry in 5s', '503'],
  ['user.created', '112 ms', '200 OK'],
]

function Preview() {
  return (
    <figure>
      <figcaption><Activity /> Delivery log <small>Sample data</small></figcaption>
      {deliveries.map(([event, timing, response]) => {
        const retry = response === '503'
        return (
          <div className={retry ? 'row retry' : 'row'} key={event}>
            {retry ? <Timer /> : <CheckCircle2 />}
            <code>{event}</code><span>{timing}</span><b>{response}</b>
          </div>
        )
      })}
    </figure>
  )
}

function App() {
  const [token, setToken] = useState('')
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  async function connect(e) {
    e.preventDefault()
    const key = new FormData(e.target).get('key').trim()
    setBusy(true)
    setError('')
    try {
      await request(key, '/endpoints')
      setToken(key)
    } catch (err) {
      setError(err.message)
    } finally {
      setBusy(false)
    }
  }
  return (
    <>
      <header>
        <strong><Webhook /> EventRelay</strong>
        {token ? <button className="quiet" onClick={() => setToken('')}><LogOut /> Disconnect</button>
          : <a href={repository}><Github size={18} /> GitHub <ArrowUpRight size={16} /></a>}
      </header>
      {token ? <Console token={token} /> : <main>
        <section>
          <div className="status">Operator console</div>
          <h1>Webhook delivery<br /><em>you can trace.</em></h1>
          <p>Follow each event from your app to its destination. See delivery attempts, track retries and investigate failures in one place.</p>
          <form onSubmit={connect} className="connect">
            <label htmlFor="key">Workspace API key</label>
            <div><input name="key" id="key" type="password" autoComplete="off" required placeholder="Enter RELAY_API_KEY" />
              <button disabled={busy}>{busy ? 'Connecting…' : 'Connect'} <ArrowRight /></button></div>
            {error && <span role="alert">{error}</span>}
          </form>
        </section>
        <Preview />
      </main>}
      <footer>Built by Ballava Tandi <span>Java 21 &nbsp; / &nbsp; Spring Boot &nbsp; / &nbsp; React</span></footer>
    </>
  )
}

createRoot(document.getElementById('root')).render(<App />)
