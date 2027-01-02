package io.github.psm8.kcalibi.shopreceipts

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.datetime.LocalDateTime

/** All receipts here are made up. */
class LidlReceiptReaderTest {
    @Test
    fun read_piecesWithDiscountsAndWeighedGoods_haveTheirAmountsAndAddUp() {
        val receipt =
            read(
                total = "9.55",
                """{"name": " Rolls ", "codeInput": "0082388", "quantity": "4",
                    "currentUnitPrice": "1,50", "originalAmount": "6,00", "isWeight": false,
                    "discounts": [{"description": "Lidl Plus", "amount": "0,44"},
                        {"description": "Coupon", "amount": "-1.01"}]}""",
                """{"name": "Bananas", "codeInput": "67890", "quantity": "0,625",
                    "currentUnitPrice": "8.00", "originalAmount": 5.00, "isWeight": true}""",
            )

        assertEquals(LocalDateTime(2026, 1, 10, 17, 0), receipt?.date)
        assertEquals(
            listOf(
                line(0, "Rolls", "82388", 4.0, isWeighed = false, price = 600, discount = 145),
                line(1, "Bananas", "67890", 0.625, isWeighed = true, price = 500),
            ),
            receipt?.lines,
        )
        assertEquals(true, receipt.addsUp)
    }

    @Test
    fun read_discountOnTheWholeReceipt_countsOnceAndOnlyWhenItAddsUp() {
        fun discountOf(total: String, totalDiscount: String): Long? {
            val rolls = item("Rolls", amount = "20,00", discounts = """[{"amount": "1,00"}]""")
            return ticket(total, """"totalDiscount": $totalDiscount, "itemsLine": [$rolls]""")
                ?.discount
                ?.grosze
        }

        assertEquals(1000, discountOf(total = "9.00", totalDiscount = "\"11,00\""))
        assertEquals(1000, discountOf(total = "9.00", totalDiscount = "-11.0"))
        // The one of the line.
        assertEquals(0, discountOf(total = "19.00", totalDiscount = "1.0"))
        assertEquals(0, discountOf(total = "19.00", totalDiscount = "11.0"))
        assertEquals(0, discountOf(total = "20.00", totalDiscount = "0"))
    }

    @Test
    fun read_depositsAndReturns_areNotBoughtFood() {
        val receipt =
            read(
                total = "-1.00",
                item("KAUCJA butelka", amount = "0,50", quantity = "1"),
                item("Cola z kaucją", amount = "4,00"),
                item("Zwrot kaucji", amount = "-1,50", quantity = "3"),
                item("Yoghurt", amount = "-4,00", quantity = "2"),
            )

        assertEquals(
            listOf(Triple(1, "Cola z kaucją", 1.0), Triple(3, "Yoghurt", -2.0)),
            receipt?.lines?.map { Triple(it.number, it.name, it.amount) },
        )
        assertEquals(Money(-100), receipt?.deposits)
        assertEquals(true, receipt.addsUp)
    }

    @Test
    fun read_onlyPrinted_joinsTheSpansOfALine() {
        val receipt =
            readPrinted(
                total = "17.95",
                // One span for each printed part.
                article("Tomatoes", "0082388", "2,99", id = "line_2", text = "Tomatoes"),
                article("Tomatoes", "0082388", "2,99", id = "line_2", text = "      "),
                article("Tomatoes", "0082388", "2,99", id = "line_2", text = "Tomatoes 1 x"),
                article("Tomatoes", "0082388", "2,99", id = "line_2", text = "<b>2,99</b>"),
                article("Tomatoes", "0082388", "2,99", id = "line_2", text = "A"),
                // The same product again.
                article("Tomatoes", "0082388", "2,99", id = "line_3", text = "Tomatoes"),
                article("Tomatoes", "0082388", "2,99", id = "line_3", text = "2,99"),
                // The amount in a row of its own.
                article(
                    "Milk &amp; d&#380;em",
                    "55",
                    "3.50",
                    "3",
                    "line_4",
                    "Milk &amp; d&#380;em",
                ),
                article("Milk &amp; d&#380;em", "55", "3.50", "3", "line_5", "3 x 3,50   10,50"),
                article("Bananas", "67890", "1.99", "0.74", text = "Bananas 1,47"),
            )

        assertEquals(
            listOf(
                line(0, "Tomatoes", "82388", 1.0, isWeighed = false, price = 299),
                line(1, "Tomatoes", "82388", 1.0, isWeighed = false, price = 299),
                line(2, "Milk & dżem", "55", 3.0, isWeighed = false, price = 1050),
                line(3, "Bananas", "67890", 0.74, isWeighed = true, price = 147),
            ),
            receipt?.lines,
        )
        assertEquals(true, receipt.addsUp)
    }

