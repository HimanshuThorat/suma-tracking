import { useCallback, useEffect, useState } from 'react'
import { api } from '../api.js'
import { Drawer, Field, PageHead, Toast } from '../components.jsx'
import '../styles/journey.css'

// Step 48: People Journey - onboarding, offboarding and the whole record of every employee, kept for ever.
// Super Admin, or roles given "Onboarding and offboarding" (EMPLOYEE_JOURNEY) in the Permission matrix.
// Step 50: onboarding and offboarding moved to Employee Lifecycle (menu > Employee Lifecycle). This page is the story only.

const EVENT_KINDS = [['CONFIRMED', 'Confirmed after probation'], ['ROLE_CHANGE', 'Promotion / role change'], ['PROJECT', 'Project note'], ['NOTE', 'Note'], ['SALARY', 'Salary change']]
const KIND_ICON = { JOINED: '\u2605', CONFIRMED: '\u2713', ROLE_CHANGE: '\u2191', SALARY: '\u20b9', PROJECT: '\u25a3', NOTE: '\u270e', NOTICE: '\u23f3', LEFT: '\u2192', REJOINED: '\u21ba', START: '\u25b6', END: '\u25a0' }

const ZONE = 'Asia/Kolkata'
function today() {
  return new Intl.DateTimeFormat('en-CA', { timeZone: ZONE }).format(new Date())
}
function fmt(d) {
  if (!d) return '\u2014'
  return new Intl.DateTimeFormat('en-IN', { day: '2-digit', month: 'short', year: 'numeric', timeZone: 'UTC' }).format(new Date(`${String(d).slice(0, 10)}T00:00:00Z`))
}
function tenure(months) {
  if (months == null) return '\u2014'
  const y = Math.floor(months / 12)
  const m = Math.round(months % 12)
  return y ? `${y} y ${m} m` : `${m} m`
}
function initials(n) {
  return (n || '?').split(/\s+/).filter(Boolean).slice(0, 2).map((x) => x[0].toUpperCase()).join('')
}
function status(p) {
  if (p.accountStatus === 'ONBOARDING') return ['Onboarding', 'new']
  if (p.exitStatus === 'LEFT' || p.accountStatus === 'INACTIVE') return ['Left', 'left']
  if (p.exitStatus === 'NOTICE') return ['On notice', 'notice']
  if (p.tenureMonths != null && p.tenureMonths < 3) return ['New joiner', 'new']
  return ['Active', 'active']
}

export default function JourneyPage() {
  const [data, setData] = useState(null)
  const [q, setQ] = useState('')
  const [filter, setFilter] = useState('ACTIVE')
  const [open, setOpen] = useState(null)
  const [toast, setToast] = useState('')
  const [error, setError] = useState('')
  const load = useCallback(() => api.journeyList(q.trim() || null, filter).then((d) => { setData(d); setError('') }).catch((e) => setError(e.message)), [q, filter])
  useEffect(() => {
    const t = setTimeout(load, q ? 300 : 0)
    return () => clearTimeout(t)
  }, [load, q])
  const s = data ? data.summary : null

  return (
    <div className="page journey">
      <PageHead title="People Journey" text="Every employee from the day they join to the day they leave: projects, months worked, attendance, onboarding and exit. Kept for ever.">
        <button type="button" className="btn" onClick={() => api.journeyExport().catch((e) => setError(e.message))}>Download Excel</button>
      </PageHead>
      {error && <div className="alert error" role="alert">{error}</div>}
      {s && (
        <div className="jr-tiles">
          <div className="jr-tile"><b>{s.active}</b><span>Working now</span></div>
          <div className="jr-tile new"><b>{s.joined90}</b><span>Joined in 90 days</span></div>
          <div className="jr-tile notice"><b>{s.onNotice}</b><span>On notice</span></div>
          <div className="jr-tile left"><b>{s.left12m}</b><span>Left in 12 months</span></div>
          <div className="jr-tile"><b>{s.attritionPct}%</b><span>Attrition (12 months)</span></div>
          <div className="jr-tile"><b>{tenure(s.avgTenureMonths)}</b><span>Average time with us</span></div>
        </div>
      )}
      <div className="jr-bar">
        <div className="segmented" role="tablist" aria-label="Show">
          {[['ACTIVE', 'Working'], ['NEW', 'New joiners'], ['NOTICE', 'On notice'], ['LEFT', 'Alumni (left)'], ['ALL', 'Everyone']].map(([k, l]) => (
            <button key={k} type="button" role="tab" aria-selected={filter === k} className={filter === k ? 'on' : ''} onClick={() => setFilter(k)}>{l}</button>
          ))}
        </div>
        <input className="search" placeholder="Search name, Employee ID or email" value={q} onChange={(e) => setQ(e.target.value)} aria-label="Search people" />
      </div>
      {!data && !error && <p className="muted">Loading...</p>}
      <div className="jr-grid">
        {(data ? data.people : []).map((p) => {
          const [sl, st] = status(p)
          return (
            <button key={p.userId} type="button" className={`jr-card s-${st}`} onClick={() => setOpen(p.userId)}>
              <span className="jr-avatar">{initials(p.name)}</span>
              <span className="jr-card-main">
                <b>{p.name}</b>
                <small>{p.code} {'\u00b7'} {p.designation || p.role}</small>
                <span className="jr-card-meta">
                  <span>Joined {fmt(p.joinedOn)}</span>
                  <span>{tenure(p.tenureMonths)}</span>
                  <span>{p.projectsEver} project{p.projectsEver === 1 ? '' : 's'}</span>
                </span>
                {st === 'notice' && <span className="jr-lwd">Last day {fmt(p.lastWorkingDay)}</span>}
              </span>
              <span className={`jr-pill ${st}`}>{sl}</span>
            </button>
          )
        })}
        {data && !data.people.length && <p className="muted">Nobody here.</p>}
      </div>
      {open && <Person id={open} canSeeSalary={data && data.canSeeSalary} onClose={() => setOpen(null)} onChanged={(m) => { setToast(m); load() }} />}
      <Toast text={toast} onDone={() => setToast('')} />
    </div>
  )
}

