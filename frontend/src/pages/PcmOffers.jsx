import { useEffect, useMemo, useState } from 'react'
import { api } from '../api.js'
import { Field } from '../components.jsx'
import '../styles/offers.css'

// Step 48: PCM > Offers & CTC (Super Admin only).
// Make any CTC structure (Basic %, HRA %, PF, gratuity, bonus, insurance, professional tax), see the monthly in-hand at once,
// or type the in-hand the candidate wants and get the CTC. Save offers and salary structures.
// Where to change later:
//  - starting values of a new structure: DEFAULT_RULES
//  - the maths: breakup()
//  - income tax slabs (new regime, Budget 2025 slabs, used from FY 2025-26): TAX_SLABS / STD_DEDUCTION / REBATE_LIMIT
// The tax is an ESTIMATE for planning; payroll does the real calculation.

export const DEFAULT_RULES = { basicPct: 40, hraPct: 50, pfMode: 'CAPPED', pfRatePct: 12, pfCapBasic: 15000, gratuity: true, gratuityPct: 4.81, ptMonthly: 200, bonusPct: 0, insuranceYearly: 0 }
const TAX_SLABS = [[400000, 0], [800000, 0.05], [1200000, 0.10], [1600000, 0.15], [2000000, 0.20], [2400000, 0.25], [Infinity, 0.30]]
const STD_DEDUCTION = 75000
const REBATE_LIMIT = 1200000
const STATUS = [['DRAFT', 'Draft'], ['OFFERED', 'Offered'], ['ACCEPTED', 'Accepted'], ['DECLINED', 'Declined'], ['WITHDRAWN', 'Withdrawn']]

const inr = (v) => (Number.isFinite(v) ? `\u20b9${Math.round(v).toLocaleString('en-IN')}` : '\u2014')
const lpa = (yearly) => `${(yearly / 1e5).toFixed(2)} LPA`

/** Income tax for a year, new regime, with the 87A rebate (and its marginal relief) and 4% cess. */
export function incomeTax(taxable) {
  if (taxable <= 0) return 0
  let tax = 0
  let lower = 0
  for (const [upto, rate] of TAX_SLABS) {
    if (taxable > lower) tax += (Math.min(taxable, upto) - lower) * rate
    lower = upto
  }
  if (taxable <= REBATE_LIMIT) tax = 0
  else tax = Math.min(tax, taxable - REBATE_LIMIT)
  return Math.round(tax * 1.04)
}

/** Everything from a yearly CTC and a structure. All amounts in rupees. */
export function breakup(ctc, r, withTax) {
  const R = { ...DEFAULT_RULES, ...r }
  const basic = ctc * (R.basicPct / 100)
  const bm = basic / 12
  const pfm = R.pfMode === 'NONE' ? 0 : (R.pfRatePct / 100) * (R.pfMode === 'CAPPED' ? Math.min(bm, R.pfCapBasic) : bm)
  const pfEmployer = pfm * 12
  const gratuity = R.gratuity ? basic * (R.gratuityPct / 100) : 0
  const insurance = Number(R.insuranceYearly) || 0
  const bonus = ctc * ((Number(R.bonusPct) || 0) / 100)
  let hra = basic * (R.hraPct / 100)
  let special = ctc - basic - hra - pfEmployer - gratuity - insurance - bonus
  const warnings = []
  if (special < 0) {
    hra = Math.max(0, hra + special)
    special = ctc - basic - hra - pfEmployer - gratuity - insurance - bonus
    warnings.push('The CTC is too small for this structure: HRA was reduced.')
  }
  if (special < 0) warnings.push('Basic % is too high for this CTC.')
  const grossYear = basic + hra + Math.max(0, special)
  const grossMonth = grossYear / 12
  const pfEmployee = pfm
  const pt = Number(R.ptMonthly) || 0
  const ptYear = pt === 200 ? 2500 : pt * 12
  const taxYear = withTax ? incomeTax(grossYear + bonus - STD_DEDUCTION) : 0
  const tds = taxYear / 12
  const inHand = grossMonth - pfEmployee - pt - tds
  return {
    ctc, basic, hra, special: Math.max(0, special), pfEmployer, gratuity, insurance, bonus, grossYear, grossMonth,
    pfEmployee, pt, ptYear, taxYear, tds, inHand, inHandYear: inHand * 12 + (pt === 200 ? -100 : 0), warnings,
  }
}

