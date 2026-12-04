import { useEffect, useState } from 'react'
import { useAuth } from '../context/AuthContext'
import { useData } from '../context/DataContext'
import { auth, app } from '../lib/firebase'
import { callNative, isAndroidApp, onNativeEvent } from '../lib/native'
import { markSeen } from '../lib/smsSeen'
import { vendorCategories } from '../lib/smsVendors'

/**
 * Android app only. The app adds bank SMS as entries by itself, even when it
 * is closed (SmsSyncWorker.kt). This keeps it supplied with what it needs to
 * do that as this user (their session, categories and vendor history) and
 * shows a note when entries arrive while the app is open.
 */
export default function SmsAutoAdd() {
  const { user } = useAuth()
  const { entries, categories, categoriesLoaded } = useData()
  const [toast, setToast] = useState(null)
  const uid = user?.uid

  // Hand over a fresh copy whenever the entries or categories change, so a
  // category the user just corrected is what the next SMS from that vendor
  // gets. Debounced: a snapshot can arrive several times in a row.
  useEffect(() => {
    if (!isAndroidApp || !uid || !categoriesLoaded) return
    const send = () => {
      const refreshToken = auth.currentUser?.refreshToken
      if (!refreshToken) return
      const live = categories.filter((c) => !c.archived)
      callNative('smsSync', {
        config: {
          apiKey: app.options.apiKey,
          projectId: app.options.projectId,
          uid,
          refreshToken,
          categories: live.map(({ key, type, label }) => ({ key, type, label })),
          vendors: vendorCategories(entries, categories),
        },
      })
        .then(({ written = [] }) => written.length && markSeen(uid, written))
        .catch(() => {})
    }
    const t = setTimeout(send, 800)
    const off = onNativeEvent((event) => event === 'resume' && send())
    return () => {
      clearTimeout(t)
      off()
    }
  }, [uid, entries, categories, categoriesLoaded])

  useEffect(
    () =>
      onNativeEvent((event, msg) => {
        if (event !== 'smsAdded' || !uid) return
        markSeen(uid, msg.ids ?? [])
        setToast(msg.count === 1 ? `Added from SMS: ${msg.note}` : `Added ${msg.count} entries from SMS`)
      }),
    [uid],
  )

  useEffect(() => {
    if (!toast) return
    const t = setTimeout(() => setToast(null), 4000)
    return () => clearTimeout(t)
  }, [toast])

  if (!toast) return null
  return (
    <div
      role="status"
      className="anim-fade-in card fixed inset-x-4 bottom-20 z-40 mx-auto max-w-sm px-4 py-3 text-sm text-ink shadow-lg"
    >
      {toast}
    </div>
  )
}
