/**
 * Reads Indian bank / UPI / card transaction SMS into entries.
 *
 * Deliberately conservative: a message is only turned into an entry when it
 * has an amount and a past-tense debit or credit verb, and none of the words
 * that mark reminders, OTPs, bills or failed payments. Missing a few messages
 * is better than inventing transactions.
 */

const AMOUNT = /(?:rs\.?|inr|₹)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)/gi

/** An amount preceded by one of these is a balance or limit, not the spend. */
const NOT_THE_AMOUNT = /(?:bal(?:ance)?|avl|available|limit|outstanding)[^0-9]{0,12}$/i

const DEBIT =
  /\b(?:debited|spent|paid|sent|withdrawn|withdrawal|purchase|deducted|debit of|txn of|transferred to|charged)\b/i
const CREDIT = /\b(?:credited|received|deposited|refunded|refund of|cashback)\b/i

const NOISE = new RegExp(
  [
    String.raw`\botp\b`,
    'one.time password',
    'verification code',
    String.raw`will be (?:debited|credited|charged)`,
    String.raw`\bis due\b`,
    String.raw`\bdue (?:on|date|by)\b`,
    String.raw`min(?:imum)?\.? (?:amt|amount)`,
    String.raw`\bstatement\b`,
    String.raw`\bgenerated\b`,
    String.raw`has requested`,
    String.raw`\brequest(?:ed)? (?:money|rs|inr|₹)`,
    String.raw`e-?mandate`,
    String.raw`\bfailed\b`,
    String.raw`\bdeclined\b`,
    String.raw`unsuccessful`,
    String.raw`received towards your`,
    String.raw`\boffer\b`,
    String.raw`\bcoupon\b`,
    String.raw`\bwin\b`,
  ].join('|'),
  'i',
)

