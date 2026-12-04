import { useCallback, useEffect, useState } from 'react'
import { callNative, isAndroidApp, onNativeEvent } from './native'

let checked // one check per launch, shared by the banner and Settings

/**
 * The Android app's update state: checks GitHub releases (through the app)
 * and installs a newer APK with Android's installer.
 */
export function useAppUpdate({ auto = false } = {}) {
  const [state, setState] = useState({ phase: 'idle' })

  const check = useCallback(async (force = false) => {
    if (!isAndroidApp) return
    setState({ phase: 'checking' })
    try {
      if (force || !checked) checked = callNative('updateCheck')
      const r = await checked
      setState({ phase: r.available ? 'available' : 'current', ...r })
    } catch (e) {
      checked = undefined
      setState({ phase: 'error', error: e.message })
    }
  }, [])

  useEffect(() => {
    if (auto) void check()
  }, [auto, check])

  useEffect(
    () =>
      onNativeEvent((event, msg) => {
        if (event === 'updateProgress') setState((s) => ({ ...s, phase: 'downloading', pct: msg.pct }))
      }),
    [],
  )

  const install = useCallback(async () => {
    setState((s) => ({ ...s, phase: 'downloading', pct: 0 }))
    try {
      const r = await callNative('updateInstall', { url: state.url })
      setState((s) => ({
        ...s,
        // First time only: Android needs "allow from this source" switched on.
        phase: r.needsPermission ? 'permission' : 'installing',
      }))
    } catch (e) {
      setState((s) => ({ ...s, phase: 'error', error: e.message }))
    }
  }, [state.url])

  return { ...state, check, install }
}
