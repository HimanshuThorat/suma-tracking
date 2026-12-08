import { useCallback, useEffect, useRef, useState } from 'react'
import { api } from '../api.js'
import { Toast } from '../components.jsx'
import { useCan, useMe } from '../permissions.js'

// Step 45: Login & Device Security. A live console of every sign-in attempt (IP, device, browser, trust),
// every device of every person, security alerts, and the Super Admin's switches and actions.

const ZONE = 'Asia/Kolkata'

const EVENT = {
  LOGIN_SUCCESS: ['ACCESS GRANTED', 'ok'],
  LOGIN_FAILED: ['ACCESS DENIED', 'bad'],
  LOGIN_LOCKED: ['ACCOUNT LOCKED', 'bad'],
  LOGIN_INACTIVE: ['INACTIVE ACCOUNT', 'bad'],
  LOGIN_NO_PASSWORD: ['NO PASSWORD SET', 'bad'],
  OTP_SENT: ['CODE SENT', 'warn'],
  OTP_VERIFIED: ['DEVICE VERIFIED', 'ok'],
  OTP_FAILED: ['WRONG CODE', 'bad'],
  LOGOUT: ['SIGNED OUT', 'dim'],
  SESSIONS_ENDED: ['SESSIONS ENDED', 'warn'],
  PASSWORD_CHANGED: ['PASSWORD CHANGED', 'dim'],
  PASSWORD_RESET: ['PASSWORD RESET', 'warn'],
  ACCESS_REVOKED: ['ACCESS REVOKED', 'warn'],
}

const TRUST = { TRUSTED: ['Trusted', 'ok'], NEW: ['New', 'warn'], REVOKED: ['Revoked', 'bad'], UNKNOWN: ['Unknown', 'dim'] }

const ALERT = {
  NEW_DEVICE: 'New device', REVOKED_DEVICE: 'Revoked device used', FAILED_BURST: 'Many failed sign-ins',
  OTP_FAILED: 'Wrong codes', OTP_SKIPPED: 'Code skipped', NEW_NETWORK: 'New network',
}

function when(iso, withDate = true) {
  if (!iso) return '\u2014'
  const o = withDate ? { day: '2-digit', month: 'short', hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false }
    : { hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false }
  return new Intl.DateTimeFormat('en-IN', { timeZone: ZONE, ...o }).format(new Date(iso))
}

function DeviceIcon({ type }) {
  const d = type === 'MOBILE' ? 'M8 2h8a1 1 0 0 1 1 1v18a1 1 0 0 1-1 1H8a1 1 0 0 1-1-1V3a1 1 0 0 1 1-1zM11 18h2'
    : type === 'TABLET' ? 'M5 3h14a1 1 0 0 1 1 1v16a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1zM11 18h2'
      : 'M3 4h18v12H3zM8 20h8M12 16v4'
  return <svg className="sec-dev-ico" width="16" height="16" viewBox="0 0 24 24" fill="none" aria-hidden="true"><path d={d} stroke="currentColor" strokeWidth="1.8" strokeLinejoin="round" /></svg>
}

