import { useCallback, useEffect, useRef, useState } from 'react'
import { useAuth } from '../context/AuthContext'
import { useData } from '../context/DataContext'
import { callNative, isAndroidApp, onNativeEvent } from '../lib/native'
import { smsToRecords } from '../lib/smsParse'
import { markSeen, readSeen } from '../lib/smsSeen'

/**
 * Android app only. Bank SMS that arrived while auto-add was on wait in the
 * app's queue; this turns them into entries whenever the app is open: on
 * launch, on returning to the app, and the moment a new one arrives.
 */
export default function SmsAutoAdd() {
  const { user } = useAuth()
  const { entries, categories, categoriesLoaded, addSmsEntries } = useData()
  const [toast, setToast] = useState(null)
  const busy = useRef(false)
  const uid = user?.uid

  const pull = useCallback(async () => {
    if (!isAndroidApp || !uid || !categoriesLoaded || busy.current) return
    busy.current = true
    try {
      const { items = [] } = await callNative('smsPending')
      if (!items.length) return
      const seen = readSeen(uid)
      const records = smsToRecords(items, categories, entries).filter((r) => !seen.has(r.id))
      if (records.length) {
        await addSmsEntries(records)
        markSeen(uid, records.map((r) => r.id))
        setToast(
          records.length === 1
            ? `Added from SMS: ${records[0].note}`
            : `Added ${records.length} entries from SMS`,
        )
      }
      await callNative('smsAck', { ids: items.map((i) => i.qid) })
    } catch {
      // Left in the queue; the next launch or resume tries again.
    } finally {
      busy.current = false
    }
  }, [uid, entries, categories, categoriesLoaded, addSmsEntries])

  useEffect(() => {
    void pull()
  }, [pull])

  useEffect(
    () =>
      onNativeEvent((event) => {
        if (event === 'sms' || event === 'resume') void pull()
      }),
    [pull],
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