const MERCHANT_PATTERNS = {
  expense: [
    /\b(?:at|@)\s+(.{2,40}?)(?=\s+(?:on|ref|via|using|txn|avl|for|with)\b|[.,;(]|$)/i,
    /\b(?:to|towards)\s+(?:vpa\s+|a\/c\s+(?:no\.?\s*)?)?(.{2,40}?)(?=\s+(?:on|ref|via|using|upi|from|avl|for)\b|[.,;(]|$)/i,
    /\binfo[:\s-]+(.{2,40}?)(?=[.,;(]|$)/i,
  ],
  income: [
    /\bfrom\s+(?:vpa\s+|a\/c\s+(?:no\.?\s*)?)?(.{2,40}?)(?=\s+(?:on|ref|via|using|upi|to|avl|for)\b|[.,;(]|$)/i,
    /\bby\s+(?:vpa\s+|a\/c\s+(?:no\.?\s*)?)?(.{2,40}?)(?=\s+(?:on|ref|via|using|upi|to|avl|for|from)\b|[.,;(]|$)/i,
    /\binfo[:\s-]+(.{2,40}?)(?=[.,;(]|$)/i,
  ],
}

/** Words that, captured as a "merchant", are really the user's own account. */
const NOT_A_MERCHANT = /^(?:your\b|a\/?c\b|acct|account|card|xx|\*|bank\b|the\b|you\b)/i

function cleanMerchant(raw) {
  if (!raw) return ''
  let m = raw
    .replace(/\s+/g, ' ')
    .trim()
    // "by NEFT from ACME LTD" -> "ACME LTD"
    .replace(/^(?:neft|imps|rtgs|upi|transfer)\b\s*(?:from\s+|by\s+)?/i, '')
  // UPI ids read better as their name part: "swiggy@icici" -> "swiggy".
  if (/^[\w.-]+@[\w.-]+$/.test(m)) m = m.split('@')[0]
  m = m.replace(/[\s.:-]+$/, '')
  if (m.length < 2 || NOT_A_MERCHANT.test(m)) return ''
  // Mostly digits or masked numbers is an account or phone, not a name.
  if ((m.match(/[0-9x*]/gi)?.length ?? 0) > m.length / 2) return ''
  return m
}

/** "VM-HDFCBK-S" -> "HDFCBK". */
export function senderName(address = '') {
  const parts = address.toUpperCase().split('-').filter(Boolean)
  if (parts.length >= 2 && parts[0].length === 2) parts.shift()
  if (parts.length >= 2 && parts[parts.length - 1].length === 1) parts.pop()
  return parts.join('-') || address
}

/**
 * @returns {{ amount: number, type: 'expense'|'income', merchant: string } | null}
 */
export function parseBankSms(body = '') {
  const text = body.replace(/\s+/g, ' ').trim()
  if (!text || NOISE.test(text)) return null

  const debit = text.search(DEBIT)
  const credit = text.search(CREDIT)
  if (debit < 0 && credit < 0) return null
  // "Rs 500 debited from A/c X and credited to Y": whichever verb comes first
  // is what happened to the user's own account.
  const type = debit >= 0 && (credit < 0 || debit < credit) ? 'expense' : 'income'

  let amount = 0
  for (const m of text.matchAll(AMOUNT)) {
    if (NOT_THE_AMOUNT.test(text.slice(Math.max(0, m.index - 30), m.index))) continue
    amount = Number(m[1].replace(/,/g, ''))
    break
  }
  if (!(amount > 0) || amount > 100000000) return null

  let merchant = ''
  for (const re of MERCHANT_PATTERNS[type]) {
    merchant = cleanMerchant(text.match(re)?.[1])
    if (merchant) break
  }

  return { amount, type, merchant }
}

/** Keyword -> category key. Only used if the user still has that category. */
const CATEGORY_HINTS = [
  [/swiggy|zomato|restaurant|cafe|caf[eé]|hotel|bakery|domino|pizza|kfc|mcdonald|starbucks|food/i, 'food'],
  [/bigbasket|blinkit|zepto|instamart|dmart|grocer|supermarket|more retail|reliance fresh|jiomart/i, 'groceries'],
  [/uber|ola\b|rapido|metro|irctc|railway|redbus|bus\b|auto\b|fastag|parking/i, 'transport'],
  [/petrol|fuel|diesel|hpcl|bpcl|iocl|indian oil|bharat petroleum|shell\b/i, 'fuel'],
  [/electricity|kseb|bescom|recharge|airtel|jio|vodafone|\bvi\b|bsnl|broadband|dth|gas\b|water|bill ?pay|insurance|lic\b/i, 'bills'],
  [/amazon|flipkart|meesho|ajio|nykaa|myntra|shop|store|mart\b/i, 'shopping'],
  [/pharma|apollo|medplus|hospital|clinic|medical|diagnostic|lab\b|1mg|netmeds/i, 'health'],
  [/netflix|spotify|hotstar|prime video|bookmyshow|pvr|inox|youtube|cinema/i, 'entertainment'],
  [/makemytrip|goibibo|indigo|air ?india|vistara|akasa|cleartrip|booking\.com|airbnb|oyo/i, 'travel'],
  [/school|college|university|course|udemy|coursera|byju|tuition|fees/i, 'education'],
  [/zerodha|groww|upstox|mutual fund|\bsip\b|nps\b|ppf\b|demat/i, 'investment'],
]

const INCOME_HINTS = [
  [/salary|sal\b|payroll/i, 'salary'],
  [/interest|int\.? pd|int\.? credit/i, 'interest'],
  [/refund|reversal|reversed|cashback/i, 'refund'],
]

/** Picks one of the user's live categories for a parsed message. */
export function guessCategory(text, type, categories = []) {
  const live = categories.filter((c) => c.type === type && !c.archived)
  const has = (key) => live.some((c) => c.key === key)
  for (const [re, key] of type === 'income' ? INCOME_HINTS : CATEGORY_HINTS) {
    if (re.test(text) && has(key)) return key
  }
  const fallback = type === 'income' ? 'other-income' : 'other'
  if (has(fallback)) return fallback
  return live[live.length - 1]?.key ?? fallback
}

/** Stable id for a message, so the same SMS never becomes two entries. */
export function smsKey(address = '', body = '') {
  const s = `${address.toUpperCase()}|${body.replace(/\s+/g, ' ').trim()}`
  let h1 = 0xdeadbeef
  let h2 = 0x41c6ce57
  for (let i = 0; i < s.length; i++) {
    const c = s.charCodeAt(i)
    h1 = Math.imul(h1 ^ c, 2654435761)
    h2 = Math.imul(h2 ^ c, 1597334677)
  }
  h1 = Math.imul(h1 ^ (h1 >>> 16), 2246822507) ^ Math.imul(h2 ^ (h2 >>> 13), 3266489909)
  h2 = Math.imul(h2 ^ (h2 >>> 16), 2246822507) ^ Math.imul(h1 ^ (h1 >>> 13), 3266489909)
  return `sms-${(h2 >>> 0).toString(16).padStart(8, '0')}${(h1 >>> 0).toString(16).padStart(8, '0')}`
}

/** "SWIGGY BANGALORE", "Swiggy" and "swiggy" all read as the same vendor. */
export const vendorKey = (name = '') => name.toLowerCase().replace(/[^a-z0-9]/g, '')

/**
 * The category last used for each vendor, from the user's own entries. An SMS
 * entry remembers its vendor in `merchant`; a hand-typed one is matched by its
 * note ("Swiggy"), or the part of it before " · ". Because it reads the
 * entries as they are now, a category the user corrected is what sticks.
 *
 * @param history  entries, newest first
 * @returns Map of `${type}:${vendorKey}` -> category key
 */
export function vendorCategories(history = [], categories = []) {
  const live = new Set(categories.filter((c) => !c.archived).map((c) => `${c.type}:${c.key}`))
  const map = new Map()
  for (const e of history) {
    if (!live.has(`${e.type}:${e.category}`)) continue
    for (const name of [e.merchant, e.note?.split(' · ')[0]]) {
      const key = vendorKey(name)
      if (key.length < 3) continue
      const k = `${e.type}:${key}`
      if (!map.has(k)) map.set(k, e.category)
    }
  }
  return map
}

/**
 * Turns raw messages from the app into entry records, skipping anything that
 * is not a transaction. A vendor seen before keeps the category it had last
 * time; a new one gets a guess from the merchant name.
 *
 * @param messages  [{ address, body, sentAt }]
 * @param history   the user's entries, newest first
 */
export function smsToRecords(messages, categories, history = []) {
  const known = vendorCategories(history, categories)
  const out = []
  for (const m of messages) {
    const parsed = parseBankSms(m.body)
    if (!parsed) continue
    const bank = senderName(m.address)
    const note = parsed.merchant ? `${parsed.merchant} · ${bank}` : `${bank} SMS`
    out.push({
      id: smsKey(m.address, m.body),
      amount: parsed.amount,
      type: parsed.type,
      merchant: parsed.merchant,
      category:
        known.get(`${parsed.type}:${vendorKey(parsed.merchant)}`) ??
        guessCategory(`${parsed.merchant} ${m.body}`, parsed.type, categories),
      note: note.slice(0, 120),
      date: new Date(Number(m.sentAt) || Date.now()),
      body: m.body,
    })
  }
  return out
}
