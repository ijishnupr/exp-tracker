/** Ids of SMS already turned into entries on this device, per user. Kept so
 *  that an entry the user deleted is not brought back by the next inbox scan.
 *  The entry ids themselves are derived from the message, so even without
 *  this list the same SMS could only ever overwrite its own entry. */
const MAX = 3000
const keyFor = (uid) => `exp-tracker:sms-seen:${uid}`

export function readSeen(uid) {
  try {
    return new Set(JSON.parse(localStorage.getItem(keyFor(uid)) ?? '[]'))
  } catch {
    return new Set()
  }
}

export function markSeen(uid, ids) {
  try {
    const all = [...readSeen(uid), ...ids]
    localStorage.setItem(keyFor(uid), JSON.stringify([...new Set(all)].slice(-MAX)))
  } catch {
    // Blocked storage: ids still dedupe at the Firestore level.
  }
}
