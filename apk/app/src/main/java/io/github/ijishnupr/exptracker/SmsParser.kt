package io.github.ijishnupr.exptracker

/**
 * Reads Indian bank / UPI / card SMS into entries: debits become expenses,
 * credits become income.
 *
 * Deliberately conservative: a message is only turned into an entry when it
 * has an amount and a past-tense debit or credit verb, and none of the words
 * that mark reminders, OTPs, bills or failed payments. Missing a few messages
 * is better than inventing transactions.
 *
 * This runs in the background with the app closed, so it is native. Its
 * results are pinned by SmsParserTest, from cases first worked out in the web
 * version.
 */
object SmsParser {

    data class Parsed(val amount: Double, val type: String, val merchant: String)

    data class Category(val key: String, val type: String, val label: String)

    data class Record(
        val key: String,
        val amount: Double,
        val type: String,
        val category: String,
        val merchant: String,
        val note: String,
        val sentAt: Long,
    )

    private val AMOUNT = Regex("(?i)(?:\\brs|\\binr|₹)[.:]?\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)")

    /** An amount preceded by one of these is a balance or limit, not the spend. */
    private val NOT_THE_AMOUNT = Regex("(?i)(?:bal(?:ance)?|avl|available|limit|outstanding)[^0-9]{0,12}$")

    private val DEBIT = Regex(
        "(?i)\\b(?:debited|spent|paid|sent|withdrawn|withdrawal|purchase|deducted|debit of|txn of|transferred to|charged)\\b",
    )
    private val CREDIT = Regex("(?i)\\b(?:credited|received|deposited|refunded|refund of|cashback)\\b")

    private val NOISE = Regex(
        listOf(
            "\\botp\\b",
            "one.time password",
            "verification code",
            "will be (?:debited|credited|charged)",
            "\\bis due\\b",
            "\\bdue (?:on|date|by)\\b",
            "min(?:imum)?\\.? (?:amt|amount)",
            "\\bstatement\\b",
            "\\bgenerated\\b",
            "has requested",
            "\\brequest(?:ed)? (?:money|rs|inr|₹)",
            "e-?mandate",
            "\\bfailed\\b",
            "\\bdeclined\\b",
            "unsuccessful",
            "received towards your",
            "\\boffer\\b",
            "\\bcoupon\\b",
            "\\bwin\\b",
        ).joinToString("|", prefix = "(?i)"),
    )

    /** Banks' safety footers ("Never share OTP/PIN/CVV") mention OTP on real
     *  transaction alerts; they are dropped before looking for OTP messages. */
    private val SAFETY_FOOTER = Regex("(?i)(?:never|do not|don'?t|pls do not|please do not)\\s+share[^.]*")

    private const val ACCOUNT = "(?:vpa\\s+|a/c\\s+(?:no\\.?\\s*)?)?"
    private val MERCHANT_PATTERNS = mapOf(
        "expense" to listOf(
            Regex("(?i)\\b(?:at|@)\\s+(.{2,40}?)(?=\\s+(?:on|ref|via|using|txn|avl|for|with)\\b|[.,;(]|$)"),
            Regex("(?i)\\b(?:to|towards)\\s+$ACCOUNT(.{2,40}?)(?=\\s+(?:on|ref|via|using|upi|from|avl|for)\\b|[.,;(]|$)"),
            Regex("(?i)\\binfo[:\\s-]+(.{2,40}?)(?=[.,;(]|$)"),
        ),
        "income" to listOf(
            Regex("(?i)\\bfrom\\s+$ACCOUNT(.{2,40}?)(?=\\s+(?:on|ref|via|using|upi|to|avl|for)\\b|[.,;(]|$)"),
            Regex("(?i)\\bby\\s+$ACCOUNT(.{2,40}?)(?=\\s+(?:on|ref|via|using|upi|to|avl|for|from)\\b|[.,;(]|$)"),
            Regex("(?i)\\binfo[:\\s-]+(.{2,40}?)(?=[.,;(]|$)"),
        ),
    )

