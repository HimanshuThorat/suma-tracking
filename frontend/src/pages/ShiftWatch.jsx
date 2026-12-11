import { useCallback, useEffect, useState } from 'react'
import { api } from '../api.js'
import { Drawer, Field } from '../components.jsx'
import '../styles/shiftwatch.css'

// Step 48: Shift Watch, inside Attendance (Super Admin and people with ATTENDANCE_VIEW).
// For each shift: who should be there (published roster, else the shift in the profile), who punched in,
// and who is really active right now (from the 1-minute pulse of each open Suma Tracking page).
// The timeline of each person shows 5-minute slots: green active, blue open but idle, red offline, amber break.
// Where to change later: STATE (labels and colours) below; the minutes are in ShiftWatchService.java.

const ZONE = 'Asia/Kolkata'
const STATE = {
  ACTIVE: ['Active', 'good', 'Working now'],
  IDLE: ['Not active', 'warn', 'Online but no keyboard / mouse'],
  OFFLINE: ['Offline', 'bad', 'Punched in but not at the computer'],
  ON_BREAK: ['On break', 'brk', 'On a break'],
  NOT_IN: ['Not in', 'bad', 'Shift started, not punched in'],
  LEFT_EARLY: ['Left early', 'bad', 'Punched out before the shift ended'],
  DONE: ['Done', 'muted', 'Shift finished'],
  UPCOMING: ['Upcoming', 'muted', 'Shift has not started'],
  MISSED: ['Missed', 'bad', 'No punch for the shift'],
  EXTRA: ['Extra day', 'warn', 'Working on an off / leave day'],
  DAY_OFF: ['Day off', 'muted', ''],
  LEAVE: ['Leave', 'muted', ''],
  ABSENT: ['Absent', 'bad', ''],
  NO_SHIFT: ['No shift', 'muted', ''],
}

function todayIso() {
  return new Intl.DateTimeFormat('en-CA', { timeZone: ZONE }).format(new Date())
}
function hm(v) {
  if (!v) return '\u2014'
  return new Intl.DateTimeFormat('en-IN', { timeZone: ZONE, hour: '2-digit', minute: '2-digit', hour12: false }).format(new Date(v))
}
function mins(m) {
  return m >= 60 ? `${Math.floor(m / 60)} h ${m % 60} m` : `${m} m`
}
function ago(v) {
  if (!v) return 'never'
  const m = Math.round((Date.now() - new Date(v).getTime()) / 60000)
  return m <= 1 ? 'just now' : m < 60 ? `${m} min ago` : `${Math.floor(m / 60)} h ${m % 60} min ago`
}

/** The day as coloured 5-minute slots, with the shift window marked. */
function Timeline({ row, big }) {
  const from = new Date(row.windowFrom).getTime()
  const to = new Date(row.windowTo).getTime()
  const span = to - from
  const tl = row.timeline || ''
  const parts = []
  let i = 0
  while (i < tl.length) {
    let j = i
    while (j < tl.length && tl[j] === tl[i]) j++
    parts.push([tl[i], j - i])
    i = j
  }
  let shiftL = null
  let shiftW = null
  if (row.shiftFrom && row.shiftTo) {
    const sh = Math.max(from, new Date(row.shiftFrom).getTime())
    const eh = Math.min(to, new Date(row.shiftTo).getTime())
    if (eh > sh) {
      shiftL = ((sh - from) / span) * 100
      shiftW = ((eh - sh) / span) * 100
    }
  }
  const nowPct = Date.now() > from && Date.now() < to ? ((Date.now() - from) / span) * 100 : null
  const ticks = []
  if (big) {
    const first = Math.ceil(from / 3600000) * 3600000
    for (let t = first; t <= to; t += 3600000) ticks.push(t)
  }
  return (
    <div className={`sw-tl${big ? ' big' : ''}`} aria-hidden={!big}>
      <div className="sw-tl-bar">
        {shiftL !== null && <span className="sw-tl-shift" style={{ left: `${shiftL}%`, width: `${shiftW}%` }} />}
        {parts.map(([c, n], k) => <span key={k} className={`sw-s s-${c === '.' ? 'n' : c}`} style={{ flexGrow: n }} />)}
        {nowPct !== null && <span className="sw-tl-now" style={{ left: `${nowPct}%` }} />}
      </div>
      {big ? (
        <div className="sw-tl-ticks">{ticks.map((t) => <span key={t} style={{ left: `${((t - from) / span) * 100}%` }}>{hm(t)}</span>)}</div>
      ) : (
        <div className="sw-tl-ends"><span>{hm(row.windowFrom)}</span><span>{hm(row.windowTo)}</span></div>
      )}
    </div>
  )
}

