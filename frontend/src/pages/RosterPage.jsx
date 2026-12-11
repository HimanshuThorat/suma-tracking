import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { api } from '../api.js'
import { Field, PageHead, Toast } from '../components.jsx'
import { useCan, useMe } from '../permissions.js'
import '../styles/roster.css'

// Step 48: Roster. Everyone: "My shifts". Project Leads (Project Manager / Team Leader of the project, ROSTER_MANAGE):
// plan the month by painting cells, publish it to the team, and import the weekly roster Excel file every Friday.
// Where to change later: shift types are added on the page (Plan > "+ Shift type"); colours and labels come from the server.

const ZONE = 'Asia/Kolkata'
const WD = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat']

function todayIso() {
  return new Intl.DateTimeFormat('en-CA', { timeZone: ZONE }).format(new Date())
}
function thisMonth() {
  return todayIso().slice(0, 7)
}
function shiftMonth(ym, n) {
  const [y, m] = ym.split('-').map(Number)
  const d = new Date(Date.UTC(y, m - 1 + n, 1))
  return `${d.getUTCFullYear()}-${String(d.getUTCMonth() + 1).padStart(2, '0')}`
}
function addDays(iso, n) {
  const d = new Date(`${iso}T00:00:00Z`)
  d.setUTCDate(d.getUTCDate() + n)
  return d.toISOString().slice(0, 10)
}
function monthName(ym) {
  const [y, m] = ym.split('-').map(Number)
  return new Intl.DateTimeFormat('en-IN', { month: 'long', year: 'numeric', timeZone: 'UTC' }).format(new Date(Date.UTC(y, m - 1, 1)))
}
function wd(iso) {
  return WD[new Date(`${iso}T00:00:00Z`).getUTCDay()]
}
function shortDate(iso) {
  return new Intl.DateTimeFormat('en-IN', { day: '2-digit', month: 'short', timeZone: 'UTC' }).format(new Date(`${iso}T00:00:00Z`))
}
function when(v) {
  if (!v) return '\u2014'
  return new Intl.DateTimeFormat('en-IN', { timeZone: ZONE, day: '2-digit', month: 'short', hour: '2-digit', minute: '2-digit' }).format(new Date(v))
}
/** Short text inside a cell: 08-17, 23-08, OFF ... */
function short(t, code) {
  if (!code) return ''
  if (t && t.kind === 'WORK' && t.start && code !== 'OT') return `${t.start.slice(0, 2)}-${t.end.slice(0, 2)}`
  return code.length > 5 ? code.slice(0, 5) : code
}
/** Text colour that can be read on the cell colour. */
function ink(hex) {
  if (!hex) return 'inherit'
  const n = parseInt(hex.slice(1), 16)
  const l = (0.299 * (n >> 16) + 0.587 * ((n >> 8) & 255) + 0.114 * (n & 255)) / 255
  return l > 0.62 ? '#1F2433' : '#FFFFFF'
}

export default function RosterPage() {
  const can = useCan()
  const [projects, setProjects] = useState(null)
  const [types, setTypes] = useState([])
  const [tab, setTab] = useState('mine')
  const [toast, setToast] = useState('')
  const [error, setError] = useState('')
  useEffect(() => {
    api.rosterProjects().then((p) => {
      setProjects(p)
      if (p.some((x) => x.canManage)) setTab('plan')
    }).catch((e) => setError(e.message))
    api.rosterShiftTypes().then(setTypes).catch(() => {})
  }, [])
  const lead = (projects || []).filter((p) => p.canManage)
  const typeMap = useMemo(() => Object.fromEntries(types.map((t) => [t.code, t])), [types])

  const tabs = [['mine', 'My shifts']]
  if (lead.length) tabs.push(['plan', 'Make roster'], ['import', 'Import Excel'])
  if ((projects || []).length) tabs.push(['results', 'Results'])

  return (
    <div className="page roster">
      <PageHead title="Roster" text={lead.length ? 'Three ways to work: make the roster here, import your Excel roster, or download it as Excel. Publish when it is ready.' : 'Your shifts, as published by your Project Lead.'} />
      {error && <div className="alert error" role="alert">{error}</div>}
      <div className="segmented ro-tabs" role="tablist" aria-label="Roster sections">
        {tabs.map(([k, l]) => <button key={k} type="button" role="tab" aria-selected={tab === k} className={tab === k ? 'on' : ''} onClick={() => setTab(k)}>{l}</button>)}
      </div>
      {tab === 'mine' && <MyShifts typeMap={typeMap} onToast={setToast} />}
      {tab === 'plan' && lead.length > 0 && <Plan projects={lead} types={types} typeMap={typeMap} onTypes={setTypes} onToast={setToast} canAddType={can('ROSTER_MANAGE')} onImport={() => setTab('import')} />}
      {tab === 'import' && lead.length > 0 && <WeeklyImport projects={lead} typeMap={typeMap} onToast={setToast} onTypes={() => api.rosterShiftTypes().then(setTypes)} />}
      {tab === 'results' && <Results projects={projects || []} />}
      <Toast text={toast} onDone={() => setToast('')} />
    </div>
  )
}

