// Runs as Ubuntu root (the Android app UID), outside the daemons' netns.
import { spawn, execFileSync } from 'node:child_process'
import { existsSync, readFileSync, readlinkSync } from 'node:fs'
import { get } from 'node:http'
import { once } from 'node:events'
import { setTimeout as delay } from 'node:timers/promises'

const pid = execFileSync('systemctl', ['show', '-p', 'MainPID', '--value', 'dsh-netns.service']).toString().trim()
const ns = '/proc/' + pid + '/ns/net'
if (readlinkSync(ns) === readlinkSync('/proc/self/ns/net')) throw Error('Missing private network')

function pasta(args) {
  return spawn('/run/dsh-net/pasta', ['-q', '-f', '--netns-only', '--netns', ns, '-T', 'none', '-U', 'none', ...args],
    { stdio: 'inherit' })
}

// Supply guest addresses and gateways independently of Android's per-UID routing.
// Use lo as a stable template even without any main-table routes. Otherwise
// pasta replaces the IPv4 address with a link-local one on an offline boot.
// No --outbound-if: Android selects the network for each new outbound socket.
const link = pasta(['--config-net', '-i', 'lo', '-I', 'eth0', '--no-map-gw', '-m', '1460',
  '-a', '10.0.2.15', '-n', '24', '-g', '10.0.2.2', '-a', 'fd42:abc::15', '-g', 'fd42:abc::1',
  '-t', 'none', '-u', 'none'])
link.on('exit', () => process.exit(1))
while (!readFileSync('/proc/' + pid + '/net/route', 'utf8').includes('eth0\t00000000')) await delay(50)
execFileSync('systemd-notify', ['--ready'])

// Use published ports only. pasta -t auto would also expose private listeners.
function containers(socketPath) {
  if (!existsSync(socketPath)) return []
  // Do not wake a stopped Docker daemon through docker.socket.
  if (socketPath === '/run/docker.sock' && !existsSync('/run/docker.pid')) return []
  return new Promise((resolve, reject) => {
    get({ socketPath, signal: AbortSignal.timeout(2000), path: '/v1.44/containers/json', agent: false }, res => {
      let data = ''
      res.setEncoding('utf8')
      res.on('data', chunk => { data += chunk })
      res.on('error', reject)
      res.on('end', () => {
        if (res.statusCode !== 200) return reject(Error('HTTP ' + res.statusCode))
        try { resolve(JSON.parse(data)) } catch (e) { reject(e) }
      })
    }).on('error', reject)
  })
}

const workers = new Map()
for (;;) {
  const lists = await Promise.all(['/run/docker.sock', '/run/podman/podman.sock'].map(async path => {
    try { return await containers(path) }
    catch (e) { console.error(path, e.code || e.message); return [] }
  }))
  const lan = existsSync('/run/dsh-net/lan')
  const ports = new Map()
  for (const { Ports } of lists.flat()) {
    for (const { IP = '', PublicPort, Type } of Ports || []) {
      // Podman's Docker-compatible API omits IP for wildcard bindings.
      if (!Number.isInteger(PublicPort) || PublicPort < 1 || PublicPort > 65535) continue
      if (!['tcp', 'udp'].includes(Type) || !['127.0.0.1', '0.0.0.0', ''].includes(IP)) continue
      ports.set(Type + ':' + PublicPort, lan && Type === 'tcp' && IP !== '127.0.0.1')
    }
  }
  for (const [key, { worker, external }] of workers) {
    if (ports.get(key) === external) continue
    workers.delete(key)
    if (worker.kill()) await once(worker, 'exit')
  }
  for (const [key, external] of ports) {
    if (workers.has(key)) continue
    const [type, port] = key.split(':')
    const spec = '127.0.0.1/' + port
    // --splice-only only accepts loopback traffic. For explicit LAN sharing,
    // systemd passes the listening fd to a proxy inside the private netns.
    const worker = external
      ? spawn('systemd-socket-activate', ['--listen=0.0.0.0:' + port, 'nsenter', '--net=' + ns,
          '/usr/lib/systemd/systemd-socket-proxyd', '127.0.0.1:' + port], { stdio: 'inherit' })
      : pasta(['--splice-only', '--host-lo-to-ns-lo',
          '-t', type === 'tcp' ? spec : 'none', '-u', type === 'udp' ? spec : 'none'])
    workers.set(key, { worker, external })
    // A port already in use stays failed until unpublished or its scope changes.
    worker.on('error', e => console.error('Cannot start port forwarder', key, e.code))
    worker.on('exit', () => {
      if (workers.get(key)?.worker === worker) console.error('Cannot forward', key)
    })
  }
  await delay(1500)
}
