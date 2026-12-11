import { useEffect, useState } from 'react'
import { api } from './api.js'

// Step 50: profile photos. One small cache for the whole website, so each photo is asked for only once.
// The photo is made small in the browser (a square JPEG, 320 x 320) before it is sent, so it is always under 400 KB.

const cache = new Map()
const waiting = new Map()
const listeners = new Set()

function photoFor(userId) {
  if (!userId) return Promise.resolve(null)
  if (cache.has(userId)) return Promise.resolve(cache.get(userId))
  if (!waiting.has(userId)) {
    waiting.set(userId, api.photoGet(userId)
      .then((r) => { const v = (r && r.dataUrl) || null; cache.set(userId, v); return v })
      .catch(() => { cache.set(userId, null); return null })
      .finally(() => waiting.delete(userId)))
  }
  return waiting.get(userId)
}

function setPhotoCache(userId, dataUrl) {
  cache.set(userId, dataUrl || null)
  listeners.forEach((fn) => fn(userId))
}

function initialsOf(name) {
  return (name || '?').split(/\s+/).filter(Boolean).slice(0, 2).map((w) => w[0].toUpperCase()).join('')
}

/** A round picture of the person, or their initials when there is no photo. */
export function Avatar({ userId, name, className, size }) {
  const [src, setSrc] = useState(cache.get(userId) || null)
  useEffect(() => {
    let live = true
    photoFor(userId).then((v) => { if (live) setSrc(v) })
    const fn = (id) => { if (id === userId && live) setSrc(cache.get(userId) || null) }
    listeners.add(fn)
    return () => { live = false; listeners.delete(fn) }
  }, [userId])
  const style = size ? { width: size, height: size, fontSize: Math.round(size * 0.38) } : undefined
  return (
    <span className={`${className || 'avatar'}${src ? ' has-photo' : ''}`} style={style} aria-hidden="true">
      {src ? <img src={src} alt="" /> : initialsOf(name)}
    </span>
  )
}

/** Reads a picture file and makes a square JPEG data URL (centre crop). */
function shrinkPhoto(file, side = 320) {
  return new Promise((resolve, reject) => {
    if (!file || !/^image\/(jpeg|png|webp)$/.test(file.type)) { reject(new Error('Choose a JPG or PNG photo.')); return }
    if (file.size > 15 * 1024 * 1024) { reject(new Error('This photo is too big (more than 15 MB).')); return }
    const url = URL.createObjectURL(file)
    const img = new Image()
    img.onload = () => {
      const s = Math.min(img.width, img.height)
      const c = document.createElement('canvas')
      c.width = side
      c.height = side
      const g = c.getContext('2d')
      g.fillStyle = '#fff'
      g.fillRect(0, 0, side, side)
      g.drawImage(img, (img.width - s) / 2, (img.height - s) / 2, s, s, 0, 0, side, side)
      URL.revokeObjectURL(url)
      let q = 0.86
      let out = c.toDataURL('image/jpeg', q)
      while (out.length > 500000 && q > 0.4) { q -= 0.1; out = c.toDataURL('image/jpeg', q) }
      resolve(out)
    }
    img.onerror = () => { URL.revokeObjectURL(url); reject(new Error('This file could not be opened as a photo.')) }
    img.src = url
  })
}

/** Upload / change / remove box. userId empty = my own photo. */
export function PhotoPicker({ userId, name, ownerId, onMessage }) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const id = userId || ownerId
  const [has, setHas] = useState(false)
  useEffect(() => { photoFor(id).then((v) => setHas(Boolean(v))) }, [id])
  async function pick(e) {
    const file = e.target.files && e.target.files[0]
    e.target.value = ''
    if (!file) return
    setError('')
    setBusy(true)
    try {
      const dataUrl = await shrinkPhoto(file)
      const r = await api.photoSave(userId, dataUrl)
      setPhotoCache(id, r.dataUrl)
      setHas(true)
      if (onMessage) onMessage('Photo saved')
    } catch (err) {
      setError(err.message)
    } finally {
      setBusy(false)
    }
  }
  async function remove() {
    setError('')
    setBusy(true)
    try {
      await api.photoRemove(userId)
      setPhotoCache(id, null)
      setHas(false)
      if (onMessage) onMessage('Photo removed')
    } catch (err) {
      setError(err.message)
    } finally {
      setBusy(false)
    }
  }
  return (
    <div className="photo-pick">
      <Avatar userId={id} name={name} className="photo-big" />
      <div className="photo-pick-side">
        <label className={`btn${busy ? ' disabled' : ''}`}>
          {busy ? 'Saving...' : has ? 'Change photo' : 'Upload photo'}
          <input type="file" accept="image/jpeg,image/png" onChange={pick} disabled={busy} hidden />
        </label>
        {has && <button type="button" className="btn ghost" onClick={remove} disabled={busy}>Remove</button>}
        <small className="muted">JPG or PNG. It is cut to a square and made small automatically.</small>
        {error && <div className="alert error" role="alert">{error}</div>}
      </div>
    </div>
  )
}