function ProjectPick({ projects, value, onChange }) {
  return (
    <label className="ro-pick"><span>Project</span>
      <select value={value || ''} onChange={(e) => onChange(Number(e.target.value))}>
        {projects.map((p) => <option key={p.projectId} value={p.projectId}>{p.client} {'\u00b7'} {p.project}</option>)}
      </select>
    </label>
  )
}

function MonthPick({ value, onChange }) {
  return (
    <div className="ro-month" role="group" aria-label="Month">
      <button type="button" className="btn small ghost" onClick={() => onChange(shiftMonth(value, -1))} aria-label="Previous month">{'\u2039'}</button>
      <b>{monthName(value)}</b>
      <button type="button" className="btn small ghost" onClick={() => onChange(shiftMonth(value, 1))} aria-label="Next month">{'\u203a'}</button>
      {value !== thisMonth() && <button type="button" className="linkish" onClick={() => onChange(thisMonth())}>This month</button>}
    </div>
  )
}

function Chip({ t, code }) {
  const c = t ? t.color : '#94A3B8'
  return <span className="ro-chip" style={{ background: c, color: ink(c) }} title={t ? t.label : code}>{short(t, code)}</span>
}

// ====================================================================== my shifts

function MyShifts({ typeMap, onToast }) {
  const [month, setMonth] = useState(thisMonth())
  const [data, setData] = useState(null)
  const [error, setError] = useState('')
  const load = useCallback(() => api.rosterMine(month).then((d) => { setData(d); setError('') }).catch((e) => setError(e.message)), [month])
  useEffect(() => { load() }, [load])
  const today = todayIso()
  const byDate = {}
  ;(data ? data.shifts : []).forEach((s) => { (byDate[s.date] = byDate[s.date] || []).push(s) })
  const first = `${month}-01`
  const lead = new Date(`${first}T00:00:00Z`).getUTCDay()
  const days = []
  for (let d = first; d.slice(0, 7) === month; d = addDays(d, 1)) days.push(d)
  const next = (data ? data.shifts : []).find((s) => s.date >= today && typeMap[s.code] && typeMap[s.code].kind === 'WORK')

  async function ack(r) {
    try {
      const x = await api.rosterAck(r.projectId, month)
      onToast(x.message)
      load()
    } catch (e) {
      setError(e.message)
    }
  }

  return (
    <section className="panel ro-mine">
      <div className="ro-bar">
        <MonthPick value={month} onChange={setMonth} />
        {data && data.rosters.map((r) => (
          <button key={r.projectId} type="button" className="btn small" onClick={() => api.rosterDownload(r.projectId, month, 'PUBLISHED').catch((e) => setError(e.message))}>
            Download {data.rosters.length > 1 ? r.project : 'Excel'}
          </button>
        ))}
        {next && <p className="ro-next">Next shift: <b>{next.date === today ? 'Today' : shortDate(next.date)}</b> <Chip t={typeMap[next.code]} code={next.code} /> {typeMap[next.code].label}</p>}
      </div>
      {error && <div className="alert error" role="alert">{error}</div>}
      {data && data.rosters.map((r) => (
        <div key={r.projectId} className={`ro-ack ${r.ackedVersion === r.version ? 'done' : ''}`}>
          <span><b>{r.project}</b> {'\u00b7'} version {r.version}, published {when(r.publishedAt)}</span>
          {r.ackedVersion === r.version ? <span className="ro-ok">{'\u2713'} You have seen this version</span>
            : <button type="button" className="btn small primary" onClick={() => ack(r)}>I have seen it</button>}
        </div>
      ))}
      <div className="ro-cal" role="grid" aria-label={`Shifts in ${monthName(month)}`}>
        {['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'].map((d) => <div key={d} className="ro-cal-h" role="columnheader">{d}</div>)}
        {Array.from({ length: lead }, (_, i) => <div key={`e${i}`} className="ro-cal-d empty" />)}
        {days.map((d) => {
          const list = byDate[d] || []
          return (
            <div key={d} className={`ro-cal-d${d === today ? ' today' : ''}${d < today ? ' past' : ''}`} role="gridcell">
              <span className="ro-cal-n">{Number(d.slice(8))}</span>
              {list.map((s) => {
                const t = typeMap[s.code]
                return (
                  <div key={s.projectId} className="ro-cal-s" style={{ borderColor: t ? t.color : '#94A3B8' }}>
                    <Chip t={t} code={s.code} />
                    <small>{t ? t.label.replace(/^(Morning|Afternoon|Evening|Night|General|Early|Shift) /, '') : s.code}</small>
                    {data.rosters.length > 1 && <em>{s.project}</em>}
                  </div>
                )
              })}
            </div>
          )
        })}
      </div>
      {data && !data.shifts.length && <p className="muted">No published shifts for {monthName(month)} yet.</p>}
    </section>
  )
}

