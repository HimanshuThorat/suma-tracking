import { useCallback, useEffect, useState } from 'react'
import { api } from '../api.js'
import { Confirm, Drawer, Field, PageHead, Toast } from '../components.jsx'
import { Avatar, PhotoPicker } from '../photo.jsx'
import '../styles/elm.css'

// Step 50: Employee Lifecycle (ELM) - onboarding, the full employee record, and offboarding.
// Who: Super Admin, and roles given "Employee lifecycle" (EMPLOYEE_LIFECYCLE) in the Permission matrix.
// Salary, bank and documents: Super Admin, and roles given EMPLOYEE_SENSITIVE.
// A new employee stays in "Onboarding": they cannot sign in and cannot be put on a project
// until somebody presses "Complete onboarding". Only the Super Admin can change an Employee ID or put someone on a project here.
// Where to change later: the checklist items are ONBOARD and OFFBOARD below (add or rename freely; old ticks stay saved).

const ONBOARD = [
  ['offer', 'Offer letter shared and accepted'], ['offerSigned', 'Signed offer letter received'], ['agreement', 'Employment agreement and NDA signed'],
  ['personal', 'Personal details filled'], ['kyc', 'Aadhaar and PAN collected'], ['education', 'Education and previous job documents collected'],
  ['bank', 'Bank details collected'], ['salary', 'Salary structure entered'], ['empId', 'Employee ID given'],
  ['email', 'Company email created'], ['suma', 'Suma Tracking account ready (password given)'], ['team', 'Role, department and team given'],
  ['shift', 'Shift and weekly off set'], ['assets', 'Laptop and other assets issued'], ['induction', 'Induction and company policies explained'],
  ['manager', 'Introduced to reporting manager and team leader'],
]
const OFFBOARD = [
  ['letter', 'Resignation / exit letter received'], ['approved', 'Exit approved'], ['notice', 'Notice period decided'],
  ['kt', 'Knowledge transfer done'], ['handover', 'Tickets and work handed over'], ['client', 'Client handover done'],
  ['laptop', 'Laptop returned'], ['otherAssets', 'ID card and other assets returned'], ['email', 'Company email disabled'],
  ['suma', 'Suma Tracking access removed'], ['vpn', 'VPN and client system access removed'], ['interview', 'Exit interview done'],
  ['leave', 'Leave balance checked'], ['fnfCalc', 'Final settlement calculated'], ['fnfPaid', 'Final settlement paid'],
  ['relieving', 'Relieving letter given'], ['experience', 'Experience letter given'], ['closed', 'Employee record closed'],
]
const ACCESS = [
  ['email', 'Company email'], ['suma', 'Suma Tracking login'], ['sessions', 'Signed-in sessions'], ['devices', 'Trusted devices'],
  ['projects', 'Project assignments'], ['vpn', 'VPN'], ['clientSystems', 'Client systems'], ['drives', 'Shared drives and tools'],
]
const EMP_TYPES = [['FULL_TIME', 'Full time'], ['PART_TIME', 'Part time'], ['CONTRACT', 'Contract'], ['INTERN', 'Intern'], ['CONSULTANT', 'Consultant']]
const LOCATIONS = [['OFFICE', 'Office'], ['REMOTE', 'Remote'], ['HYBRID', 'Hybrid']]
const GENDERS = [['', 'Choose'], ['Male', 'Male'], ['Female', 'Female'], ['Other', 'Other'], ['Prefer not to say', 'Prefer not to say']]
const DOC_TYPES = [['AADHAAR', 'Aadhaar card'], ['PAN', 'PAN card'], ['PASSPORT', 'Passport'], ['DRIVING_LICENCE', 'Driving licence'], ['RESUME', 'Resume'],
  ['EDUCATION', 'Education certificate'], ['PREVIOUS_EMPLOYMENT', 'Previous job documents'], ['PHOTO', 'Photograph'], ['OFFER_LETTER', 'Signed offer letter'],
  ['AGREEMENT', 'Employment agreement'], ['RELIEVING_LETTER', 'Relieving letter'], ['OTHER', 'Other']]
const ASSET_TYPES = ['Laptop', 'Desktop', 'Monitor', 'Headset', 'Mouse', 'Keyboard', 'Mobile', 'SIM card', 'ID card', 'Access card', 'Data card', 'Other']
const ASSET_STATUS = [['ASSIGNED', 'Assigned'], ['RETURNED', 'Returned'], ['PENDING', 'Return pending'], ['MISSING', 'Missing'], ['DAMAGED', 'Damaged']]
const CONDITIONS = ['', 'New', 'Good', 'Fair', 'Damaged']
const EXIT_TYPES = [['RESIGNATION', 'Resignation'], ['TERMINATION', 'Termination'], ['CONTRACT_COMPLETED', 'Contract completed'], ['RETIREMENT', 'Retirement'],
  ['ABSCONDING', 'Absconding'], ['MUTUAL_SEPARATION', 'Mutual separation'], ['INTERNAL_TRANSFER', 'Internal transfer (not leaving Suma Soft)']]
const SERVED = [['', 'Not decided'], ['FULL', 'Full'], ['PARTIAL', 'Partial'], ['WAIVED', 'Waived']]
const DAYS = ['MON', 'TUE', 'WED', 'THU', 'FRI', 'SAT', 'SUN']
const STAGE = { ONBOARDING: ['Onboarding', 'onb'], OFFBOARDING: ['Offboarding', 'off'], ACTIVE: ['Active', 'act'], INACTIVE: ['Left / inactive', 'left'] }

const ZONE = 'Asia/Kolkata'
function today() {
  return new Intl.DateTimeFormat('en-CA', { timeZone: ZONE }).format(new Date())
}
function fmt(d) {
  if (!d) return '\u2014'
  return new Intl.DateTimeFormat('en-IN', { day: '2-digit', month: 'short', year: 'numeric', timeZone: 'UTC' }).format(new Date(`${String(d).slice(0, 10)}T00:00:00Z`))
}
function rupees(n) {
  return `\u20b9 ${Number(n || 0).toLocaleString('en-IN', { maximumFractionDigits: 2 })}`
}
function parse(json) {
  try { return JSON.parse(json || '{}') || {} } catch { return {} }
}
function count(json, list) {
  const v = parse(json)
  return list.filter(([k]) => v[k]).length
}
function v(x) {
  return x == null ? '' : String(x)
}
function num(x) {
  return x === '' || x == null ? null : Number(x)
}
function label(list, k) {
  const f = list.find(([a]) => a === k)
  return f ? f[1] : (k || '\u2014')
}