export default function ShiftWatch() {
  const [date, setDate] = useState(todayIso())
  const [data, setData] = useState(null)
  const [error, setError] = useState('')
  const [open, setOpen] = useState(null)
  const [filter, setFilter] = useState('ATTENTION')
  const load = useCallback(() => api.attendanceLive(date).then((d) => { setData(d); setError('') }).catch((e) => setError(e.message)), [date])
  useEffect(() => {
    load()
    if (date !== todayIso()) return undefined
    const id = setInterval(load, 60000)
    return () => clearInterval(id)
  }, [load, date])

  const rows = data ? data.people : []
  const attention = rows.filter((r) => ['OFFLINE', 'IDLE', 'NOT_IN', 'LEFT_EARLY', 'MISSED'].includes(r.state))
  const shown = filter === 'ATTENTION' ? attention : filter === 'ONSHIFT' ? rows.filter((r) => r.inShift || r.state === 'ACTIVE' || r.state === 'ON_BREAK') : rows

  return (
    <div className="sw">
      <div className="sw-head">
        <div>
          <h2>Shift Watch</h2>
          <p className="muted small">Who should be on shift, who punched in, and who is really at the computer. {date === todayIso() ? 'Updates every minute.' : ''}</p>
        </div>
        <div className="sw-controls">
          <input type="date" value={date} max={todayIso()} onChange={(e) => setDate(e.target.value || todayIso())} aria-label="Day" />
          <button type="button" className="btn small" onClick={load}>Refresh</button>
        </div>
      </div>
      {error && <div className="alert error" role="alert">{error}</div>}
      {data && !data.pulsesSeen && (
        <p className="sw-note">Activity starts after this update: each person must open Suma Tracking once (or press Refresh in the browser). Until then, people show as Offline.</p>
      )}

      {data && data.coverage.length > 0 && (
        <div className="sw-cov">
          {data.coverage.map((c) => {
            const gap = c.now && c.active < c.planned
            return (
              <article key={c.code} className={`sw-cov-card${c.now ? ' now' : ''}${gap ? ' gap' : ''}`} style={{ '--c': c.color }}>
                <header><i /><b>{c.start} {'\u2013'} {c.end}</b>{c.now && <em>NOW</em>}</header>
                <div className="sw-cov-nums">
                  <span><b>{c.planned}</b>planned</span>
                  <span><b>{c.punched}</b>punched in</span>
                  <span className={gap ? 'bad' : 'good'}><b>{c.active}</b>active</span>
                </div>
                <div className="sw-cov-dots">{Array.from({ length: c.planned }, (_, i) => <span key={i} className={i < c.active ? 'a' : i < c.punched ? 'p' : ''} />)}</div>
              </article>
            )
          })}
        </div>
      )}

      <div className="sw-filters">
        <div className="segmented" role="tablist" aria-label="Show">
          <button type="button" role="tab" aria-selected={filter === 'ATTENTION'} className={filter === 'ATTENTION' ? 'on' : ''} onClick={() => setFilter('ATTENTION')}>Needs attention ({attention.length})</button>
          <button type="button" role="tab" aria-selected={filter === 'ONSHIFT'} className={filter === 'ONSHIFT' ? 'on' : ''} onClick={() => setFilter('ONSHIFT')}>On shift now</button>
          <button type="button" role="tab" aria-selected={filter === 'ALL'} className={filter === 'ALL' ? 'on' : ''} onClick={() => setFilter('ALL')}>Everyone ({rows.length})</button>
        </div>
        <div className="sw-legend">
          <span><i className="s-A" />Active</span><span><i className="s-o" />Open, idle</span><span><i className="s-x" />Offline</span><span><i className="s-b" />Break</span><span><i className="sw-lg-shift" />Shift</span>
        </div>
      </div>

      {!data && !error && <p className="muted">Loading...</p>}
      <ul className="sw-list">
        {shown.map((r) => {
          const [label, tone, hint] = STATE[r.state] || [r.state, 'muted', '']
          return (
            <li key={r.userId}>
              <button type="button" className={`sw-row t-${tone}`} onClick={() => setOpen(r)}>
                <span className="sw-who">
                  <b>{r.name}</b>
                  <small>{r.code}{r.shift ? ` \u00b7 ${r.shift.kind === 'WORK' ? `${r.shift.start}-${r.shift.end}` : r.shift.label}` : ' \u00b7 no shift'}{r.shift && r.shift.source === 'PROFILE' ? ' (profile)' : ''}</small>
                </span>
                <span className="sw-state"><span className={`sw-pill ${tone}`} title={hint}>{label}</span><small>{r.stateNote}</small></span>
                <span className="sw-nums"><span>In {hm(r.punchIn)}</span><span>Active {mins(r.activeMinutes)}</span>{r.offlineMinutes > 0 && <span className="bad">Offline {mins(r.offlineMinutes)}</span>}</span>
                <Timeline row={r} />
              </button>
            </li>
          )
        })}
        {data && !shown.length && <li className="sw-empty">{filter === 'ATTENTION' ? 'All good: nobody needs attention right now.' : 'Nobody here.'}</li>}
      </ul>
      {open && <PersonDay row={open} date={date} onClose={() => setOpen(null)} />}
    </div>
  )
}

