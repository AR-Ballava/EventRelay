import { createServer } from 'node:http'

const seen = new Set()
createServer(async (req, res) => {
  for await (const chunk of req) { /* drain input */ }
  const id = req.headers['webhook-id']
  let code = 204
  if (!id || !req.headers['webhook-signature'] || !req.headers['webhook-timestamp']) code = 400
  else if (req.url === '/reject') code = 422
  else if (req.url === '/retry' && !seen.has(id)) {
    if (seen.size >= 10000) seen.delete(seen.values().next().value)
    seen.add(id)
    code = 503
  }
  res.writeHead(code).end()
}).listen(8080)