export default function ElmPage({ user }) {
  const [data, setData] = useState(null)
  const [opts, setOpts] = useState(null)
  const [q, setQ] = useState('')
  const [filter, setFilter] = useState('ALL')
  const [open, setOpen] = useState(null)
  const [adding, setAdding] = useState(false)
  const [toast, setToast] = useState('')
  const [error, setError] = useState('')
  const load = useCallback(() => api.elmList(q.trim() || null, filter).then((d) => { setData(d); setError('') }).catch((e) => setError(e.message)), [q, filter])
  useEffect(() => {
    const t = setTimeout(load, q ? 300 : 0)
    return () => clearTimeout(t)
  }, [load, q])
  useEffect(() => { api.elmOptions().then(setOpts).catch(() => setOpts({ roles: [], managers: [], clients: [], projects: [] })) }, [])
  const s = data ? data.summary : null
  const tiles = [['ALL', 'Total employees', s && s.total, ''], ['ACTIVE', 'Active', s && s.active, 'act'], ['ONBOARDING', 'Onboarding', s && s.onboarding, 'onb'],
    ['OFFBOARDING', 'Offboarding', s && s.offboarding, 'off'], ['INACTIVE', 'Left / inactive', s && s.inactive, 'left']]

  return (
    <div className="page elm">
      <PageHead title="Employee Lifecycle" text="Add a new employee, fill every detail, finish onboarding, and handle the exit. A new employee is seen in projects only after onboarding is complete.">
        <button type="button" className="btn primary" onClick={() => setAdding(true)}>+ Add employee</button>
      </PageHead>
      {error && <div className="alert error" role="alert">{error}</div>}
      {opts && opts.dataKeyReady === false && (
        <div className="alert warn" role="status">The data key is not loaded, so bank account numbers cannot be saved yet. Start Suma Tracking with the Step 50 start script once.</div>
      )}
      <div className="elm-tiles">
        {tiles.map(([k, l, n, c]) => (
          <button key={k} type="button" className={`elm-tile ${c}${filter === k ? ' on' : ''}`} onClick={() => setFilter(k)} aria-pressed={filter === k}>
            <b>{n == null ? '\u2014' : n}</b><span>{l}</span>
          </button>
        ))}
      </div>
      <div className="elm-bar">
        <input className="search" placeholder="Search name, Employee ID, email or department" value={q} onChange={(e) => setQ(e.target.value)} aria-label="Search employees" />
      </div>
      {!data && !error && <p className="muted">Loading...</p>}
      {data && (
        <div className="table-wrap">
          <table className="table elm-table">
            <thead>
              <tr><th>Employee</th><th>Employee ID</th><th>Department</th><th>Joined</th><th>Stage</th><th>Progress</th></tr>
            </thead>
            <tbody>
              {data.people.map((p) => {
                const [sl, sc] = STAGE[p.stage] || [p.stage, '']
                const onb = count(p.onboarding, ONBOARD)
                const off = count(p.exit_checklist, OFFBOARD)
                return (
                  <tr key={p.id} className="click" onClick={() => setOpen(p.id)} tabIndex={0} onKeyDown={(e) => { if (e.key === 'Enter') setOpen(p.id) }}>
                    <td>
                      <span className="elm-who">
                        {p.has_photo ? <Avatar userId={p.id} name={p.full_name} className="elm-avatar" /> : <span className="elm-avatar">{(p.full_name || '?').split(/\s+/).slice(0, 2).map((w) => w[0]).join('').toUpperCase()}</span>}
                        <span><b>{p.full_name}</b><small>{p.designation || p.role_name}{p.email ? ` \u00b7 ${p.email}` : ''}</small></span>
                      </span>
                    </td>
                    <td className="mono">{p.employee_code}</td>
                    <td>{p.department || '\u2014'}</td>
                    <td>{fmt(p.date_of_joining)}</td>
                    <td><span className={`elm-pill ${sc}`}>{sl}</span></td>
                    <td>
                      {p.stage === 'ONBOARDING' && <Bar n={onb} of={ONBOARD.length} text="onboarding" />}
                      {p.stage === 'OFFBOARDING' && <Bar n={off} of={OFFBOARD.length} text={`exit${p.last_working_date ? `, last day ${fmt(p.last_working_date)}` : ''}`} warn />}
                      {p.stage === 'ACTIVE' && <span className="muted small">Working</span>}
                      {p.stage === 'INACTIVE' && <span className="muted small">Record kept</span>}
                    </td>
                  </tr>
                )
              })}
              {!data.people.length && <tr><td colSpan={6} className="muted">Nobody here.</td></tr>}
            </tbody>
          </table>
        </div>
      )}
      {adding && opts && (
        <AddEmployee opts={opts} superAdmin={data && data.superAdmin} onClose={() => setAdding(false)}
          onDone={(d) => { setAdding(false); setToast(`${d.user.full_name} added. Fill the details and finish onboarding.`); load(); setOpen(d.user.id) }} />
      )}
      {open && <Person id={open} me={user} opts={opts || { roles: [], managers: [], clients: [], projects: [] }} onClose={() => setOpen(null)} onChanged={(m) => { setToast(m); load() }} />}
      <Toast text={toast} onDone={() => setToast('')} />
    </div>
  )
}

function Bar({ n, of, text, warn }) {
  return (
    <span className={`elm-bar-mini${warn ? ' warn' : ''}`}>
      <i style={{ width: `${(n / of) * 100}%` }} />
      <em>{n}/{of} {text}</em>
    </span>
  )
}

