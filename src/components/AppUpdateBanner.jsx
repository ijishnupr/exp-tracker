import { useState } from 'react'
import { useAppUpdate } from '../lib/appUpdate'
import { isAndroidApp } from '../lib/native'

/** Android app: says so at launch when a newer version is out. */
export default function AppUpdateBanner() {
  const u = useAppUpdate({ auto: isAndroidApp })
  const [dismissed, setDismissed] = useState(false)
  if (!isAndroidApp || dismissed || !['available', 'downloading', 'permission'].includes(u.phase)) return null
  return (
    <div className="anim-fade-in card fixed inset-x-4 bottom-20 z-40 mx-auto flex max-w-sm items-center gap-3 px-4 py-3 shadow-lg">
      <p className="flex-1 text-sm text-ink">
        {u.phase === 'downloading'
          ? `Downloading update… ${u.pct ?? 0}%`
          : u.phase === 'permission'
            ? 'Allow installs from Expenses, then come back and tap Update.'
            : `Update available: ${u.version}`}
      </p>
      {u.phase !== 'downloading' && (
        <>
          <button
            type="button"
            onClick={() => void u.install()}
            className="press rounded-lg px-3 py-2 text-sm font-semibold text-white"
            style={{ background: 'var(--series-1)' }}
          >
            Update
          </button>
          <button type="button" onClick={() => setDismissed(true)} className="press text-sm text-muted">
            Later
          </button>
        </>
      )}
    </div>
  )
}
