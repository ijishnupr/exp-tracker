import { useEffect, useState } from 'react'
import { useAppUpdate } from '../lib/appUpdate'
import { callNative, isAndroidApp } from '../lib/native'

/** GitHub serves the newest release's asset at this fixed URL; the APK
 *  workflow (.github/workflows/android-apk.yml) marks each build as latest. */
const APK_URL = 'https://github.com/ijishnupr/exp-tracker/releases/latest/download/expense-tracker.apk'

const buttonClass =
  'press mt-3 flex min-h-[44px] w-full items-center justify-center rounded-lg px-4 text-sm font-semibold text-white disabled:opacity-60'

/** Settings card: the APK download in a browser, the update button in the app. */
export default function AndroidAppDownload() {
  return isAndroidApp ? <InAppUpdate /> : <Download />
}

function Download() {
  return (
    <section className="card p-4">
      <h2 className="text-sm font-semibold text-ink">Android app</h2>
      <p className="mt-1 text-xs text-muted">
        The same app, plus adding transactions automatically from bank SMS. Download on your phone
        and open the file to install; Android will ask you to allow installs from your browser.
      </p>
      <a href={APK_URL} download className={buttonClass} style={{ background: 'var(--series-1)' }}>
        Download APK
      </a>
    </section>
  )
}

function InAppUpdate() {
  const u = useAppUpdate()
  const [version, setVersion] = useState(null)
  useEffect(() => {
    callNative('appInfo')
      .then((r) => setVersion(r.versionName))
      .catch(() => {})
  }, [])

  const busy = ['checking', 'downloading', 'installing'].includes(u.phase)
  const label = {
    idle: 'Check for updates',
    checking: 'Checking…',
    current: 'Up to date · check again',
    available: `Update to ${u.version}`,
    downloading: `Downloading… ${u.pct ?? 0}%`,
    permission: `Update to ${u.version}`,
    installing: 'Opening installer…',
    error: 'Try again',
  }[u.phase]
  const onClick = () =>
    u.phase === 'available' || u.phase === 'permission' ? void u.install() : void u.check(true)

  return (
    <section className="card p-4">
      <h2 className="text-sm font-semibold text-ink">App updates</h2>
      <p className="mt-1 text-xs text-muted">
        Installed version: {version ?? '…'}. Updates install over this version and keep your
        settings. Changes to the website reach the app without an update.
      </p>
      <button
        type="button"
        disabled={busy}
        onClick={onClick}
        className={buttonClass}
        style={{ background: 'var(--series-1)' }}
      >
        {label}
      </button>
      {u.phase === 'permission' && (
        <p className="mt-2 text-xs text-muted">
          Turn on “Allow from this source” for Expenses, come back, and tap Update again.
        </p>
      )}
      {u.phase === 'error' && (
        <p className="mt-2 text-xs" style={{ color: 'var(--status-critical)' }}>
          {u.error}
        </p>
      )}
    </section>
  )
}