function AddEmployee({ opts, superAdmin, onClose, onDone }) {
  const [f, setF] = useState({ employeeCode: '', firstName: '', middleName: '', lastName: '', email: '', roleCode: 'L1_SUPPORT', department: '', designation: '', dateOfJoining: today(), employmentType: 'FULL_TIME', reportingManagerId: '' })
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const set = (k) => (e) => setF({ ...f, [k]: e.target.value })
  const roles = (opts.roles || []).filter((r) => superAdmin || r.code !== 'SUPER_ADMIN')
  async function save(e) {
    e.preventDefault()
    setError('')
    setBusy(true)
    try {
      onDone(await api.elmCreate({ ...f, reportingManagerId: f.reportingManagerId ? Number(f.reportingManagerId) : null }))
    } catch (err) {
      setError(err.message)
    } finally {
      setBusy(false)
    }
  }
  return (
    <Drawer title="Add employee (start onboarding)" onClose={onClose}
      footer={<><button type="button" className="btn" onClick={onClose}>Cancel</button><button type="submit" form="elm-add" className="btn primary" disabled={busy}>{busy ? 'Adding...' : 'Add and start onboarding'}</button></>}>
      <form id="elm-add" className="elm-form" onSubmit={save}>
        <p className="muted small">The employee is saved in <b>Onboarding</b>. They cannot sign in and cannot be put on a project until you press <b>Complete onboarding</b>. Every Employee ID must be different.</p>
        <Field label="Employee ID *" hint="Example: SS1045. Must be unique."><input value={f.employeeCode} onChange={set('employeeCode')} required maxLength={30} /></Field>
        <div className="elm-grid3">
          <Field label="First name *"><input value={f.firstName} onChange={set('firstName')} required maxLength={60} /></Field>
          <Field label="Middle name"><input value={f.middleName} onChange={set('middleName')} maxLength={60} /></Field>
          <Field label="Last name *"><input value={f.lastName} onChange={set('lastName')} required maxLength={60} /></Field>
        </div>
        <Field label="Official email (login) *" hint="This is the email they will sign in with"><input type="email" value={f.email} onChange={set('email')} required maxLength={150} /></Field>
        <div className="elm-grid2">
          <Field label="Suma Tracking role *">
            <select value={f.roleCode} onChange={set('roleCode')}>{roles.map((r) => <option key={r.code} value={r.code}>{r.name}</option>)}</select>
          </Field>
          <Field label="Employment type"><select value={f.employmentType} onChange={set('employmentType')}>{EMP_TYPES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select></Field>
          <Field label="Department"><input value={f.department} onChange={set('department')} maxLength={100} /></Field>
          <Field label="Designation"><input value={f.designation} onChange={set('designation')} maxLength={100} /></Field>
          <Field label="Date of joining *"><input type="date" value={f.dateOfJoining} onChange={set('dateOfJoining')} required /></Field>
          <Field label="Reporting manager">
            <select value={f.reportingManagerId} onChange={set('reportingManagerId')}>
              <option value="">Nobody yet</option>
              {(opts.managers || []).map((m) => <option key={m.id} value={m.id}>{m.name} ({m.code})</option>)}
            </select>
          </Field>
        </div>
        {error && <div className="alert error" role="alert">{error}</div>}
      </form>
    </Drawer>
  )
}

function Person({ id, me, opts, onClose, onChanged }) {
  const [d, setD] = useState(null)
  const [tab, setTab] = useState('personal')
  const [error, setError] = useState('')
  const [ask, setAsk] = useState(null)
  const [busy, setBusy] = useState(false)
  const load = useCallback(() => api.elmPerson(id).then(setD).catch((e) => setError(e.message)), [id])
  useEffect(() => { load() }, [load])
  async function run(fn, msg) {
    setError('')
    setBusy(true)
    try {
      const r = await fn()
      if (r && r.user) setD(r)
      onChanged(msg)
      return true
    } catch (e) {
      setError(e.message)
      return false
    } finally {
      setBusy(false)
    }
  }
  if (!d) return <Drawer title="Loading..." onClose={onClose} wide>{error ? <div className="alert error">{error}</div> : <p className="muted">Loading...</p>}</Drawer>
  const u = d.user
  const p = d.profile || {}
  const openExit = (d.exits || []).find((x) => x.status === 'IN_PROGRESS')
  const stage = u.status === 'ONBOARDING' ? 'ONBOARDING' : openExit ? 'OFFBOARDING' : u.status === 'ACTIVE' ? 'ACTIVE' : 'INACTIVE'
  const [sl, sc] = STAGE[stage]
  const onb = count(p.onboarding, ONBOARD)
  const tabs = [['personal', 'Personal'], ['employment', 'Employment'], ['access', 'Work & access']]
  if (d.canSensitive) tabs.push(['salary', 'Salary & bank'], ['documents', `Documents (${(d.documents || []).length})`])
  tabs.push(['assets', `Assets (${(d.assets || []).length})`], ['onboarding', `Onboarding ${onb}/${ONBOARD.length}`], ['projects', `Projects (${d.projects.length})`],
    ['offboarding', openExit ? 'Offboarding (open)' : 'Offboarding'])
  const save = (part, msg) => (body) => run(() => api.elmSave(id, part, body), msg)

  return (
    <Drawer title={u.full_name} onClose={onClose} wide>
      <div className="elm-person">
        <header className="elm-hero">
          <Avatar userId={u.id} name={u.full_name} className="photo-big" />
          <div className="elm-hero-main">
            <h2>{u.full_name} <span className={`elm-pill ${sc}`}>{sl}</span></h2>
            <p><span className="mono">{u.employee_code}</span> {'\u00b7'} {u.designation || u.role_name}{u.department ? ` \u00b7 ${u.department}` : ''}</p>
            <p className="muted small">{u.email}{u.manager_name ? ` \u00b7 reports to ${u.manager_name}` : ''} {'\u00b7'} joined {fmt(p.date_of_joining)}</p>
          </div>
          <div className="elm-hero-actions">
            {stage === 'ONBOARDING' && <button type="button" className="btn primary" disabled={busy} onClick={() => setAsk('complete')}>Complete onboarding</button>}
            {stage === 'ACTIVE' && d.superAdmin && <button type="button" className="btn" onClick={() => setTab('projects')}>Assign project</button>}
            {stage === 'ACTIVE' && <button type="button" className="btn" onClick={() => setTab('offboarding')}>Start offboarding</button>}
          </div>
        </header>
        {stage === 'ONBOARDING' && (
          <div className="alert warn small" role="status">
            Onboarding: {onb} of {ONBOARD.length} checklist items done. Until you press <b>Complete onboarding</b>, {u.full_name.split(' ')[0]} cannot sign in and is not shown in projects.
          </div>
        )}
        {error && <div className="alert error" role="alert">{error}</div>}
        <div className="segmented elm-tabs" role="tablist">
          {tabs.map(([k, l]) => <button key={k} type="button" role="tab" aria-selected={tab === k} className={tab === k ? 'on' : ''} onClick={() => setTab(k)}>{l}</button>)}
        </div>
        {tab === 'personal' && <Personal d={d} onSave={save('personal', 'Personal details saved')} onMsg={onChanged} />}
        {tab === 'employment' && <Employment d={d} opts={opts} onSave={save('employment', 'Employment details saved')} />}
        {tab === 'access' && <WorkAccess d={d} onSave={save('access', 'Work and access saved')} />}
        {tab === 'salary' && d.canSensitive && <Salary d={d} id={id} onSave={save('salary', 'Salary and bank saved')} />}
        {tab === 'documents' && d.canSensitive && <Documents d={d} id={id} run={run} />}
        {tab === 'assets' && <Assets d={d} onSave={(body) => run(() => api.elmAsset(id, body), 'Asset saved')} />}
        {tab === 'onboarding' && <OnboardingTab d={d} onSave={save('onboarding', 'Onboarding checklist saved')} onComplete={() => setAsk('complete')} />}
        {tab === 'projects' && <Projects d={d} opts={opts} stage={stage} onAssign={(body) => run(() => api.elmAssign(id, body), 'Put on the project')} />}
        {tab === 'offboarding' && <Offboarding d={d} me={me} openExit={openExit} stage={stage} run={run} id={id} />}
      </div>
      {ask === 'complete' && (
        <Confirm title="Complete onboarding?" confirmLabel="Yes, complete onboarding" busy={busy}
          message={`${u.full_name} becomes Active: they can sign in (give the first password in Team Management > Reset password) and the Super Admin can put them on projects.${onb < ONBOARD.length ? ` Note: only ${onb} of ${ONBOARD.length} checklist items are ticked.` : ''}`}
          onCancel={() => setAsk(null)}
          onConfirm={async () => { if (await run(() => api.elmCompleteOnboarding(id), `${u.full_name} is now Active`)) setAsk(null) }} />
      )}
    </Drawer>
  )
}

function useForm(init) {
  const [f, setF] = useState(init)
  const set = (k) => (e) => { const val = e.target.type === 'checkbox' ? e.target.checked : e.target.value; setF((o) => ({ ...o, [k]: val })) }
  return [f, setF, set]
}

function Personal({ d, onSave, onMsg }) {
  const p = d.profile || {}
  const [f, , set] = useForm({
    firstName: v(p.first_name), middleName: v(p.middle_name), lastName: v(p.last_name), dateOfBirth: v(p.date_of_birth), gender: v(p.gender),
    personalEmail: v(p.personal_email), mobile: v(p.mobile || d.user.contact_number), alternateMobile: v(p.alternate_mobile), currentAddress: v(p.current_address),
    permanentAddress: v(p.permanent_address), emergencyName: v(p.emergency_name), emergencyNumber: v(p.emergency_number), emergencyRelation: v(p.emergency_relation),
  })
  const [same, setSame] = useState(false)
  return (
    <form className="elm-form" onSubmit={(e) => { e.preventDefault(); onSave({ ...f, permanentAddress: same ? f.currentAddress : f.permanentAddress }) }}>
      <h3>A. Personal information</h3>
      <PhotoPicker userId={d.user.id} name={d.user.full_name} onMessage={onMsg} />
      <div className="elm-grid3">
        <Field label="First name *"><input value={f.firstName} onChange={set('firstName')} required maxLength={60} /></Field>
        <Field label="Middle name"><input value={f.middleName} onChange={set('middleName')} maxLength={60} /></Field>
        <Field label="Last name *"><input value={f.lastName} onChange={set('lastName')} required maxLength={60} /></Field>
        <Field label="Date of birth"><input type="date" value={f.dateOfBirth} onChange={set('dateOfBirth')} /></Field>
        <Field label="Gender"><select value={f.gender} onChange={set('gender')}>{GENDERS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select></Field>
        <Field label="Personal email"><input type="email" value={f.personalEmail} onChange={set('personalEmail')} maxLength={150} /></Field>
        <Field label="Mobile number"><input value={f.mobile} onChange={set('mobile')} maxLength={20} inputMode="tel" /></Field>
        <Field label="Alternate mobile"><input value={f.alternateMobile} onChange={set('alternateMobile')} maxLength={20} inputMode="tel" /></Field>
      </div>
      <Field label="Current address"><textarea rows={2} value={f.currentAddress} onChange={set('currentAddress')} maxLength={500} /></Field>
      <label className="elm-check-inline"><input type="checkbox" checked={same} onChange={(e) => setSame(e.target.checked)} /> Permanent address is the same</label>
      {!same && <Field label="Permanent address"><textarea rows={2} value={f.permanentAddress} onChange={set('permanentAddress')} maxLength={500} /></Field>}
      <h3>Emergency contact</h3>
      <div className="elm-grid3">
        <Field label="Name"><input value={f.emergencyName} onChange={set('emergencyName')} maxLength={100} /></Field>
        <Field label="Number"><input value={f.emergencyNumber} onChange={set('emergencyNumber')} maxLength={20} inputMode="tel" /></Field>
        <Field label="Relation"><input value={f.emergencyRelation} onChange={set('emergencyRelation')} maxLength={40} placeholder="Father, wife..." /></Field>
      </div>
      <div className="elm-actions"><button type="submit" className="btn primary">Save personal details</button></div>
    </form>
  )
}

function Employment({ d, opts, onSave }) {
  const u = d.user
  const p = d.profile || {}
  const sa = d.superAdmin
  const [f, , set] = useForm({
    employeeCode: v(u.employee_code), email: v(u.email), department: v(u.department), designation: v(u.designation), roleCode: v(u.role_code),
    employmentType: v(p.employment_type) || 'FULL_TIME', dateOfJoining: v(p.date_of_joining), reportingManagerId: v(u.reporting_manager_id), teamLeaderId: v(p.team_leader_id),
    plannedClientId: v(p.planned_client_id), plannedProjectId: v(p.planned_project_id), workLocation: v(p.work_location) || 'OFFICE', probationMonths: v(p.probation_months),
    probationEnd: v(p.probation_end), confirmationDate: v(p.confirmation_date), grade: v(p.grade), noticeDays: v(p.notice_days),
  })
  const projects = (opts.projects || []).filter((x) => !f.plannedClientId || String(x.clientId) === String(f.plannedClientId))
  const people = (opts.managers || []).filter((m) => m.id !== u.id)
  function submit(e) {
    e.preventDefault()
    onSave({
      ...f, reportingManagerId: num(f.reportingManagerId), teamLeaderId: num(f.teamLeaderId), plannedClientId: num(f.plannedClientId), plannedProjectId: num(f.plannedProjectId),
      probationMonths: num(f.probationMonths), noticeDays: num(f.noticeDays),
    })
  }
  return (
    <form className="elm-form" onSubmit={submit}>
      <h3>B. Employment information</h3>
      <div className="elm-grid3">
        <Field label="Employee ID *" hint={sa ? 'Must be unique. Only the Super Admin can change it.' : 'Only the Super Admin can change the Employee ID.'}>
          <input value={f.employeeCode} onChange={set('employeeCode')} required maxLength={30} disabled={!sa} />
        </Field>
        <Field label="Official email (login) *"><input type="email" value={f.email} onChange={set('email')} required maxLength={150} /></Field>
        <Field label="Suma Tracking role" hint={sa ? '' : 'Only the Super Admin can change the role.'}>
          <select value={f.roleCode} onChange={set('roleCode')} disabled={!sa}>{(opts.roles || []).map((r) => <option key={r.code} value={r.code}>{r.name}</option>)}</select>
        </Field>
        <Field label="Department"><input value={f.department} onChange={set('department')} maxLength={100} /></Field>
        <Field label="Designation"><input value={f.designation} onChange={set('designation')} maxLength={100} /></Field>
        <Field label="Employment type"><select value={f.employmentType} onChange={set('employmentType')}>{EMP_TYPES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select></Field>
        <Field label="Date of joining *"><input type="date" value={f.dateOfJoining} onChange={set('dateOfJoining')} required /></Field>
        <Field label="Reporting manager">
          <select value={f.reportingManagerId} onChange={set('reportingManagerId')}><option value="">Nobody</option>{people.map((m) => <option key={m.id} value={m.id}>{m.name}</option>)}</select>
        </Field>
        <Field label="Team leader">
          <select value={f.teamLeaderId} onChange={set('teamLeaderId')}><option value="">Nobody</option>{people.map((m) => <option key={m.id} value={m.id}>{m.name}</option>)}</select>
        </Field>
        <Field label="Planned client" hint="Only a plan. The real project is given in the Projects tab after onboarding.">
          <select value={f.plannedClientId} onChange={set('plannedClientId')}><option value="">Not decided</option>{(opts.clients || []).map((c) => <option key={c.id} value={c.id}>{c.name}</option>)}</select>
        </Field>
        <Field label="Planned project">
          <select value={f.plannedProjectId} onChange={set('plannedProjectId')}><option value="">Not decided</option>{projects.map((x) => <option key={x.id} value={x.id}>{x.name}</option>)}</select>
        </Field>
        <Field label="Work location"><select value={f.workLocation} onChange={set('workLocation')}>{LOCATIONS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select></Field>
        <Field label="Probation (months)"><input type="number" min="0" max="24" value={f.probationMonths} onChange={set('probationMonths')} /></Field>
        <Field label="Probation end date" hint="Left empty: worked out from joining date + months"><input type="date" value={f.probationEnd} onChange={set('probationEnd')} /></Field>
        <Field label="Confirmation date"><input type="date" value={f.confirmationDate} onChange={set('confirmationDate')} /></Field>
        <Field label="Grade / level"><input value={f.grade} onChange={set('grade')} maxLength={20} /></Field>
        <Field label="Notice period (days)"><input type="number" min="0" max="365" value={f.noticeDays} onChange={set('noticeDays')} /></Field>
      </div>
      <div className="elm-actions"><button type="submit" className="btn primary">Save employment details</button></div>
    </form>
  )
}

function WorkAccess({ d, onSave }) {
  const u = d.user
  const p = d.profile || {}
  const [f, setF, set] = useForm({
    companyEmailCreated: Boolean(p.company_email_created), systemAccount: Boolean(p.system_account), teamName: v(p.team_name),
    shiftStart: v(u.shift_start).slice(0, 5), shiftEnd: v(u.shift_end).slice(0, 5), weeklyOff: v(u.weekly_off) || 'SAT,SUN',
    attendanceTracking: p.attendance_tracking !== false, vpnAccess: Boolean(p.vpn_access), accessApproval: v(p.access_approval) || 'PENDING',
  })
  const off = f.weeklyOff ? f.weeklyOff.split(',') : []
  const toggleDay = (dd) => setF({ ...f, weeklyOff: DAYS.filter((x) => (x === dd ? !off.includes(x) : off.includes(x))).join(',') })
  return (
    <form className="elm-form" onSubmit={(e) => { e.preventDefault(); onSave(f) }}>
      <h3>E. Work and system access</h3>
      <div className="elm-checks">
        <label><input type="checkbox" checked={f.companyEmailCreated} onChange={set('companyEmailCreated')} /> Company email created</label>
        <label><input type="checkbox" checked={f.systemAccount} onChange={set('systemAccount')} /> System / Windows account created</label>
        <label><input type="checkbox" checked={f.attendanceTracking} onChange={set('attendanceTracking')} /> Attendance tracking on</label>
        <label><input type="checkbox" checked={f.vpnAccess} onChange={set('vpnAccess')} /> VPN access given</label>
      </div>
      <div className="elm-grid3">
        <Field label="Team name"><input value={f.teamName} onChange={set('teamName')} maxLength={100} /></Field>
        <Field label="Shift start"><input type="time" value={f.shiftStart} onChange={set('shiftStart')} /></Field>
        <Field label="Shift end"><input type="time" value={f.shiftEnd} onChange={set('shiftEnd')} /></Field>
      </div>
      <div className="field"><span>Weekly off</span>
        <div className="elm-days">{DAYS.map((x) => <button key={x} type="button" className={off.includes(x) ? 'on' : ''} onClick={() => toggleDay(x)} aria-pressed={off.includes(x)}>{x}</button>)}</div>
      </div>
      <Field label="Access approval" hint={d.superAdmin ? 'Only the Super Admin can approve.' : 'Waiting for the Super Admin to approve.'}>
        <select value={f.accessApproval} onChange={set('accessApproval')} disabled={!d.superAdmin}><option value="PENDING">Pending</option><option value="APPROVED">Approved</option></select>
      </Field>
      <p className="muted small">The Suma Tracking role and Employee ID are in the Employment tab. The laptop and other devices are in the Assets tab.</p>
      <div className="elm-actions"><button type="submit" className="btn primary">Save work and access</button></div>
    </form>
  )
}

function Salary({ d, id, onSave }) {
  const s = d.salary || {}
  const [f, , set] = useForm({
    basic: v(s.basic), hra: v(s.hra), specialAllowance: v(s.special_allowance), otherAllowances: v(s.other_allowances), pfDeduction: v(s.pf_deduction),
    professionalTax: v(s.professional_tax), otherDeductions: v(s.other_deductions), payCycle: v(s.pay_cycle) || 'MONTHLY', effectiveDate: v(s.effective_date),
    bankHolder: v(s.bank_holder), bankName: v(s.bank_name), accountNumber: '', ifsc: v(s.ifsc), alsoPcm: false, pcmExtraMonthly: '',
  })
  const [shown, setShown] = useState('')
  const [err, setErr] = useState('')
  const gross = ['basic', 'hra', 'specialAllowance', 'otherAllowances'].reduce((a, k) => a + Number(f[k] || 0), 0)
  const ded = ['pfDeduction', 'professionalTax', 'otherDeductions'].reduce((a, k) => a + Number(f[k] || 0), 0)
  const money = (k, l) => <Field label={l}><input type="number" min="0" step="0.01" value={f[k]} onChange={set(k)} /></Field>
  async function reveal() {
    setErr('')
    try { setShown((await api.elmAccount(id)).accountNumber) } catch (e) { setErr(e.message) }
  }
  function submit(e) {
    e.preventDefault()
    const body = { ...f, pcmExtraMonthly: num(f.pcmExtraMonthly) }
    ;['basic', 'hra', 'specialAllowance', 'otherAllowances', 'pfDeduction', 'professionalTax', 'otherDeductions'].forEach((k) => { body[k] = num(f[k]) || 0 })
    onSave(body)
  }
  return (
    <form className="elm-form" onSubmit={submit}>
      <h3>C. Salary and bank <span className="elm-lock">Restricted</span></h3>
      <p className="muted small">Only the Super Admin and people with "Employee salary, bank and documents" can see this. Amounts are never written in the activity log. The account number is locked (encrypted) in the database.</p>
      <div className="elm-grid4">
        {money('basic', 'Basic salary')}{money('hra', 'HRA')}{money('specialAllowance', 'Special allowance')}{money('otherAllowances', 'Other allowances')}
        {money('pfDeduction', 'PF deduction')}{money('professionalTax', 'Professional tax')}{money('otherDeductions', 'Other deductions')}
        <Field label="Pay cycle"><select value={f.payCycle} onChange={set('payCycle')}><option value="MONTHLY">Monthly</option><option value="WEEKLY">Weekly</option></select></Field>
      </div>
      <div className="elm-sum"><span>Gross <b>{rupees(gross)}</b></span><span>Deductions <b>{rupees(ded)}</b></span><span className="net">Net pay <b>{rupees(gross - ded)}</b></span><span>Yearly gross (CTC approx) <b>{rupees(gross * 12)}</b></span></div>
      <Field label="Salary effective from"><input type="date" value={f.effectiveDate} onChange={set('effectiveDate')} /></Field>
      <h3>Bank details</h3>
      <div className="elm-grid2">
        <Field label="Account holder name"><input value={f.bankHolder} onChange={set('bankHolder')} maxLength={100} /></Field>
        <Field label="Bank name"><input value={f.bankName} onChange={set('bankName')} maxLength={100} /></Field>
        <Field label="Account number" hint={s.has_account ? `Saved: ending ${s.account_last4}. Type a new number only to change it.` : 'Saved locked (encrypted).'}>
          <input value={f.accountNumber} onChange={set('accountNumber')} inputMode="numeric" autoComplete="off" maxLength={24} placeholder={s.has_account ? `XXXXXX${s.account_last4}` : ''} />
        </Field>
        <Field label="IFSC code" hint="Example: HDFC0001234"><input value={f.ifsc} onChange={set('ifsc')} maxLength={11} style={{ textTransform: 'uppercase' }} /></Field>
      </div>
      {s.has_account && (
        <div className="elm-reveal">
          {shown ? <span className="mono">{shown}</span> : <button type="button" className="btn small" onClick={reveal}>Show full account number</button>}
          <small className="muted">Showing it is written in the activity log.</small>
          {err && <span className="field-error">{err}</span>}
        </div>
      )}
      {d.dataKeyReady === false && <div className="alert warn small">The data key is not loaded, so a new account number cannot be saved. Restart with the Step 50 start script.</div>}
      <label className="elm-check-inline"><input type="checkbox" checked={f.alsoPcm} onChange={set('alsoPcm')} /> Also use this gross as the monthly cost in PCM (Project Cost)</label>
      {f.alsoPcm && <Field label="PCM extra monthly cost (laptop, seat...)"><input type="number" min="0" value={f.pcmExtraMonthly} onChange={set('pcmExtraMonthly')} /></Field>}
      <div className="elm-actions"><button type="submit" className="btn primary">Save salary and bank</button></div>
    </form>
  )
}

function Documents({ d, id, run }) {
  const [type, setType] = useState('AADHAAR')
  const [note, setNote] = useState('')
  const [file, setFile] = useState(null)
  const [key, setKey] = useState(0)
  const [ask, setAsk] = useState(null)
  const docs = d.documents || []
  const have = new Set(docs.map((x) => x.doc_type))
  async function upload(e) {
    e.preventDefault()
    if (!file) return
    if (await run(() => api.elmUpload(id, type, note, file), 'Document uploaded')) { setFile(null); setNote(''); setKey(key + 1) }
  }
  return (
    <div className="elm-form">
      <h3>D. Documents <span className="elm-lock">Restricted</span></h3>
      <div className="elm-doc-need">
        {DOC_TYPES.filter(([k]) => k !== 'OTHER' && k !== 'RELIEVING_LETTER').map(([k, l]) => <span key={k} className={have.has(k) ? 'ok' : ''}>{have.has(k) ? '\u2713 ' : ''}{l}</span>)}
      </div>
      <form className="elm-upload" onSubmit={upload}>
        <Field label="Document"><select value={type} onChange={(e) => setType(e.target.value)}>{DOC_TYPES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select></Field>
        <Field label="File (PDF, JPG, PNG, Word; up to 5 MB)"><input key={key} type="file" accept=".pdf,.jpg,.jpeg,.png,.doc,.docx" onChange={(e) => setFile(e.target.files[0] || null)} /></Field>
        <Field label="Note"><input value={note} onChange={(e) => setNote(e.target.value)} maxLength={300} placeholder="Example: front and back" /></Field>
        <div><button type="submit" className="btn primary" disabled={!file}>Upload</button></div>
      </form>
      <div className="table-wrap">
        <table className="table compact">
          <thead><tr><th>Document</th><th>File</th><th>Uploaded</th><th>Checked</th><th /></tr></thead>
          <tbody>
            {docs.map((x) => (
              <tr key={x.id}>
                <td>{label(DOC_TYPES, x.doc_type)}{x.note ? <small className="muted block">{x.note}</small> : null}</td>
                <td>{x.file_name} <small className="muted">({Math.ceil(x.size_bytes / 1024)} KB)</small></td>
                <td>{fmt(x.uploaded_at)}<small className="muted block">{x.uploaded_by}</small></td>
                <td>{x.verified ? <span className="tag ok">Checked by {x.verified_by}</span> : <button type="button" className="btn small" onClick={() => run(() => api.elmDocAction(x.id, 'verify'), 'Marked as checked')}>Mark checked</button>}</td>
                <td className="actions-col">
                  <button type="button" className="btn small" onClick={() => api.elmDownloadDoc(x.id, x.file_name).catch(() => {})}>Download</button>
                  <button type="button" className="btn small ghost" onClick={() => setAsk(x)}>Remove</button>
                </td>
              </tr>
            ))}
            {!docs.length && <tr><td colSpan={5} className="muted">No documents yet.</td></tr>}
          </tbody>
        </table>
      </div>
      {ask && <Confirm title="Remove this document?" message={`${ask.file_name} is hidden from the list. It is kept in the database (nothing is deleted for ever).`} confirmLabel="Remove" danger
        onCancel={() => setAsk(null)} onConfirm={async () => { await run(() => api.elmDocAction(ask.id, 'remove'), 'Document removed'); setAsk(null) }} />}
    </div>
  )
}

const NEW_ASSET = { id: null, assetType: 'Laptop', assetCode: '', brand: '', model: '', serialNumber: '', issueDate: today(), conditionIssued: 'Good', accessories: '', status: 'ASSIGNED', expectedReturn: '', returnedOn: '', conditionReturned: '', note: '' }

function Assets({ d, onSave }) {
  const [edit, setEdit] = useState(null)
  const list = d.assets || []
  function open(a) {
    setEdit(a ? {
      id: a.id, assetType: v(a.asset_type), assetCode: v(a.asset_code), brand: v(a.brand), model: v(a.model), serialNumber: v(a.serial_number), issueDate: v(a.issue_date),
      conditionIssued: v(a.condition_issued), accessories: v(a.accessories), status: v(a.status), expectedReturn: v(a.expected_return), returnedOn: v(a.returned_on),
      conditionReturned: v(a.condition_returned), note: v(a.note),
    } : { ...NEW_ASSET })
  }
  const set = (k) => (e) => setEdit({ ...edit, [k]: e.target.value })
  return (
    <div className="elm-form">
      <h3>F. Assets <button type="button" className="btn small" onClick={() => open(null)}>+ Give an asset</button></h3>
      <div className="table-wrap">
        <table className="table compact">
          <thead><tr><th>Asset</th><th>Asset ID / serial</th><th>Issued</th><th>Status</th><th /></tr></thead>
          <tbody>
            {list.map((a) => (
              <tr key={a.id}>
                <td><b>{a.asset_type}</b> <small className="muted">{[a.brand, a.model].filter(Boolean).join(' ')}</small>{a.accessories ? <small className="muted block">With: {a.accessories}</small> : null}</td>
                <td className="mono">{a.asset_code || '\u2014'}<small className="muted block">{a.serial_number}</small></td>
                <td>{fmt(a.issue_date)}<small className="muted block">{a.condition_issued}</small></td>
                <td><span className={`elm-pill ${a.status === 'ASSIGNED' ? 'act' : a.status === 'RETURNED' ? '' : 'off'}`}>{label(ASSET_STATUS, a.status)}</span>{a.returned_on ? <small className="muted block">Returned {fmt(a.returned_on)}</small> : null}</td>
                <td className="actions-col"><button type="button" className="btn small" onClick={() => open(a)}>Edit / return</button></td>
              </tr>
            ))}
            {!list.length && <tr><td colSpan={5} className="muted">No assets given yet.</td></tr>}
          </tbody>
        </table>
      </div>
      {edit && (
        <form className="elm-asset-form" onSubmit={async (e) => { e.preventDefault(); if (await onSave(edit)) setEdit(null) }}>
          <h4>{edit.id ? 'Edit asset' : 'Give an asset'}</h4>
          <div className="elm-grid3">
            <Field label="Asset type"><select value={edit.assetType} onChange={set('assetType')}>{ASSET_TYPES.map((x) => <option key={x}>{x}</option>)}</select></Field>
            <Field label="Asset ID"><input value={edit.assetCode} onChange={set('assetCode')} maxLength={50} placeholder="SS-LAP-0123" /></Field>
            <Field label="Serial number"><input value={edit.serialNumber} onChange={set('serialNumber')} maxLength={80} /></Field>
            <Field label="Brand"><input value={edit.brand} onChange={set('brand')} maxLength={60} /></Field>
            <Field label="Model"><input value={edit.model} onChange={set('model')} maxLength={80} /></Field>
            <Field label="Issue date"><input type="date" value={edit.issueDate} onChange={set('issueDate')} /></Field>
            <Field label="Condition when given"><select value={edit.conditionIssued} onChange={set('conditionIssued')}>{CONDITIONS.map((x) => <option key={x} value={x}>{x || 'Choose'}</option>)}</select></Field>
            <Field label="Accessories"><input value={edit.accessories} onChange={set('accessories')} maxLength={200} placeholder="Charger, bag, mouse" /></Field>
            <Field label="Status"><select value={edit.status} onChange={set('status')}>{ASSET_STATUS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select></Field>
            <Field label="Return expected on"><input type="date" value={edit.expectedReturn} onChange={set('expectedReturn')} /></Field>
            <Field label="Returned on"><input type="date" value={edit.returnedOn} onChange={set('returnedOn')} /></Field>
            <Field label="Condition when returned"><select value={edit.conditionReturned} onChange={set('conditionReturned')}>{CONDITIONS.map((x) => <option key={x} value={x}>{x || 'Choose'}</option>)}</select></Field>
          </div>
          <Field label="Note"><input value={edit.note} onChange={set('note')} maxLength={300} /></Field>
          <div className="elm-actions"><button type="button" className="btn" onClick={() => setEdit(null)}>Cancel</button><button type="submit" className="btn primary">Save asset</button></div>
        </form>
      )}
    </div>
  )
}

function Checklist({ list, value, onChange, disabled }) {
  const val = parse(value)
  const n = list.filter(([k]) => val[k]).length
  return (
    <div className="elm-check">
      <div className="elm-progress"><i style={{ width: `${(n / list.length) * 100}%` }} /><em>{n} of {list.length} done</em></div>
      <ul>
        {list.map(([k, l], i) => (
          <li key={k}>
            <label className={val[k] ? 'done' : ''}>
              <input type="checkbox" disabled={disabled} checked={Boolean(val[k])} onChange={(e) => onChange(JSON.stringify({ ...val, [k]: e.target.checked ? today() : false }))} />
              <span><em>{i + 1}.</em> {l}</span>
              {val[k] && typeof val[k] === 'string' && <small>{fmt(val[k])}</small>}
            </label>
          </li>
        ))}
      </ul>
    </div>
  )
}

function OnboardingTab({ d, onSave, onComplete }) {
  const p = d.profile || {}
  const [c, setC] = useState(p.onboarding || '{}')
  const doneAll = p.onboarding_status === 'DONE'
  return (
    <div className="elm-form">
      <h3>G. Onboarding checklist</h3>
      {doneAll && <div className="alert ok small">Onboarding completed {p.onboarded_at ? `on ${fmt(p.onboarded_at)}` : ''}{p.onboarded_by ? ` by ${p.onboarded_by}` : ''}.</div>}
      <Checklist list={ONBOARD} value={c} onChange={setC} />
      <div className="elm-actions">
        <button type="button" className="btn" onClick={() => onSave({ checklist: c })}>Save checklist</button>
        {d.user.status === 'ONBOARDING' && <button type="button" className="btn primary" onClick={async () => { await onSave({ checklist: c }); onComplete() }}>Save and complete onboarding</button>}
      </div>
    </div>
  )
}

function Projects({ d, opts, stage, onAssign }) {
  const [f, setF] = useState({ projectId: v(d.profile && d.profile.planned_project_id), projectRole: 'MEMBER', supportLevel: 'L1' })
  const mine = new Set(d.projects.map((x) => x.projectId))
  return (
    <div className="elm-form">
      <h3>Projects now</h3>
      {d.projects.length ? (
        <ul className="elm-projects">{d.projects.map((x) => <li key={x.projectId}><b>{x.project}</b> <span className="muted">{x.client}</span> <span className="tag">{x.projectRole === 'MEMBER' ? x.supportLevel : x.projectRole === 'TEAM_LEADER' ? 'Team Leader' : 'Project Manager'}</span></li>)}</ul>
      ) : <p className="muted">Not on any project.</p>}
      <h3>Put on a project</h3>
      {stage === 'ONBOARDING' && <div className="alert warn small">First press <b>Complete onboarding</b>. An employee in onboarding cannot be put on a project.</div>}
      {stage !== 'ONBOARDING' && !d.superAdmin && <p className="muted">Only the Super Admin can put an employee on a project from here.</p>}
      {stage === 'ACTIVE' && d.superAdmin && (
        <form className="elm-assign" onSubmit={async (e) => { e.preventDefault(); if (f.projectId) await onAssign({ projectId: Number(f.projectId), projectRole: f.projectRole, supportLevel: f.projectRole === 'MEMBER' ? f.supportLevel : null }) }}>
          <Field label="Project"><select value={f.projectId} onChange={(e) => setF({ ...f, projectId: e.target.value })} required>
            <option value="">Choose a project</option>
            {(opts.projects || []).filter((x) => !mine.has(x.id)).map((x) => <option key={x.id} value={x.id}>{x.name}</option>)}
          </select></Field>
          <Field label="Role in project"><select value={f.projectRole} onChange={(e) => setF({ ...f, projectRole: e.target.value })}>
            <option value="MEMBER">Member</option><option value="TEAM_LEADER">Team Leader</option><option value="PROJECT_MANAGER">Project Manager</option>
          </select></Field>
          {f.projectRole === 'MEMBER' && <Field label="Support level"><select value={f.supportLevel} onChange={(e) => setF({ ...f, supportLevel: e.target.value })}><option>L1</option><option>L2</option><option>L3</option></select></Field>}
          <div><button type="submit" className="btn primary">Assign project</button></div>
        </form>
      )}
    </div>
  )
}

function Offboarding({ d, me, openExit, stage, run, id }) {
  const [start, setStart] = useState({ initiatedOn: today(), lastWorkingDate: '', exitType: 'RESIGNATION', reason: '', noticeDays: v(d.profile && d.profile.notice_days) || '', noticeServed: '' })
  const past = (d.exits || []).filter((x) => x.status !== 'IN_PROGRESS')
  if (!openExit) {
    return (
      <div className="elm-form">
        {stage === 'ONBOARDING' && <div className="alert warn small">This employee is still in onboarding.</div>}
        {stage === 'INACTIVE' && <p className="muted">This employee is not active. Past exits are below.</p>}
        {stage === 'ACTIVE' && (
          me && me.id === d.user.id ? <p className="muted">You cannot start your own exit here. Ask the Super Admin.</p> : (
            <form onSubmit={(e) => { e.preventDefault(); run(() => api.elmStartExit(id, { ...start, noticeDays: num(start.noticeDays), noticeServed: start.noticeServed || null }), 'Offboarding started') }}>
              <h3>A. Start offboarding</h3>
              <div className="elm-grid3">
                <Field label="Exit type *"><select value={start.exitType} onChange={(e) => setStart({ ...start, exitType: e.target.value })}>{EXIT_TYPES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select></Field>
                <Field label="Resignation / exit date *"><input type="date" value={start.initiatedOn} onChange={(e) => setStart({ ...start, initiatedOn: e.target.value })} required /></Field>
                <Field label="Last working date"><input type="date" value={start.lastWorkingDate} onChange={(e) => setStart({ ...start, lastWorkingDate: e.target.value })} /></Field>
                <Field label="Notice period (days)"><input type="number" min="0" value={start.noticeDays} onChange={(e) => setStart({ ...start, noticeDays: e.target.value })} /></Field>
                <Field label="Notice served"><select value={start.noticeServed} onChange={(e) => setStart({ ...start, noticeServed: e.target.value })}>{SERVED.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select></Field>
              </div>
              <Field label="Reason"><textarea rows={2} value={start.reason} onChange={(e) => setStart({ ...start, reason: e.target.value })} maxLength={1000} /></Field>
              <p className="muted small">Nothing is removed now. Access is removed on the last working date after the Super Admin approves, or at once with "Remove access now".</p>
              <div className="elm-actions"><button type="submit" className="btn primary">Start offboarding</button></div>
            </form>
          )
        )}
        <PastExits list={past} />
      </div>
    )
  }
  return <OpenExit key={openExit.id + openExit.updated_at} d={d} x={openExit} run={run} past={past} />
}

function PastExits({ list }) {
  if (!list.length) return null
  return (
    <>
      <h3>Past exits</h3>
      <ul className="elm-projects">{list.map((x) => <li key={x.id}><b>{label(EXIT_TYPES, x.exit_type)}</b> {fmt(x.initiated_on)} {'\u2192'} {fmt(x.last_working_date)} <span className="tag">{x.status === 'COMPLETED' ? 'Completed' : 'Cancelled'}</span></li>)}</ul>
    </>
  )
}

function OpenExit({ d, x, run, past }) {
  const sens = d.canSensitive
  const [form, setForm] = useState({
    lastWorkingDate: v(x.last_working_date), exitType: v(x.exit_type), reason: v(x.reason), noticeDays: v(x.notice_days), noticeServed: v(x.notice_served),
    interviewDone: Boolean(x.interview_done), interviewDate: v(x.interview_date), interviewReason: v(x.interview_reason), ratingEnvironment: v(x.rating_environment),
    managementFeedback: v(x.management_feedback), ratingSalary: v(x.rating_salary), suggestions: v(x.suggestions), rehire: v(x.rehire),
    accessItems: x.access_items || '{}', accessMode: v(x.access_mode) || 'SCHEDULED',
    pendingSalary: v(x.pending_salary), uplDeduction: v(x.upl_deduction), noticeRecovery: v(x.notice_recovery), incentives: v(x.incentives),
    reimbursements: v(x.reimbursements), otherDeductions: v(x.other_deductions), gratuity: v(x.gratuity), leaveEncashment: v(x.leave_encashment),
    settlementStatus: v(x.settlement_status) || 'PENDING', paymentDate: v(x.payment_date), paymentReference: v(x.payment_reference), checklist: x.checklist || '{}',
  })
  const [ask, setAsk] = useState(null)
  const g = (k) => Number(form[k] || 0)
  const total = g('pendingSalary') + g('incentives') + g('reimbursements') + g('gratuity') + g('leaveEncashment') - g('uplDeduction') - g('noticeRecovery') - g('otherDeductions')
  const acc = parse(form.accessItems)
  const transfer = form.exitType === 'INTERNAL_TRANSFER'
  const assetsOut = (d.assets || []).filter((a) => a.status !== 'RETURNED')
  function payload() {
    const b = { ...form, noticeDays: num(form.noticeDays), noticeServed: form.noticeServed || null, ratingEnvironment: num(form.ratingEnvironment), ratingSalary: num(form.ratingSalary), rehire: form.rehire || null }
    ;['pendingSalary', 'uplDeduction', 'noticeRecovery', 'incentives', 'reimbursements', 'otherDeductions', 'gratuity', 'leaveEncashment'].forEach((k) => { b[k] = num(form[k]) || 0 })
    return b
  }
  const save = () => run(() => api.elmSaveExit(x.id, payload()), 'Offboarding saved')
  const S = (k) => (e) => { const val = e.target.type === 'checkbox' ? e.target.checked : e.target.value; setForm((o) => ({ ...o, [k]: val })) }
  const money = (k, l) => <Field label={l}><input type="number" min="0" step="0.01" value={form[k]} onChange={S(k)} /></Field>
  const actions = {
    approve: ['Approve this exit?', 'The exit is approved. If access removal is "on the last working date", it happens by itself after that date.', 'Approve', () => api.elmExitAction(x.id, 'approve'), 'Exit approved'],
    remove: ['Remove access now?', transfer ? 'Internal transfer: only signed-in sessions are closed. The account stays active.' : 'All sessions are closed, trusted devices are blocked, project assignments are ended and the account is made inactive. Records are kept.', 'Remove access now', () => api.elmExitAction(x.id, 'remove-access'), 'Access removed'],
    complete: ['Complete offboarding?', transfer ? 'The internal transfer is closed.' : 'The employee is marked as left. Their whole record stays in Suma Tracking for ever.', 'Complete offboarding', () => api.elmExitAction(x.id, 'complete'), 'Offboarding completed'],
    cancel: ['Cancel this exit?', 'Use this if the person is staying. The exit is kept as "Cancelled". (If access was already removed, activate the account again in Team Management.)', 'Cancel exit', () => api.elmExitAction(x.id, 'cancel'), 'Exit cancelled'],
  }
  return (
    <div className="elm-form elm-exit">
      <div className="elm-exit-head">
        <span><b>{label(EXIT_TYPES, x.exit_type)}</b> started {fmt(x.initiated_on)} {'\u00b7'} last day {fmt(x.last_working_date)}</span>
        <span>{x.approved_at ? <span className="tag ok">Approved by {x.approved_by}</span> : <span className="tag warn">Waiting for Super Admin approval</span>}</span>
        <span>{x.access_removed_at ? <span className="tag ok">Access removed {fmt(x.access_removed_at)}</span> : <span className="tag">Access still on</span>}</span>
      </div>
      <div className="elm-actions left">
        {!x.approved_at && d.superAdmin && <button type="button" className="btn primary" onClick={() => setAsk('approve')}>Approve exit</button>}
        {!x.access_removed_at && <button type="button" className="btn danger" onClick={() => setAsk('remove')}>Remove access now</button>}
        {x.approved_at && <button type="button" className="btn primary" onClick={() => setAsk('complete')}>Complete offboarding</button>}
        <button type="button" className="btn ghost" onClick={() => setAsk('cancel')}>Cancel exit</button>
      </div>

      <h3>A. Exit information</h3>
      <div className="elm-grid3">
        <Field label="Exit type"><select value={form.exitType} onChange={S('exitType')}>{EXIT_TYPES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select></Field>
        <Field label="Last working date"><input type="date" value={form.lastWorkingDate} onChange={S('lastWorkingDate')} /></Field>
        <Field label="Notice period (days)"><input type="number" min="0" value={form.noticeDays} onChange={S('noticeDays')} /></Field>
        <Field label="Notice served"><select value={form.noticeServed} onChange={S('noticeServed')}>{SERVED.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select></Field>
      </div>
      <Field label="Reason"><textarea rows={2} value={form.reason} onChange={S('reason')} maxLength={1000} /></Field>

      <h3>B. Exit interview</h3>
      <label className="elm-check-inline"><input type="checkbox" checked={form.interviewDone} onChange={S('interviewDone')} /> Exit interview done</label>
      <div className="elm-grid3">
        <Field label="Interview date"><input type="date" value={form.interviewDate} onChange={S('interviewDate')} /></Field>
        <Field label="Work environment (1 to 5)"><select value={form.ratingEnvironment} onChange={S('ratingEnvironment')}><option value="">-</option>{[1, 2, 3, 4, 5].map((n) => <option key={n}>{n}</option>)}</select></Field>
        <Field label="Salary and growth (1 to 5)"><select value={form.ratingSalary} onChange={S('ratingSalary')}><option value="">-</option>{[1, 2, 3, 4, 5].map((n) => <option key={n}>{n}</option>)}</select></Field>
        <Field label="Would we hire again?"><select value={form.rehire} onChange={S('rehire')}><option value="">Not decided</option><option value="YES">Yes</option><option value="NO">No</option><option value="REVIEW">Needs review</option></select></Field>
      </div>
      <Field label="Main reason for leaving"><textarea rows={2} value={form.interviewReason} onChange={S('interviewReason')} maxLength={1000} /></Field>
      <Field label="Feedback about management"><textarea rows={2} value={form.managementFeedback} onChange={S('managementFeedback')} maxLength={1000} /></Field>
      <Field label="Suggestions"><textarea rows={2} value={form.suggestions} onChange={S('suggestions')} maxLength={1000} /></Field>

      <h3>C. Asset return</h3>
      {assetsOut.length ? <p className="alert warn small">{assetsOut.length} asset(s) not returned yet: {assetsOut.map((a) => `${a.asset_type}${a.asset_code ? ` ${a.asset_code}` : ''}`).join(', ')}. Mark them in the Assets tab.</p> : <p className="muted small">All assets are returned (or none were given).</p>}

      <h3>D. System access removal</h3>
      <Field label="When to remove access">
        <select value={form.accessMode} onChange={S('accessMode')}><option value="SCHEDULED">On the last working date (after approval)</option><option value="IMMEDIATE">Now (use the red button above)</option></select>
      </Field>
      <div className="elm-checks">
        {ACCESS.map(([k, l]) => (
          <label key={k}><input type="checkbox" checked={Boolean(acc[k])} onChange={(e) => { const on = e.target.checked; setForm((o) => ({ ...o, accessItems: JSON.stringify({ ...parse(o.accessItems), [k]: on ? today() : false }) })) }} /> {l}{acc[k] && typeof acc[k] === 'string' ? <small className="muted"> {fmt(acc[k])}</small> : null}</label>
        ))}
      </div>

      {sens && (
        <>
          <h3>E. Final settlement <span className="elm-lock">Restricted</span></h3>
          <div className="elm-grid4">
            {money('pendingSalary', 'Pending salary')}{money('incentives', 'Incentives')}{money('reimbursements', 'Reimbursements')}{money('gratuity', 'Gratuity')}
            {money('leaveEncashment', 'Leave encashment')}{money('uplDeduction', 'UPL deduction')}{money('noticeRecovery', 'Notice pay recovery')}{money('otherDeductions', 'Other deductions')}
          </div>
          <div className="elm-sum"><span className="net">Total to pay <b>{rupees(total)}</b></span>{total < 0 && <span className="muted small">Negative: the employee owes the company.</span>}</div>
          <div className="elm-grid3">
            <Field label="Settlement status"><select value={form.settlementStatus} onChange={S('settlementStatus')}><option value="PENDING">Pending</option><option value="PAID">Paid</option></select></Field>
            <Field label="Payment date"><input type="date" value={form.paymentDate} onChange={S('paymentDate')} /></Field>
            <Field label="Payment reference"><input value={form.paymentReference} onChange={S('paymentReference')} maxLength={100} /></Field>
          </div>
        </>
      )}

      <h3>F. Offboarding checklist</h3>
      <Checklist list={OFFBOARD} value={form.checklist} onChange={(c) => setForm((o) => ({ ...o, checklist: c }))} />
      <div className="elm-actions"><button type="button" className="btn primary" onClick={save}>Save offboarding</button></div>
      <PastExits list={past} />
      {ask && (
        <Confirm title={actions[ask][0]} message={actions[ask][1]} confirmLabel={actions[ask][2]} danger={ask === 'remove' || ask === 'cancel'}
          onCancel={() => setAsk(null)} onConfirm={async () => { await run(actions[ask][3], actions[ask][4]); setAsk(null) }} />
      )}
    </div>
  )
}