export default function LoginSecurityPage() {
  const can = useCan()
  const [tab, setTab] = useState('feed')
  const [sum, setSum] = useState(null)
  const [error, setError] = useState('')
  const [toast, setToast] = useState('')

  const loadSummary = useCallback(() => {
    api.secSummary().then(setSum).catch((e) => setError(e.message))
  }, [])
  useEffect(() => {
    loadSummary()
    const id = setInterval(loadSummary, 15000)
    return () => clearInterval(id)
  }, [loadSummary])

  if (!can('SECURITY_MONITOR')) return null
  const canManage = Boolean(sum && sum.canManage)
  const tabs = [['feed', 'Live feed'], ['devices', 'Devices'], ['alerts', `Alerts${sum && sum.openAlerts ? ` (${sum.openAlerts})` : ''}`]]
  if (canManage) tabs.push(['controls', 'Controls'])

  return (
    <div className="page sec">
      <header className="sec-head">
        <Radar alerts={sum ? sum.openAlerts : 0} />
        <div className="sec-title">
          <p className="sec-prompt"><span className="sec-caret">root@suma-tracking</span>:~$ watch --logins --devices<span className="sec-cursor" aria-hidden="true" /></p>
          <h1>Login &amp; Device Security</h1>
          <p className="sec-sub">Every sign-in attempt with its IP address, device and browser. New and revoked devices are flagged as they happen.</p>
          {sum && (
            <ul className="sec-lights" aria-label="Status">
              <li className={sum.otpOn ? 'on' : 'off'}>New-device codes {sum.otpOn ? 'ON' : 'OFF'}</li>
              <li className={sum.geoOn ? 'on' : 'off'}>Location lookup {sum.geoOn ? 'ON' : 'OFF'}</li>
              <li className={sum.mailReady ? (sum.mailMode === 'TEST' ? 'warn' : 'on') : 'off'}>
                Email {sum.mailReady ? (sum.mailMode === 'TEST' ? 'TEST MODE' : 'READY') : 'NOT READY'}
              </li>
              <li className="on">{sum.activeSessions} active sessions</li>
            </ul>
          )}
        </div>
      </header>

      {error && <div className="alert error" role="alert">{error}</div>}

      {sum && (
        <div className="sec-tiles">
          <Tile label="Sign-ins today" value={sum.loginsToday} />
          <Tile label="Successful" value={sum.successToday} tone="ok" />
          <Tile label="Failed" value={sum.failedToday} tone={sum.failedToday ? 'bad' : ''} />
          <Tile label="Trusted devices" value={sum.trustedDevices} tone="ok" />
          <Tile label="New-device attempts today" value={sum.newDeviceAttemptsToday} tone={sum.newDeviceAttemptsToday ? 'warn' : ''} />
          <Tile label="Open alerts" value={sum.openAlerts} tone={sum.openAlerts ? 'bad' : ''} onClick={() => setTab('alerts')} />
        </div>
      )}

      <div className="segmented sec-tabs" role="tablist">
        {tabs.map(([k, label]) => (
          <button key={k} type="button" role="tab" aria-selected={tab === k} className={tab === k ? 'on' : ''} onClick={() => setTab(k)}>{label}</button>
        ))}
      </div>

      {tab === 'feed' && <Feed onNew={loadSummary} />}
      {tab === 'devices' && <Devices canManage={canManage} onToast={setToast} onChanged={loadSummary} />}
      {tab === 'alerts' && <Alerts canManage={canManage} onToast={setToast} onChanged={loadSummary} />}
      {tab === 'controls' && canManage && sum && <Controls sum={sum} onSaved={(s) => { setSum(s); setToast('Saved') }} />}
      <Toast text={toast} onDone={() => setToast('')} />
    </div>
  )
}

function Tile({ label, value, tone = '', onClick }) {
  const Tag = onClick ? 'button' : 'div'
  return (
    <Tag type={onClick ? 'button' : undefined} className={`sec-tile ${tone}`} onClick={onClick}>
      <strong>{value}</strong><span>{label}</span>
    </Tag>
  )
}

/** The rotating radar: one sweep, and a blip for each open alert. */
function Radar({ alerts }) {
  const blips = Array.from({ length: Math.min(alerts, 6) }, (_, i) => [50 + 30 * Math.cos(i * 2.1), 50 + 30 * Math.sin(i * 2.1)])
  return (
    <svg className="sec-radar" viewBox="0 0 100 100" role="img" aria-label={`${alerts} open alerts`}>
      <circle cx="50" cy="50" r="46" className="r-ring" />
      <circle cx="50" cy="50" r="31" className="r-ring" />
      <circle cx="50" cy="50" r="16" className="r-ring" />
      <path d="M50 4V96M4 50H96" className="r-ring" />
      <g className="r-sweep"><path d="M50 50L50 4A46 46 0 0 1 89 26Z" /></g>
      {blips.map(([x, y], i) => <circle key={i} cx={x} cy={y} r="3" className="r-blip" style={{ animationDelay: `${i * 0.4}s` }} />)}
    </svg>
  )
}

