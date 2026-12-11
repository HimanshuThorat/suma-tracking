import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from 'react'
import { Bar, CartesianGrid, ComposedChart, Line, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { api } from '../api.js'
import { Field, PageHead, Toast } from '../components.jsx'
import { useChartColors } from '../theme.jsx'
import PcmOffers from './PcmOffers.jsx'

// Step 47: PCM - Project Cost Management. Super Admin only (the server checks again on every call).
// All amounts are kept in INR on the server. A client contract can be in any currency.
// The currency picker at the top only changes how numbers are SHOWN: everything is converted with the rates on the Settings tab.

const ZONE = 'Asia/Kolkata'
const CUR_KEY = 'suma.pcm.currency'
const MODEL_LABEL = { FIXED: 'Fixed price', MONTHLY: 'Monthly fee', HOURLY: 'Hourly rate' }
const HEALTH = {
  HEALTHY: ['Healthy', 'good'], WATCH: ['Below target', 'warn'], LOSS: ['Loss', 'bad'], NOT_SET: ['Billing not set', 'muted'], IDLE: ['No activity', 'muted'],
}
const CATS = [['TOOLS', 'Tools'], ['LICENSE', 'Licences'], ['INFRA', 'Servers / cloud'], ['TRAVEL', 'Travel'], ['HARDWARE', 'Hardware'], ['VENDOR', 'Vendor / outsourcing'], ['OTHER', 'Other']]
const SYMBOL = { INR: '\u20b9', USD: '$', EUR: '\u20ac', GBP: '\u00a3', JPY: '\u00a5', AED: 'AED', SAR: 'SAR', SGD: 'S$', AUD: 'A$', CAD: 'C$', NZD: 'NZ$', CHF: 'CHF' }

// ====================================================================== money helpers

const CurCtx = createContext(null)
const useCur = () => useContext(CurCtx)

function thisMonth() {
  const p = new Intl.DateTimeFormat('en-CA', { timeZone: ZONE, year: 'numeric', month: '2-digit' }).format(new Date())
  return p.slice(0, 7)
}
function addMonths(ym, n) {
  const [y, m] = ym.split('-').map(Number)
  const d = new Date(Date.UTC(y, m - 1 + n, 1))
  return `${d.getUTCFullYear()}-${String(d.getUTCMonth() + 1).padStart(2, '0')}`
}
function monthLabel(ym, long = false) {
  if (!ym) return '\u2014'
  const [y, m] = ym.split('-').map(Number)
  return new Intl.DateTimeFormat('en-IN', { month: long ? 'long' : 'short', year: long ? 'numeric' : '2-digit', timeZone: 'UTC' }).format(new Date(Date.UTC(y, m - 1, 1)))
}
const n0 = (v) => (Number.isFinite(v) ? v : 0)
const pct = (v) => (v == null || !Number.isFinite(v) ? '\u2014' : `${Math.round(v * 10) / 10}%`)

/** Formats an INR amount in the chosen currency. compact: 12.5 L / 1.2 Cr for INR, 12.5K / 1.2M for others. */
function makeMoney(code, rate) {
  const locale = code === 'INR' ? 'en-IN' : 'en-US'
  let full
  try {
    full = new Intl.NumberFormat(locale, { style: 'currency', currency: code, maximumFractionDigits: 0 })
  } catch {
    full = new Intl.NumberFormat(locale, { maximumFractionDigits: 0 })
  }
  const sym = SYMBOL[code] || code
  const money = (inr, opts = {}) => {
    if (inr == null || !Number.isFinite(inr)) return '\u2014'
    const v = inr / (rate || 1)
    if (opts.compact) {
      const a = Math.abs(v)
      const sign = v < 0 ? '-' : ''
      if (code === 'INR') {
        if (a >= 1e7) return `${sign}${sym}${(a / 1e7).toFixed(a >= 1e9 ? 0 : 2)} Cr`
        if (a >= 1e5) return `${sign}${sym}${(a / 1e5).toFixed(2)} L`
      } else if (a >= 1e4) {
        return `${sign}${sym}${new Intl.NumberFormat('en-US', { notation: 'compact', maximumFractionDigits: 1 }).format(a)}`
      }
    }
    if (opts.decimals && Math.abs(v) < 1000) {
      try {
        return new Intl.NumberFormat(locale, { style: 'currency', currency: code, maximumFractionDigits: 2 }).format(v)
      } catch { /* fall through */ }
    }
    return full.format(v)
  }
  /** A monthly salary shown per year: "6.6 LPA" in INR, "$7,700 / year" in others. */
  const yearly = (monthlyInr) => {
    if (monthlyInr == null || !Number.isFinite(monthlyInr)) return '\u2014'
    if (code === 'INR') return `${(monthlyInr * 12 / 1e5).toFixed(2)} LPA`
    return `${money(monthlyInr * 12)} / year`
  }
  return { code, rate, sym, money, yearly, toInr: (v) => n0(Number(v)) * (rate || 1) }
}

// ====================================================================== page

export default function PcmPage() {
  const [tab, setTab] = useState('dashboard')
  const [currencies, setCurrencies] = useState([])
  const [code, setCode] = useState(() => {
    try { return localStorage.getItem(CUR_KEY) || 'INR' } catch { return 'INR' }
  })
  const [settings, setSettings] = useState(null)
  const [openProject, setOpenProject] = useState(null)
  const [toast, setToast] = useState('')
  const [error, setError] = useState('')

  const loadCurrencies = useCallback(() => api.pcmCurrencies().then(setCurrencies).catch((e) => setError(e.message)), [])
  const loadSettings = useCallback(() => api.pcmSettings().then(setSettings).catch((e) => setError(e.message)), [])
  useEffect(() => { loadCurrencies(); loadSettings() }, [loadCurrencies, loadSettings])

  const cur = useMemo(() => {
    const c = currencies.find((x) => x.code === code) || { code: 'INR', inrPerUnit: 1 }
    return { ...makeMoney(c.code, c.inrPerUnit), list: currencies }
  }, [currencies, code])

  function pick(c) {
    setCode(c)
    try { localStorage.setItem(CUR_KEY, c) } catch { /* private window */ }
  }

  const tabs = [['dashboard', 'Dashboard'], ['projects', 'Projects'], ['calculator', 'Calculator'], ['people', 'People & salaries'], ['offers', 'Offers & CTC'], ['settings', 'Settings & currencies']]

  return (
    <CurCtx.Provider value={cur}>
      <div className="page pcm">
        <PageHead title={'PCM \u00b7 Project Cost Management'} text="What each client pays, what each project costs, how much Suma Soft keeps, and what we can afford to pay. Only the Super Admin sees this page.">
          <CurrencyPicker list={currencies} value={cur.code} onPick={pick} />
        </PageHead>
        {error && <div className="alert error" role="alert">{error}</div>}
        <div className="segmented pcm-tabs" role="tablist" aria-label="PCM sections">
          {tabs.map(([k, l]) => (
            <button key={k} type="button" role="tab" aria-selected={tab === k} className={tab === k ? 'on' : ''} onClick={() => setTab(k)}>{l}</button>
          ))}
        </div>
        {tab === 'dashboard' && <Dashboard onOpen={(id) => { setOpenProject(id); setTab('projects') }} />}
        {tab === 'projects' && <Projects openId={openProject} onOpen={setOpenProject} onToast={setToast} />}
        {tab === 'calculator' && <Calculator settings={settings} />}
        {tab === 'people' && <People settings={settings} onToast={setToast} />}
        {tab === 'offers' && <PcmOffers onToast={setToast} />}
        {tab === 'settings' && <SettingsTab settings={settings} onSettings={setSettings} onCurrencies={setCurrencies} reloadCurrencies={loadCurrencies} onToast={setToast} />}
        <Toast text={toast} onDone={() => setToast('')} />
      </div>
    </CurCtx.Provider>
  )
}

/** The currency switch: a button that opens a searchable list with each rate. */
function CurrencyPicker({ list, value, onPick }) {
  const [open, setOpen] = useState(false)
  const [q, setQ] = useState('')
  const box = useRef(null)
  useEffect(() => {
    if (!open) return undefined
    const close = (e) => { if (box.current && !box.current.contains(e.target)) setOpen(false) }
    const esc = (e) => { if (e.key === 'Escape') setOpen(false) }
    document.addEventListener('mousedown', close)
    document.addEventListener('keydown', esc)
    return () => { document.removeEventListener('mousedown', close); document.removeEventListener('keydown', esc) }
  }, [open])
  const current = list.find((c) => c.code === value)
  const shown = list.filter((c) => !q || `${c.code} ${c.name}`.toLowerCase().includes(q.toLowerCase()))
  return (
    <div className="pcm-cur" ref={box}>
      <button type="button" className="pcm-cur-btn" aria-haspopup="listbox" aria-expanded={open} onClick={() => setOpen((v) => !v)}>
        <span className="pcm-cur-sym">{SYMBOL[value] || value}</span>
        <span className="pcm-cur-code">{value}<small>{current ? current.name : 'Show amounts in'}</small></span>
        <svg width="14" height="14" viewBox="0 0 24 24" aria-hidden="true"><path d="M6 9l6 6 6-6" fill="none" stroke="currentColor" strokeWidth="2" /></svg>
      </button>
      {open && (
        <div className="pcm-cur-pop" role="listbox" aria-label="Show amounts in">
          <input autoFocus placeholder="Search currency" value={q} onChange={(e) => setQ(e.target.value)} aria-label="Search currency" />
          <ul>
            {shown.map((c) => (
              <li key={c.code}>
                <button type="button" role="option" aria-selected={c.code === value} className={c.code === value ? 'on' : ''} onClick={() => { onPick(c.code); setOpen(false); setQ('') }}>
                  <span className="pcm-cur-sym">{SYMBOL[c.code] || c.code}</span>
                  <span><b>{c.code}</b> {c.name}</span>
                  <em>{c.code === 'INR' ? 'base' : `1 = \u20b9${fmtRate(c.inrPerUnit)}`}</em>
                </button>
              </li>
            ))}
            {!shown.length && <li className="muted small pcm-cur-none">No match. Add currencies on the Settings tab.</li>}
          </ul>
          <p className="pcm-cur-foot">Salaries and expenses are kept in INR. Other currencies are converted with the rates on the Settings tab.</p>
        </div>
      )}
    </div>
  )
}

const fmtRate = (r) => (r >= 100 ? r.toFixed(2) : r >= 1 ? r.toFixed(3) : r.toFixed(5))

function Stat({ label, value, note, tone }) {
  return (
    <div className={`stat${tone ? ` ${tone}` : ''}`}>
      <div className="stat-label">{label}</div>
      <div className="stat-value">{value}</div>
      <div className="stat-note">{note}</div>
    </div>
  )
}

function PanelHead({ title, hint, children }) {
  return (
    <div className="panel-head pcm-panel-head">
      <div><h2>{title}</h2>{hint && <p>{hint}</p>}</div>
      {children}
    </div>
  )
}

/** "Of every 100 the client pays": one bar split into salaries, overhead, expenses and profit. */
function SplitBar({ revenue, people, overhead, expenses, title = 'Of every 100 the client pays' }) {
  const cur = useCur()
  if (!revenue || revenue <= 0) return <p className="muted small">No revenue in this period yet, so there is nothing to split.</p>
  const profit = revenue - people - overhead - expenses
  const parts = [
    ['Salaries (team)', people, 'p'], ['Overhead', overhead, 'o'], ['Other expenses', expenses, 'e'], [profit >= 0 ? 'Profit kept by Suma Soft' : 'Loss', Math.abs(profit), profit >= 0 ? 'k' : 'l'],
  ]
  const total = people + overhead + expenses + Math.max(profit, 0)
  const per100 = (v) => Math.round((v / revenue) * 1000) / 10
  return (
    <div className="pcm-split">
      <p className="pcm-split-title">{title} <b>{cur.sym}100</b>:</p>
      <div className="pcm-split-bar" role="img" aria-label="Split of the price">
        {parts.filter(([, v, k]) => v > 0 && k !== 'l').map(([l, v, k]) => (
          <span key={k} className={`s-${k}`} style={{ width: `${(v / total) * 100}%` }} title={`${l}: ${per100(v)}`} />
        ))}
      </div>
      <ul className="pcm-split-legend">
        {parts.map(([l, v, k]) => (
          <li key={k} className={`s-${k}`}><i /> <span>{l}</span> <b>{cur.sym}{per100(v)}</b> <em>{cur.money(v, { compact: true })}</em></li>
        ))}
      </ul>
    </div>
  )
}

// ====================================================================== dashboard

function periods() {
  const now = thisMonth()
  const [y, m] = now.split('-').map(Number)
  const fyStart = m >= 4 ? `${y}-04` : `${y - 1}-04`
  return [
    ['month', 'This month', now, now],
    ['3m', 'Last 3 months', addMonths(now, -2), now],
    ['fy', `FY ${fyStart.slice(2, 4)}-${String(Number(fyStart.slice(2, 4)) + 1).padStart(2, '0')}`, fyStart, addMonths(fyStart, 11)],
    ['12m', 'Last 12 months', addMonths(now, -11), now],
    ['next6', 'Next 6 months (plan)', now, addMonths(now, 5)],
  ]
}

function Dashboard({ onOpen }) {
  const cur = useCur()
  const cc = useChartColors()
  const [period, setPeriod] = useState('fy')
  const [data, setData] = useState(null)
  const [error, setError] = useState('')
  const [loading, setLoading] = useState(false)
  const list = periods()
  const [, , from, to] = list.find((p) => p[0] === period)

  useEffect(() => {
    setLoading(true)
    api.pcmOverview(from, to).then((d) => { setData(d); setError('') }).catch((e) => setError(e.message)).finally(() => setLoading(false))
  }, [from, to])

  const t = data && data.totals
  const target = data ? data.settings.targetMarginPct : 0
  const bench = data ? data.people.reduce((s, p) => s + p.benchCost, 0) : 0
  const chart = data ? data.months.map((m) => ({ label: monthLabel(m.month), revenue: m.revenue / cur.rate, cost: m.cost / cur.rate, profit: m.profit / cur.rate })) : []

  return (
    <>
      <div className="filters pcm-periods">
        <div className="segmented" role="tablist" aria-label="Period">
          {list.map(([k, l]) => <button key={k} type="button" role="tab" aria-selected={period === k} className={period === k ? 'on' : ''} onClick={() => setPeriod(k)}>{l}</button>)}
        </div>
        <span className="muted small">{monthLabel(from, true)} to {monthLabel(to, true)}</span>
      </div>
      {error && <div className="alert error" role="alert">{error}</div>}
      {!data && !error && <p className="muted">Loading the numbers...</p>}
      {data && (
        <>
          <section className={`summary pcm-summary${loading ? ' dim' : ''}`} aria-label="Totals">
            <Stat label="Revenue (without GST)" value={cur.money(t.revenue, { compact: true })} note={`+ GST to collect ${cur.money(data.gst, { compact: true })}`} />
            <Stat label="Total cost" value={cur.money(t.cost, { compact: true })} note={`Team ${cur.money(t.people, { compact: true })} \u00b7 overhead ${cur.money(t.overhead, { compact: true })}`} />
            <Stat label="Profit kept by Suma Soft" value={cur.money(t.profit, { compact: true })} tone={t.profit < 0 ? 'bad' : 'good'} note={t.profit < 0 ? 'Loss in this period' : 'Revenue minus every cost'} />
            <Stat label="Profit margin" value={pct(t.marginPct)} tone={t.marginPct == null ? '' : t.marginPct < 0 ? 'bad' : t.marginPct < target ? 'warn' : 'good'} note={`Target ${pct(target)}`} />
            <Stat label="Bench cost per month" value={cur.money(bench, { compact: true })} tone={bench > 0 ? 'warn' : ''} note="Paid time not on any project" />
          </section>

          {data.warnings.length > 0 && (
            <ul className="pcm-warnings" aria-label="Things to check">
              {data.warnings.map((w) => <li key={w}>{w}</li>)}
            </ul>
          )}

          <div className="grid two">
            <section className="panel">
              <PanelHead title="Revenue, cost and profit by month" hint={`Amounts in ${cur.code}`} />
              <div className="chart">
                <ResponsiveContainer width="100%" height={280}>
                  <ComposedChart data={chart} margin={{ top: 10, right: 12, left: 4, bottom: 0 }}>
                    <CartesianGrid stroke={cc.grid} vertical={false} />
                    <XAxis dataKey="label" tick={{ fontSize: 12, fill: cc.tick }} tickLine={false} axisLine={false} />
                    <YAxis tick={{ fontSize: 11, fill: cc.tick }} tickLine={false} axisLine={false} width={70}
                      tickFormatter={(v) => cur.money(v * cur.rate, { compact: true })} />
                    <Tooltip content={<MoneyTip />} cursor={{ fill: cc.cursor }} />
                    <Bar dataKey="revenue" name="Revenue" fill="var(--pcm-rev)" radius={[4, 4, 0, 0]} maxBarSize={26} />
                    <Bar dataKey="cost" name="Cost" fill="var(--pcm-cost)" radius={[4, 4, 0, 0]} maxBarSize={26} />
                    <Line dataKey="profit" name="Profit" stroke="var(--pcm-profit)" strokeWidth={2.5} dot={{ r: 3 }} type="monotone" />
                  </ComposedChart>
                </ResponsiveContainer>
              </div>
              <div className="legend">
                <span><i style={{ background: 'var(--pcm-rev)' }} />Revenue</span>
                <span><i style={{ background: 'var(--pcm-cost)' }} />Cost</span>
                <span><i style={{ background: 'var(--pcm-profit)' }} />Profit</span>
              </div>
            </section>
            <section className="panel">
              <PanelHead title="Where the money goes" hint="All projects in this period" />
              <SplitBar revenue={t.revenue} people={t.people} overhead={t.overhead} expenses={t.expenses} title="Of every 100 our clients pay" />
            </section>
          </div>

          <section className="panel">
            <PanelHead title="Clients" hint="Revenue and profit per client in this period" />
            <div className="table-wrap">
              <table className="table">
                <thead><tr><th scope="col">Client</th><th scope="col" className="num">Projects</th><th scope="col" className="num">Revenue</th><th scope="col" className="num">Cost</th><th scope="col" className="num">Profit</th><th scope="col">Margin</th></tr></thead>
                <tbody>
                  {data.clients.map((c) => (
                    <tr key={c.clientId}>
                      <td><strong>{c.client}</strong></td>
                      <td className="num">{c.projects}</td>
                      <td className="num">{cur.money(c.revenue)}</td>
                      <td className="num">{cur.money(c.cost)}</td>
                      <td className={`num ${c.profit < 0 ? 'pcm-neg' : 'pcm-pos'}`}>{cur.money(c.profit)}</td>
                      <td><MarginBar value={c.marginPct} target={target} /></td>
                    </tr>
                  ))}
                  {!data.clients.length && <tr><td colSpan={6} className="muted">No client has billing or a team in PCM yet. Start on the Projects tab.</td></tr>}
                </tbody>
              </table>
            </div>
          </section>

          <section className="panel">
            <PanelHead title="Projects" hint="Weakest first. Click a project to open its cost plan." />
            <div className="table-wrap">
              <table className="table">
                <thead><tr><th scope="col">Project</th><th scope="col">Billing</th><th scope="col" className="num">Team</th><th scope="col" className="num">Revenue</th><th scope="col" className="num">Cost</th><th scope="col" className="num">Profit</th><th scope="col">Margin</th><th scope="col">Health</th></tr></thead>
                <tbody>
                  {data.projects.map((p) => {
                    const [hl, ht] = HEALTH[p.health] || [p.health, 'muted']
                    return (
                      <tr key={p.projectId} className="pcm-click" onClick={() => onOpen(p.projectId)} tabIndex={0} onKeyDown={(e) => { if (e.key === 'Enter') onOpen(p.projectId) }}>
                        <td><strong>{p.project}</strong><span className="muted small block">{p.client}</span></td>
                        <td className="small">{MODEL_LABEL[p.billingModel] || '\u2014'}</td>
                        <td className="num">{p.team}</td>
                        <td className="num">{cur.money(p.revenue)}</td>
                        <td className="num">{cur.money(p.cost)}</td>
                        <td className={`num ${p.profit < 0 ? 'pcm-neg' : 'pcm-pos'}`}>{cur.money(p.profit)}</td>
                        <td><MarginBar value={p.marginPct} target={p.targetPct} /></td>
                        <td><span className={`pcm-pill ${ht}`}>{hl}</span></td>
                      </tr>
                    )
                  })}
                  {!data.projects.length && <tr><td colSpan={8} className="muted">No projects in PCM yet.</td></tr>}
                </tbody>
              </table>
            </div>
          </section>

          {data.people.length > 0 && (
            <section className="panel">
              <PanelHead title="People and bench cost" hint={`In ${monthLabel(data.peopleMonth, true)}. Bench = paid time not given to any project.`} />
              <div className="table-wrap">
                <table className="table compact">
                  <thead><tr><th scope="col">Person</th><th scope="col" className="num">Monthly cost</th><th scope="col">On projects</th><th scope="col" className="num">Projects</th><th scope="col" className="num">Bench cost</th></tr></thead>
                  <tbody>
                    {data.people.map((p) => (
                      <tr key={p.userId}>
                        <td><strong>{p.name}</strong><span className="muted small block">{[p.code, p.designation].filter(Boolean).join(' \u00b7 ')}</span></td>
                        <td className="num">{p.monthlyCost == null ? <span className="pcm-pill muted">Not set</span> : cur.money(p.monthlyCost)}</td>
                        <td><UseBar value={p.allocatedPct} /></td>
                        <td className="num">{p.projects}</td>
                        <td className={`num ${p.benchCost > 0 ? 'pcm-warn' : ''}`}>{cur.money(p.benchCost)}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </section>
          )}
        </>
      )}
    </>
  )
}

function MoneyTip({ active, payload, label }) {
  const cur = useCur()
  if (!active || !payload || !payload.length) return null
  return (
    <div className="tip pcm-tip">
      <b>{label}</b>
      {payload.map((p) => <div key={p.dataKey}><i style={{ background: p.color || p.stroke }} /> {p.name}: {cur.money(p.value * cur.rate)}</div>)}
    </div>
  )
}

function MarginBar({ value, target }) {
  if (value == null) return <span className="muted small">{'\u2014'}</span>
  const tone = value < 0 ? 'bad' : value < target ? 'warn' : 'good'
  return (
    <div className={`pcm-mbar ${tone}`} title={`Margin ${pct(value)}, target ${pct(target)}`}>
      <span className="track"><span className="fill" style={{ width: `${Math.max(0, Math.min(100, value))}%` }} /><span className="tgt" style={{ left: `${Math.min(100, target)}%` }} /></span>
      <b>{pct(value)}</b>
    </div>
  )
}

function UseBar({ value }) {
  const tone = value > 100 ? 'bad' : value >= 80 ? 'good' : 'warn'
  return (
    <div className={`pcm-mbar ${tone}`}>
      <span className="track"><span className="fill" style={{ width: `${Math.min(100, value)}%` }} /></span>
      <b>{Math.round(value)}%</b>
    </div>
  )
}

// ====================================================================== projects

function Projects({ openId, onOpen, onToast }) {
  const [rows, setRows] = useState(null)
  const [q, setQ] = useState('')
  const [error, setError] = useState('')
  const load = useCallback(() => api.pcmProjects().then((r) => { setRows(r); setError('') }).catch((e) => setError(e.message)), [])
  useEffect(() => { load() }, [load])
  useEffect(() => {
    if (!openId && rows && rows.length) onOpen(rows[0].projectId)
  }, [rows, openId, onOpen])

  const shown = (rows || []).filter((r) => !q || `${r.project} ${r.client}`.toLowerCase().includes(q.toLowerCase()))
  const byClient = []
  for (const r of shown) {
    const last = byClient[byClient.length - 1]
    if (last && last.clientId === r.clientId) last.items.push(r)
    else byClient.push({ clientId: r.clientId, client: r.client, items: [r] })
  }

  return (
    <div className="pcm-projects">
      <aside className="panel pcm-plist" aria-label="Projects">
        <input className="search" placeholder="Search project or client" value={q} onChange={(e) => setQ(e.target.value)} aria-label="Search projects" />
        {error && <div className="alert error" role="alert">{error}</div>}
        {!rows && <p className="muted small">Loading...</p>}
        {byClient.map((g) => (
          <div key={g.clientId} className="pcm-pgroup">
            <p className="pcm-pclient">{g.client}</p>
            {g.items.map((r) => (
              <button key={r.projectId} type="button" className={`pcm-pitem${openId === r.projectId ? ' on' : ''}`} onClick={() => onOpen(r.projectId)}>
                <span>{r.project}{r.status !== 'ACTIVE' && <small className="muted"> ({r.status.toLowerCase()})</small>}</span>
                <small className={r.configured ? 'ok' : 'todo'}>{r.configured ? `${MODEL_LABEL[r.billingModel]} \u00b7 ${r.currency} \u00b7 ${r.team} people` : 'Billing not set'}</small>
              </button>
            ))}
          </div>
        ))}
        {rows && !rows.length && <p className="muted small">No projects yet. Add projects in Project Management first.</p>}
      </aside>
      <div className="pcm-pdetail">
        {openId ? <ProjectDetail key={openId} id={openId} onToast={onToast} onChanged={load} /> : <p className="muted">Choose a project.</p>}
      </div>
    </div>
  )
}

function ProjectDetail({ id, onToast, onChanged }) {
  const cur = useCur()
  const [d, setD] = useState(null)
  const [error, setError] = useState('')
  const [people, setPeople] = useState([])
  const load = useCallback(() => api.pcmProject(id).then((x) => { setD(x); setError('') }).catch((e) => setError(e.message)), [id])
  useEffect(() => { load(); api.pcmPeople().then(setPeople).catch(() => {}) }, [load])
  const changed = (text) => { onToast(text); load(); onChanged() }

  if (error) return <div className="alert error" role="alert">{error}</div>
  if (!d) return <p className="muted">Loading the cost plan...</p>
  const t = d.totals
  const [hl, ht] = HEALTH[d.finance ? (t.revenue === 0 && t.cost === 0 ? 'IDLE' : t.marginPct == null || t.marginPct < 0 ? 'LOSS' : t.marginPct < d.targetPct ? 'WATCH' : 'HEALTHY') : 'NOT_SET']

  return (
    <div className="pcm-detail">
      <header className="panel pcm-dhead">
        <div>
          <p className="muted small">{d.client}</p>
          <h2>{d.project}</h2>
          <p className="muted small">{monthLabel(d.from, true)} to {monthLabel(d.to, true)}{' \u00b7 '}{d.months.length} months</p>
        </div>
        <span className={`pcm-pill big ${ht}`}>{hl}</span>
      </header>

      <section className="summary pcm-summary" aria-label="Project totals">
        <Stat label="Revenue" value={cur.money(t.revenue, { compact: true })} note={d.finance ? `${MODEL_LABEL[d.finance.billingModel]} in ${d.finance.currency}` : 'Billing not set'} />
        <Stat label="Cost" value={cur.money(t.cost, { compact: true })} note={`Team ${cur.money(t.people, { compact: true })}`} />
        <Stat label="Profit" value={cur.money(t.profit, { compact: true })} tone={t.profit < 0 ? 'bad' : 'good'} note="Kept by Suma Soft" />
        <Stat label="Margin" value={pct(t.marginPct)} tone={t.marginPct == null ? '' : t.marginPct < 0 ? 'bad' : t.marginPct < d.targetPct ? 'warn' : 'good'} note={`Target ${pct(d.targetPct)}`} />
      </section>

      {d.warnings.length > 0 && <ul className="pcm-warnings">{d.warnings.map((w) => <li key={w}>{w}</li>)}</ul>}

      <Advice d={d} />

      <BillingForm d={d} onSaved={changed} />
      <TeamPanel d={d} people={people} onChanged={changed} />
      <ExpensesPanel d={d} onChanged={changed} />

      <section className="panel">
        <PanelHead title="Month by month" hint={`Amounts in ${cur.code}`} />
        <div className="table-wrap">
          <table className="table compact">
            <thead><tr><th scope="col">Month</th><th scope="col" className="num">Revenue</th><th scope="col" className="num">Team</th><th scope="col" className="num">Overhead</th><th scope="col" className="num">Expenses</th><th scope="col" className="num">Profit</th><th scope="col" className="num">Margin</th></tr></thead>
            <tbody>
              {d.months.map((m) => (
                <tr key={m.month}>
                  <td>{monthLabel(m.month, true)}</td>
                  <td className="num">{cur.money(m.revenue)}</td>
                  <td className="num">{cur.money(m.people)}</td>
                  <td className="num">{cur.money(m.overhead)}</td>
                  <td className="num">{cur.money(m.expenses)}</td>
                  <td className={`num ${m.profit < 0 ? 'pcm-neg' : 'pcm-pos'}`}>{cur.money(m.profit)}</td>
                  <td className="num">{pct(m.marginPct)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </section>
    </div>
  )
}

/** The recommendations for one project: price, salary budget, and what a new hire can be paid. */
function Advice({ d }) {
  const cur = useCur()
  const n = Math.max(1, d.months.length)
  const t = d.totals
  const R = t.revenue / n
  const P = t.people / n
  const E = t.expenses / n
  const o = d.overheadPct / 100
  const target = d.targetPct / 100
  const C = P * (1 + o) + E
  const hoursMonth = d.finance && d.finance.billingModel === 'HOURLY' ? d.finance.billableHours : d.settings.workingDays * d.settings.hoursPerDay
  const breakEven = C
  const recommended = target < 1 ? C / (1 - target) : C
  const premiumT = Math.min(0.9, target + 0.1)
  const premium = C / (1 - premiumT)
  const teamBudget = Math.max(0, (R * (1 - target) - E) / (1 + o))
  const headroom = teamBudget - P
  const extra = 0.1 // employer PF, insurance, laptop... on top of the CTC
  const hireCtc = headroom > 0 ? headroom / (1 + extra) : 0
  const avgPerson = d.team.length ? d.team.reduce((s, x) => s + (x.monthlyCost || 0), 0) / d.team.length : 0
  const priceWithOneMore = avgPerson > 0 ? ((P + avgPerson) * (1 + o) + E) / (1 - target) : 0
  const totalLabel = d.finance && d.finance.billingModel === 'FIXED' ? 'for the whole contract' : `for ${n} months`

  let verdict
  if (!d.finance) verdict = ['muted', 'Set up billing below to compare the price with the cost.']
  else if (C === 0) verdict = ['muted', 'Add the team (and their monthly cost) below to see the recommendations.']
  else if (R < breakEven) verdict = ['bad', `The client pays ${cur.money(R)} a month, but the project costs ${cur.money(C)}. Raise the price to at least ${cur.money(recommended)} a month, or reduce the team.`]
  else if (R < recommended) verdict = ['warn', `Profitable, but below the ${pct(d.targetPct)} target. To reach it, charge ${cur.money(recommended)} a month (${cur.money(recommended - R)} more).`]
  else verdict = ['good', `On target: the client pays ${cur.money(R)} a month against a recommended ${cur.money(recommended)}.`]

  return (
    <section className="panel pcm-advice">
      <PanelHead title="Recommendations" hint={`Monthly averages over ${n} months. Target margin ${pct(d.targetPct)}, overhead ${pct(d.overheadPct)}.`} />
      <p className={`pcm-verdict ${verdict[0]}`}>{verdict[1]}</p>
      <div className="pcm-advice-grid">
        <article>
          <h3>What to charge the client</h3>
          <dl className="pcm-ladder">
            <div className="lo"><dt>Lowest (no profit)</dt><dd>{cur.money(breakEven)}<small>/ month</small></dd></div>
            <div className="mid"><dt>Recommended ({pct(d.targetPct)} margin)</dt><dd>{cur.money(recommended)}<small>/ month</small></dd></div>
            <div className="hi"><dt>Premium ({pct(premiumT * 100)} margin)</dt><dd>{cur.money(premium)}<small>/ month</small></dd></div>
          </dl>
          <p className="small muted">Recommended {totalLabel}: <b>{cur.money(recommended * n)}</b> + GST {pct(d.settings.gstPct)} = {cur.money(recommended * n * (1 + d.settings.gstPct / 100))}.
            {hoursMonth > 0 && <> Per hour: <b>{cur.money(recommended / hoursMonth, { decimals: true })}</b> at {Math.round(hoursMonth)} h a month.</>}</p>
        </article>
        <article>
          <h3>Salary budget for this project</h3>
          <p className="pcm-big">{cur.money(teamBudget)}<small> / month for the whole team</small></p>
          <p className="small">That is the most the team can cost while the project still makes {pct(d.targetPct)}. Today the team costs <b>{cur.money(P)}</b> a month.</p>
          <div className="pcm-gauge"><span style={{ width: `${teamBudget > 0 ? Math.min(100, (P / teamBudget) * 100) : 100}%` }} className={P > teamBudget ? 'bad' : 'good'} /></div>
          <p className="small muted">{teamBudget > 0 ? `${Math.round((P / teamBudget) * 100)}% of the budget used` : 'No budget: the price does not cover the expenses and the target profit.'}</p>
        </article>
        <article>
          <h3>Hiring someone for this project</h3>
          {headroom > 0 ? (
            <>
              <p className="pcm-big">{cur.money(hireCtc)}<small> / month CTC</small></p>
              <p className="small">= <b>{cur.yearly(hireCtc)}</b> for one full-time person, and the target profit is still kept.
                Offer between <b>{cur.yearly(hireCtc * 0.8)}</b> and <b>{cur.yearly(hireCtc)}</b>; part time (50%) can be up to {cur.yearly(hireCtc * 2)}.</p>
              <p className="small muted">About 10% on top of the CTC is kept for PF, insurance and laptop.</p>
            </>
          ) : (
            <>
              <p className="pcm-big bad">No room<small> at today&apos;s price</small></p>
              <p className="small">{avgPerson > 0 ? <>To add one more person like the current team ({cur.yearly(avgPerson)}), charge about <b>{cur.money(priceWithOneMore)}</b> a month.</> : 'Add the team and their monthly cost first.'}</p>
            </>
          )}
        </article>
      </div>
      <SplitBar revenue={R} people={P} overhead={P * o} expenses={E} />
    </section>
  )
}

function BillingForm({ d, onSaved }) {
  const cur = useCur()
  const f = d.finance
  const [form, setForm] = useState({
    billingModel: f ? f.billingModel : 'MONTHLY', currency: f ? f.currency : 'INR', contractValue: f ? String(f.contractValue) : '',
    billableHours: f ? String(f.billableHours || '') : '', startMonth: f ? f.startMonth : thisMonth(), endMonth: f && f.endMonth ? f.endMonth : '',
    targetMarginPct: f && f.targetMarginPct != null ? String(f.targetMarginPct) : '', overheadPct: f && f.overheadPct != null ? String(f.overheadPct) : '', notes: f && f.notes ? f.notes : '',
  })
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const set = (k) => (e) => setForm({ ...form, [k]: e.target.value })
  const valueLabel = form.billingModel === 'HOURLY' ? 'Rate per hour' : form.billingModel === 'MONTHLY' ? 'Fee per month' : 'Whole contract value'
  const rate = (cur.list.find((c) => c.code === form.currency) || { inrPerUnit: 1 }).inrPerUnit

  async function save(e) {
    e.preventDefault()
    setBusy(true)
    setError('')
    try {
      const num = (v) => (v === '' ? null : Number(v))
      const r = await api.pcmSaveFinance(d.projectId, {
        ...form, contractValue: num(form.contractValue), billableHours: num(form.billableHours), endMonth: form.endMonth || null,
        targetMarginPct: num(form.targetMarginPct), overheadPct: num(form.overheadPct), notes: form.notes || null,
      })
      onSaved(r.message)
    } catch (err) {
      setError(err.message)
    } finally {
      setBusy(false)
    }
  }

  return (
    <section className="panel">
      <PanelHead title="How the client pays" hint="The contract can be in any currency. It is converted with the rate on the Settings tab." />
      <form className="pcm-form" onSubmit={save}>
        <div className="segmented" role="radiogroup" aria-label="Billing model">
          {Object.entries(MODEL_LABEL).map(([k, l]) => (
            <button key={k} type="button" role="radio" aria-checked={form.billingModel === k} className={form.billingModel === k ? 'on' : ''} onClick={() => setForm({ ...form, billingModel: k })}>{l}</button>
          ))}
        </div>
        <div className="pcm-fields">
          <Field label="Currency of the contract">
            <select value={form.currency} onChange={set('currency')}>{cur.list.map((c) => <option key={c.code} value={c.code}>{`${c.code} \u00b7 ${c.name}`}</option>)}</select>
          </Field>
          <Field label={`${valueLabel} (${form.currency})`} hint={form.currency !== 'INR' && form.contractValue ? `= \u20b9${Math.round(Number(form.contractValue) * rate).toLocaleString('en-IN')}` : null}>
            <input type="number" min="0" step="any" value={form.contractValue} onChange={set('contractValue')} required />
          </Field>
          {form.billingModel === 'HOURLY' && (
            <Field label="Hours billed per month"><input type="number" min="1" step="any" value={form.billableHours} onChange={set('billableHours')} required /></Field>
          )}
          <Field label="Start month"><input type="month" value={form.startMonth} onChange={set('startMonth')} required /></Field>
          <Field label={form.billingModel === 'FIXED' ? 'End month' : 'End month (empty = ongoing)'}><input type="month" value={form.endMonth} onChange={set('endMonth')} required={form.billingModel === 'FIXED'} /></Field>
          <Field label={`Target margin % (empty = ${d.settings.targetMarginPct})`}><input type="number" min="0" max="99" step="any" value={form.targetMarginPct} onChange={set('targetMarginPct')} /></Field>
          <Field label={`Overhead % (empty = ${d.settings.overheadPct})`} hint="Office, HR, admin, tools for everyone"><input type="number" min="0" max="300" step="any" value={form.overheadPct} onChange={set('overheadPct')} /></Field>
        </div>
        <Field label="Notes"><input value={form.notes} maxLength={500} onChange={set('notes')} placeholder="For example: price agreed in the 2026 contract, review in April" /></Field>
        {error && <div className="alert error" role="alert">{error}</div>}
        <div className="pcm-form-actions"><button type="submit" className="btn primary" disabled={busy}>{busy ? 'Saving...' : 'Save billing'}</button></div>
      </form>
    </section>
  )
}

function TeamPanel({ d, people, onChanged }) {
  const cur = useCur()
  const [form, setForm] = useState({ userId: '', allocationPct: '100', fromMonth: d.finance ? d.finance.startMonth : thisMonth(), toMonth: '' })
  const [edit, setEdit] = useState(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const inTeam = new Set(d.team.map((x) => x.userId))

  async function run(fn) {
    setBusy(true)
    setError('')
    try {
      const r = await fn()
      setEdit(null)
      onChanged(r.message)
    } catch (e) {
      setError(e.message)
    } finally {
      setBusy(false)
    }
  }

  return (
    <section className="panel">
      <PanelHead title="Team on this project" hint="Who works here and what share of their time. Their monthly cost comes from People & salaries.">
        <button type="button" className="btn small" disabled={busy} onClick={() => run(() => api.pcmImportTeam(d.projectId))}>Import assigned people</button>
      </PanelHead>
      <div className="table-wrap">
        <table className="table compact">
          <thead><tr><th scope="col">Person</th><th scope="col" className="num">Share</th><th scope="col">Months</th><th scope="col" className="num">Monthly cost</th><th scope="col" className="num">Cost to project / month</th><th scope="col" className="num">All projects</th><th scope="col"><span className="sr-only">Actions</span></th></tr></thead>
          <tbody>
            {d.team.map((a) => (
              edit && edit.id === a.id ? (
                <tr key={a.id}>
                  <td><strong>{a.name}</strong></td>
                  <td><input className="pcm-mini" type="number" min="1" max="100" value={edit.allocationPct} onChange={(e) => setEdit({ ...edit, allocationPct: e.target.value })} aria-label="Share of time %" /></td>
                  <td className="nowrap"><input className="pcm-mini m" type="month" value={edit.fromMonth} onChange={(e) => setEdit({ ...edit, fromMonth: e.target.value })} aria-label="From month" /> <input className="pcm-mini m" type="month" value={edit.toMonth || ''} onChange={(e) => setEdit({ ...edit, toMonth: e.target.value })} aria-label="To month" /></td>
                  <td colSpan={3} />
                  <td className="nowrap">
                    <button type="button" className="btn small primary" disabled={busy} onClick={() => run(() => api.pcmUpdateAllocation(a.id, { allocationPct: Number(edit.allocationPct), fromMonth: edit.fromMonth, toMonth: edit.toMonth || null }))}>Save</button>
                    <button type="button" className="btn small ghost" onClick={() => setEdit(null)}>Cancel</button>
                  </td>
                </tr>
              ) : (
                <tr key={a.id}>
                  <td><strong>{a.name}</strong><span className="muted small block">{[a.code, a.designation].filter(Boolean).join(' \u00b7 ')}</span></td>
                  <td className="num">{a.allocationPct}%</td>
                  <td className="small nowrap">{monthLabel(a.fromMonth)} {'\u2192'} {a.toMonth ? monthLabel(a.toMonth) : 'ongoing'}</td>
                  <td className="num">{a.monthlyCost == null ? <span className="pcm-pill warn">Not set</span> : <>{cur.money(a.monthlyCost)}<span className="muted small block">{cur.yearly(a.monthlyCost)}</span></>}</td>
                  <td className="num"><b>{cur.money(a.monthlyShare)}</b></td>
                  <td className={`num ${a.totalPctThatMonth > 100 ? 'pcm-neg' : ''}`}>{a.totalPctThatMonth}%</td>
                  <td className="nowrap">
                    <button type="button" className="btn small ghost" onClick={() => setEdit({ id: a.id, allocationPct: a.allocationPct, fromMonth: a.fromMonth, toMonth: a.toMonth })}>Edit</button>
                    <button type="button" className="btn small ghost danger" disabled={busy} onClick={() => run(() => api.pcmRemoveAllocation(a.id))}>Remove</button>
                  </td>
                </tr>
              )
            ))}
            {!d.team.length && <tr><td colSpan={7} className="muted">Nobody yet. Add people below, or import the people assigned to this project.</td></tr>}
          </tbody>
        </table>
      </div>
      <form className="pcm-inline" onSubmit={(e) => { e.preventDefault(); run(() => api.pcmAddAllocation(d.projectId, { userId: Number(form.userId), allocationPct: Number(form.allocationPct), fromMonth: form.fromMonth, toMonth: form.toMonth || null })) }}>
        <Field label="Person">
          <select value={form.userId} onChange={(e) => setForm({ ...form, userId: e.target.value })} required>
            <option value="">Choose...</option>
            {people.filter((p) => !inTeam.has(p.userId)).map((p) => <option key={p.userId} value={p.userId}>{p.name}{p.designation ? ` \u00b7 ${p.designation}` : ''}{p.monthlyCost == null ? ' (cost not set)' : ''}</option>)}
          </select>
        </Field>
        <Field label="Share of time %"><input type="number" min="1" max="100" value={form.allocationPct} onChange={(e) => setForm({ ...form, allocationPct: e.target.value })} required /></Field>
        <Field label="From"><input type="month" value={form.fromMonth} onChange={(e) => setForm({ ...form, fromMonth: e.target.value })} required /></Field>
        <Field label="To (optional)"><input type="month" value={form.toMonth} onChange={(e) => setForm({ ...form, toMonth: e.target.value })} /></Field>
        <button type="submit" className="btn primary" disabled={busy || !form.userId}>Add to team</button>
      </form>
      {error && <div className="alert error" role="alert">{error}</div>}
    </section>
  )
}

function ExpensesPanel({ d, onChanged }) {
  const cur = useCur()
  const [form, setForm] = useState({ category: 'TOOLS', description: '', amount: '', month: thisMonth(), recurring: false, endMonth: '' })
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const cat = Object.fromEntries(CATS)

  async function run(fn, reset) {
    setBusy(true)
    setError('')
    try {
      const r = await fn()
      if (reset) setForm({ ...form, description: '', amount: '' })
      onChanged(r.message)
    } catch (e) {
      setError(e.message)
    } finally {
      setBusy(false)
    }
  }

  return (
    <section className="panel">
      <PanelHead title="Other project expenses" hint="Tools, licences, servers, travel... Amounts in INR." />
      <div className="table-wrap">
        <table className="table compact">
          <thead><tr><th scope="col">What</th><th scope="col">Type</th><th scope="col">When</th><th scope="col" className="num">Amount</th><th scope="col"><span className="sr-only">Actions</span></th></tr></thead>
          <tbody>
            {d.expenses.map((x) => (
              <tr key={x.id}>
                <td><strong>{x.description}</strong><span className="muted small block">{cat[x.category] || x.category}</span></td>
                <td className="small">{x.recurring ? 'Every month' : 'One time'}</td>
                <td className="small nowrap">{monthLabel(x.month)}{x.recurring ? ` \u2192 ${x.endMonth ? monthLabel(x.endMonth) : 'project end'}` : ''}</td>
                <td className="num">{cur.money(x.amount)}{x.recurring && <small className="muted"> / month</small>}</td>
                <td><button type="button" className="btn small ghost danger" disabled={busy} onClick={() => run(() => api.pcmRemoveExpense(x.id))}>Remove</button></td>
              </tr>
            ))}
            {!d.expenses.length && <tr><td colSpan={5} className="muted">No expenses yet.</td></tr>}
          </tbody>
        </table>
      </div>
      <form className="pcm-inline" onSubmit={(e) => {
        e.preventDefault()
        run(() => api.pcmAddExpense(d.projectId, { ...form, amount: Number(form.amount), endMonth: form.recurring && form.endMonth ? form.endMonth : null }), true)
      }}>
        <Field label="Category"><select value={form.category} onChange={(e) => setForm({ ...form, category: e.target.value })}>{CATS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select></Field>
        <Field label="What for"><input value={form.description} maxLength={200} onChange={(e) => setForm({ ...form, description: e.target.value })} placeholder="Zendesk licence" required /></Field>
        <Field label="Amount (INR)"><input type="number" min="1" step="any" value={form.amount} onChange={(e) => setForm({ ...form, amount: e.target.value })} required /></Field>
        <Field label={form.recurring ? 'First month' : 'Month'}><input type="month" value={form.month} onChange={(e) => setForm({ ...form, month: e.target.value })} required /></Field>
        <label className="pcm-check"><input type="checkbox" checked={form.recurring} onChange={(e) => setForm({ ...form, recurring: e.target.checked })} /> Every month</label>
        {form.recurring && <Field label="Until (optional)"><input type="month" value={form.endMonth} onChange={(e) => setForm({ ...form, endMonth: e.target.value })} /></Field>}
        <button type="submit" className="btn primary" disabled={busy}>Add expense</button>
      </form>
      {error && <div className="alert error" role="alert">{error}</div>}
    </section>
  )
}

// ====================================================================== calculator (nothing is saved)

function Calculator({ settings }) {
  const cur = useCur()
  const [mode, setMode] = useState('budget')
  const s = settings || { targetMarginPct: 30, overheadPct: 15, gstPct: 18, workingDays: 22, hoursPerDay: 8 }
  const [inCode, setInCode] = useState(cur.code)
  const inRate = (cur.list.find((c) => c.code === inCode) || { inrPerUnit: 1 }).inrPerUnit
  const toInr = (v) => n0(Number(v)) * inRate
  const [a, setA] = useState({ amount: '100000', per: 'MONTH', months: '12', withGst: false, target: String(s.targetMarginPct), overhead: String(s.overheadPct), gst: String(s.gstPct), expenses: '0', team: '2' })
  const [rows, setRows] = useState([{ role: 'L1 Support engineer', count: '2', pay: '30000', share: '100' }, { role: 'Team Leader', count: '1', pay: '70000', share: '25' }])
  const [payIn, setPayIn] = useState('MONTH')
  const [b, setB] = useState({ months: '12', expenses: '0', target: String(s.targetMarginPct), overhead: String(s.overheadPct), gst: String(s.gstPct), extra: '10' })
  const setAk = (k) => (e) => setA({ ...a, [k]: e.target.type === 'checkbox' ? e.target.checked : e.target.value })
  const setBk = (k) => (e) => setB({ ...b, [k]: e.target.value })
  const hours = s.workingDays * s.hoursPerDay

  // ---- mode A: the client's budget -> what we can pay
  const months = Math.max(1, n0(Number(a.months)))
  const gst = n0(Number(a.gst)) / 100
  const paid = toInr(a.amount) * (a.per === 'TOTAL' ? 1 : months)            // whole contract, INR
  const revenue = a.withGst ? paid / (1 + gst) : paid
  const gstAmount = a.withGst ? paid - revenue : revenue * gst
  const target = Math.min(0.99, n0(Number(a.target)) / 100)
  const ovh = n0(Number(a.overhead)) / 100
  const profit = revenue * target
  const exp = toInr(a.expenses) * months
  const teamTotal = Math.max(0, (revenue - profit - exp) / (1 + ovh))
  const overheadAmount = teamTotal * ovh
  const perMonth = teamTotal / months
  const team = Math.max(1, Math.round(n0(Number(a.team))))
  const perPerson = perMonth / team
  const perPersonCtc = perPerson / 1.1

  // ---- mode B: our team -> what to charge
  const bMonths = Math.max(1, n0(Number(b.months)))
  const extra = n0(Number(b.extra)) / 100
  // monthly pay of one person in INR: typed per month, or per year (LPA when typing in INR)
  const monthlyPay = (r) => (payIn === 'YEAR' ? (inCode === 'INR' ? n0(Number(r.pay)) * 1e5 / 12 : toInr(r.pay) / 12) : toInr(r.pay))
  const teamMonthly = rows.reduce((sum, r) => sum + n0(Number(r.count)) * monthlyPay(r) * (1 + extra) * (n0(Number(r.share)) / 100), 0)
  const fte = rows.reduce((sum, r) => sum + n0(Number(r.count)) * n0(Number(r.share)) / 100, 0)
  const bOvh = n0(Number(b.overhead)) / 100
  const bCost = teamMonthly * (1 + bOvh) + toInr(b.expenses)
  const bTarget = Math.min(0.99, n0(Number(b.target)) / 100)
  const bPrice = bCost / (1 - bTarget)
  const bPremium = bCost / (1 - Math.min(0.9, bTarget + 0.1))
  const bGst = n0(Number(b.gst)) / 100

  return (
    <div className="pcm-calc">
      <div className="pcm-calc-top">
        <div className="segmented" role="tablist" aria-label="Calculator">
          <button type="button" role="tab" aria-selected={mode === 'budget'} className={mode === 'budget' ? 'on' : ''} onClick={() => setMode('budget')}>Client&apos;s budget {'\u2192'} what we can pay</button>
          <button type="button" role="tab" aria-selected={mode === 'team'} className={mode === 'team' ? 'on' : ''} onClick={() => setMode('team')}>Our team {'\u2192'} what to charge</button>
        </div>
        <label className="pcm-inline-select"><span>Type amounts in</span>
          <select value={inCode} onChange={(e) => setInCode(e.target.value)}>{cur.list.map((c) => <option key={c.code} value={c.code}>{c.code}</option>)}</select>
        </label>
        <span className="muted small">Results are shown in {cur.code}. Nothing here is saved.</span>
      </div>

      {mode === 'budget' && (
        <div className="grid two pcm-calc-grid">
          <section className="panel">
            <PanelHead title="The deal" hint="Type what the client will pay." />
            <div className="pcm-fields">
              <Field label={`Client pays (${inCode})`}><input type="number" min="0" step="any" value={a.amount} onChange={setAk('amount')} /></Field>
              <Field label="That amount is">
                <select value={a.per} onChange={setAk('per')}><option value="MONTH">Per month</option><option value="TOTAL">For the whole project</option></select>
              </Field>
              <Field label="Project length (months)"><input type="number" min="1" max="120" value={a.months} onChange={setAk('months')} /></Field>
              <Field label="People in the team"><input type="number" min="1" max="500" value={a.team} onChange={setAk('team')} /></Field>
              <Field label="Target profit %"><input type="number" min="0" max="90" step="any" value={a.target} onChange={setAk('target')} /></Field>
              <Field label="Overhead %" hint="Office, HR, admin"><input type="number" min="0" max="300" step="any" value={a.overhead} onChange={setAk('overhead')} /></Field>
              <Field label={`Other expenses per month (${inCode})`}><input type="number" min="0" step="any" value={a.expenses} onChange={setAk('expenses')} /></Field>
              <Field label="GST %"><input type="number" min="0" max="50" step="any" value={a.gst} onChange={setAk('gst')} /></Field>
            </div>
            <label className="pcm-check"><input type="checkbox" checked={a.withGst} onChange={setAk('withGst')} /> The amount already includes GST</label>
          </section>
          <section className="panel pcm-result">
            <PanelHead title="Result" hint={`For ${months} months`} />
            <dl className="pcm-rows">
              <div><dt>Client pays in total</dt><dd>{cur.money(revenue + gstAmount)}</dd></div>
              <div className="sub"><dt>GST (goes to the government)</dt><dd>{cur.money(gstAmount)}</dd></div>
              <div><dt>Our revenue (without GST)</dt><dd>{cur.money(revenue)}</dd></div>
              <div className="good"><dt>Profit kept by Suma Soft ({pct(target * 100)})</dt><dd>{cur.money(profit)}</dd></div>
              <div className="sub"><dt>Other expenses</dt><dd>{cur.money(exp)}</dd></div>
              <div className="sub"><dt>Overhead ({pct(ovh * 100)} of salaries)</dt><dd>{cur.money(overheadAmount)}</dd></div>
              <div className="strong"><dt>Salary budget for the team</dt><dd>{cur.money(teamTotal)}</dd></div>
            </dl>
            <div className="pcm-pay">
              <div><span>Team per month</span><b>{cur.money(perMonth)}</b></div>
              <div><span>Each person per month (cost)</span><b>{cur.money(perPerson)}</b></div>
              <div className="hl"><span>Each person: CTC to offer</span><b>{cur.money(perPersonCtc)} <small>/ month</small></b><em>{cur.yearly(perPersonCtc)}</em></div>
              <div><span>Each person per hour</span><b>{cur.money(perPerson / hours, { decimals: true })}</b><em>{hours} h a month</em></div>
            </div>
            {revenue - profit - exp <= 0 && <p className="pcm-verdict bad">The expenses and the profit take the whole amount: there is nothing left for salaries. Ask for more, or lower the expenses.</p>}
            <SplitBar revenue={revenue} people={teamTotal} overhead={overheadAmount} expenses={exp} />
          </section>
        </div>
      )}

      {mode === 'team' && (
        <div className="grid two pcm-calc-grid">
          <section className="panel">
            <PanelHead title="The team we need">
              <label className="pcm-inline-select"><span>Pay typed as</span>
                <select value={payIn} onChange={(e) => setPayIn(e.target.value)}>
                  <option value="MONTH">Monthly CTC</option>
                  <option value="YEAR">{inCode === 'INR' ? 'LPA (lakhs per year)' : 'Yearly CTC'}</option>
                </select>
              </label>
            </PanelHead>
            <div className="table-wrap">
              <table className="table compact pcm-team-table">
                <thead><tr><th scope="col">Role</th><th scope="col">People</th><th scope="col">{payIn === 'YEAR' ? (inCode === 'INR' ? 'LPA each' : `Per year (${inCode})`) : `Per month (${inCode})`}</th><th scope="col">Time on project %</th><th scope="col"><span className="sr-only">Remove</span></th></tr></thead>
                <tbody>
                  {rows.map((r, i) => (
                    <tr key={i}>
                      <td><input value={r.role} onChange={(e) => setRows(rows.map((x, j) => (j === i ? { ...x, role: e.target.value } : x)))} aria-label="Role" /></td>
                      <td><input className="pcm-mini" type="number" min="0" step="any" value={r.count} onChange={(e) => setRows(rows.map((x, j) => (j === i ? { ...x, count: e.target.value } : x)))} aria-label="People" /></td>
                      <td><input className="pcm-mini w" type="number" min="0" step="any" value={r.pay} onChange={(e) => setRows(rows.map((x, j) => (j === i ? { ...x, pay: e.target.value } : x)))} aria-label="Pay" /></td>
                      <td><input className="pcm-mini" type="number" min="0" max="100" step="any" value={r.share} onChange={(e) => setRows(rows.map((x, j) => (j === i ? { ...x, share: e.target.value } : x)))} aria-label="Time on project %" /></td>
                      <td><button type="button" className="btn small ghost danger" onClick={() => setRows(rows.filter((_, j) => j !== i))} aria-label="Remove row">{'\u00d7'}</button></td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            <button type="button" className="btn small" onClick={() => setRows([...rows, { role: '', count: '1', pay: '', share: '100' }])}>+ Add role</button>
            <div className="pcm-fields">
              <Field label="Project length (months)"><input type="number" min="1" max="120" value={b.months} onChange={setBk('months')} /></Field>
              <Field label="PF, insurance, laptop % on top of pay"><input type="number" min="0" max="100" step="any" value={b.extra} onChange={setBk('extra')} /></Field>
              <Field label="Overhead %"><input type="number" min="0" max="300" step="any" value={b.overhead} onChange={setBk('overhead')} /></Field>
              <Field label={`Other expenses per month (${inCode})`}><input type="number" min="0" step="any" value={b.expenses} onChange={setBk('expenses')} /></Field>
              <Field label="Target profit %"><input type="number" min="0" max="90" step="any" value={b.target} onChange={setBk('target')} /></Field>
              <Field label="GST %"><input type="number" min="0" max="50" step="any" value={b.gst} onChange={setBk('gst')} /></Field>
            </div>
          </section>
          <section className="panel pcm-result">
            <PanelHead title="What to charge" hint={`${Math.round(fte * 10) / 10} full-time people \u00b7 ${bMonths} months`} />
            <dl className="pcm-ladder">
              <div className="lo"><dt>Lowest (no profit)</dt><dd>{cur.money(bCost)}<small>/ month</small></dd></div>
              <div className="mid"><dt>Recommended ({pct(bTarget * 100)} profit)</dt><dd>{cur.money(bPrice)}<small>/ month</small></dd></div>
              <div className="hi"><dt>Premium ({pct(Math.min(90, bTarget * 100 + 10))} profit)</dt><dd>{cur.money(bPremium)}<small>/ month</small></dd></div>
            </dl>
            <div className="pcm-pay">
              <div className="hl"><span>Quote for {bMonths} months</span><b>{cur.money(bPrice * bMonths)}</b><em>+ GST = {cur.money(bPrice * bMonths * (1 + bGst))}</em></div>
              <div><span>Per hour (hourly billing)</span><b>{fte > 0 ? cur.money(bPrice / (fte * hours), { decimals: true }) : '\u2014'}</b><em>{hours} h per person a month</em></div>
              <div><span>Team cost per month</span><b>{cur.money(teamMonthly)}</b></div>
              <div><span>Profit kept per month</span><b>{cur.money(bPrice - bCost)}</b></div>
            </div>
            <SplitBar revenue={bPrice} people={teamMonthly} overhead={teamMonthly * bOvh} expenses={toInr(b.expenses)} />
          </section>
        </div>
      )}
    </div>
  )
}

// ====================================================================== people & salaries

function People({ settings, onToast }) {
  const cur = useCur()
  const [rows, setRows] = useState(null)
  const [q, setQ] = useState('')
  const [onlyMissing, setOnlyMissing] = useState(false)
  const [open, setOpen] = useState(null)
  const [form, setForm] = useState(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const load = useCallback(() => api.pcmPeople().then((r) => { setRows(r); setError('') }).catch((e) => setError(e.message)), [])
  useEffect(() => { load() }, [load])

  function start(p) {
    setOpen(p.userId)
    setForm({ effectiveFrom: thisMonth(), unit: 'MONTH', ctc: p.monthlyCtc != null ? String(p.monthlyCtc) : '', extra: p.extraMonthly != null ? String(p.extraMonthly) : '', note: '' })
  }

  async function save(p) {
    setBusy(true)
    setError('')
    try {
      const monthly = form.unit === 'LPA' ? Number(form.ctc) * 1e5 / 12 : Number(form.ctc)
      const r = await api.pcmSetCost(p.userId, { effectiveFrom: form.effectiveFrom, monthlyCtc: Math.round(monthly), extraMonthly: form.extra === '' ? 0 : Number(form.extra), note: form.note || null })
      onToast(r.message)
      setOpen(null)
      load()
    } catch (e) {
      setError(e.message)
    } finally {
      setBusy(false)
    }
  }

  const shown = (rows || []).filter((p) => (!onlyMissing || p.monthlyCost == null) && (!q || `${p.name} ${p.code} ${p.designation || ''}`.toLowerCase().includes(q.toLowerCase())))
  const missing = (rows || []).filter((p) => p.monthlyCost == null).length
  const payroll = (rows || []).reduce((s, p) => s + (p.monthlyCost || 0), 0)
  const hours = settings ? settings.workingDays * settings.hoursPerDay : 176

  return (
    <>
      <section className="summary pcm-summary" aria-label="Payroll">
        <Stat label="Monthly people cost" value={cur.money(payroll, { compact: true })} note={`${cur.yearly(payroll)} a year`} />
        <Stat label="People with a cost" value={rows ? rows.length - missing : '\u2014'} note={`of ${rows ? rows.length : 0} active people`} />
        <Stat label="Cost not set" value={missing} tone={missing ? 'warn' : 'good'} note={missing ? 'Their time counts as zero' : 'Everyone is set'} />
      </section>
      <section className="panel">
        <PanelHead title="People & salaries" hint={`Monthly cost = CTC + extras (PF, insurance, laptop, seat). Hourly cost uses ${hours} working hours a month. Salary amounts are not written to the audit log.`} />
        <div className="filters">
          <input className="search" placeholder="Search name, code or designation" value={q} onChange={(e) => setQ(e.target.value)} aria-label="Search people" />
          <label className="pcm-check"><input type="checkbox" checked={onlyMissing} onChange={(e) => setOnlyMissing(e.target.checked)} /> Only people without a cost</label>
        </div>
        {error && <div className="alert error" role="alert">{error}</div>}
        <div className="table-wrap">
          <table className="table">
            <thead><tr><th scope="col">Person</th><th scope="col" className="num">CTC / month</th><th scope="col" className="num">Per year</th><th scope="col" className="num">Extras / month</th><th scope="col" className="num">Total cost / month</th><th scope="col" className="num">Per hour</th><th scope="col">On projects</th><th scope="col"><span className="sr-only">Actions</span></th></tr></thead>
            <tbody>
              {shown.map((p) => (
                <PersonRows key={p.userId} p={p} open={open === p.userId} form={form} setForm={setForm} busy={busy}
                  onStart={() => start(p)} onCancel={() => setOpen(null)} onSave={() => save(p)} />
              ))}
              {rows && !shown.length && <tr><td colSpan={8} className="muted">Nobody matches.</td></tr>}
            </tbody>
          </table>
        </div>
      </section>
    </>
  )
}

function PersonRows({ p, open, form, setForm, busy, onStart, onCancel, onSave }) {
  const cur = useCur()
  return (
    <>
      <tr>
        <td><strong>{p.name}</strong><span className="muted small block">{[p.code, p.designation, p.role].filter(Boolean).join(' \u00b7 ')}</span></td>
        <td className="num">{p.monthlyCtc == null ? <span className="pcm-pill warn">Not set</span> : cur.money(p.monthlyCtc)}</td>
        <td className="num">{p.monthlyCtc == null ? '\u2014' : cur.yearly(p.monthlyCtc)}</td>
        <td className="num">{p.extraMonthly == null ? '\u2014' : cur.money(p.extraMonthly)}</td>
        <td className="num"><b>{p.monthlyCost == null ? '\u2014' : cur.money(p.monthlyCost)}</b>{p.costFrom && <span className="muted small block">from {monthLabel(p.costFrom)}</span>}</td>
        <td className="num">{p.hourlyCost == null ? '\u2014' : cur.money(p.hourlyCost, { decimals: true })}</td>
        <td><UseBar value={p.allocatedPct} /><span className="muted small">{p.projects} project{p.projects === 1 ? '' : 's'}</span></td>
        <td><button type="button" className="btn small" onClick={open ? onCancel : onStart}>{open ? 'Close' : p.monthlyCost == null ? 'Set cost' : 'Change'}</button></td>
      </tr>
      {open && form && (
        <tr className="pcm-edit-row">
          <td colSpan={8}>
            <form className="pcm-inline" onSubmit={(e) => { e.preventDefault(); onSave() }}>
              <Field label="From month"><input type="month" value={form.effectiveFrom} onChange={(e) => setForm({ ...form, effectiveFrom: e.target.value })} required /></Field>
              <Field label="Type CTC as">
                <select value={form.unit} onChange={(e) => setForm({ ...form, unit: e.target.value, ctc: '' })}><option value="MONTH">Monthly (INR)</option><option value="LPA">LPA (lakhs per year)</option></select>
              </Field>
              <Field label={form.unit === 'LPA' ? 'CTC in LPA' : 'CTC per month (INR)'} hint={form.ctc ? (form.unit === 'LPA' ? `= \u20b9${Math.round(Number(form.ctc) * 1e5 / 12).toLocaleString('en-IN')} a month` : `= ${(Number(form.ctc) * 12 / 1e5).toFixed(2)} LPA`) : null}>
                <input type="number" min="0" step="any" value={form.ctc} onChange={(e) => setForm({ ...form, ctc: e.target.value })} required />
              </Field>
              <Field label="Extras per month (INR)" hint="Employer PF/ESI, insurance, laptop, seat"><input type="number" min="0" step="any" value={form.extra} onChange={(e) => setForm({ ...form, extra: e.target.value })} /></Field>
              <Field label="Note"><input value={form.note} maxLength={200} onChange={(e) => setForm({ ...form, note: e.target.value })} placeholder="Appraisal 2026" /></Field>
              <button type="submit" className="btn primary" disabled={busy}>{busy ? 'Saving...' : 'Save'}</button>
            </form>
            {p.history.length > 0 && (
              <p className="muted small pcm-history">History: {p.history.map((h) => `${monthLabel(h.effectiveFrom)}: ${cur.money(h.monthlyCtc + h.extraMonthly)}`).join(' \u00b7 ')}</p>
            )}
          </td>
        </tr>
      )}
    </>
  )
}

// ====================================================================== settings & currencies

function SettingsTab({ settings, onSettings, onCurrencies, reloadCurrencies, onToast }) {
  const cur = useCur()
  const [form, setForm] = useState(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [rates, setRates] = useState({})
  const [add, setAdd] = useState({ code: '', name: '', inrPerUnit: '' })
  useEffect(() => { if (settings) setForm({ ...settings }) }, [settings])

  async function run(fn, done) {
    setBusy(true)
    setError('')
    try {
      const r = await fn()
      done(r)
    } catch (e) {
      setError(e.message)
    } finally {
      setBusy(false)
    }
  }

  if (!form) return <p className="muted">Loading...</p>
  const set = (k) => (e) => setForm({ ...form, [k]: e.target.value })

  return (
    <div className="grid two pcm-settings">
      <section className="panel">
        <PanelHead title="Company defaults" hint="Used for every project that does not set its own." />
        <form className="pcm-form" onSubmit={(e) => {
          e.preventDefault()
          run(() => api.pcmSaveSettings({ overheadPct: Number(form.overheadPct), targetMarginPct: Number(form.targetMarginPct), gstPct: Number(form.gstPct), workingDays: Number(form.workingDays), hoursPerDay: Number(form.hoursPerDay) }),
            (s) => { onSettings(s); onToast('Defaults saved') })
        }}>
          <div className="pcm-fields">
            <Field label="Target profit margin %" hint="What Suma Soft wants to keep"><input type="number" min="0" max="99" step="any" value={form.targetMarginPct} onChange={set('targetMarginPct')} /></Field>
            <Field label="Overhead % on salaries" hint="Office rent, HR, admin, shared tools"><input type="number" min="0" max="300" step="any" value={form.overheadPct} onChange={set('overheadPct')} /></Field>
            <Field label="GST %"><input type="number" min="0" max="50" step="any" value={form.gstPct} onChange={set('gstPct')} /></Field>
            <Field label="Working days per month"><input type="number" min="1" max="31" value={form.workingDays} onChange={set('workingDays')} /></Field>
            <Field label="Working hours per day"><input type="number" min="1" max="24" step="any" value={form.hoursPerDay} onChange={set('hoursPerDay')} /></Field>
          </div>
          <div className="pcm-form-actions"><button type="submit" className="btn primary" disabled={busy}>Save defaults</button></div>
        </form>
      </section>
      <section className="panel">
        <PanelHead title="Currencies and rates" hint="1 unit of each currency in INR. Salaries and expenses are kept in INR.">
          <button type="button" className="btn small" disabled={busy} onClick={() => run(() => api.pcmRefreshRates(), (r) => { onToast(r.message); reloadCurrencies() })}>Update live rates</button>
        </PanelHead>
        {error && <div className="alert error" role="alert">{error}</div>}
        <div className="table-wrap">
          <table className="table compact">
            <thead><tr><th scope="col">Currency</th><th scope="col" className="num">1 unit = INR</th><th scope="col">Source</th><th scope="col"><span className="sr-only">Save</span></th></tr></thead>
            <tbody>
              {cur.list.map((c) => (
                <tr key={c.code}>
                  <td><span className="pcm-cur-sym sm">{SYMBOL[c.code] || c.code}</span> <b>{c.code}</b> <span className="muted small">{c.name}</span></td>
                  <td className="num">{c.code === 'INR' ? '1 (base)' : (
                    <input className="pcm-mini w" type="number" min="0" step="any" value={rates[c.code] ?? c.inrPerUnit} onChange={(e) => setRates({ ...rates, [c.code]: e.target.value })} aria-label={`INR for 1 ${c.code}`} />
                  )}</td>
                  <td><span className={`pcm-pill ${c.source === 'LIVE' ? 'good' : c.source === 'MANUAL' ? '' : 'warn'}`}>{c.source === 'DEFAULT' ? 'Approximate' : c.source === 'LIVE' ? 'Live' : 'Typed'}</span><span className="muted small block">{new Date(c.updatedAt).toLocaleDateString('en-IN', { timeZone: ZONE, day: '2-digit', month: 'short', year: 'numeric' })}</span></td>
                  <td>{c.code !== 'INR' && rates[c.code] != null && Number(rates[c.code]) !== c.inrPerUnit && (
                    <button type="button" className="btn small primary" disabled={busy} onClick={() => run(() => api.pcmSaveCurrency({ code: c.code, name: c.name, inrPerUnit: Number(rates[c.code]) }), (list) => { onCurrencies(list); setRates({ ...rates, [c.code]: undefined }); onToast(`${c.code} rate saved`) })}>Save</button>
                  )}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        <form className="pcm-inline" onSubmit={(e) => {
          e.preventDefault()
          run(() => api.pcmSaveCurrency({ code: add.code, name: add.name, inrPerUnit: Number(add.inrPerUnit) }), (list) => { onCurrencies(list); setAdd({ code: '', name: '', inrPerUnit: '' }); onToast('Currency added') })
        }}>
          <Field label="Code"><input value={add.code} maxLength={3} onChange={(e) => setAdd({ ...add, code: e.target.value.toUpperCase() })} placeholder="QAR" required /></Field>
          <Field label="Name"><input value={add.name} maxLength={60} onChange={(e) => setAdd({ ...add, name: e.target.value })} placeholder="Qatari Riyal" /></Field>
          <Field label="1 unit = INR"><input type="number" min="0" step="any" value={add.inrPerUnit} onChange={(e) => setAdd({ ...add, inrPerUnit: e.target.value })} required /></Field>
          <button type="submit" className="btn" disabled={busy}>Add currency</button>
        </form>
        <p className="muted small">"Update live rates" asks open.er-api.com for today&apos;s rates. Starting rates are approximate.</p>
      </section>
    </div>
  )
}