    /** Words that, captured as a "merchant", are really the user's own account. */
    private val NOT_A_MERCHANT = Regex("(?i)^(?:your\\b|a/?c\\b|acct|account|card|xx|\\*|bank\\b|the\\b|you\\b|mob\\.? ?bk|mobile|net ?banking|internet banking)")
    private val TRANSFER_MODE = Regex("(?i)^(?:neft|imps|rtgs|upi|transfer)\\b\\s*(?:from\\s+|by\\s+)?")
    private val UPI_ID = Regex("^[\\w.-]+@[\\w.-]+$")
    private val SPACES = Regex("(?U)\\s+")

    private fun cleanMerchant(raw: String?): String {
        if (raw == null) return ""
        var m = SPACES.replace(raw, " ").trim()
        // "by NEFT from ACME LTD" -> "ACME LTD"
        m = TRANSFER_MODE.replace(m, "")
        // UPI ids read better as their name part: "swiggy@icici" -> "swiggy".
        if (UPI_ID.matches(m)) m = m.substringBefore('@')
        m = m.trimEnd(' ', '.', ':', '-', '\t')
        if (m.length < 2 || NOT_A_MERCHANT.containsMatchIn(m)) return ""
        // Mostly digits or masked numbers is an account or phone, not a name.
        val masked = m.count { it.isDigit() || it == 'x' || it == 'X' || it == '*' }
        if (masked * 2 > m.length) return ""
        return m
    }

    /** "VM-HDFCBK-S" -> "HDFCBK". */
    fun senderName(address: String): String {
        val parts = address.uppercase().split('-').filter { it.isNotEmpty() }.toMutableList()
        if (parts.size >= 2 && parts[0].length == 2) parts.removeAt(0)
        if (parts.size >= 2 && parts.last().length == 1) parts.removeAt(parts.size - 1)
        return parts.joinToString("-").ifEmpty { address }
    }

    fun parse(body: String): Parsed? {
        val text = SAFETY_FOOTER.replace(SPACES.replace(body, " "), "").trim()
        if (text.isEmpty() || NOISE.containsMatchIn(text)) return null

        val debit = DEBIT.find(text)?.range?.first ?: -1
        val credit = CREDIT.find(text)?.range?.first ?: -1
        if (debit < 0 && credit < 0) return null
        // "Rs 500 debited from A/c X and credited to Y": whichever verb comes
        // first is what happened to the user's own account.
        val type = if (debit >= 0 && (credit < 0 || debit < credit)) "expense" else "income"

        var amount = 0.0
        for (m in AMOUNT.findAll(text)) {
            val before = text.substring(maxOf(0, m.range.first - 30), m.range.first)
            if (NOT_THE_AMOUNT.containsMatchIn(before)) continue
            amount = m.groupValues[1].replace(",", "").toDoubleOrNull() ?: 0.0
            break
        }
        if (amount <= 0 || amount > 100_000_000) return null

        var merchant = ""
        for (re in MERCHANT_PATTERNS.getValue(type)) {
            merchant = cleanMerchant(re.find(text)?.groupValues?.get(1))
            if (merchant.isNotEmpty()) break
        }
        return Parsed(amount, type, merchant)
    }