/** The yearly CTC that gives this monthly in-hand. */
function ctcFor(inHand, rules, withTax) {
  let lo = inHand * 12
  let hi = inHand * 12 * 3
  for (let i = 0; i < 60; i++) {
    const mid = (lo + hi) / 2
    if (breakup(mid, rules, withTax).inHand < inHand) lo = mid
    else hi = mid
  }
  return Math.round(hi / 100) * 100
}

export default function PcmOffers({ onToast }) {
  const [templates, setTemplates] = useState([])
  const [offers, setOffers] = useState([])
  const [projects, setProjects] = useState([])
  const [people, setPeople] = useState([])
  const [error, setError] = useState('')
  const [form, setForm] = useState({ id: null, candidateName: '', designation: '', projectId: '', userId: '', templateId: '', status: 'DRAFT', joiningDate: '', note: '' })
  const [rules, setRules] = useState(DEFAULT_RULES)
  const [mode, setMode] = useState('CTC')
  const [ctcLpa, setCtcLpa] = useState('4.5')
  const [wantInHand, setWantInHand] = useState('30000')
  const [withTax, setWithTax] = useState(true)
  const [tplName, setTplName] = useState('')

  useEffect(() => {
    api.pcmTemplates().then((t) => {
      setTemplates(t)
      const d = t.find((x) => x.isDefault) || t[0]
      if (d) { setRules({ ...DEFAULT_RULES, ...JSON.parse(d.rules || '{}') }); setForm((f) => ({ ...f, templateId: String(d.id) })) }
    }).catch((e) => setError(e.message))
    api.pcmOffers().then(setOffers).catch(() => {})
    api.pcmProjects().then(setProjects).catch(() => {})
    api.pcmPeople().then(setPeople).catch(() => {})
  }, [])

  const ctc = useMemo(() => (mode === 'CTC' ? Math.max(0, Number(ctcLpa) * 1e5) : ctcFor(Math.max(0, Number(wantInHand)), rules, withTax)), [mode, ctcLpa, wantInHand, rules, withTax])
  const b = useMemo(() => breakup(ctc, rules, withTax), [ctc, rules, withTax])
  const setR = (k) => (e) => setRules({ ...rules, [k]: e.target.type === 'checkbox' ? e.target.checked : (e.target.type === 'number' ? Number(e.target.value) : e.target.value) })

  function pickTemplate(id) {
    setForm({ ...form, templateId: id })
    const t = templates.find((x) => String(x.id) === String(id))
    if (t) setRules({ ...DEFAULT_RULES, ...JSON.parse(t.rules || '{}') })
  }

  async function saveOffer(status) {
    setError('')
    try {
      const list = await api.pcmSaveOffer({
        ...form, status: status || form.status, projectId: form.projectId ? Number(form.projectId) : null, userId: form.userId ? Number(form.userId) : null,
        templateId: form.templateId ? Number(form.templateId) : null, annualCtc: Math.round(b.ctc), monthlyInHand: Math.round(b.inHand),
        breakdown: JSON.stringify({ rules, withTax, monthly: { basic: b.basic / 12, hra: b.hra / 12, special: b.special / 12, pfEmployee: b.pfEmployee, pt: b.pt, tds: b.tds, inHand: b.inHand }, yearly: { ctc: b.ctc, basic: b.basic, hra: b.hra, special: b.special, pfEmployer: b.pfEmployer, gratuity: b.gratuity, insurance: b.insurance, bonus: b.bonus, tax: b.taxYear } }),
        joiningDate: form.joiningDate || null, note: form.note || null,
      })
      setOffers(list)
      if (!form.id && list[0]) setForm((f) => ({ ...f, id: list[0].id, status: status || f.status }))
      onToast('Offer saved')
    } catch (e) {
      setError(e.message)
    }
  }

  function openOffer(o) {
    const bd = JSON.parse(o.breakdown || '{}')
    setForm({ id: o.id, candidateName: o.candidateName, designation: o.designation || '', projectId: o.projectId ? String(o.projectId) : '', userId: o.userId ? String(o.userId) : '', templateId: o.templateId ? String(o.templateId) : '', status: o.status, joiningDate: o.joiningDate || '', note: o.note || '' })
    if (bd.rules) setRules({ ...DEFAULT_RULES, ...bd.rules })
    if (bd.withTax != null) setWithTax(bd.withTax)
    setMode('CTC')
    setCtcLpa(String(Number(o.annualCtc) / 1e5))
    window.scrollTo({ top: 0, behavior: 'smooth' })
  }

  async function saveTemplate(asNew) {
    setError('')
    const current = templates.find((t) => String(t.id) === String(form.templateId))
    try {
      const list = await api.pcmSaveTemplate({ id: asNew ? null : current ? current.id : null, name: asNew ? tplName : current ? current.name : tplName, rules: JSON.stringify(rules), isDefault: !asNew && current ? current.isDefault : false })
      setTemplates(list)
      setTplName('')
      onToast('Salary structure saved')
    } catch (e) {
      setError(e.message)
    }
  }

  const rows = [
    ['Basic', b.basic, `${rules.basicPct}% of CTC`],
    ['HRA', b.hra, `${rules.hraPct}% of Basic`],
    ['Special allowance', b.special, 'Balance'],
  ]
  const employer = [
    ['Employer PF', b.pfEmployer, rules.pfMode === 'NONE' ? 'Not paid' : rules.pfMode === 'CAPPED' ? `${rules.pfRatePct}% of Basic up to \u20b9${Number(rules.pfCapBasic).toLocaleString('en-IN')}` : `${rules.pfRatePct}% of full Basic`],
    ['Gratuity', b.gratuity, rules.gratuity ? `${rules.gratuityPct}% of Basic (paid after 5 years)` : 'Not in CTC'],
    ['Insurance', b.insurance, 'Group health'],
    ['Bonus / variable', b.bonus, `${rules.bonusPct}% of CTC, paid as per policy`],
  ].filter((r) => r[1] > 0 || r[0] === 'Employer PF')

  return (
    <div className="of">
      {error && <div className="alert error" role="alert">{error}</div>}
      <div className="of-grid">
        <section className="panel of-build">
          <div className="panel-head"><h2>Build an offer</h2><p>Type a CTC, or the in-hand the candidate asks for. Change any part of the structure.</p></div>
          <div className="of-fields">
            <Field label="Candidate / employee name"><input value={form.candidateName} maxLength={150} onChange={(e) => setForm({ ...form, candidateName: e.target.value })} placeholder="Full name" /></Field>
            <Field label="Designation"><input value={form.designation} maxLength={100} onChange={(e) => setForm({ ...form, designation: e.target.value })} placeholder="L1 Support Engineer" /></Field>
            <Field label="For project"><select value={form.projectId} onChange={(e) => setForm({ ...form, projectId: e.target.value })}><option value="">Not decided</option>{projects.map((p) => <option key={p.projectId} value={p.projectId}>{p.client} {'\u00b7'} {p.project}</option>)}</select></Field>
            <Field label="Existing employee (for a raise)"><select value={form.userId} onChange={(e) => setForm({ ...form, userId: e.target.value })}><option value="">New hire</option>{people.map((p) => <option key={p.userId} value={p.userId}>{p.name} ({p.code})</option>)}</select></Field>
          </div>

          <div className="of-mode segmented" role="radiogroup" aria-label="Start from">
            <button type="button" role="radio" aria-checked={mode === 'CTC'} className={mode === 'CTC' ? 'on' : ''} onClick={() => setMode('CTC')}>I know the CTC</button>
            <button type="button" role="radio" aria-checked={mode === 'INHAND'} className={mode === 'INHAND' ? 'on' : ''} onClick={() => setMode('INHAND')}>I know the in-hand</button>
          </div>
          {mode === 'CTC' ? (
            <Field label="Yearly CTC in LPA" hint={`= ${inr(ctc)} a year, ${inr(ctc / 12)} a month`}>
              <input className="of-big-input" type="number" min="0" step="0.1" value={ctcLpa} onChange={(e) => setCtcLpa(e.target.value)} />
            </Field>
          ) : (
            <Field label="In-hand per month wanted (&#8377;)" hint={`Needs a CTC of ${inr(ctc)} = ${lpa(ctc)}`}>
              <input className="of-big-input" type="number" min="0" step="500" value={wantInHand} onChange={(e) => setWantInHand(e.target.value)} />
            </Field>
          )}

          <div className="of-struct">
            <div className="of-struct-head">
              <b>Salary structure</b>
              <select value={form.templateId} onChange={(e) => pickTemplate(e.target.value)} aria-label="Salary structure">
                <option value="">Custom</option>
                {templates.map((t) => <option key={t.id} value={t.id}>{t.name}{t.isDefault ? ' (default)' : ''}</option>)}
              </select>
            </div>
            <div className="of-fields small">
              <Field label="Basic % of CTC"><input type="number" min="10" max="80" step="1" value={rules.basicPct} onChange={setR('basicPct')} /></Field>
              <Field label="HRA % of Basic"><input type="number" min="0" max="60" step="1" value={rules.hraPct} onChange={setR('hraPct')} /></Field>
              <Field label="PF">
                <select value={rules.pfMode} onChange={setR('pfMode')}><option value="CAPPED">12% up to {'\u20b9'}15,000 Basic ({'\u20b9'}1,800)</option><option value="FULL">12% of full Basic</option><option value="NONE">No PF</option></select>
              </Field>
              <Field label="Bonus / variable % of CTC"><input type="number" min="0" max="50" step="1" value={rules.bonusPct} onChange={setR('bonusPct')} /></Field>
              <Field label="Insurance per year (&#8377;)"><input type="number" min="0" step="500" value={rules.insuranceYearly} onChange={setR('insuranceYearly')} /></Field>
              <Field label="Professional tax / month"><input type="number" min="0" max="300" step="1" value={rules.ptMonthly} onChange={setR('ptMonthly')} /></Field>
            </div>
            <div className="of-checks">
              <label><input type="checkbox" checked={rules.gratuity} onChange={setR('gratuity')} /> Gratuity is part of CTC</label>
              <label><input type="checkbox" checked={withTax} onChange={(e) => setWithTax(e.target.checked)} /> Take off income tax (estimate, new regime)</label>
            </div>
            <div className="of-tpl">
              <button type="button" className="btn small" disabled={!form.templateId} onClick={() => saveTemplate(false)}>Update this structure</button>
              <input placeholder="New structure name" value={tplName} maxLength={80} onChange={(e) => setTplName(e.target.value)} />
              <button type="button" className="btn small" disabled={!tplName.trim()} onClick={() => saveTemplate(true)}>Save as new</button>
              {form.templateId && <button type="button" className="linkish danger" onClick={async () => { try { setTemplates(await api.pcmArchiveTemplate(Number(form.templateId))); setForm({ ...form, templateId: '' }) } catch (e) { setError(e.message) } }}>Archive</button>}
            </div>
          </div>
          <div className="of-fields">
            <Field label="Joining date"><input type="date" value={form.joiningDate} onChange={(e) => setForm({ ...form, joiningDate: e.target.value })} /></Field>
            <Field label="Status"><select value={form.status} onChange={(e) => setForm({ ...form, status: e.target.value })}>{STATUS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select></Field>
          </div>
          <Field label="Note"><input value={form.note} maxLength={1000} onChange={(e) => setForm({ ...form, note: e.target.value })} placeholder="Negotiated from 4 LPA, joining bonus discussed..." /></Field>
          <div className="of-actions">
            {form.id && <button type="button" className="btn ghost" onClick={() => setForm({ id: null, candidateName: '', designation: '', projectId: '', userId: '', templateId: form.templateId, status: 'DRAFT', joiningDate: '', note: '' })}>New offer</button>}
            <button type="button" className="btn" onClick={() => window.print()}>Print</button>
            <button type="button" className="btn primary" disabled={!form.candidateName.trim() || !ctc} onClick={() => saveOffer()}>{form.id ? 'Save changes' : 'Save offer'}</button>
          </div>
        </section>

        <section className="panel of-slip of-print">
          <div className="of-slip-head">
            <div><p className="muted small">Salary break-up{form.candidateName ? ` for ${form.candidateName}` : ''}{form.designation ? `, ${form.designation}` : ''}</p><h2>{lpa(b.ctc)}</h2></div>
            <div className="of-inhand"><span>In-hand per month</span><b>{inr(b.inHand)}</b><small>{inr(b.inHand * 12)} a year (before bonus)</small></div>
          </div>
          {b.warnings.map((w) => <p key={w} className="of-warn">{w}</p>)}
          <div className="of-bar" aria-hidden="true">
            <span className="p1" style={{ flexGrow: b.inHand * 12 }} title="In-hand" />
            <span className="p2" style={{ flexGrow: (b.pfEmployee * 2) * 12 }} title="PF (both)" />
            <span className="p3" style={{ flexGrow: b.taxYear + b.ptYear }} title="Tax" />
            <span className="p4" style={{ flexGrow: b.gratuity + b.insurance + b.bonus }} title="Gratuity, insurance, bonus" />
          </div>
          <div className="of-legend"><span><i className="p1" />In-hand</span><span><i className="p2" />PF (yours + company)</span><span><i className="p3" />Tax</span><span><i className="p4" />Gratuity, insurance, bonus</span></div>
          <table className="of-table">
            <thead><tr><th scope="col">Component</th><th scope="col" className="num">Per month</th><th scope="col" className="num">Per year</th></tr></thead>
            <tbody>
              <tr className="of-sec"><td colSpan={3}>Earnings (paid every month)</td></tr>
              {rows.map(([l, v, n]) => <tr key={l}><td>{l}<small>{n}</small></td><td className="num">{inr(v / 12)}</td><td className="num">{inr(v)}</td></tr>)}
              <tr className="of-sum"><td>Gross salary</td><td className="num">{inr(b.grossMonth)}</td><td className="num">{inr(b.grossYear)}</td></tr>
              <tr className="of-sec"><td colSpan={3}>Paid by the company on top (part of CTC)</td></tr>
              {employer.map(([l, v, n]) => <tr key={l}><td>{l}<small>{n}</small></td><td className="num">{inr(v / 12)}</td><td className="num">{inr(v)}</td></tr>)}
              <tr className="of-sum ctc"><td>CTC</td><td className="num">{inr(b.ctc / 12)}</td><td className="num">{inr(b.ctc)}</td></tr>
              <tr className="of-sec"><td colSpan={3}>Deductions from gross</td></tr>
              <tr><td>Employee PF</td><td className="num">{inr(b.pfEmployee)}</td><td className="num">{inr(b.pfEmployee * 12)}</td></tr>
              <tr><td>Professional tax</td><td className="num">{inr(b.pt)}</td><td className="num">{inr(b.ptYear)}</td></tr>
              {withTax && <tr><td>Income tax (TDS estimate)<small>{b.taxYear === 0 ? 'No tax: income up to \u20b912 lakh after the \u20b975,000 deduction' : 'New regime, with 4% cess'}</small></td><td className="num">{inr(b.tds)}</td><td className="num">{inr(b.taxYear)}</td></tr>}
              <tr className="of-sum net"><td>In-hand (take home)</td><td className="num">{inr(b.inHand)}</td><td className="num">{inr(b.inHand * 12)}</td></tr>
            </tbody>
          </table>
          <p className="muted small">Cost to the project: {inr(b.ctc / 12)} a month (use this as the CTC in PCM &gt; People &amp; salaries). Tax is an estimate for planning; payroll calculates the real TDS.</p>
        </section>
      </div>

      <section className="panel">
        <div className="panel-head"><h2>Saved offers</h2><p>Click an offer to open it again.</p></div>
        <div className="table-wrap">
          <table className="table">
            <thead><tr><th scope="col">Candidate</th><th scope="col">Project</th><th scope="col" className="num">CTC</th><th scope="col" className="num">In-hand / month</th><th scope="col">Status</th><th scope="col">Joining</th><th scope="col">Updated</th></tr></thead>
            <tbody>
              {offers.map((o) => (
                <tr key={o.id} className="of-click" onClick={() => openOffer(o)} tabIndex={0} onKeyDown={(e) => { if (e.key === 'Enter') openOffer(o) }}>
                  <td><b>{o.candidateName}</b><span className="muted small block">{o.designation || ''}{o.employee ? ` \u00b7 raise for ${o.employee}` : ''}</span></td>
                  <td className="small">{o.project || '\u2014'}</td>
                  <td className="num">{lpa(Number(o.annualCtc))}</td>
                  <td className="num">{inr(Number(o.monthlyInHand))}</td>
                  <td><span className={`of-pill s-${o.status}`}>{(STATUS.find(([k]) => k === o.status) || [null, o.status])[1]}</span></td>
                  <td className="small">{o.joiningDate || '\u2014'}</td>
                  <td className="small muted">{String(o.updatedAt || '').slice(0, 10)}</td>
                </tr>
              ))}
              {!offers.length && <tr><td colSpan={7} className="muted">No offers yet.</td></tr>}
            </tbody>
          </table>
        </div>
      </section>
    </div>
  )
}