// ====================================================================== live feed

function Feed({ onNew }) {
  const [rows, setRows] = useState(null)
  const [filter, setFilter] = useState('ALL')
  const [q, setQ] = useState('')
  const [fresh, setFresh] = useState(new Set())
  const [live, setLive] = useState(true)
  const [error, setError] = useState('')
  const lastId = useRef(null)

  const load = useCallback(() => {
    api.secActivity(null, filter === 'ALL' ? null : filter, q.trim() || null, 150)
      .then((r) => { setRows(r || []); lastId.current = r && r.length ? r[0].id : lastId.current; setError('') })
      .catch((e) => setError(e.message))
  }, [filter, q])

  useEffect(() => {
    const t = setTimeout(load, q ? 300 : 0)
    return () => clearTimeout(t)
  }, [load, q])

  // every 8 seconds: only the newer events, added on top with a flash
  useEffect(() => {
    if (!live) return undefined
    const id = setInterval(() => {
      if (lastId.current == null) return
      api.secActivity(lastId.current, filter === 'ALL' ? null : filter, q.trim() || null, 50).then((r) => {
        if (!r || !r.length) return
        lastId.current = r[0].id
        setRows((old) => [...r, ...(old || [])].slice(0, 300))
        setFresh(new Set(r.map((x) => x.id)))
        onNew()
      }).catch(() => {})
    }, 8000)
    return () => clearInterval(id)
  }, [live, filter, q, onNew])

  return (
    <section className="sec-panel">
      <div className="sec-term" aria-live="polite" aria-label="Newest sign-in events">
        <div className="sec-term-bar"><span /><span /><span /><em>live.log</em>
          <button type="button" className={`sec-live ${live ? 'on' : ''}`} onClick={() => setLive((v) => !v)}>{live ? '\u25cf LIVE' : '\u25cb PAUSED'}</button>
        </div>
        <div className="sec-term-body">
          {!rows && <p className="dim">&gt; connecting...</p>}
          {rows && !rows.length && <p className="dim">&gt; no events yet</p>}
          {rows && rows.slice(0, 12).map((r) => {
            const [label, tone] = EVENT[r.event] || [r.event, 'dim']
            return (
              <p key={r.id} className={`sec-line ${tone}${fresh.has(r.id) ? ' fresh' : ''}`}>
                <span className="dim">[{when(r.at, false)}]</span> <b>{label}</b> {r.employee || r.email}
                <span className="dim"> from </span>{r.ip || 'unknown'}{r.location ? ` (${r.location})` : ''}
                <span className="dim">{' \u00b7 '}</span>{r.browser || '?'}{r.browserVersion ? ` ${r.browserVersion}` : ''} / {r.os || '?'}
                {r.trust && r.trust !== 'TRUSTED' && <span className={`sec-tag ${(TRUST[r.trust] || ['', 'dim'])[1]}`}> {r.trust}</span>}
              </p>
            )
          })}
        </div>
      </div>

      <div className="sec-filters">
        <div className="segmented" role="tablist" aria-label="Filter">
          {[['ALL', 'All'], ['SUCCESS', 'Successful'], ['FAILED', 'Failed'], ['NEW_DEVICE', 'New devices']].map(([k, l]) => (
            <button key={k} type="button" role="tab" aria-selected={filter === k} className={filter === k ? 'on' : ''} onClick={() => setFilter(k)}>{l}</button>
          ))}
        </div>
        <input className="search" placeholder="Search name, email or IP" value={q} maxLength={60} onChange={(e) => setQ(e.target.value)} aria-label="Search" />
      </div>
      {error && <div className="alert error" role="alert">{error}</div>}
      <div className="table-wrap">
        <table className="table compact sec-table">
          <thead><tr><th scope="col">Time</th><th scope="col">Employee</th><th scope="col">IP address</th><th scope="col">Location</th><th scope="col">Device</th><th scope="col">System</th><th scope="col">Browser</th><th scope="col">Status</th><th scope="col">Device trust</th></tr></thead>
          <tbody>
            {(rows || []).map((r) => {
              const [label, tone] = EVENT[r.event] || [r.event, 'dim']
              const [tl, tt] = TRUST[r.trust] || ['\u2014', 'dim']
              return (
                <tr key={r.id} className={`${fresh.has(r.id) ? 'sec-fresh' : ''}${tone === 'bad' ? ' row-alert' : ''}`}>
                  <td className="mono small nowrap">{when(r.at)}</td>
                  <td><strong>{r.employee || 'Unknown email'}</strong><span className="muted small block">{r.employeeCode ? `${r.employeeCode} \u00b7 ` : ''}{r.email}</span></td>
                  <td className="mono small">{r.ip || '\u2014'}</td>
                  <td className="small">{r.location || <span className="muted">{'\u2014'}</span>}</td>
                  <td className="small nowrap"><DeviceIcon type={r.deviceType} /> {r.deviceType ? r.deviceType.charAt(0) + r.deviceType.slice(1).toLowerCase() : '\u2014'}</td>
                  <td className="small">{r.os || '\u2014'}</td>
                  <td className="small">{r.browser || '\u2014'}{r.browserVersion ? ` ${r.browserVersion}` : ''}</td>
                  <td><span className={`sec-pill ${tone}`}>{label}</span></td>
                  <td><span className={`sec-pill ${tt}`}>{tl}</span></td>
                </tr>
              )
            })}
            {rows && !rows.length && <tr><td colSpan={9} className="muted">No sign-in events match.</td></tr>}
          </tbody>
        </table>
      </div>
    </section>
  )
}

