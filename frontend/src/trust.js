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
