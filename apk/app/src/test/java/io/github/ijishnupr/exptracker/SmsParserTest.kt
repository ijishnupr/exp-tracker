package io.github.ijishnupr.exptracker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Cases worked out with the web version of this parser; the native one must
 *  give the same answers, and the same ids, so an SMS never becomes two
 *  entries whichever side wrote it. */
class SmsParserTest {

    data class Expected(val amount: Double, val type: String, val merchant: String, val category: String, val note: String)
    data class Case(val body: String, val key: String, val expected: Expected?)

    private val categories = listOf(
        SmsParser.Category("food", "expense", "Food"),
        SmsParser.Category("shopping", "expense", "Shopping"),
        SmsParser.Category("transport", "expense", "Transport"),
        SmsParser.Category("other", "expense", "Other"),
        SmsParser.Category("salary", "income", "Salary"),
        SmsParser.Category("gift", "income", "Gift"),
        SmsParser.Category("other-income", "income", "Other income"),
    )

    // The user once re-filed Swiggy as shopping, and Raj's transfers as gifts.
    private val vendors = mapOf("expense:swiggy" to "shopping", "income:raj" to "gift")

    private val cases = listOf(
        // Union Bank: "Rs:" amount, and an OTP warning in the footer.
        Case(
            "A/c *0461 Credited for Rs:1.00 on 04-12-2026 11:31:47 by Mob Bk ref no 633813531468 Avl Bal Rs:83484.93.Never Share OTP/PIN/CVV-Union Bank of India",
            "sms-ab054c8679e63d14",
            Expected(1.0, "income", "", "other-income", "HDFCBK SMS"),
        ),
        Case("Rs.450.00 debited from A/c XX1234 on 03-12-26 to VPA swiggy@icici (UPI Ref No 123456). Not you? Call 1800", "sms-163a19088a17d9a5", Expected(450.0, "expense", "swiggy", "shopping", "swiggy · HDFCBK")),
        Case("Sent Rs.200.00 From HDFC Bank A/C x1234 To RAMESH KUMAR On 03/12/26 Ref 1234 Not You? Call", "sms-d7d6de68076436de", Expected(200.0, "expense", "RAMESH KUMAR", "other", "RAMESH KUMAR · HDFCBK")),
        Case("INR 1,250.00 spent on ICICI Bank Card XX4321 on 03-Dec-26 at AMAZON PAY. Avl Lmt: INR 45,000.00", "sms-a0b59e8f3849761a", Expected(1250.0, "expense", "AMAZON PAY", "shopping", "AMAZON PAY · HDFCBK")),
        Case("Your A/c XX1234 is credited with INR 50,000.00 on 01-12-26 by NEFT from ACME PVT LTD SALARY. Avl Bal Rs 80,000", "sms-941e6d03ff623deb", Expected(50000.0, "income", "ACME PVT LTD SALARY", "salary", "ACME PVT LTD SALARY · HDFCBK")),
        Case("Dear customer, Rs 2,000 has been credited to your a/c XX99 from RAJ@okaxis. Bal: Rs.10,000", "sms-dba32b36009b5160", Expected(2000.0, "income", "RAJ", "gift", "RAJ · HDFCBK")),
        Case("123456 is your OTP for txn of Rs 500 at FLIPKART", "sms-10a2b42735ea134d", null),
        Case("Your credit card bill of Rs 5,000 is due on 10-12-26. Min amt due Rs 250", "sms-efafc5b60bf0cca4", null),
        Case("Rs 99 will be debited for Netflix on 05-12", "sms-8c9c6a6e280705d7", null),
        Case("Your a/c no. XXXXXXXX1234 is debited for Rs.300.00 on 03-12-2026 and credited to a/c no. XXXXXXXX9876 (UPI Ref no 3333)", "sms-7f73eef1fba4be3a", Expected(300.0, "expense", "", "other", "HDFCBK SMS")),
        Case("Rs 120 paid to UBER INDIA via UPI on 03-12", "sms-66edf7ba7bfd4e57", Expected(120.0, "expense", "UBER INDIA", "transport", "UBER INDIA · HDFCBK")),
    )

    @Test
    fun matchesTheWebParser() {
        for (c in cases) {
            assertEquals(c.body, c.key, SmsParser.key("VM-HDFCBK", c.body))
            val r = SmsParser.toRecord("VM-HDFCBK", c.body, 1000, categories, vendors)
            if (c.expected == null) {
                assertNull(c.body, r)
                continue
            }
            requireNotNull(r) { "not parsed: ${c.body}" }
            assertEquals(c.body, c.expected.amount, r.amount, 0.001)
            assertEquals(c.body, c.expected.type, r.type)
            assertEquals(c.body, c.expected.merchant, r.merchant)
            assertEquals(c.body, c.expected.category, r.category)
            assertEquals(c.body, c.expected.note, r.note)
        }
    }

    @Test
    fun debitsAreExpensesAndCreditsAreIncome() {
        assertEquals("expense", SmsParser.parse("Rs 100 debited from your a/c")?.type)
        assertEquals("income", SmsParser.parse("Rs 100 credited to your a/c")?.type)
    }
}