function PersonDay({ row, date, onClose }) {
  const [d, setD] = useState(null)
  const [error, setError] = useState('')
  const [from, setFrom] = useState(`${todayIso().slice(0, 7)}-01`)
  const [to, setTo] = useState(todayIso())
  const [busy, setBusy] = useState(false)
  useEffect(() => { api.attendanceActivity(row.userId, date).then(setD).catch((e) => setError(e.message)) }, [row.userId, date])
  const r = d || row
  const [label, tone] = STATE[r.state] || [r.state, 'muted']

  async function download() {
    setBusy(true)
    setError('')
    try {
      await api.downloadActivity(row.userId, from, to, (row.code || row.name).replace(/\s+/g, '-'))
    } catch (e) {
      setError(e.message)
    } finally {
      setBusy(false)
    }
  }

  return (
    <Drawer title={row.name} onClose={onClose} wide>
      <div className="sw-person">
        <div className="sw-person-top">
          <span className={`sw-pill big ${tone}`}>{label}</span>
          <span>{r.stateNote}</span>
        </div>
        <dl className="sw-facts">
          <div><dt>Shift</dt><dd>{r.shift ? (r.shift.kind === 'WORK' ? `${r.shift.start} \u2013 ${r.shift.end}` : r.shift.label) : 'None'}<small>{r.shift ? (r.shift.source === 'ROSTER' ? 'from the roster' : 'from the profile') : ''}</small></dd></div>
          <div><dt>Punch in / out</dt><dd>{hm(r.punchIn)} / {hm(r.punchOut)}</dd></div>
          <div><dt>Active</dt><dd>{mins(r.activeMinutes)}</dd></div>
          <div><dt>Online</dt><dd>{mins(r.onlineMinutes)}</dd></div>
          <div><dt>Offline in shift</dt><dd className={r.offlineMinutes ? 'bad' : ''}>{mins(r.offlineMinutes)}</dd></div>
          <div><dt>Last seen</dt><dd>{ago(r.lastSeen)}</dd></div>
        </dl>
        <Timeline row={r} big />
        <h3>What happened ({date})</h3>
        {error && <div className="alert error" role="alert">{error}</div>}
        <ul className="sw-gaps">
          {(d ? d.gaps : []).map((g, i) => (
            <li key={i} className={`g-${g.kind}`}>
              <b>{hm(g.from)} {'\u2013'} {hm(g.to)}</b>
              <span className="sw-gap-k">{g.kind === 'OFFLINE' ? 'Offline' : g.kind === 'NOT_ACTIVE' ? 'Not active' : g.kind === 'BREAK' ? 'Break' : 'Idle check'}</span>
              <span>{mins(g.minutes)}</span>
              <small>{g.note}</small>
            </li>
          ))}
          {d && !d.gaps.length && <li className="sw-empty">No gaps of 10 minutes or more.</li>}
          {!d && !error && <li className="muted">Loading...</li>}
        </ul>
        <div className="sw-download">
          <h3>Download the attendance and activity report</h3>
          <p className="muted small">One row per day (shift, punch in / out, late, left early, active, offline) and a sheet with every offline and not-active gap.</p>
          <div className="sw-dl-row">
            <Field label="From"><input type="date" value={from} onChange={(e) => setFrom(e.target.value)} /></Field>
            <Field label="To"><input type="date" value={to} max={todayIso()} onChange={(e) => setTo(e.target.value)} /></Field>
            <button type="button" className="btn primary" disabled={busy} onClick={download}>{busy ? 'Making the file...' : 'Download Excel'}</button>
          </div>
        </div>
      </div>
    </Drawer>
  )
}