// ====================================================================== devices

function Devices({ canManage, onToast, onChanged }) {
  const me = useMe()
  const [rows, setRows] = useState(null)
  const [status, setStatus] = useState('')
  const [q, setQ] = useState('')
  const [revoking, setRevoking] = useState(null)
  const [reason, setReason] = useState('')
  const [error, setError] = useState('')

  const load = useCallback(() => {
    api.secDevices(status || null, q.trim() || null).then((r) => { setRows(r || []); setError('') }).catch((e) => setError(e.message))
  }, [status, q])
  useEffect(() => {
    const t = setTimeout(load, q ? 300 : 0)
    return () => clearTimeout(t)
  }, [load, q])

  async function run(fn, done) {
    setError('')
    try {
      const r = await fn()
      onToast(done(r))
      setRevoking(null)
      setReason('')
      load()
      onChanged()
    } catch (e) {
      setError(e.message)
    }
  }

  return (
    <section className="sec-panel">
      <div className="sec-filters">
        <div className="segmented" role="tablist" aria-label="Device status">
          {[['', 'All'], ['TRUSTED', 'Trusted'], ['NEW', 'New'], ['REVOKED', 'Revoked']].map(([k, l]) => (
            <button key={k || 'all'} type="button" role="tab" aria-selected={status === k} className={status === k ? 'on' : ''} onClick={() => setStatus(k)}>{l}</button>
          ))}
        </div>
        <input className="search" placeholder="Search name, email or IP" value={q} maxLength={60} onChange={(e) => setQ(e.target.value)} aria-label="Search devices" />
      </div>
      {error && <div className="alert error" role="alert">{error}</div>}
      {!rows && <p className="muted">Loading devices...</p>}
      <div className="sec-devices">
        {(rows || []).map((d) => {
          const [tl, tt] = TRUST[d.status] || [d.status, 'dim']
          return (
            <article key={d.id} className={`sec-dev ${tt}`}>
              <header>
                <span className="sec-dev-type"><DeviceIcon type={d.deviceType} /></span>
                <div>
                  <strong>{d.employee}</strong>
                  <span className="muted small block">{d.email}</span>
                </div>
                <span className={`sec-pill ${tt}`}>{tl}</span>
              </header>
              <dl>
                <div><dt>Device</dt><dd>{d.label || '\u2014'}</dd></div>
                <div><dt>Last IP</dt><dd className="mono">{d.lastIp || '\u2014'}</dd></div>
                <div><dt>First IP</dt><dd className="mono">{d.firstIp || '\u2014'}</dd></div>
                <div><dt>Location</dt><dd>{d.lastLocation || '\u2014'}</dd></div>
                <div><dt>First seen</dt><dd>{when(d.firstSeenAt)}</dd></div>
                <div><dt>Last seen</dt><dd>{when(d.lastSeenAt)}</dd></div>
                <div><dt>Sign-ins</dt><dd>{d.logins}</dd></div>
                <div><dt>Open sessions</dt><dd>{d.activeSessions}</dd></div>
              </dl>
              <p className="muted small">
                {d.status === 'TRUSTED' && (d.trustedBy === 'FIRST' ? 'Trusted as the first device of this person.' : d.trustedBy === 'OTP' ? 'Trusted after the email code.' : 'Trusted by the Super Admin.')}
                {d.status === 'NEW' && 'Not verified. Signed in while new-device codes were off.'}
                {d.status === 'REVOKED' && `Revoked by ${d.revokedBy || 'the Super Admin'} on ${when(d.revokedAt)}: ${d.revokeReason || ''}`}
              </p>
              {canManage && (
                <div className="sec-actions">
                  {d.status !== 'REVOKED' && <button type="button" className="btn small danger" onClick={() => { setRevoking(d.id); setReason('') }}>Revoke</button>}
                  {d.status !== 'TRUSTED' && <button type="button" className="btn small" onClick={() => run(() => api.secTrust(d.id), () => 'Device trusted')}>Trust</button>}
                  {me && me.id !== d.userId && (
                    <button type="button" className="btn small ghost" onClick={() => run(() => api.secEndSessions(d.userId), (r) => r.message)}>Sign out everywhere</button>
                  )}
                </div>
              )}
              {revoking === d.id && (
                <form className="sec-revoke" onSubmit={(e) => { e.preventDefault(); run(() => api.secRevoke(d.id, reason.trim()), () => 'Device revoked and its sessions ended') }}>
                  <label className="field"><span>Why revoke? (saved in the audit log)</span>
                    <input value={reason} maxLength={200} autoFocus onChange={(e) => setReason(e.target.value)} placeholder="Not the employee's laptop" />
                  </label>
                  <div className="modal-actions">
                    <button type="button" className="btn ghost small" onClick={() => setRevoking(null)}>Cancel</button>
                    <button type="submit" className="btn danger small" disabled={reason.trim().length < 3}>Revoke and sign out</button>
                  </div>
                </form>
              )}
            </article>
          )
        })}
        {rows && !rows.length && <p className="muted">No devices yet. They appear after the first sign-in with this version.</p>}
      </div>
    </section>
  )
}

