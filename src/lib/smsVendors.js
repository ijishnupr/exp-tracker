/**
 * Vendor -> category memory for SMS entries.
 *
 * The SMS themselves are read by the Android app (SmsParser.kt), which has to
 * work with the app closed. What it cannot know on its own is how the user
 * files things, so the page works that out from their entries and hands it
 * over whenever the app is open (SmsAutoAdd.jsx).
 */

/** "SWIGGY BANGALORE", "Swiggy" and "swiggy" all read as the same vendor. */
export const vendorKey = (name = '') => name.toLowerCase().replace(/[^a-z0-9]/g, '')

/**
 * The category last used for each vendor, from the user's own entries. An SMS
 * entry remembers its vendor in `merchant`; a hand-typed one is matched by its
 * note ("Swiggy"), or the part of it before " · ". Because it reads the
 * entries as they are now, a category the user corrected is what sticks.
 *
 * @param history  entries, newest first
 * @returns object of `${type}:${vendorKey}` -> category key
 */
export function vendorCategories(history = [], categories = []) {
  const live = new Set(categories.filter((c) => !c.archived).map((c) => `${c.type}:${c.key}`))
  const map = {}
  for (const e of history) {
    if (!live.has(`${e.type}:${e.category}`)) continue
    for (const name of [e.merchant, e.note?.split(' · ')[0]]) {
      const key = vendorKey(name)
      if (key.length < 3) continue
      const k = `${e.type}:${key}`
      if (!(k in map)) map[k] = e.category
    }
  }
  return map
}