    /** Keyword -> category key. Only used if the user still has that category. */
    private val CATEGORY_HINTS = listOf(
        "swiggy|zomato|restaurant|cafe|café|hotel|bakery|domino|pizza|kfc|mcdonald|starbucks|food" to "food",
        "bigbasket|blinkit|zepto|instamart|dmart|grocer|supermarket|more retail|reliance fresh|jiomart" to "groceries",
        "uber|ola\\b|rapido|metro|irctc|railway|redbus|bus\\b|auto\\b|fastag|parking" to "transport",
        "petrol|fuel|diesel|hpcl|bpcl|iocl|indian oil|bharat petroleum|shell\\b" to "fuel",
        "electricity|kseb|bescom|recharge|airtel|jio|vodafone|\\bvi\\b|bsnl|broadband|dth|gas\\b|water|bill ?pay|insurance|lic\\b" to "bills",
        "amazon|flipkart|meesho|ajio|nykaa|myntra|shop|store|mart\\b" to "shopping",
        "pharma|apollo|medplus|hospital|clinic|medical|diagnostic|lab\\b|1mg|netmeds" to "health",
        "netflix|spotify|hotstar|prime video|bookmyshow|pvr|inox|youtube|cinema" to "entertainment",
        "makemytrip|goibibo|indigo|air ?india|vistara|akasa|cleartrip|booking\\.com|airbnb|oyo" to "travel",
        "school|college|university|course|udemy|coursera|byju|tuition|fees" to "education",
        "zerodha|groww|upstox|mutual fund|\\bsip\\b|nps\\b|ppf\\b|demat" to "investment",
    ).map { (re, key) -> Regex("(?i)$re") to key }

    private val INCOME_HINTS = listOf(
        "salary|sal\\b|payroll" to "salary",
        "interest|int\\.? pd|int\\.? credit" to "interest",
        "refund|reversal|reversed|cashback" to "refund",
    ).map { (re, key) -> Regex("(?i)$re") to key }

    fun guessCategory(text: String, type: String, categories: List<Category>): String {
        val live = categories.filter { it.type == type }
        val has = { key: String -> live.any { it.key == key } }
        for ((re, key) in if (type == "income") INCOME_HINTS else CATEGORY_HINTS) {
            if (re.containsMatchIn(text) && has(key)) return key
        }
        val fallback = if (type == "income") "other-income" else "other"
        if (has(fallback)) return fallback
        return live.lastOrNull()?.key ?: fallback
    }

    /** "SWIGGY BANGALORE", "Swiggy" and "swiggy" all read as the same vendor. */
    fun vendorKey(name: String) = name.lowercase().replace(Regex("[^a-z0-9]"), "")

    /** Stable id for a message, so the same SMS can never become two entries.
     *  Same function as the web's smsKey (32-bit integer arithmetic). */
    fun key(address: String, body: String): String {
        val s = "${address.uppercase()}|${SPACES.replace(body, " ").trim()}"
        var h1 = 0xdeadbeef.toInt()
        var h2 = 0x41c6ce57
        for (ch in s) {
            val c = ch.code
            h1 = (h1 xor c) * 2654435761L.toInt()
            h2 = (h2 xor c) * 1597334677
        }
        h1 = ((h1 xor (h1 ushr 16)) * 2246822507L.toInt()) xor ((h2 xor (h2 ushr 13)) * 3266489909L.toInt())
        h2 = ((h2 xor (h2 ushr 16)) * 2246822507L.toInt()) xor ((h1 xor (h1 ushr 13)) * 3266489909L.toInt())
        return "sms-" + Integer.toHexString(h2).padStart(8, '0') + Integer.toHexString(h1).padStart(8, '0')
    }

    /**
     * A message as an entry, or null if it is not a transaction. A vendor seen
     * before keeps the category it had last time (`vendors`, kept up to date
     * by the page); a new one gets a guess from the merchant name.
     */
    fun toRecord(
        address: String,
        body: String,
        sentAt: Long,
        categories: List<Category>,
        vendors: Map<String, String>,
    ): Record? {
        val p = parse(body) ?: return null
        val bank = senderName(address)
        val note = (if (p.merchant.isNotEmpty()) "${p.merchant} · $bank" else "$bank SMS").take(120)
        val known = vendors["${p.type}:${vendorKey(p.merchant)}"]?.takeIf { k ->
            categories.any { it.key == k && it.type == p.type }
        }
        val category = known ?: guessCategory("${p.merchant} $body", p.type, categories)
        return Record(key(address, body), Math.round(p.amount * 100) / 100.0, p.type, category, p.merchant, note, sentAt)
    }
}