// ====================================================================== plan (Project Leads)

function Plan({ projects, types, typeMap, onTypes, onToast, onImport }) {
  const [projectId, setProjectId] = useState(projects[0].projectId)
  const [month, setMonth] = useState(thisMonth())
  const [view, setView] = useState(null)
  const [brush, setBrush] = useState('08:00-17:00')
  const [local, setLocal] = useState({})
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState('')
  const [note, setNote] = useState('')
  const [asking, setAsking] = useState(false)
  const [newType, setNewType] = useState(null)
  const [filling, setFilling] = useState(false)
  const [dl, setDl] = useState(false)
  const queue = useRef({})
  const timer = useRef(null)
  const painting = useRef(false)

  const load = useCallback(() => api.rosterMonth(projectId, month).then((v) => { setView(v); setLocal({}); setError('') }).catch((e) => setError(e.message)), [projectId, month])
  useEffect(() => { load() }, [load])
  useEffect(() => {
    const up = () => { painting.current = false }
    window.addEventListener('mouseup', up)
    return () => window.removeEventListener('mouseup', up)
  }, [])

  const flush = useCallback(async () => {
    const cells = Object.values(queue.current)
    if (!cells.length) return
    queue.current = {}
    setSaving(true)
    try {
      await api.rosterSaveCells(projectId, month, cells)
      const v = await api.rosterMonth(projectId, month)
      setView(v)
      setLocal({})
    } catch (e) {
      setError(e.message)
    } finally {
      setSaving(false)
    }
  }, [projectId, month])

  function paint(userId, date) {
    const code = brush === 'CLEAR' ? null : brush
    const key = `${userId}|${date}`
    setLocal((l) => ({ ...l, [key]: code }))
    queue.current[key] = { userId, date, code }
    clearTimeout(timer.current)
    timer.current = setTimeout(flush, 700)
  }

  const cellCode = (p, d) => {
    const key = `${p.userId}|${d}`
    if (key in local) return local[key]
    const c = p.cells[d]
    return c ? c.draft : null
  }

  async function run(fn) {
    setError('')
    try {
      await flush()
      const r = await fn()
      onToast(r.message)
      setAsking(false)
      setNote('')
      load()
    } catch (e) {
      setError(e.message)
    }
  }

  async function addType(e) {
    e.preventDefault()
    try {
      const list = await api.rosterAddShiftType(newType)
      onTypes(list)
      setNewType(null)
      onToast('Shift type added')
    } catch (err) {
      setError(err.message)
    }
  }

  const work = types.filter((t) => t.kind === 'WORK')
  const today = todayIso()
  // coverage: for each day, how many people on each work shift
  const coverage = view ? view.days.map((d) => {
    const c = {}
    view.people.forEach((p) => { const code = cellCode(p, d); if (code && typeMap[code] && typeMap[code].kind === 'WORK') c[code] = (c[code] || 0) + 1 })
    return c
  }) : []
  const usedWork = work.filter((t) => coverage.some((c) => c[t.code]))

  return (
    <section className="panel ro-plan">
      <div className="ro-bar">
        <ProjectPick projects={projects} value={projectId} onChange={setProjectId} />
        <MonthPick value={month} onChange={setMonth} />
        {view && (
          <span className={`ro-status ${view.status === 'PUBLISHED' ? (view.pendingChanges ? 'warn' : 'ok') : 'draft'}`}>
            {view.status === 'PUBLISHED' ? `Published v${view.version}` : 'Draft (team cannot see it)'}
            {view.pendingChanges > 0 && ` \u00b7 ${view.pendingChanges} change${view.pendingChanges === 1 ? '' : 's'} not published`}
          </span>
        )}
        <span className="ro-save">{saving ? 'Saving...' : Object.keys(local).length ? 'Unsaved' : 'All changes saved'}</span>
        <div className="ro-actions">
          <button type="button" className="btn small" onClick={() => setFilling(!filling)}>{filling ? 'Close fill' : 'Fill shifts'}</button>
          <button type="button" className="btn small" onClick={() => run(() => api.rosterCopyPrevious(projectId, month))}>Copy last month</button>
          <span className="ro-dl">
            <button type="button" className="btn small" onClick={() => setDl(!dl)} aria-expanded={dl}>Download Excel</button>
            {dl && (
              <span className="ro-dl-menu">
                <button type="button" onClick={() => { setDl(false); api.rosterDownload(projectId, month, 'PUBLISHED').catch((e) => setError(e.message)) }}>Published (what the team sees)</button>
                <button type="button" onClick={() => { setDl(false); flush().then(() => api.rosterDownload(projectId, month, 'DRAFT')).catch((e) => setError(e.message)) }}>Draft (with my changes)</button>
              </span>
            )}
          </span>
          <button type="button" className="btn small" onClick={onImport}>Import Excel</button>
          <button type="button" className="btn small primary" onClick={() => setAsking(true)}>Publish</button>
        </div>
      </div>
      {filling && view && (
        <QuickFill view={view} types={types} month={month} onFill={async (cells) => {
          setError('')
          try {
            for (let i = 0; i < cells.length; i += 2000) await api.rosterSaveCells(projectId, month, cells.slice(i, i + 2000))
            onToast(`${cells.length} cells filled (not published yet)`)
            load()
          } catch (e) {
            setError(e.message)
          }
        }} />
      )}
      {asking && (
        <form className="ro-publish" onSubmit={(e) => { e.preventDefault(); run(() => api.rosterPublish(projectId, month, note)) }}>
          <p>Publish {monthName(month)}? The team gets a notification and sees the new shifts.</p>
          <input placeholder="Note for the team (optional), for example: night shift swapped for Kunal" value={note} maxLength={500} onChange={(e) => setNote(e.target.value)} />
          <div className="ro-actions">
            <button type="button" className="btn small ghost" onClick={() => setAsking(false)}>Cancel</button>
            <button type="submit" className="btn small primary">Publish now</button>
          </div>
        </form>
      )}
      {error && <div className="alert error" role="alert">{error}</div>}

      <div className="ro-palette" role="radiogroup" aria-label="Shift to paint">
        <span className="ro-palette-l">Paint with</span>
        {types.map((t) => (
          <button key={t.code} type="button" role="radio" aria-checked={brush === t.code} className={`ro-brush${brush === t.code ? ' on' : ''}`} onClick={() => setBrush(t.code)} title={t.label}>
            <i style={{ background: t.color }} />{t.kind === 'WORK' && t.start && t.code !== 'OT' ? `${t.start}-${t.end}` : t.code}{t.night && ' \u263e'}
          </button>
        ))}
        <button type="button" role="radio" aria-checked={brush === 'CLEAR'} className={`ro-brush${brush === 'CLEAR' ? ' on' : ''}`} onClick={() => setBrush('CLEAR')}><i className="clear" />Clear</button>
        <button type="button" className="linkish" onClick={() => setNewType(newType ? null : { kind: 'WORK', start: '07:00', end: '16:00', color: '#0EA5E9', label: '' })}>+ Shift type</button>
      </div>
      {newType && (
        <form className="ro-newtype" onSubmit={addType}>
          <Field label="Kind"><select value={newType.kind} onChange={(e) => setNewType({ ...newType, kind: e.target.value })}><option value="WORK">Work shift</option><option value="OFF">Off</option><option value="LEAVE">Leave</option></select></Field>
          {newType.kind === 'WORK' ? (
            <>
              <Field label="Start"><input type="time" value={newType.start} onChange={(e) => setNewType({ ...newType, start: e.target.value })} required /></Field>
              <Field label="End (next day if earlier)"><input type="time" value={newType.end} onChange={(e) => setNewType({ ...newType, end: e.target.value })} required /></Field>
            </>
          ) : <Field label="Name"><input value={newType.label} maxLength={20} onChange={(e) => setNewType({ ...newType, label: e.target.value })} placeholder="Comp off" required /></Field>}
          <Field label="Colour"><input type="color" value={newType.color} onChange={(e) => setNewType({ ...newType, color: e.target.value })} /></Field>
          <button type="submit" className="btn small primary">Add</button>
        </form>
      )}

      {!view && !error && <p className="muted">Loading...</p>}
      {view && (
        <div className="ro-grid-wrap" onMouseLeave={() => { painting.current = false }}>
          <table className="ro-grid">
            <thead>
              <tr>
                <th scope="col" className="ro-name">Team ({view.people.length})</th>
                {view.days.map((d) => (
                  <th key={d} scope="col" className={`${['Sat', 'Sun'].includes(wd(d)) ? 'we' : ''}${d === today ? ' today' : ''}`}>
                    <span>{wd(d).slice(0, 2)}</span><b>{Number(d.slice(8))}</b>
                  </th>
                ))}
                <th scope="col" className="ro-tot">Nights</th>
                <th scope="col" className="ro-tot">Off</th>
                <th scope="col" className="ro-tot">Seen</th>
              </tr>
            </thead>
            <tbody>
              {view.people.map((p) => {
                let nights = 0
                let off = 0
                view.days.forEach((d) => { const c = cellCode(p, d); const t = typeMap[c]; if (t && t.night) nights++; if (t && t.kind !== 'WORK') off++ })
                return (
                  <tr key={p.userId} className={p.onTeam ? '' : 'gone'}>
                    <th scope="row" className="ro-name">
                      <b>{p.name}</b>
                      <small>{p.code}{p.projectRole === 'PROJECT_MANAGER' ? ' \u00b7 PM' : p.projectRole === 'TEAM_LEADER' ? ' \u00b7 TL' : ''}{!p.onTeam && ' \u00b7 left team'}</small>
                    </th>
                    {view.days.map((d) => {
                      const code = cellCode(p, d)
                      const t = typeMap[code]
                      const pub = p.cells[d] ? p.cells[d].published : null
                      const changed = view.version > 0 && (code || null) !== (pub || null)
                      return (
                        <td key={d} className={`ro-cell${d === today ? ' today' : ''}${changed ? ' changed' : ''}`}
                          style={code ? { background: t ? t.color : '#94A3B8', color: ink(t ? t.color : '#94A3B8') } : undefined}
                          onMouseDown={(e) => { e.preventDefault(); painting.current = true; paint(p.userId, d) }}
                          onMouseEnter={() => { if (painting.current) paint(p.userId, d) }}
                          onKeyDown={(e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); paint(p.userId, d) } }}
                          tabIndex={0} title={`${p.name}, ${shortDate(d)}: ${t ? t.label : 'empty'}${changed ? ' (not published yet)' : ''}`}>
                          {short(t, code)}
                        </td>
                      )
                    })}
                    <td className="ro-tot">{nights}</td>
                    <td className="ro-tot">{off}</td>
                    <td className="ro-tot">{p.ackedVersion && p.ackedVersion === view.version ? <span className="ro-ok">{'\u2713'}</span> : view.version ? <span className="muted">{'\u2014'}</span> : ''}</td>
                  </tr>
                )
              })}
              {!view.people.length && <tr><td colSpan={view.days.length + 4} className="muted">Nobody is on this project&apos;s team yet. Add people in Project Management.</td></tr>}
            </tbody>
            {usedWork.length > 0 && (
              <tfoot>
                {usedWork.map((t) => (
                  <tr key={t.code}>
                    <th scope="row" className="ro-name"><span className="ro-cov-l"><i style={{ background: t.color }} />{t.start}-{t.end}</span></th>
                    {coverage.map((c, i) => <td key={view.days[i]} className={`ro-cov${!c[t.code] ? ' zero' : ''}`}>{c[t.code] || 0}</td>)}
                    <td colSpan={3} />
                  </tr>
                ))}
              </tfoot>
            )}
          </table>
        </div>
      )}
      <p className="muted small">Click a cell, or hold the mouse and drag across cells, to paint them with the chosen shift. Cells with a dot are changed but not published. The bottom rows count people on each shift per day: a red 0 means nobody covers that shift.</p>
    </section>
  )
}

