import { createContext, useCallback, useContext, useEffect, useMemo, useState } from 'react'
import {
  Timestamp,
  addDoc,
  collection,
  deleteDoc,
  doc,
  getDocs,
  onSnapshot,
  orderBy,
  query,
  enableNetwork,
  serverTimestamp,
  setDoc,
  updateDoc,
  waitForPendingWrites,
  where,
  writeBatch,
} from 'firebase/firestore'
import { startOfMonth } from 'date-fns'
import { db } from '../lib/firebase'
import { useAuth } from './AuthContext'
import { monthKey, monthWindow } from '../lib/analytics'
import { DEFAULT_CATEGORIES, makeCategoryKey, nextSlot } from '../lib/categories'
import { round2 } from '../lib/money'
import { settleLocally } from '../lib/firestoreWrite'
import { getLastSyncedAt, setLastSyncedAt } from '../lib/prefs'

// Exported so tests and the dev preview harness can supply values directly.
export const DataContext = createContext(null)

/** How many months the live subscription covers. One query serves both the
 *  selected month's list and the trailing trend chart. */
export const WINDOW_MONTHS = 6

/** Firestore caps a batch at 500 writes. */
const BATCH_LIMIT = 500


const toEntry = (d) => {
  const raw = d.data()
  return {
    id: d.id,
    amount: Number(raw.amount) || 0,
    // Entries written before income existed have no type; they are expenses.
    type: raw.type === 'income' ? 'income' : 'expense',
    category: raw.category ?? 'other',
    note: raw.note ?? '',
    // Set on entries read from bank SMS; lets the next SMS from the same
    // vendor reuse this entry's category.
    merchant: raw.merchant ?? '',
    // A locally-queued write has no server timestamp yet; fall back to now so
    // the row still sorts and renders while offline.
    date: raw.date?.toDate?.() ?? new Date(),
  }
}

const toCategory = (d) => {
  const raw = d.data()
  return {
    key: d.id,
    label: raw.label ?? d.id,
    icon: raw.icon ?? '📦',
    type: raw.type === 'income' ? 'income' : 'expense',
    slot: Number(raw.slot) || 1,
    archived: raw.archived === true,
    order: Number(raw.order) || 0,
  }
}