// ====================================================================== alerts

function Alerts({ canManage, onToast, onChanged }) {
  const [open, setOpen] = useState(true)
  const [rows, setRows] = useState(null)
  const [notes, setNotes] = useState({})
  const [error, setError] = useState('')

  const load = useCallback(() => {
    api.secAlerts(open).then((r) => { setRows(r || []); setError('') }).catch((e) => setError(e.message))
  }, [open])
  useEffect(() => { load() }, [load])

  async function close(id) {
    try {
      await api.secReview(id, (notes[id] || '').trim() || null)
      onToast('Alert closed')
      load()
      onChanged()
    } catch (e) {
      setError(e.message)
    }
  }

  return (
    <section className="sec-panel">
      <div className="sec-filters">
        <div className="segmented" role="tablist" aria-label="Alert filter">
          <button type="button" role="tab" aria-selected={open} className={open ? 'on' : ''} onClick={() => setOpen(true)}>Open</button>
          <button type="button" role="tab" aria-selected={!open} className={!open ? 'on' : ''} onClick={() => setOpen(false)}>All</button>
        </div>
      </div>
      {error && <div className="alert error" role="alert">{error}</div>}
      {!rows && <p className="muted">Loading alerts...</p>}
      <ul className="sec-alerts">
        {(rows || []).map((a) => (
          <li key={a.id} className={a.reviewedAt ? 'done' : ''}>
            <div className="sec-alert-top">
              <span className={`sec-pill ${a.kind === 'NEW_NETWORK' || a.kind === 'OTP_SKIPPED' ? 'warn' : 'bad'}`}>{ALERT[a.kind] || a.kind}</span>
              <span className="mono small muted">{when(a.at)}{a.ip ? ` \u00b7 ${a.ip}` : ''}</span>
            </div>
            <p>{a.detail}</p>
            {a.reviewedAt ? (
              <p className="muted small">Closed by {a.reviewedBy} on {when(a.reviewedAt)}{a.reviewNote ? `: ${a.reviewNote}` : ''}</p>
            ) : canManage && (
              <div className="sec-alert-act">
                <input placeholder="Note (optional), for example: checked with the employee" maxLength={300} value={notes[a.id] || ''}
                  onChange={(e) => setNotes({ ...notes, [a.id]: e.target.value })} aria-label="Note" />
                <button type="button" className="btn small" onClick={() => close(a.id)}>Close alert</button>
              </div>
            )}
          </li>
        ))}
        {rows && !rows.length && <li className="sec-empty">No {open ? 'open ' : ''}alerts. All clear.</li>}
      </ul>
    </section>
  )
}

