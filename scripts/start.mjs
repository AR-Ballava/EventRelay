import './init.mjs'
import { spawnSync } from 'node:child_process'

const steps = [
  ['mvn', '-B', '-ntp', '-f', 'backend/pom.xml', 'package'],
  ['npm', '--prefix', 'frontend', 'ci'],
  ['npm', '--prefix', 'frontend', 'run', 'build'],
  ['docker', 'compose', 'up', '-d', '--build', '--wait', '--wait-timeout', '300'],
]
for (const [program, ...args] of steps) {
  const run = spawnSync(program, args, { stdio: 'inherit', shell: process.platform === 'win32' })
  if (run.error) throw run.error
  if (run.status !== 0) process.exit(run.status ?? 1)
}
console.log('Open http://localhost:8280 and connect with RELAY_API_KEY from .env')
