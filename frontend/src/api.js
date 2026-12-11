// Talks to the backend. The login token is kept only for this browser tab (sessionStorage)
// and is sent as "Authorization: Bearer <token>". It is never written to the code or to GitHub.

const TOKEN_KEY = 'suma.token'
let onUnauthorized = () => {}

export function setUnauthorizedHandler(fn) {
  onUnauthorized = fn
}

export function getToken() {
  try {
    return sessionStorage.getItem(TOKEN_KEY)
  } catch {
    return null
  }
}

export function setToken(token) {
  try {
    if (token) sessionStorage.setItem(TOKEN_KEY, token)
    else sessionStorage.removeItem(TOKEN_KEY)
  } catch {
    /* private mode: the token simply lives until the page is closed */
  }
}

export class ApiError extends Error {
  constructor(status, message, fieldErrors) {
    super(message)
    this.status = status
    this.fieldErrors = fieldErrors || {}
  }
}

async function request(method, path, { body, form, query } = {}) {
  const url = new URL(path, window.location.origin)
  if (query) {
    Object.entries(query).forEach(([k, v]) => {
      if (v !== undefined && v !== null && v !== '') url.searchParams.set(k, v)
    })
  }
  const headers = {}
  const token = getToken()
  if (token) headers.Authorization = `Bearer ${token}`
  let payload
  if (form) {
    payload = form
  } else if (body !== undefined) {
    headers['Content-Type'] = 'application/json'
    payload = JSON.stringify(body)
  }
  let res
  try {
    res = await fetch(url, { method, headers, body: payload })
  } catch {
    throw new ApiError(0, 'Cannot reach the server. Is the backend running on port 8080?')
  }
  const text = await res.text()
  let data = null
  if (text) {
    try {
      data = JSON.parse(text)
    } catch {
      data = null
    }
  }
  if (!res.ok) {
    if (res.status === 401 && !path.startsWith('/api/auth/')) onUnauthorized()
    const message = (data && data.message) || `Request failed (${res.status})`
    throw new ApiError(res.status, message, data && data.fieldErrors)
  }
  return data
}

/** Downloads a file from the backend (with the sign-in token) and saves it in the browser's Downloads. */
export async function downloadFile(path, query, fallbackName) {
  const url = new URL(path, window.location.origin)
  Object.entries(query || {}).forEach(([k, v]) => { if (v !== undefined && v !== null && v !== '') url.searchParams.set(k, v) })
  const headers = {}
  const token = getToken()
  if (token) headers.Authorization = `Bearer ${token}`
  let res
  try {
    res = await fetch(url, { headers })
  } catch {
    throw new ApiError(0, 'Cannot reach the server. Is the backend running?')
  }
  if (!res.ok) {
    let message = `Download failed (${res.status})`
    try { message = (await res.json()).message || message } catch { /* not JSON */ }
    if (res.status === 401) onUnauthorized()
    throw new ApiError(res.status, message)
  }
  const blob = await res.blob()
  const cd = res.headers.get('Content-Disposition') || ''
  const m = cd.match(/filename="?([^";]+)"?/)
  const a = document.createElement('a')
  a.href = URL.createObjectURL(blob)
  a.download = m ? m[1] : fallbackName
  document.body.appendChild(a)
  a.click()
  a.remove()
  setTimeout(() => URL.revokeObjectURL(a.href), 2000)
  return a.download
}

