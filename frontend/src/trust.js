// Step 45: the trusted-device token of this browser, one per email address.
// It is a random value the server gave after a good sign-in. It is not a password, but keep it private.
const KEY = 'suma.trust.v1'

function readAll() {
  try {
    const v = JSON.parse(localStorage.getItem(KEY) || '{}')
    return v && typeof v === 'object' ? v : {}
  } catch {
    return {}
  }
}

export function getDeviceToken(email) {
  const t = readAll()[(email || '').trim().toLowerCase()]
  return typeof t === 'string' && /^[A-Za-z0-9_-]{30,64}$/.test(t) ? t : null
}

export function saveDeviceToken(email, token) {
  if (!token) return
  try {
    const all = readAll()
    all[(email || '').trim().toLowerCase()] = token
    localStorage.setItem(KEY, JSON.stringify(all))
  } catch {
    /* private window: the device is simply new next time */
  }
}

// Step 46: the internet (public) IP address of this network, asked from api.ipify.org when the login page opens.
// Inside an office every computer shares one internet IP; at home it is the home connection's IP.
// It is only shown to the Super Admin ("reported by the browser"); the server never trusts it for access.
let ipPromise = null

export function internetIp() {
  if (!ipPromise) {
    ipPromise = (async () => {
      try {
        const ctl = new AbortController()
        const t = setTimeout(() => ctl.abort(), 2500)
        const r = await fetch('https://api.ipify.org?format=json', { signal: ctl.signal, cache: 'no-store', credentials: 'omit', referrerPolicy: 'no-referrer' })
        clearTimeout(t)
        const j = await r.json()
        return typeof j.ip === 'string' && /^[0-9a-fA-F:.]{3,45}$/.test(j.ip) ? j.ip : null
      } catch {
        return null
      }
    })()
  }
  return ipPromise
}

/** Waits at most `ms` for the internet IP, so signing in is never slowed down much. */
export function internetIpWithin(ms = 1200) {
  return Promise.race([internetIp(), new Promise((res) => setTimeout(() => res(null), ms))])
}
