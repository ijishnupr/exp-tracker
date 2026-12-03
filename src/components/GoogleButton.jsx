import { useEffect, useRef, useState } from 'react'
import { resolveTheme } from '../lib/theme'

const CLIENT_ID = import.meta.env.VITE_GOOGLE_WEB_CLIENT_ID
const SCRIPT = 'https://accounts.google.com/gsi/client'

let loading
function loadGis() {
  if (window.google?.accounts?.id) return Promise.resolve()
  loading ??= new Promise((resolve, reject) => {
    const s = document.createElement('script')
    s.src = SCRIPT
    s.async = true
    s.onload = resolve
    s.onerror = () => {
      loading = undefined
      reject(new Error('Could not load Google sign-in.'))
    }
    document.head.appendChild(s)
  })
  return loading
}

/** Whether this build can show Google's own button. */
export const hasGoogleButton = Boolean(CLIENT_ID)

/**
 * Google Identity Services' "Sign in with Google" button. It hands back an ID
 * token directly, with no trip through firebaseapp.com, so it works in the
 * installed web app where Firebase's popup and redirect come back empty.
 * Calls `onFallback` if the script cannot load, so the page can show the
 * Firebase popup button instead.
 */
export default function GoogleButton({ onToken, onFallback }) {
  const ref = useRef(null)
  const [ready, setReady] = useState(false)

  useEffect(() => {
    let live = true
    loadGis()
      .then(() => {
        if (!live || !ref.current) return
        window.google.accounts.id.initialize({
          client_id: CLIENT_ID,
          callback: (r) => r.credential && onToken(r.credential),
          use_fedcm_for_button: true,
          ux_mode: 'popup',
        })
        window.google.accounts.id.renderButton(ref.current, {
          type: 'standard',
          theme: resolveTheme() === 'dark' ? 'filled_black' : 'outline',
          size: 'large',
          shape: 'rectangular',
          text: 'continue_with',
          width: Math.min(ref.current.offsetWidth || 320, 400),
        })
        setReady(true)
      })
      .catch(() => live && onFallback?.())
    return () => {
      live = false
    }
  }, [onToken, onFallback])

  return (
    <div
      ref={ref}
      className="mt-6 flex min-h-[44px] w-full justify-center"
      style={{ opacity: ready ? 1 : 0, transition: 'opacity 150ms' }}
    />
  )
}
