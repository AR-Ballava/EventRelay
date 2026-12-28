import { randomBytes } from 'node:crypto'
import { existsSync, writeFileSync } from 'node:fs'

if (existsSync('.env')) {
  console.log('Keeping existing .env')
} else {
  const keys = ['RELAY_API_KEY', 'RELAY_MASTER', 'MYSQL_PASSWORD', 'MYSQL_ROOT_PASSWORD']
  const values = keys.map(k => k + '=' + randomBytes(32).toString('hex'))
  writeFileSync('.env', values.join('\n') + '\n', { flag: 'wx', mode: 0o600 })
  console.log('Local credentials created in .env. Use RELAY_API_KEY to connect.')
}