    @Test
    fun read_onlyPrinted_sameProductTwiceUnderAShortenedName_isTwoLines() {
        fun cherry(id: String, text: String) =
            article("Cherry tomatoes 500 g", "1", "2,00", quantity = "2", id = id, text = text)

        val receipt =
            readPrinted(
                total = "8.00",
                cherry("line_1", "CHERRY TOM   4,00 A"),
                cherry("line_2", "2 x 2,00 PLN"),
                cherry("line_3", "CHERRY TOM   4,00 C"),
                cherry("line_4", "2 x 2,00 PLN"),
            )

        assertEquals(listOf(2.0, 2.0), receipt?.lines?.map { it.amount })
        assertEquals(true, receipt.addsUp)
    }

    @Test
    fun read_onlyPrinted_onlyADiscountLargerThanTheLineBeforeIsOfTheWholeReceipt() {
        val receipt =
            readPrinted(
                total = "3.00",
                article("Cheese", "1", "9,00", "1", text = "Cheese 9,00"),
                """<span class="discount">Lidl Plus</span><span class="discount">-2,00</span>""",
                article("Milk", "2", "3,50", "2", text = "Milk 2 x 3,50 7,00"),
                """<span class="css_bold discount">Coupon  -11.0 A</span>""",
            )

        assertEquals(listOf(200L, 0L), receipt?.lines?.map { it.discount.grosze })
        assertEquals(Money(1100), receipt?.discount)
        assertEquals(true, receipt.addsUp)
    }

    @Test
    fun read_onlyPrintedWithoutAnAmount_isOnePieceOnlyWhenThatWasPaid() {
        fun amountOf(text: String) =
            readPrinted(total = "2.99", article("Ham", "1", "2,99", text = text))
                ?.lines
                ?.single()
                ?.amount

        assertEquals(1.0, amountOf("Ham 2,99 A"))
        assertEquals(null, amountOf("Ham 1,50"))
        assertEquals(null, amountOf("Ham"))
    }

    @Test
    fun read_onlyPrinted_nameThatStartsWithANumber_isNotCountedAgainWithItsAmount() {
        fun amountsOf(name: String, unitPrice: String, total: String, vararg rows: String) =
            readPrinted(
                    total,
                    *(listOf(name) + rows)
                        .mapIndexed { row, text ->
                            article(name, "1", unitPrice, name.take(1), "line_$row", text)
                        }
                        .toTypedArray(),
                )
                ?.lines
                ?.map { it.amount }

        assertEquals(listOf(3.0), amountsOf("3 Bit", "2.99", "8.97", "3 * 2.99 8.97 A"))
        assertEquals(listOf(7.0), amountsOf("7 Days", "3.49", "24.43", "7 * 3.49", "24.43 A"))
    }

    @Test
    fun read_onlyPrinted_takesThePrintedAmountAndItsUnit() {
        fun amountOf(text: String, unitPrice: String, total: String, quantity: String? = null) =
            readPrinted(total, article("Ham", "1", unitPrice, quantity, text = "Ham $text"))
                ?.lines
                ?.single()
                ?.let { Triple(it.amount, it.isWeighed, it.price.grosze) }

        assertEquals(Triple(3.0, false, 450L), amountOf("3 * 1.50 4.5 A", "1.50", "4.5"))
        assertEquals(
            Triple(1.486, true, 1930L),
            amountOf("1,486kg x 12.99 19.3 C", "12.99", "19.3"),
        )
        assertEquals(
            Triple(1.0, true, 1299L),
            amountOf("1kg x 12.99 12.99 C", "12.99", "12.99", quantity = "1"),
        )
        assertEquals(Triple(1.0, false, 450L), amountOf("4.5 A", "4.50", "4.5"))
        // The shop rounded it down.
        assertEquals(Triple(0.5, true, 149L), amountOf("0,5kg x 2,99 1,49", "2,99", "1.49"))
        // A part of the name.
        assertEquals(Triple(1.0, false, 899L), amountOf("6 x 1,5 l 8,99", "8,99", "8.99"))
    }

