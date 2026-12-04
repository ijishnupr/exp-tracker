import { useEffect, useState } from 'react'
import { format } from 'date-fns'
import { useAuth } from '../context/AuthContext'
import { useData } from '../context/DataContext'
import { callNative, isAndroidApp } from '../lib/native'
import { formatMoney } from '../lib/money'
import { resolveCategory } from '../lib/categories'
import { markSeen, readSeen } from '../lib/smsSeen'

const RANGES = [
  { days: 7, label: '7 days' },
  { days: 30, label: '30 days' },
  { days: 90, label: '90 days' },
]

/** Settings card, Android app only: auto-add from incoming bank SMS, and a
 *  one-off scan of the inbox with a review step before anything is written. */
export default function SmsSettings() {
  const { user } = useAuth()
  const { categories, currency, addSmsEntries } = useData()
  const [state, setState] = useState(null) // { autoAdd, permission }
  const [busy, setBusy] = useState(null)
  const [status, setStatus] = useState(null)
  const [preview, setPreview] = useState(null) // records
  const [picked, setPicked] = useState(new Set())

  useEffect(() => {
    if (!isAndroidApp) return
    callNative('smsState')
      .then(setState)
      .catch(() => setState({ autoAdd: false, permission: false }))
  }, [])

  if (!isAndroidApp) return null

  const ensurePermission = async () => {
    if (state?.permission) return true
    const { granted } = await callNative('smsRequestPermission')
    setState((s) => ({ ...s, permission: granted }))
    if (!granted) {
      setStatus({
        kind: 'critical',
        text: 'SMS permission was not given. Allow it under Android Settings › Apps › Expenses › Permissions.',
      })
    }
    return granted
  }

  const toggleAuto = async (on) => {
    setStatus(null)
    if (on && !(await ensurePermission())) return
    const next = await callNative('smsSetAutoAdd', { on })
    setState((s) => ({ ...s, ...next }))
  }

  const scan = async (days) => {
    setStatus(null)
    setPreview(null)
    if (!(await ensurePermission())) return
    setBusy(days)
    try {
      const since = Date.now() - days * 24 * 60 * 60 * 1000
      const { items = [] } = await callNative('smsScanInbox', { since })
      const seen = readSeen(user.uid)
      // Already read and categorised by the app, the same way as auto-add.
      const records = items
        .map((r) => ({ ...r, date: new Date(r.sentAt) }))
        .filter((r) => !seen.has(r.id))
      if (!records.length) {
        setStatus({ kind: 'good', text: `No new transactions in the last ${days} days.` })
        return
      }
      setPreview(records)
      setPicked(new Set(records.map((r) => r.id)))
    } catch (e) {
      setStatus({ kind: 'critical', text: e.message })
    } finally {
      setBusy(null)
    }
  }

  const addPicked = async () => {
    const chosen = preview.filter((r) => picked.has(r.id))
    setBusy('add')
    try {
      await addSmsEntries(chosen)
      // Unticked ones count as seen too: the user has decided about them.
      markSeen(user.uid, preview.map((r) => r.id))
      setStatus({ kind: 'good', text: `Added ${chosen.length} ${chosen.length === 1 ? 'entry' : 'entries'}.` })
      setPreview(null)
    } catch (e) {
      setStatus({ kind: 'critical', text: e.message })
    } finally {
      setBusy(null)
    }
  }

  const toggle = (id) =>
    setPicked((prev) => {
      const next = new Set(prev)
      if (next.has(id)) next.delete(id)
      else next.add(id)
      return next
    })

  return (
    <section className="card p-4">
      <h2 className="text-sm font-semibold text-ink">Bank SMS</h2>

      <label className="mt-2 flex items-start gap-3">
        <input
          type="checkbox"
          checked={Boolean(state?.autoAdd)}
          disabled={!state}
          onChange={(e) => void toggleAuto(e.target.checked)}
          className="mt-0.5 h-5 w-5 shrink-0 accent-[var(--series-1)]"
        />
        <span>
          <span className="block text-sm text-ink">Add transactions from SMS automatically</span>
          <span className="block text-xs text-muted">
            Debits become expenses and credits become income, as soon as the SMS arrives, even with
            the app closed. A vendor you have used before gets the same category as last time;
            a new one gets a guess. OTPs, bills, reminders and failed payments are ignored.
            Messages are read on this phone only.
          </span>
        </span>
      </label>

      <p className="mt-4 text-xs text-muted">Scan messages already in your inbox:</p>
      <div className="mt-2 flex flex-wrap gap-2">
        {RANGES.map((r) => (
          <button
            key={r.days}
            type="button"
            disabled={busy !== null}
            onClick={() => void scan(r.days)}
            className="press min-h-[44px] rounded-lg border px-4 text-sm font-medium text-ink disabled:opacity-50"
            style={{ borderColor: 'var(--border)' }}
          >
            {busy === r.days ? 'Scanning…' : `Last ${r.label}`}
          </button>
        ))}
      </div>

      {preview && (
        <div className="mt-4">
          <p className="mb-2 text-xs text-muted">
            {preview.length} found. Untick any you do not want, then add.
          </p>
          <ul className="max-h-80 divide-y divide-hairline overflow-y-auto rounded-lg border border-hairline">
            {preview.map((r) => {
              const cat = resolveCategory(categories, r.category)
              return (
                <li key={r.id}>
                  <label className="flex items-start gap-3 px-3 py-2">
                    <input
                      type="checkbox"
                      checked={picked.has(r.id)}
                      onChange={() => toggle(r.id)}
                      className="mt-0.5 h-5 w-5 shrink-0 accent-[var(--series-1)]"
                    />
                    <span className="min-w-0 flex-1">
                      <span className="flex justify-between gap-2 text-sm text-ink">
                        <span className="truncate">{r.note}</span>
                        <span
                          className="shrink-0 tabular-nums"
                          style={{ color: r.type === 'income' ? 'var(--status-good)' : undefined }}
                        >
                          {r.type === 'income' ? '+' : '−'}
                          {formatMoney(r.amount, currency)}
                        </span>
                      </span>
                      <span className="block text-xs text-muted">
                        {format(r.date, 'd MMM, HH:mm')} · {cat.icon} {cat.label}
                      </span>
                    </span>
                  </label>
                </li>
              )
            })}
          </ul>
          <div className="mt-3 flex gap-2">
            <button
              type="button"
              disabled={busy !== null || picked.size === 0}
              onClick={() => void addPicked()}
              className="press min-h-[44px] flex-1 rounded-lg px-4 text-sm font-semibold text-white disabled:opacity-50"
              style={{ background: 'var(--series-1)' }}
            >
              {busy === 'add' ? 'Adding…' : `Add ${picked.size}`}
            </button>
            <button
              type="button"
              onClick={() => setPreview(null)}
              className="press min-h-[44px] rounded-lg border px-4 text-sm font-medium text-ink"
              style={{ borderColor: 'var(--border)' }}
            >
              Cancel
            </button>
          </div>
        </div>
      )}

      {status && (
        <p
          className="mt-3 text-xs"
          style={{ color: status.kind === 'good' ? 'var(--status-good)' : 'var(--status-critical)' }}
        >
          {status.text}
        </p>
      )}
    </section>
  )
}