// ====================================================================== weekly import (Fridays)

function WeeklyImport({ projects, typeMap, onToast, onTypes }) {
  const [projectId, setProjectId] = useState(projects[0].projectId)
  const [to, setTo] = useState(todayIso())
  const [from, setFrom] = useState(addDays(todayIso(), -6))
  const [file, setFile] = useState(null)
  const [sheet, setSheet] = useState('')
  const [links, setLinks] = useState({})
  const [publish, setPublish] = useState(true)
  const [preview, setPreview] = useState(null)
  const [done, setDone] = useState(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [history, setHistory] = useState([])
  const loadHistory = useCallback(() => api.rosterImports(projectId).then(setHistory).catch(() => {}), [projectId])
  useEffect(() => { loadHistory(); setPreview(null); setDone(null) }, [loadHistory])

  async function go(apply) {
    if (!file) { setError('Choose the roster Excel file'); return }
    setBusy(true)
    setError('')
    try {
      const r = await api.rosterImport(projectId, apply, { file, sheet, from, to, links, publish })
      if (apply) {
        setDone(r)
        setPreview(null)
        onToast(r.message)
        onTypes()
        loadHistory()
      } else {
        setPreview(r)
        setDone(null)
      }
    } catch (e) {
      setError(e.message)
    } finally {
      setBusy(false)
    }
  }

  const dates = []
  for (let d = from; d <= to && dates.length < 63; d = addDays(d, 1)) dates.push(d)

  return (
    <section className="panel ro-import">
      <div className="ro-steps">
        <div className="ro-step"><b>1</b><span>Choose the project and the dates (a week, or a whole month)</span></div>
        <div className="ro-step"><b>2</b><span>Upload the roster Excel file (the same file the team uses)</span></div>
        <div className="ro-step"><b>3</b><span>Check the preview, link unknown names, then Import</span></div>
      </div>
      <div className="ro-form">
        <ProjectPick projects={projects} value={projectId} onChange={setProjectId} />
        <Field label="From"><input type="date" value={from} onChange={(e) => setFrom(e.target.value)} /></Field>
        <Field label="To"><input type="date" value={to} onChange={(e) => setTo(e.target.value)} /></Field>
        <Field label="Roster file (.xlsx)"><input type="file" accept=".xlsx,.xls" onChange={(e) => { setFile(e.target.files[0] || null); setPreview(null); setDone(null) }} /></Field>
        <div className="segmented ro-quick">
          <button type="button" onClick={() => { setTo(todayIso()); setFrom(addDays(todayIso(), -6)) }}>Last 7 days</button>
          <button type="button" onClick={() => { const m = from.slice(0, 7); setFrom(`${m}-01`); setTo(addDays(`${shiftMonth(m, 1)}-01`, -1)) }}>Whole month</button>
          <button type="button" onClick={() => { const m = shiftMonth(thisMonth(), 1); setFrom(`${m}-01`); setTo(addDays(`${shiftMonth(m, 1)}-01`, -1)) }}>Next month</button>
        </div>
        <Field label="Sheet (optional)" hint="Empty = every sheet that has these dates"><input value={sheet} onChange={(e) => setSheet(e.target.value)} placeholder="Dec26" /></Field>
        <button type="button" className="btn" disabled={busy || !file} onClick={() => go(false)}>{busy && !preview ? 'Reading...' : 'Preview'}</button>
      </div>
      {error && <div className="alert error" role="alert">{error}</div>}

      {preview && (
        <div className="ro-preview">
          <div className="ro-sum">
            <span><b>{preview.people.length}</b> names found</span>
            <span><b>{preview.cells}</b> cells</span>
            <span className={preview.changes ? 'warn' : ''}><b>{preview.changes}</b> will change</span>
            <span>Sheets: {preview.sheetsUsed.join(', ')}</span>
          </div>
          {preview.unmatched.length > 0 && (
            <div className="ro-link">
              <p><b>Who is this?</b> These names in the file did not match anybody on the team. Choose the employee (remembered next time), or leave empty to skip.</p>
              {preview.unmatched.map((n) => (
                <label key={n} className="ro-link-row"><span>{n}</span>
                  <select value={links[n] || ''} onChange={(e) => setLinks({ ...links, [n]: e.target.value })}>
                    <option value="">Skip this name</option>
                    {preview.candidates.map((c) => <option key={c.userId} value={c.userId}>{c.name} ({c.code})</option>)}
                  </select>
                </label>
              ))}
              <button type="button" className="btn small" disabled={busy} onClick={() => go(false)}>Check again</button>
            </div>
          )}
          {preview.unknownValues.length > 0 && <p className="ro-unknown">Not understood (skipped): {preview.unknownValues.map((v) => <code key={v}>{v}</code>)}</p>}
          <div className="ro-grid-wrap">
            <table className="ro-grid small">
              <thead><tr><th scope="col" className="ro-name">In the file</th>{dates.map((d) => <th key={d} scope="col"><span>{wd(d).slice(0, 2)}</span><b>{Number(d.slice(8))}</b></th>)}</tr></thead>
              <tbody>
                {preview.people.map((p) => {
                  const byDate = Object.fromEntries(p.cells.map((c) => [c.date, c]))
                  return (
                    <tr key={p.sheetName} className={p.userId ? '' : 'gone'}>
                      <th scope="row" className="ro-name"><b>{p.sheetName}</b><small>{p.userId ? `\u2192 ${p.userName}` : 'not matched'}</small></th>
                      {dates.map((d) => {
                        const c = byDate[d]
                        if (!c) return <td key={d} className="ro-cell empty" />
                        const code = c.code && c.code.startsWith('T:') ? c.code.slice(2) : c.code
                        const t = typeMap[code]
                        const changed = p.userId && c.code && code !== c.current
                        return (
                          <td key={d} className={`ro-cell${changed ? ' changed' : ''}${!c.code ? ' bad' : ''}`} title={`${c.raw}${c.current ? ` (now: ${c.current})` : ''}`}
                            style={t ? { background: t.color, color: ink(t.color) } : undefined}>
                            {c.code ? short(t || { kind: 'WORK', start: code.slice(0, 5), end: code.slice(6) }, code) : '?'}
                          </td>
                        )
                      })}
                    </tr>
                  )
                })}
              </tbody>
            </table>
          </div>
          <div className="ro-actions end">
            <label className="ro-pubcheck"><input type="checkbox" checked={publish} onChange={(e) => setPublish(e.target.checked)} /> Publish to the team at once (untick to keep it as a draft and check it on Make roster first)</label>
            <button type="button" className="btn primary" disabled={busy} onClick={() => go(true)}>{busy ? 'Importing...' : `Import ${preview.changes} changes`}</button>
          </div>
        </div>
      )}

      {done && (
        <div className="ro-done">
          <p className="ro-ok big">{'\u2713'} {done.message}</p>
          <ResultsTable rows={done.results.people} />
        </div>
      )}

      <h3 className="ro-h3">Import history</h3>
      <div className="table-wrap">
        <table className="table compact">
          <thead><tr><th scope="col">When</th><th scope="col">Week</th><th scope="col">File</th><th scope="col" className="num">Changed</th><th scope="col">By</th><th scope="col">Not matched</th></tr></thead>
          <tbody>
            {history.map((h) => (
              <tr key={h.id}>
                <td className="nowrap">{when(h.at)}</td>
                <td className="nowrap">{shortDate(h.from)} {'\u2013'} {shortDate(h.to)}</td>
                <td className="small">{h.fileName}<span className="muted block">{h.sheet}</span></td>
                <td className="num">{h.changed}</td>
                <td>{h.by}</td>
                <td className="small muted">{h.unmatched || '\u2014'}</td>
              </tr>
            ))}
            {!history.length && <tr><td colSpan={6} className="muted">No imports yet. Every Friday the Project Leads get a reminder.</td></tr>}
          </tbody>
        </table>
      </div>
    </section>
  )
}

// ====================================================================== weekly results

function Results({ projects }) {
  const me = useMe()
  const [projectId, setProjectId] = useState(projects[0] ? projects[0].projectId : null)
  const [to, setTo] = useState(todayIso())
  const [from, setFrom] = useState(addDays(todayIso(), -6))
  const [data, setData] = useState(null)
  const [error, setError] = useState('')
  useEffect(() => {
    if (!projectId) return
    api.rosterResults(projectId, from, to).then((d) => { setData(d); setError('') }).catch((e) => setError(e.message))
  }, [projectId, from, to])
  if (!projectId) return <p className="muted">You are not on any project.</p>
  return (
    <section className="panel">
      <div className="ro-bar">
        <ProjectPick projects={projects} value={projectId} onChange={setProjectId} />
        <Field label="From"><input type="date" value={from} onChange={(e) => setFrom(e.target.value)} /></Field>
        <Field label="To"><input type="date" value={to} onChange={(e) => setTo(e.target.value)} /></Field>
        <div className="segmented">
          <button type="button" onClick={() => { setTo(todayIso()); setFrom(addDays(todayIso(), -6)) }}>Last 7 days</button>
          <button type="button" onClick={() => { const t = todayIso(); setFrom(`${t.slice(0, 7)}-01`); setTo(t) }}>This month</button>
        </div>
      </div>
      {error && <div className="alert error" role="alert">{error}</div>}
      {data && <ResultsTable rows={data.people} highlight={me ? me.id : null} />}
      <p className="muted small">Shifts come from the published roster. Punched, missed and late come from Attendance (late = more than 15 minutes after the shift start).</p>
    </section>
  )
}

function ResultsTable({ rows, highlight }) {
  const h = (m) => `${Math.floor(m / 60)}:${String(m % 60).padStart(2, '0')}`
  return (
    <div className="table-wrap">
      <table className="table ro-results">
        <thead>
          <tr><th scope="col">Person</th><th scope="col" className="num">Shifts</th><th scope="col" className="num">Nights</th><th scope="col" className="num">OT</th>
            <th scope="col" className="num">Off</th><th scope="col" className="num">Leave</th><th scope="col" className="num">UPL</th><th scope="col" className="num">Absent</th>
            <th scope="col" className="num">Punched in</th><th scope="col" className="num">Missed</th><th scope="col" className="num">Late</th><th scope="col" className="num">Worked</th></tr>
        </thead>
        <tbody>
          {rows.map((r) => (
            <tr key={r.userId} className={highlight === r.userId ? 'ro-me' : ''}>
              <td><b>{r.name}</b><span className="muted small block">{r.code}</span></td>
              <td className="num">{r.workShifts}</td>
              <td className="num">{r.nightShifts ? <span className="ro-night">{r.nightShifts}</span> : 0}</td>
              <td className="num">{r.ot}</td>
              <td className="num">{r.off}</td>
              <td className="num">{r.leave}</td>
              <td className={`num${r.upl ? ' ro-bad' : ''}`}>{r.upl}</td>
              <td className={`num${r.absent ? ' ro-bad' : ''}`}>{r.absent}</td>
              <td className="num">{r.punchedDays}</td>
              <td className={`num${r.missedShifts ? ' ro-bad' : ''}`}>{r.missedShifts}</td>
              <td className={`num${r.lateDays ? ' ro-warn' : ''}`}>{r.lateDays}</td>
              <td className="num">{h(r.workedMinutes)}</td>
            </tr>
          ))}
          {!rows.length && <tr><td colSpan={12} className="muted">No published shifts in these dates.</td></tr>}
        </tbody>
      </table>
    </div>
  )
}

// ====================================================================== quick fill ("Monday to Friday, Himanshu 14:00 - 23:00")

const WEEK = [['Mon', 1], ['Tue', 2], ['Wed', 3], ['Thu', 4], ['Fri', 5], ['Sat', 6], ['Sun', 0]]

function QuickFill({ view, types, month, onFill }) {
  const [who, setWho] = useState([])
  const [from, setFrom] = useState(view.days[0])
  const [to, setTo] = useState(view.days[view.days.length - 1])
  const [days, setDays] = useState([1, 2, 3, 4, 5])
  const [code, setCode] = useState(types.find((t) => t.kind === 'WORK') ? types.find((t) => t.kind === 'WORK').code : '')
  const [onlyEmpty, setOnlyEmpty] = useState(false)
  const [busy, setBusy] = useState(false)
  useEffect(() => { setFrom(view.days[0]); setTo(view.days[view.days.length - 1]) }, [month, view.days])

  const cells = []
  view.people.filter((p) => who.includes(p.userId)).forEach((p) => {
    view.days.forEach((d) => {
      if (d < from || d > to) return
      if (!days.includes(new Date(`${d}T00:00:00Z`).getUTCDay())) return
      if (onlyEmpty && p.cells[d] && p.cells[d].draft) return
      cells.push({ userId: p.userId, date: d, code: code === 'CLEAR' ? null : code })
    })
  })
  const toggle = (list, v) => (list.includes(v) ? list.filter((x) => x !== v) : [...list, v])

  return (
    <div className="ro-fill">
      <div className="ro-fill-row">
        <span className="ro-fill-l">1. Who</span>
        <div className="ro-fill-chips">
          <button type="button" className="linkish" onClick={() => setWho(who.length === view.people.length ? [] : view.people.map((p) => p.userId))}>{who.length === view.people.length ? 'None' : 'Everyone'}</button>
          {view.people.map((p) => (
            <button key={p.userId} type="button" className={`ro-fill-chip${who.includes(p.userId) ? ' on' : ''}`} aria-pressed={who.includes(p.userId)} onClick={() => setWho(toggle(who, p.userId))}>{p.name}</button>
          ))}
        </div>
      </div>
      <div className="ro-fill-row">
        <span className="ro-fill-l">2. Which days</span>
        <div className="ro-fill-chips">
          {WEEK.map(([l, n]) => <button key={l} type="button" className={`ro-fill-chip day${days.includes(n) ? ' on' : ''}`} aria-pressed={days.includes(n)} onClick={() => setDays(toggle(days, n))}>{l}</button>)}
          <button type="button" className="linkish" onClick={() => setDays([1, 2, 3, 4, 5])}>Mon-Fri</button>
          <button type="button" className="linkish" onClick={() => setDays([0, 1, 2, 3, 4, 5, 6])}>All days</button>
          <label className="ro-fill-date">from <input type="date" value={from} min={view.days[0]} max={view.days[view.days.length - 1]} onChange={(e) => setFrom(e.target.value)} /></label>
          <label className="ro-fill-date">to <input type="date" value={to} min={view.days[0]} max={view.days[view.days.length - 1]} onChange={(e) => setTo(e.target.value)} /></label>
        </div>
      </div>
      <div className="ro-fill-row">
        <span className="ro-fill-l">3. Shift</span>
        <div className="ro-fill-chips">
          {types.map((t) => (
            <button key={t.code} type="button" className={`ro-brush${code === t.code ? ' on' : ''}`} onClick={() => setCode(t.code)}>
              <i style={{ background: t.color }} />{t.kind === 'WORK' && t.start && t.code !== 'OT' ? `${t.start}-${t.end}` : t.code}
            </button>
          ))}
          <button type="button" className={`ro-brush${code === 'CLEAR' ? ' on' : ''}`} onClick={() => setCode('CLEAR')}><i className="clear" />Clear</button>
        </div>
      </div>
      <div className="ro-fill-go">
        <label className="ro-pubcheck"><input type="checkbox" checked={onlyEmpty} onChange={(e) => setOnlyEmpty(e.target.checked)} /> Only fill empty cells</label>
        <span className="muted small">{cells.length} cell{cells.length === 1 ? '' : 's'} will be filled</span>
        <button type="button" className="btn primary" disabled={busy || !cells.length || !code} onClick={async () => { setBusy(true); await onFill(cells); setBusy(false) }}>{busy ? 'Filling...' : 'Fill'}</button>
      </div>
      <p className="muted small">Example: choose Himanshu, Mon-Fri, 14:00-23:00, press Fill. Then choose Pratik, Mon and Tue, 08:00-17:00, Fill; then Wed to Fri, 14:00-23:00, Fill.</p>
    </div>
  )
}