function Person({ id, canSeeSalary, onClose, onChanged }) {
  const [d, setD] = useState(null)
  const [tab, setTab] = useState('story')
  const [error, setError] = useState('')
  const load = useCallback(() => api.journeyPerson(id).then(setD).catch((e) => setError(e.message)), [id])
  useEffect(() => { load() }, [load])
  async function run(fn, msg) {
    setError('')
    try {
      setD(await fn())
      onChanged(msg)
      return true
    } catch (e) {
      setError(e.message)
      return false
    }
  }
  if (!d) return <Drawer title="Loading..." onClose={onClose} wide>{error ? <div className="alert error">{error}</div> : <p className="muted">Loading...</p>}</Drawer>
  const u = d.user
  const j = d.journey
  const left = j.exit_status === 'LEFT'
  const end = left && j.last_working_day ? j.last_working_day : today()
  const months = j.joined_on ? (new Date(`${end}T00:00:00Z`) - new Date(`${j.joined_on}T00:00:00Z`)) / (30.44 * 86400000) : null
  const tabs = [['story', 'Story'], ['projects', `Projects (${d.projects.length})`]]
  if (canSeeSalary) tabs.push(['salary', 'Salary'])

  return (
    <Drawer title={u.full_name} onClose={onClose} wide>
      <div className="jr-person">
        <header className="jr-hero">
          <span className="jr-avatar big">{initials(u.full_name)}</span>
          <div>
            <h2>{u.full_name}</h2>
            <p>{u.employee_code} {'\u00b7'} {u.designation || u.role_name}{u.department ? ` \u00b7 ${u.department}` : ''}</p>
            <p className="muted small">{u.email}{u.contact_number ? ` \u00b7 ${u.contact_number}` : ''}{u.manager ? ` \u00b7 reports to ${u.manager}` : ''}</p>
          </div>
          <div className="jr-hero-stats">
            <span><b>{fmt(j.joined_on)}</b>Joined</span>
            <span><b>{months == null ? '\u2014' : tenure(months)}</b>{left ? 'Was with us' : 'With us'}</span>
            <span><b>{d.projects.length}</b>Projects</span>
            <span><b>{d.attendance.days}</b>Days present</span>
          </div>
        </header>
        {error && <div className="alert error" role="alert">{error}</div>}
        <p className="jr-moved">Onboarding, exit, documents and assets are now in <a href="#/elm">Employee Lifecycle</a>.</p>
        <div className="segmented" role="tablist">
          {tabs.map(([k, l]) => <button key={k} type="button" role="tab" aria-selected={tab === k} className={tab === k ? 'on' : ''} onClick={() => setTab(k)}>{l}</button>)}
        </div>
        {tab === 'story' && <Story d={d} onAdd={(body) => run(() => api.journeyEvent(id, body), 'Added to the story')} canSeeSalary={canSeeSalary} />}
        {tab === 'projects' && <Projects d={d} />}
        {tab === 'salary' && canSeeSalary && <Salary d={d} />}
      </div>
    </Drawer>
  )
}