export function DataProvider({ children }) {
  const { user } = useAuth()
  const [selectedMonth, setSelectedMonth] = useState(() => startOfMonth(new Date()))
  const [entries, setEntries] = useState([])
  const [budgets, setBudgets] = useState({})
  const [categories, setCategories] = useState([])
  const [categoriesLoaded, setCategoriesLoaded] = useState(false)
  // True once the server (not just the local cache) has answered. An offline
  // launch with an empty or cleared cache also reports zero categories, and
  // seeding then would queue writes that overwrite the user's own categories
  // as soon as the device reconnects.
  const [categoriesConfirmed, setCategoriesConfirmed] = useState(false)
  const [profile, setProfile] = useState(null)
  const [loading, setLoading] = useState(true)
  const [pendingWrites, setPendingWrites] = useState(false)
  // How many documents in view are still waiting on the server. Firestore only
  // exposes a boolean globally, so this is counted from the snapshot.
  const [pendingCount, setPendingCount] = useState(0)
  const [lastSyncedAt, setLastSynced] = useState(getLastSyncedAt)
  const [error, setError] = useState(null)
  // Bumped by every entry write. Views that read outside the live window
  // (all-time search, older report ranges) re-read on it; the live snapshot
  // only covers the last six months, so it cannot tell them a write happened.
  const [revision, setRevision] = useState(0)
  const bumpRevision = useCallback(() => setRevision((n) => n + 1), [])

  const uid = user?.uid
  const entriesRef = useCallback(() => collection(db, 'users', uid, 'expenses'), [uid])

  // Keeps object identity when the month is unchanged — tapping the current
  // month would otherwise tear down and rebuild the subscription.
  const selectMonth = useCallback((date) => {
    setSelectedMonth((prev) => (monthKey(prev) === monthKey(date) ? prev : startOfMonth(date)))
  }, [])

  // Entries in the rolling window. Range + orderBy on the same field needs no
  // composite index.
  useEffect(() => {
    if (!uid) {
      setEntries([])
      setLoading(false)
      return
    }
    setLoading(true)
    const { start, end } = monthWindow(selectedMonth, WINDOW_MONTHS)
    const q = query(
      collection(db, 'users', uid, 'expenses'),
      where('date', '>=', Timestamp.fromDate(start)),
      where('date', '<=', Timestamp.fromDate(end)),
      orderBy('date', 'desc'),
    )
    return onSnapshot(
      q,
      { includeMetadataChanges: true },
      (snap) => {
        setEntries(snap.docs.map(toEntry))
        setPendingWrites(snap.metadata.hasPendingWrites)
        setPendingCount(snap.docs.filter((d) => d.metadata.hasPendingWrites).length)
        // A snapshot with nothing pending, served from the server rather than
        // the cache, is the honest definition of "everything is up to date".
        if (!snap.metadata.hasPendingWrites && !snap.metadata.fromCache) {
          const now = Date.now()
          setLastSynced(now)
          setLastSyncedAt(now)
        }
        setLoading(false)
        setError(null)
      },
      (e) => {
        setError(e.message)
        setLoading(false)
      },
    )
  }, [uid, selectedMonth])

  // Budgets: one small doc per category, keyed by the category key.
  useEffect(() => {
    if (!uid) {
      setBudgets({})
      return
    }
    return onSnapshot(
      collection(db, 'users', uid, 'budgets'),
      (snap) => {
        const next = {}
        for (const d of snap.docs) next[d.id] = { limit: Number(d.data().limit) || 0 }
        setBudgets(next)
      },
      (e) => setError(e.message),
    )
  }, [uid])

  // Categories, seeded on first run then fully user-editable.
  useEffect(() => {
    if (!uid) {
      setCategories([])
      setCategoriesLoaded(false)
      setCategoriesConfirmed(false)
      return
    }
    return onSnapshot(
      collection(db, 'users', uid, 'categories'),
      { includeMetadataChanges: true },
      (snap) => {
        if (!snap.metadata.fromCache) setCategoriesConfirmed(true)
        setCategories(
          snap.docs
            .map(toCategory)
            .sort((a, b) => a.order - b.order || a.label.localeCompare(b.label)),
        )
        setCategoriesLoaded(true)
      },
      (e) => setError(e.message),
    )
  }, [uid])

  useEffect(() => {
    if (!uid) {
      setProfile(null)
      return
    }
    return onSnapshot(
      doc(db, 'users', uid),
      (snap) => setProfile(snap.exists() ? snap.data() : null),
      (e) => setError(e.message),
    )
  }, [uid])

  // Seed the defaults exactly once, when the collection is confirmed empty.
  useEffect(() => {
    if (!uid || !categoriesConfirmed || categories.length) return
    void (async () => {
      try {
        const batch = writeBatch(db)
        DEFAULT_CATEGORIES.forEach((c, i) => {
          batch.set(doc(db, 'users', uid, 'categories', c.key), {
            label: c.label,
            icon: c.icon,
            type: c.type,
            slot: c.slot,
            order: i,
          })
        })
        await batch.commit()
      } catch {
        // Offline on first run: seeded on the next launch with a connection.
      }
    })()
  }, [uid, categoriesConfirmed, categories.length])

  const currency = profile?.currency ?? 'INR'

  const reportWriteError = useCallback(
    (e) => setError(e?.message ?? 'A change could not be saved.'),
    [],
  )

  /** Firestore applies a write to the local cache before any later read on
   *  the same client, so readers can be told straight away. */
  const afterWrite = useCallback(
    (promise) => {
      bumpRevision()
      return promise
    },
    [bumpRevision],
  )

  const addEntry = useCallback(
    ({ amount, type, category, note, date }) =>
      afterWrite(settleLocally(
        addDoc(entriesRef(), {
        amount: round2(amount),
        type: type === 'income' ? 'income' : 'expense',
        category,
        note: note?.trim() ?? '',
          date: Timestamp.fromDate(date),
          createdAt: serverTimestamp(),
        }),
        reportWriteError,
      )),
    [entriesRef, reportWriteError, afterWrite],
  )

  const updateEntry = useCallback(
    (id, { amount, type, category, note, date }) =>
      afterWrite(settleLocally(
        updateDoc(doc(db, 'users', uid, 'expenses', id), {
        amount: round2(amount),
        type: type === 'income' ? 'income' : 'expense',
        category,
        note: note?.trim() ?? '',
          date: Timestamp.fromDate(date),
          updatedAt: serverTimestamp(),
        }),
        reportWriteError,
      )),
    [uid, reportWriteError, afterWrite],
  )

  const deleteEntry = useCallback(
    (id) =>
      afterWrite(settleLocally(deleteDoc(doc(db, 'users', uid, 'expenses', id)), reportWriteError)),
    [uid, reportWriteError, afterWrite],
  )

  const setBudget = useCallback(
    (categoryKey, limit) =>
      settleLocally(
        setDoc(
          doc(db, 'users', uid, 'budgets', categoryKey),
          { limit: round2(limit) },
          { merge: true },
        ),
        reportWriteError,
      ),
    [uid, reportWriteError],
  )

  const removeBudget = useCallback(
    (categoryKey) =>
      settleLocally(deleteDoc(doc(db, 'users', uid, 'budgets', categoryKey)), reportWriteError),
    [uid, reportWriteError],
  )

  const setCurrency = useCallback(
    (code) =>
      settleLocally(
        setDoc(
          doc(db, 'users', uid),
          { currency: code, updatedAt: serverTimestamp() },
          { merge: true },
        ),
        reportWriteError,
      ),
    [uid, reportWriteError],
  )

  const addCategory = useCallback(
    ({ label, icon, type }) => {
      const key = makeCategoryKey(label, categories)
      return settleLocally(
        setDoc(doc(db, 'users', uid, 'categories', key), {
          label: label.trim().slice(0, 40),
          icon: icon || (type === 'income' ? '💰' : '📦'),
          type: type === 'income' ? 'income' : 'expense',
          slot: nextSlot(categories),
          order: categories.length,
        }),
        reportWriteError,
      )
    },
    [uid, categories, reportWriteError],
  )

  const updateCategory = useCallback(
    (key, patch) =>
      settleLocally(updateDoc(doc(db, 'users', uid, 'categories', key), patch), reportWriteError),
    [uid, reportWriteError],
  )

  /** Archiving rather than deleting keeps historical entries readable; a
   *  category with no entries is removed outright. */
  const removeCategory = useCallback(
    async (key) => {
      const used = await getDocs(query(entriesRef(), where('category', '==', key)))
      if (used.empty) {
        await settleLocally(
          deleteDoc(doc(db, 'users', uid, 'categories', key)),
          reportWriteError,
        )
        return { archived: false, entries: 0 }
      }
      await settleLocally(
        updateDoc(doc(db, 'users', uid, 'categories', key), { archived: true }),
        reportWriteError,
      )
      return { archived: true, entries: used.size }
    },
    [uid, entriesRef, reportWriteError],
  )

  /**
   * Firestore syncs on its own; this is the manual nudge for when you want to
   * be sure before closing the app or getting on a plane. It re-enables the
   * network in case it was dropped, then waits for every queued write to be
   * acknowledged by the server.
   */
  const syncNow = useCallback(async () => {
    if (!navigator.onLine) {
      throw new Error('Still offline — your changes are saved on this device and will sync by themselves once you reconnect.')
    }
    await enableNetwork(db)
    let timer
    try {
      await Promise.race([
        waitForPendingWrites(db),
        new Promise((_, reject) => {
          timer = setTimeout(
            () => reject(new Error('Sync is taking unusually long. Your changes are safe locally; leave the app open and it will finish.')),
            20000,
          )
        }),
      ])
    } finally {
      clearTimeout(timer)
    }
    const now = Date.now()
    setLastSynced(now)
    setLastSyncedAt(now)
    return now
  }, [])

  /** Entries between two dates, inclusive — for a custom range that can reach
   *  past the live window. A one-off read rather than a second subscription;
   *  offline it is answered from the local cache. Category is filtered by the
   *  caller, so this needs no composite index. */
  const fetchEntriesBetween = useCallback(
    async (start, end) => {
      const snap = await getDocs(
        query(
          entriesRef(),
          where('date', '>=', Timestamp.fromDate(start)),
          where('date', '<=', Timestamp.fromDate(end)),
          orderBy('date', 'desc'),
        ),
      )
      return snap.docs.map(toEntry)
    },
    [entriesRef],
  )

  /** Reads the full history for "export everything" — deliberately a one-off
   *  get rather than widening the live subscription. */
  const fetchAllEntries = useCallback(async () => {
    const snap = await getDocs(query(entriesRef(), orderBy('date', 'desc')))
    return snap.docs.map(toEntry)
  }, [entriesRef])

  /**
   * Writes imported records using their deterministic ids, so re-importing the
   * same file updates in place instead of duplicating. Reports progress so a
   * 1500-row import is not a silent freeze.
   */
  const importEntries = useCallback(
    async (records, newCategories = [], onProgress) => {
      // Deliberately NOT fire-and-forget. Offline, each batch commit would stay
      // pending, so the progress bar would either freeze or lie while 1500
      // writes piled into IndexedDB. A bulk import is an online operation.
      if (!navigator.onLine) {
        throw new Error(
          'Importing needs a connection — it writes in batches and reports real progress. ' +
            'Reconnect and try again; nothing has been written.',
        )
      }

      // Any category the file needs must exist first, or entries would resolve
      // to a fallback label.
      if (newCategories.length) {
        const batch = writeBatch(db)
        newCategories.forEach((c, i) => {
          batch.set(
            doc(db, 'users', uid, 'categories', c.key),
            {
              label: c.label,
              icon: c.type === 'income' ? '💰' : '📦',
              type: c.type,
              slot: ((categories.length + i) % 8) + 1,
              order: categories.length + i,
            },
            { merge: true },
          )
        })
        await batch.commit()
      }

      let written = 0
      for (let i = 0; i < records.length; i += BATCH_LIMIT) {
        const chunk = records.slice(i, i + BATCH_LIMIT)
        const batch = writeBatch(db)
        for (const r of chunk) {
          batch.set(
            doc(db, 'users', uid, 'expenses', r.id),
            {
              amount: round2(r.amount),
              type: r.type,
              category: r.category,
              note: r.note ?? '',
              date: Timestamp.fromDate(r.date),
              importedAt: serverTimestamp(),
            },
            { merge: true },
          )
        }
        await batch.commit()
        written += chunk.length
        onProgress?.(written, records.length)
      }
      bumpRevision()
      return written
    },
    [uid, categories.length, bumpRevision],
  )

  /** Entries read from bank SMS by the Android app. Unlike a CSV import these
   *  arrive a few at a time and often offline, so they are written to the
   *  local cache and left to sync, like a hand-typed entry. Ids come from the
   *  message, so the same SMS can never become two entries. */
  const addSmsEntries = useCallback(
    async (records) => {
      if (!uid || !records.length) return 0
      for (let i = 0; i < records.length; i += BATCH_LIMIT) {
        const batch = writeBatch(db)
        for (const r of records.slice(i, i + BATCH_LIMIT)) {
          batch.set(doc(db, 'users', uid, 'expenses', r.id), {
            amount: round2(r.amount),
            type: r.type,
            category: r.category,
            note: r.note ?? '',
            merchant: r.merchant ?? '',
            date: Timestamp.fromDate(r.date),
            source: 'sms',
            createdAt: serverTimestamp(),
          })
        }
        await settleLocally(batch.commit(), reportWriteError)
      }
      bumpRevision()
      return records.length
    },
    [uid, reportWriteError, bumpRevision],
  )

  const value = useMemo(
    () => ({
      selectedMonth,
      setSelectedMonth: selectMonth,
      entries,
      budgets,
      categories,
      categoriesLoaded,
      profile,
      currency,
      loading,
      pendingWrites,
      pendingCount,
      lastSyncedAt,
      syncNow,
      error,
      dismissError: () => setError(null),
      addEntry,
      updateEntry,
      deleteEntry,
      setBudget,
      removeBudget,
      setCurrency,
      addCategory,
      updateCategory,
      removeCategory,
      fetchAllEntries,
      fetchEntriesBetween,
      revision,
      importEntries,
      addSmsEntries,
    }),
    [
      selectedMonth,
      selectMonth,
      entries,
      budgets,
      categories,
      categoriesLoaded,
      profile,
      currency,
      loading,
      pendingWrites,
      pendingCount,
      lastSyncedAt,
      syncNow,
      error,
      addEntry,
      updateEntry,
      deleteEntry,
      setBudget,
      removeBudget,
      setCurrency,
      addCategory,
      updateCategory,
      removeCategory,
      fetchAllEntries,
      fetchEntriesBetween,
      revision,
      importEntries,
      addSmsEntries,
    ],
  )

  return <DataContext.Provider value={value}>{children}</DataContext.Provider>
}

export const useData = () => {
  const ctx = useContext(DataContext)
  if (!ctx) throw new Error('useData must be used inside <DataProvider>')
  return ctx
}