    @Test
    fun read_onlyPrinted_return_isNotBoughtFood() {
        val receipt =
            readPrinted(total = "-2.99", article("Ham", "1", "2,99", "1", text = "Ham -2,99"))

        assertEquals(listOf(-1.0), receipt?.lines?.map { it.amount })
        assertEquals(listOf(-299L), receipt?.lines?.map { it.price.grosze })
    }

    @Test
    fun read_sumThatDoesNotMatch_isUnreadableOnlyWhenPrinted() {
        assertEquals(
            null,
            readPrinted(total = "5.00", article("Ham", "1", "4,00", "1", text = "Ham 4,00")),
        )
        assertNotNull(read(total = "5.00", item("Ham", amount = "4,00")))
    }

    @Test
    fun read_onlyPrinted_discountWithAPriceNotUnderstood_isUnreadable() {
        // Adds up without the discount, so only the discount can make it unreadable.
        fun withDiscount(text: String) =
            readPrinted(
                total = "4.00",
                article("Ham", "1", "4,00", "1", text = "Ham 4,00"),
                """<span class="discount">$text</span>""",
            )

        assertNotNull(withDiscount("Lidl Plus -20%"))
        assertEquals(null, withDiscount("Lidl Plus 1,50"))
        assertEquals(null, withDiscount("Lidl Plus -1"))
    }

    @Test
    fun read_onlyPrinted_namesKeepPolishLettersAndAreDecodedOnce() {
        fun nameOf(name: String) =
            readPrinted(total = "4.00", article(name, "1", "4,00", "1", text = "4,00"))
                ?.lines
                ?.single()
                ?.name

        assertEquals("Żółty ser", nameOf("&Zdot;&oacute;&lstrok;ty ser"))
        assertEquals("A &oacute; B", nameOf("A &amp;oacute; B"))
    }

    @Test
    fun read_dateOnlyAsDateTime_isTheDate() {
        val receipt =
            readLidlReceipt(
                """{"dateTime": "2026-01-10T17:00:00", "totalAmount": 4.0,
                    "itemsLine": [${item("Ham", amount = "4,00")}]}"""
            )

        assertEquals(LocalDateTime(2026, 1, 10, 17, 0), receipt?.date)
    }

    @Test
    fun read_receiptInsideAnotherObject_isRead() {
        val inside =
            """{"date": "2026-01-10T17:00:00", "totalAmount": 4.0,
                "itemsLine": [${item("Ham", amount = "4,00")}]}"""

        assertEquals(
            listOf("Ham"),
            readLidlReceipt("""{"data": $inside}""")?.lines?.map { it.name },
        )
    }

    @Test
    fun read_spacesBetweenThousands_arePartOfTheNumber() {
        fun priceOf(amount: String) =
            read(total = "1.0", item("Ham", amount = amount))?.lines?.single()?.price?.grosze

        assertEquals(123450, priceOf("1 234,50"))
        assertEquals(123450, priceOf("1\u00A0234,50"))
        assertEquals(null, priceOf("1 23,50"))
        assertEquals(null, priceOf("1.234,50"))
    }

    @Test
    fun read_piecesOrWeightNotCertain_isNoReceiptInsteadOfAWrongOne() {
        fun amountOf(quantity: String, more: String) =
            read(total = "4.0", item("Ham", amount = "4,00", quantity = quantity, more = more))
                ?.lines
                ?.single()
                ?.let { it.amount to it.isWeighed }

        assertEquals(1.0 to true, amountOf("1,000", more = """, "isWeight": true"""))
        assertEquals(1.0 to false, amountOf("1,000", more = """, "isWeight": false"""))
        assertEquals(null, amountOf("0,5", more = """, "isWeight": false"""))
        assertEquals(0.5 to true, amountOf("0,5", more = ""))
        assertEquals(2.0 to false, amountOf("2", more = ""))
        assertEquals(null, amountOf("1,000", more = ""))
        assertEquals(0.625 to true, amountOf("0,625 kg", more = ""))
        assertEquals(1.0 to true, amountOf("1,000 kg", more = ""))
        assertEquals(2.0 to false, amountOf("2 szt.", more = ""))
        assertEquals(null, amountOf("1 kg", more = """, "isWeight": false"""))
        assertEquals(null, amountOf("625 g", more = ""))
    }