export const api = {
  // ---- Step 50: Employee Lifecycle (onboarding / offboarding) and profile photos
  elmList: (q, filter) => request('GET', '/api/elm', { query: { q, filter } }),
  elmOptions: () => request('GET', '/api/elm/options'),
  elmCreate: (body) => request('POST', '/api/elm/employees', { body }),
  elmPerson: (id) => request('GET', `/api/elm/employees/${id}`),
  elmSave: (id, part, body) => request('PUT', `/api/elm/employees/${id}/${part}`, { body }),
  elmAccount: (id) => request('GET', `/api/elm/employees/${id}/account`),
  elmUpload: (id, docType, note, file) => {
    const form = new FormData()
    form.append('file', file)
    form.append('docType', docType)
    if (note) form.append('note', note)
    return request('POST', `/api/elm/employees/${id}/documents`, { form })
  },
  elmDownloadDoc: (docId, name) => downloadFile(`/api/elm/documents/${docId}/download`, {}, name || 'document'),
  elmDocAction: (docId, action) => request('POST', `/api/elm/documents/${docId}/${action}`),
  elmAsset: (id, body) => request('POST', `/api/elm/employees/${id}/assets`, { body }),
  elmCompleteOnboarding: (id) => request('POST', `/api/elm/employees/${id}/onboarding/complete`),
  elmAssign: (id, body) => request('POST', `/api/elm/employees/${id}/assign`, { body }),
  elmStartExit: (id, body) => request('POST', `/api/elm/employees/${id}/exit`, { body }),
  elmSaveExit: (exitId, body) => request('PUT', `/api/elm/exits/${exitId}`, { body }),
  elmExitAction: (exitId, action) => request('POST', `/api/elm/exits/${exitId}/${action}`),
  photoGet: (userId) => request('GET', `/api/photos/${userId}`),
  photoSave: (userId, dataUrl) => request('PUT', `/api/photos/${userId || 'me'}`, { body: { dataUrl } }),
  photoRemove: (userId) => request('DELETE', `/api/photos/${userId || 'me'}`),

  // ---- Step 48: Roster (shift timetable) + Friday weekly import
  rosterProjects: () => request('GET', '/api/roster/projects'),
  rosterShiftTypes: () => request('GET', '/api/roster/shift-types'),
  rosterAddShiftType: (body) => request('POST', '/api/roster/shift-types', { body }),
  rosterMine: (month) => request('GET', '/api/roster/me', { query: { month } }),
  rosterMonth: (projectId, month) => request('GET', `/api/roster/${projectId}/${month}`),
  rosterSaveCells: (projectId, month, cells) => request('PUT', `/api/roster/${projectId}/${month}/cells`, { body: { cells } }),
  rosterCopyPrevious: (projectId, month) => request('POST', `/api/roster/${projectId}/${month}/copy-previous`),
  rosterPublish: (projectId, month, note) => request('POST', `/api/roster/${projectId}/${month}/publish`, { body: { note: note || null } }),
  rosterAck: (projectId, month) => request('POST', `/api/roster/${projectId}/${month}/ack`),
  rosterResults: (projectId, from, to) => request('GET', `/api/roster/${projectId}/results`, { query: { from, to } }),
  rosterImports: (projectId) => request('GET', `/api/roster/${projectId}/imports`),
  rosterDownload: (projectId, month, which) => downloadFile(`/api/roster/${projectId}/${month}/download`, { which }, `roster-${month}.xlsx`),
  rosterImport: (projectId, apply, { file, sheet, from, to, links, publish }) => {
    const form = new FormData()
    form.append('file', file)
    if (sheet) form.append('sheet', sheet)
    if (from) form.append('from', from)
    if (to) form.append('to', to)
    if (publish === false) form.append('publish', 'false')
    Object.entries(links || {}).forEach(([name, id]) => { if (id) form.append('link', `${name}|${id}`) })
    return request('POST', `/api/roster/${projectId}/import/${apply ? 'apply' : 'preview'}`, { form })
  },

  // ---- Step 48: live shift board, activity, pulse
  attendancePulse: (active, visible) => request('POST', '/api/attendance/me/pulse', { body: { active, visible } }),
  attendanceLive: (date) => request('GET', '/api/attendance/live', { query: { date } }),
  attendanceActivity: (userId, date) => request('GET', `/api/attendance/activity/${userId}`, { query: { date } }),
  downloadActivity: (userId, from, to, name) => downloadFile(`/api/attendance/activity/${userId}/download`, { from, to }, `activity-${name || userId}-${from}.xlsx`),

  // ---- Step 48: People Journey
  journeyList: (q, filter) => request('GET', '/api/journey', { query: { q, filter } }),
  journeyPerson: (id) => request('GET', `/api/journey/${id}`),
  journeyProfile: (id, body) => request('PUT', `/api/journey/${id}/profile`, { body }),
  journeyStartExit: (id, body) => request('POST', `/api/journey/${id}/exit`, { body }),
  journeyOffboarding: (id, body) => request('PUT', `/api/journey/${id}/offboarding`, { body }),
  journeyCompleteExit: (id) => request('POST', `/api/journey/${id}/exit/complete`),
  journeyCancelExit: (id) => request('POST', `/api/journey/${id}/exit/cancel`),
  journeyRejoin: (id, joinedOn) => request('POST', `/api/journey/${id}/rejoin`, { body: { joinedOn } }),
  journeyEvent: (id, body) => request('POST', `/api/journey/${id}/events`, { body }),
  journeyExport: () => downloadFile('/api/journey/export', {}, 'people-journey.xlsx'),

  // ---- Step 48: PCM salary structures and offers
  pcmTemplates: () => request('GET', '/api/pcm/ctc-templates'),
  pcmSaveTemplate: (body) => request('POST', '/api/pcm/ctc-templates', { body }),
  pcmArchiveTemplate: (id) => request('POST', `/api/pcm/ctc-templates/${id}/archive`),
  pcmOffers: () => request('GET', '/api/pcm/offers'),
  pcmSaveOffer: (body) => request('POST', '/api/pcm/offers', { body }),

  // password reset by email (Step 43) - these work without signing in
  forgotPassword: (email) => request('POST', '/api/auth/forgot-password', { body: { email } }),
  checkResetLink: (token) => request('GET', '/api/auth/reset-password/check', { query: { token } }),
  resetPasswordByLink: (token, newPassword) => request('POST', '/api/auth/reset-password', { body: { token, newPassword } }),
  // email set-up (Super Admin)
  mailStatus: () => request('GET', '/api/mail/status'),
  mailTest: () => request('POST', '/api/mail/test'),
  mailLog: () => request('GET', '/api/mail/log'),
  // attendance reports (Step 43)
  reportDaily: (date) => request('GET', '/api/attendance/reports/daily', { query: { date } }),
  reportMonthly: (month) => request('GET', '/api/attendance/reports/monthly', { query: { month } }),
  reportRecipients: (q) => request('GET', '/api/attendance/reports/recipients', { query: { q } }),
  reportSend: (body) => request('POST', '/api/attendance/reports/send', { body }),
  reportDownload: (type, period) => (type === 'DAILY'
    ? downloadFile('/api/attendance/reports/daily/download', { date: period }, `attendance-daily-${period}.csv`)
    : downloadFile('/api/attendance/reports/monthly/download', { month: period }, `attendance-monthly-${period}.csv`)),
  attendanceIdle: (body) => request('POST', '/api/attendance/me/idle', { body }),
  // attendance (Step 41)
  attendanceMe: () => request('GET', '/api/attendance/me'),
  punchIn: (device) => request('POST', '/api/attendance/me/punch-in', { body: device }),
  breakStart: (device) => request('POST', '/api/attendance/me/break-start', { body: device }),
  breakEnd: (device) => request('POST', '/api/attendance/me/break-end', { body: device }),
  punchOut: (device) => request('POST', '/api/attendance/me/punch-out', { body: device }),
  attendanceSeen: (device) => request('POST', '/api/attendance/me/seen', { body: device }),
  attendanceHistory: (days) => request('GET', '/api/attendance/me/history', { query: { days } }),
  attendanceTeam: (date) => request('GET', '/api/attendance/team', { query: { date } }),
  attendanceEvents: (userId, days) => request('GET', `/api/attendance/people/${userId}/events`, { query: { days } }),
  attendanceDays: (userId, days) => request('GET', `/api/attendance/people/${userId}/days`, { query: { days } }),
  workSchedules: () => request('GET', '/api/attendance/schedules'),
  saveWorkSchedule: (userId, shiftMinutes, breakMinutes) =>
    request('PUT', `/api/attendance/schedules/${userId}`, { body: { shiftMinutes, breakMinutes } }),
  closeAttendanceDay: (dayId, punchOutTime, note) =>
    request('POST', `/api/attendance/days/${dayId}/close`, { body: { punchOutTime, note } }),
  // Login
  login: (email, password, deviceToken, reportedIp) => request('POST', '/api/auth/login', { body: { email, password, deviceToken: deviceToken || null, reportedIp: reportedIp || null } }),
  // Step 45: the email code for a sign-in from a new device
  verifyDeviceCode: (challenge, code, reportedIp) => request('POST', '/api/auth/device/verify', { body: { challenge, code, reportedIp: reportedIp || null } }),
  resendDeviceCode: (challenge) => request('POST', '/api/auth/device/resend', { body: { challenge } }),
  // Step 45: Login & Device Security
  secSummary: () => request('GET', '/api/security/summary'),
  secActivity: (afterId, filter, q, limit) => request('GET', '/api/security/activity', { query: { afterId, filter, q, limit } }),
  secDevices: (status, q) => request('GET', '/api/security/devices', { query: { status, q } }),
  secAlerts: (open) => request('GET', '/api/security/alerts', { query: { open } }),
  secRevoke: (id, reason) => request('POST', `/api/security/devices/${id}/revoke`, { body: { reason } }),
  secTrust: (id) => request('POST', `/api/security/devices/${id}/trust`),
  secEndSessions: (userId) => request('POST', `/api/security/users/${userId}/end-sessions`),
  secReview: (id, note) => request('POST', `/api/security/alerts/${id}/review`, { body: { note } }),
  secSwitches: (body) => request('PUT', '/api/security/switches', { body }),
  // Step 46: permanent delete and clean-up (Super Admin)
  secStorage: () => request('GET', '/api/security/storage'),
  secDeleteDevice: (id) => request('DELETE', `/api/security/devices/${id}`),
  secDeleteAlert: (id) => request('DELETE', `/api/security/alerts/${id}`),
  secCleanup: (what, olderThanDays) => request('POST', '/api/security/cleanup', { body: { what, olderThanDays } }),
  // Step 47: PCM - Project Cost Management (Super Admin only)
  pcmOverview: (from, to) => request('GET', '/api/pcm/overview', { query: { from, to } }),
  pcmProjects: () => request('GET', '/api/pcm/projects'),
  pcmProject: (id, from, to) => request('GET', `/api/pcm/projects/${id}`, { query: { from, to } }),
  pcmSaveFinance: (id, body) => request('PUT', `/api/pcm/projects/${id}/finance`, { body }),
  pcmAddAllocation: (id, body) => request('POST', `/api/pcm/projects/${id}/allocations`, { body }),
  pcmImportTeam: (id) => request('POST', `/api/pcm/projects/${id}/allocations/import`),
  pcmUpdateAllocation: (id, body) => request('PUT', `/api/pcm/allocations/${id}`, { body }),
  pcmRemoveAllocation: (id) => request('DELETE', `/api/pcm/allocations/${id}`),
  pcmAddExpense: (id, body) => request('POST', `/api/pcm/projects/${id}/expenses`, { body }),
  pcmRemoveExpense: (id) => request('DELETE', `/api/pcm/expenses/${id}`),
  pcmPeople: () => request('GET', '/api/pcm/people'),
  pcmSetCost: (userId, body) => request('POST', `/api/pcm/people/${userId}/costs`, { body }),
  pcmSettings: () => request('GET', '/api/pcm/settings'),
  pcmSaveSettings: (body) => request('PUT', '/api/pcm/settings', { body }),
  pcmCurrencies: () => request('GET', '/api/pcm/currencies'),
  pcmSaveCurrency: (body) => request('POST', '/api/pcm/currencies', { body }),
  pcmRefreshRates: () => request('POST', '/api/pcm/currencies/refresh'),
  logout: () => request('POST', '/api/auth/logout'),
  me: () => request('GET', '/api/auth/me'),
  changePassword: (currentPassword, newPassword) =>
    request('POST', '/api/auth/change-password', { body: { currentPassword, newPassword } }),

  // Dashboard and reports
  dashboard: (query) => request('GET', '/api/dashboard', { query }),
  workload: () => request('GET', '/api/workload'),

  // Tickets
  statuses: () => request('GET', '/api/ticket-statuses'),
  tickets: (query) => request('GET', '/api/tickets', { query }),
  ticket: (id) => request('GET', `/api/tickets/${id}`),
  ticketHistory: (id) => request('GET', `/api/tickets/${id}/history`),
  changeStatus: (id, statusCode, note) => request('POST', `/api/tickets/${id}/status`, { body: { statusCode, note } }),
  assignTicket: (id, assigneeUserId, note) => request('POST', `/api/tickets/${id}/assign`, { body: { assigneeUserId, note } }),
  escalateTicket: (id, note) => request('POST', `/api/tickets/${id}/escalate`, { body: { note } }),

  // Excel import
  importTickets: ({ file, projectId, mode, sheet }) => {
    const form = new FormData()
    form.append('file', file)
    form.append('projectId', projectId)
    form.append('mode', mode)
    if (sheet) form.append('sheet', sheet)
    return request('POST', '/api/imports/tickets', { form })
  },
  imports: (projectId) => request('GET', '/api/imports', { query: { projectId } }),
  importDetails: (id) => request('GET', `/api/imports/${id}`),

  // Client Management
  clients: () => request('GET', '/api/clients'),
  adminClients: (includeRemoved) => request('GET', '/api/admin/clients', { query: { includeRemoved } }),
  addClient: (body) => request('POST', '/api/admin/clients', { body }),
  updateClient: (id, body) => request('PUT', `/api/admin/clients/${id}`, { body }),
  removeClient: (id) => request('DELETE', `/api/admin/clients/${id}`),
  restoreClient: (id) => request('POST', `/api/admin/clients/${id}/restore`),

  // Project Management
  projects: () => request('GET', '/api/projects'),
  createProject: (body) => request('POST', '/api/projects', { body }),
  updateProject: (id, body) => request('PUT', `/api/projects/${id}`, { body }),
  activateProject: (id) => request('POST', `/api/projects/${id}/activate`),
  deactivateProject: (id) => request('POST', `/api/projects/${id}/deactivate`),
  closeProject: (id) => request('POST', `/api/projects/${id}/close`),
  projectTeam: (id) => request('GET', `/api/projects/${id}/team`),
  assignToProject: (projectId, body) => request('PUT', `/api/projects/${projectId}/team`, { body }),
  removeFromProject: (projectId, userId) => request('POST', `/api/projects/${projectId}/team/${userId}/remove`),

  // Team Management
  users: () => request('GET', '/api/users'),
  createUser: (body) => request('POST', '/api/users', { body }),
  updateUser: (id, body) => request('PUT', `/api/users/${id}`, { body }),
  activateUser: (id) => request('POST', `/api/users/${id}/activate`),
  deactivateUser: (id) => request('POST', `/api/users/${id}/deactivate`),
  resetPassword: (id, newPassword) => request('POST', `/api/users/${id}/reset-password`, { body: { newPassword } }),
  userProjects: (id) => request('GET', `/api/users/${id}/projects`),

  // SLA Management (Step 37)
  slaOverview: (query) => request('GET', '/api/sla/overview', { query }),
  slaSettings: (projectId) => request('GET', `/api/sla/settings/${projectId}`),
  saveSlaSettings: (projectId, body) => request('PUT', `/api/sla/settings/${projectId}`, { body }),

  // Notifications (Step 37)
  notifications: (unreadOnly) => request('GET', '/api/notifications', { query: { unreadOnly } }),
  unreadCount: () => request('GET', '/api/notifications/unread-count'),
  markNotificationRead: (id) => request('POST', `/api/notifications/${id}/read`),
  markAllNotificationsRead: () => request('POST', '/api/notifications/read-all'),

  // Automation (Step 37)
  automationRules: () => request('GET', '/api/automation/rules'),
  setAutomationRule: (code, enabled) => request('PUT', `/api/automation/rules/${code}`, { body: { enabled } }),
  runAutomation: () => request('POST', '/api/automation/run'),
  automationRuns: () => request('GET', '/api/automation/runs'),
  automationActions: (runId) => request('GET', `/api/automation/runs/${runId}/actions`),

  // Knowledge Base (Step 38)
  kbArticles: (all) => request('GET', '/api/kb/articles', { query: { all } }),
  kbArticle: (slug) => request('GET', `/api/kb/articles/${encodeURIComponent(slug)}`),
  kbSearch: (q) => request('GET', '/api/kb/search', { query: { q } }),
  kbAsk: (question) => request('POST', '/api/kb/ask', { body: { question } }),
  kbFeedback: (slug, helpful) => request('POST', `/api/kb/articles/${encodeURIComponent(slug)}/feedback`, { body: { helpful } }),
  kbCreate: (body) => request('POST', '/api/kb/articles', { body }),
  kbUpdate: (id, body) => request('PUT', `/api/kb/articles/${id}`, { body }),
  kbVersions: (id) => request('GET', `/api/kb/articles/${id}/versions`),
  kbUnanswered: () => request('GET', '/api/kb/unanswered'),

  // Settings (Step 38)
  settings: () => request('GET', '/api/settings'),
  saveSettings: (values) => request('PUT', '/api/settings', { body: { values } }),
  publicSettings: () => request('GET', '/api/settings/public'),

  // Roles and permissions (Step 39)
  myPermissions: () => request('GET', '/api/rbac/me'),
  rbacMatrix: () => request('GET', '/api/rbac/matrix'),
  saveRolePermissions: (code, permissions) => request('PUT', `/api/rbac/roles/${code}/permissions`, { body: { permissions } }),
  resetRolePermissions: (code) => request('POST', `/api/rbac/roles/${code}/reset`),

  // Security
  roles: () => request('GET', '/api/roles'),
  createRole: (body) => request('POST', '/api/roles', { body }),
  updateRole: (code, body) => request('PUT', `/api/roles/${code}`, { body }),
  audit: (query) => request('GET', '/api/audit', { query }),
}
