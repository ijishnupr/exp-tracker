import { isAndroidApp } from '../lib/native'

/** GitHub serves the newest release's asset at this fixed URL; the APK
 *  workflow (.github/workflows/android-apk.yml) marks each build as latest. */
const APK_URL = 'https://github.com/ijishnupr/exp-tracker/releases/latest/download/expense-tracker.apk'

/** Settings card offering the Android app. Hidden inside the app itself. */
export default function AndroidAppDownload() {
  if (isAndroidApp) return null
  return (
    <section className="card p-4">
      <h2 className="text-sm font-semibold text-ink">Android app</h2>
      <p className="mt-1 text-xs text-muted">
        The same app, plus adding transactions automatically from bank SMS. Download on your phone
        and open the file to install; Android will ask you to allow installs from your browser.
      </p>
      <a
        href={APK_URL}
        download
        className="press mt-3 flex min-h-[44px] w-full items-center justify-center rounded-lg px-4 text-sm font-semibold text-white"
        style={{ background: 'var(--series-1)' }}
      >
        Download APK
      </a>
    </section>
  )
}
