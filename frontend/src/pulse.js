import { useEffect } from 'react'
import { api } from './api.js'

// Step 48: the activity pulse. While Suma Tracking is open, every minute it tells the server:
//   active  = keyboard or mouse used in the last 2 minutes (in this page, or anywhere on the computer when
//             Chrome / Edge "idle detection" was allowed at punch in)
//   visible = the page is on the screen
// The Super Admin's Shift Watch uses this to see who is really working in a shift.
// To change how often: EVERY_MS. To change what counts as active: ACTIVE_MS.

const EVERY_MS = 60000
const ACTIVE_MS = 120000

export function usePulse(enabled) {
  useEffect(() => {
    if (!enabled) return undefined
    let last = Date.now()
    let systemActive = null
    const mark = () => { last = Date.now() }
    const events = ['mousemove', 'mousedown', 'keydown', 'wheel', 'touchstart', 'scroll']
    events.forEach((e) => window.addEventListener(e, mark, { passive: true }))

    const ctrl = new AbortController()
    ;(async () => {
      try {
        if (!('IdleDetector' in window)) return
        const p = await navigator.permissions.query({ name: 'idle-detection' })
        if (p.state !== 'granted') return
        const d = new window.IdleDetector()
        d.addEventListener('change', () => {
          systemActive = d.userState === 'active'
          if (systemActive) mark()
        })
        await d.start({ threshold: 60000, signal: ctrl.signal })
        systemActive = d.userState === 'active'
      } catch {
        /* not allowed: only this page's activity counts */
      }
    })()

    const send = () => {
      const active = Date.now() - last < ACTIVE_MS || systemActive === true
      const visible = document.visibilityState === 'visible'
      api.attendancePulse(active, visible).catch(() => {})
    }
    const first = setTimeout(send, 5000)
    const timer = setInterval(send, EVERY_MS)
    return () => {
      events.forEach((e) => window.removeEventListener(e, mark))
      clearTimeout(first)
      clearInterval(timer)
      ctrl.abort()
    }
  }, [enabled])
}