// ====================================================================== controls (Super Admin)

function Controls({ sum, onSaved }) {
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)

  async function flip(body) {
    setBusy(true)
    setError('')
    try {
      onSaved(await api.secSwitches(body))
    } catch (e) {
      setError(e.message)
    } finally {
      setBusy(false)
    }
  }

  return (
    <section className="sec-panel sec-controls">
      <article>
        <div>
          <h3>Email code for new devices</h3>
          <p>When ON, a sign-in from a device that is not trusted must type a 6-digit code sent to the person&apos;s email.
            When OFF, new devices can sign in, but they are flagged and you get an alert.</p>
          {sum.mailMode === 'TEST' && <p className="warn small">Email is in TEST mode: codes go to the test inbox (http://localhost:8025), not to employees. Switch it ON only when email is REAL.</p>}
          {!sum.mailReady && <p className="bad small">Email is not ready. If this is ON, new devices still get in without a code, and an alert is raised.</p>}
        </div>
        <button type="button" role="switch" aria-checked={sum.otpOn} className={`sec-switch ${sum.otpOn ? 'on' : ''}`} disabled={busy}
          onClick={() => flip({ newDeviceOtp: !sum.otpOn })}><span /></button>
      </article>
      <article>
        <div>
          <h3>Location lookup</h3>
          <p>When ON, public IP addresses are looked up online (ipwho.is) to show an approximate city and country.
            Office and home network addresses are never sent. The place is approximate, never an exact address.</p>
          <p className="muted small">On this computer, every sign-in comes from a private address, so the location shows as the office or home network until the tool runs on a server.</p>
        </div>
        <button type="button" role="switch" aria-checked={sum.geoOn} className={`sec-switch ${sum.geoOn ? 'on' : ''}`} disabled={busy}
          onClick={() => flip({ geoLookup: !sum.geoOn })}><span /></button>
      </article>
      {error && <div className="alert error" role="alert">{error}</div>}
    </section>
  )
}