    @Test
    fun read_unknownForm_isNoReceiptInsteadOfAWrongOne() {
        assertNotNull(read(total = "4.0", item("Ham", amount = "4,00")))
        assertEquals(null, read(total = "4.0"))
        assertEquals(null, read(total = "4.0", item("Ham", amount = "free")))
        assertEquals(null, read(total = "4.0", """{"name": "Ham", "originalAmount": "4,00"}"""))
        assertEquals(null, readPrinted(total = "0.0", "<pre>HAM    0,00 A</pre>"))
        assertEquals(
            null,
            readPrinted(total = "4.0", """<span class="article" data-art-id="1">4,00</span>"""),
        )
        assertEquals(null, readLidlReceipt("<html>Welcome</html>"))
    }

    @Test
    fun productNumber_isNeverABarcodeNorANumberOfAnotherShop() {
        for (number in listOf("59000001", "5900000000001", "1234567")) {
            val line =
                read(total = "4.0", item("Ham", amount = "4,00", code = number))!!.lines.single()

            assertEquals(ShopProduct.Numbered(Shop.Lidl, number), line.productIn(Shop.Lidl))
            assertEquals(null, line.publicBarcode)
        }
    }

    @Test
    fun productNumber_isTheSameInBothForms_andZerosAreNone() {
        fun productOf(receipt: Receipt?) = receipt?.lines?.single()?.productIn(Shop.Lidl)
        fun inBothForms(short: String, long: String) =
            listOf(
                productOf(read(total = "4.0", item("Ham", amount = "4,00", code = short))),
                productOf(
                    readPrinted(total = "4.0", article("Ham", long, "4,00", "1", text = "Ham"))
                ),
            )

        assertEquals(
            List(2) { ShopProduct.Numbered(Shop.Lidl, "12345") },
            inBothForms("0012345", "0000000012345"),
        )
        assertEquals(List(2) { ShopProduct.Named(Shop.Lidl, "Ham") }, inBothForms("", "0000000"))
    }

    /** How to tell that no line, discount or deposit was missed or misread. */
    private val Receipt?.addsUp: Boolean?
        get() =
            this?.let {
                lines.sumOf { it.paid.grosze } + deposits.grosze - discount.grosze == total.grosze
            }

    private fun line(
        number: Int,
        name: String,
        productNumber: String,
        amount: Double,
        isWeighed: Boolean,
        price: Long,
        discount: Long = 0,
    ) =
        ReceiptLine(
            number,
            name,
            barcode = null,
            amount,
            isWeighed,
            Money(price),
            Money(discount),
            productNumber,
        )

    private fun item(
        name: String,
        amount: String,
        quantity: String = "1",
        code: String = "1",
        discounts: String = "null",
        more: String = "",
    ) =
        """{"name": "$name", "codeInput": "$code", "quantity": "$quantity",
            "originalAmount": "$amount", "discounts": $discounts$more}"""

    private fun article(
        name: String,
        number: String,
        unitPrice: String,
        quantity: String? = null,
        id: String? = null,
        text: String,
    ): String {
        val more =
            listOfNotNull(
                    id?.let { "id='$it'" },
                    quantity?.let { """data-art-quantity="$it"""" },
                )
                .joinToString(" ")
        return """<span class="css_bold article" data-art-id="$number" data-unit-price="$unitPrice"
            data-art-description="$name" $more>$text</span>"""
    }

    private fun read(total: String, vararg items: String) =
        ticket(total, """"itemsLine": [${items.joinToString()}]""")

    private fun readPrinted(total: String, vararg html: String): Receipt? {
        val page = "<html><body><span>${html.joinToString("\n")}</span></body></html>"
        val text = page.replace("\"", "\\\"").replace("\n", "\\n")
        return ticket(total, """"itemsLine": [], "htmlPrintedReceipt": "$text"""")
    }

    private fun ticket(total: String, fields: String) =
        readLidlReceipt("""{"date": "2026-01-10T17:00:00", "totalAmount": $total, $fields}""")
}