function Story({ d, onAdd, canSeeSalary }) {
  const [form, setForm] = useState(null)
  // the story: events plus the start and end of every project
  const items = [...d.events.map((e) => ({ date: e.date, kind: e.kind, title: e.title, detail: e.detail, by: e.by }))]
  d.projects.forEach((p) => {
    items.push({ date: p.from, kind: 'START', title: `Started on ${p.project}`, detail: `${p.client}${p.role ? ` \u00b7 ${p.role.replace('_', ' ').toLowerCase()}` : ''}` })
    if (p.to) items.push({ date: p.to, kind: 'END', title: `Left ${p.project}`, detail: `${p.months} months on this project` })
  })
  items.sort((a, b) => String(b.date).localeCompare(String(a.date)))
  const a = d.attendance
  return (
    <div className="jr-story">
      <div className="jr-facts">
        <div><b>{a.days}</b><span>days present</span></div>
        <div><b>{Math.round(Number(a.minutes) / 60)}</b><span>hours worked</span></div>
        <div><b>{d.roster.shifts || 0}</b><span>roster shifts</span></div>
        <div><b>{d.roster.leave || 0}</b><span>leave days</span></div>
        <div><b>{d.tickets.assigned}</b><span>tickets handled</span></div>
        <div><b>{fmt(a.first_day)}</b><span>first punch</span></div>
      </div>
      <div className="jr-story-head">
        <h3>Timeline</h3>
        <button type="button" className="btn small" onClick={() => setForm(form ? null : { date: today(), kind: 'NOTE', title: '', detail: '' })}>+ Add to the story</button>
      </div>
      {form && (
        <form className="jr-form" onSubmit={async (e) => { e.preventDefault(); if (await onAdd(form)) setForm(null) }}>
          <Field label="Date"><input type="date" value={form.date} onChange={(e) => setForm({ ...form, date: e.target.value })} required /></Field>
          <Field label="What happened"><select value={form.kind} onChange={(e) => setForm({ ...form, kind: e.target.value })}>{EVENT_KINDS.filter(([k]) => k !== 'SALARY' || canSeeSalary).map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select></Field>
          <Field label="Title"><input value={form.title} maxLength={200} onChange={(e) => setForm({ ...form, title: e.target.value })} placeholder="Promoted to Team Leader" required /></Field>
          <Field label="Details"><input value={form.detail} maxLength={1000} onChange={(e) => setForm({ ...form, detail: e.target.value })} /></Field>
          <button type="submit" className="btn primary">Add</button>
        </form>
      )}
      <ol className="jr-timeline">
        {items.map((it, i) => (
          <li key={i} className={`k-${it.kind}`}>
            <span className="jr-dot">{KIND_ICON[it.kind] || '\u2022'}</span>
            <div>
              <p><b>{it.title}</b> <span className="muted small">{fmt(it.date)}</span></p>
              {it.detail && <p className="muted small">{it.detail}{it.by ? ` \u00b7 by ${it.by}` : ''}</p>}
            </div>
          </li>
        ))}
        {!items.length && <li className="muted">Nothing yet.</li>}
      </ol>
    </div>
  )
}

function Projects({ d }) {
  const all = d.projects
  if (!all.length) return <p className="muted">Never on a project.</p>
  const start = Math.min(...all.map((p) => new Date(p.from).getTime()))
  const end = Math.max(...all.map((p) => new Date(p.to || today()).getTime()))
  const span = Math.max(1, end - start)
  const total = all.reduce((s, p) => s + p.months, 0)
  return (
    <div className="jr-projects">
      <p className="muted small">{Math.round(total * 10) / 10} project-months in total. Bars show when each project ran for this person.</p>
      <ul className="jr-gantt">
        {all.map((p, i) => (
          <li key={i}>
            <span className="jr-g-name"><b>{p.project}</b><small>{p.client}</small></span>
            <span className="jr-g-track">
              <span className={`jr-g-bar${p.current ? ' now' : ''}`} style={{ left: `${((new Date(p.from).getTime() - start) / span) * 100}%`, width: `${Math.max(1.5, ((new Date(p.to || today()).getTime() - new Date(p.from).getTime()) / span) * 100)}%` }} />
            </span>
            <span className="jr-g-dates">{fmt(p.from)} {'\u2192'} {p.current ? 'now' : fmt(p.to)}<b>{p.months} months</b></span>
          </li>
        ))}
      </ul>
    </div>
  )
}

function Salary({ d }) {
  const inr = (v) => `\u20b9${Math.round(Number(v)).toLocaleString('en-IN')}`
  return (
    <div className="jr-salary">
      <h3>Salary history (from PCM)</h3>
      <table className="table compact">
        <thead><tr><th scope="col">From</th><th scope="col" className="num">CTC / month</th><th scope="col" className="num">LPA</th><th scope="col" className="num">Extras / month</th><th scope="col">Note</th></tr></thead>
        <tbody>
          {(d.salary || []).map((s, i) => (
            <tr key={i}><td>{fmt(s.from)}</td><td className="num">{inr(s.monthlyCtc)}</td><td className="num">{(Number(s.monthlyCtc) * 12 / 1e5).toFixed(2)}</td><td className="num">{inr(s.extra)}</td><td className="small muted">{s.note || ''}</td></tr>
          ))}
          {!(d.salary || []).length && <tr><td colSpan={5} className="muted">No salary in PCM yet (PCM &gt; People &amp; salaries).</td></tr>}
        </tbody>
      </table>
      {(d.offers || []).length > 0 && (
        <>
          <h3>Offers</h3>
          <ul className="jr-offers">{d.offers.map((o) => <li key={o.id}><b>{inr(o.annualCtc)}</b> a year {'\u00b7'} in-hand {inr(o.inHand)} / month {'\u00b7'} {o.status.toLowerCase()} {'\u00b7'} {fmt(o.at)}</li>)}</ul>
        </>
      )}
    </div>
  )
}
