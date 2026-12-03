/**
 * Bridge to the Android app in apk/.
 *
 * The app is a WebView around this same site. It injects `window.ExpAndroid`
 * (a WebMessageListener restricted to this site's origin) before any page
 * script runs, so its presence is the test for "running inside the app". In a
 * browser it is absent and every export here is a no-op or a rejection.
 *
 * Messages are JSON both ways. A request carries an `id`; the app answers with
 * `{ id, ok, result | error, code }`. Unprompted messages carry `event`.
 */
const bridge = typeof window !== 'undefined' ? window.ExpAndroid : undefined

export const isAndroidApp = Boolean(bridge)

let seq = 0
const waiting = new Map()
const listeners = new Set()

if (bridge) {
  bridge.onmessage = (e) => {
    let msg
    try {
      msg = JSON.parse(e.data)
    } catch {
      return
    }
    if (msg.id && waiting.has(msg.id)) {
      const { resolve, reject } = waiting.get(msg.id)
      waiting.delete(msg.id)
      if (msg.ok) resolve(msg.result ?? {})
      else reject(Object.assign(new Error(msg.error || 'The app could not do that.'), { code: msg.code }))
    } else if (msg.event) {
      for (const fn of listeners) fn(msg.event, msg)
    }
  }
}

/** Asks the app to do something and resolves with its answer. */
export function callNative(type, payload = {}) {
  if (!bridge) return Promise.reject(new Error('Only available in the Android app.'))
  const id = String(++seq)
  return new Promise((resolve, reject) => {
    waiting.set(id, { resolve, reject })
    bridge.postMessage(JSON.stringify({ id, type, ...payload }))
  })
}

/** Fire-and-forget message to the app. */
export function sendNative(type, payload = {}) {
  bridge?.postMessage(JSON.stringify({ type, ...payload }))
}

/** Subscribes to unprompted events from the app ('sms', 'resume'). */
export function onNativeEvent(fn) {
  listeners.add(fn)
  return () => listeners.delete(fn)
}

/** Base64 of a Blob, without the data-URL prefix. */
export function blobToBase64(blob) {
  return new Promise((resolve, reject) => {
    const r = new FileReader()
    r.onload = () => resolve(String(r.result).split(',')[1] ?? '')
    r.onerror = () => reject(r.error)
    r.readAsDataURL(blob)
  })
}
