import React from 'react'
import { createRoot } from 'react-dom/client'
import { ArrowUpRight, Github, Unplug, Webhook, Activity, CheckCircle2, Timer } from 'lucide-react'
import '@fontsource-variable/dm-sans'
import './style.css'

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
  return (
    <>
      <header>
        <strong><Webhook /> EventRelay</strong>
        <a href={repository}><Github size={18} /> GitHub <ArrowUpRight size={16} /></a>
      </header>
      <main>
        <section>
          <div className="status">Coming soon</div>
          <h1>Webhook delivery<br /><em>you can trace.</em></h1>
          <p>Follow each event from your app to its destination. See delivery attempts, track retries and investigate failures in one place.</p>
          <aside><Unplug size={17} /> Backend connection pending</aside>
        </section>
        <Preview />
      </main>
      <footer>Built by Ballava Tandi <span>Java 21 &nbsp; / &nbsp; Spring Boot &nbsp; / &nbsp; React</span></footer>
    </>
  )
}

createRoot(document.getElementById('root')).render(<App />)
