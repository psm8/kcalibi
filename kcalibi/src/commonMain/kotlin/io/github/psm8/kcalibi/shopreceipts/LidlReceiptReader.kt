package io.github.psm8.kcalibi.shopreceipts

import kotlin.math.absoluteValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive

/**
 * Null when the app does not know the form of the [answer]. Ported from home-assistant-lidlplus and
 * paragony, see THIRD_PARTY_NOTICES.md.
 */
internal fun readLidlReceipt(answer: String): Receipt? = readOrNull {
    shopJson.decodeFromString<TicketNetwork>(answer).toReceipt()
}

/** @property totalDiscount includes the discounts of the lines. */
@Serializable
private class TicketNetwork(
    val date: String,
    val totalAmount: JsonPrimitive,
    val totalDiscount: JsonPrimitive? = null,
    val itemsLine: List<ItemNetwork>? = null,
    val htmlPrintedReceipt: String? = null,
) {
    fun toReceipt(): Receipt {
        val printed =
            if (itemsLine.isNullOrEmpty())
                readPrintedLidlReceipt(requireNotNull(htmlPrintedReceipt) { "No lines" })
            else LidlLines(itemsLine.map { it.toLine() })
        val (deposits, products) =
            printed.lines.withIndex().partition { isDepositName(it.value.name) }
        val total = totalAmount.toNumber().toGrosze()

        // What the shop took off the whole receipt is known only from the sum of all discounts, and
        // only believed when the receipt adds up with it.
        val lineDiscounts = printed.lines.sumOf { it.discount }
        val unprinted =
            totalDiscount.toGrosze().absoluteValue - lineDiscounts - printed.receiptDiscount
        val unpaid =
            printed.lines.sumOf { it.price } - lineDiscounts - printed.receiptDiscount - total
        return Receipt(
            date = date.toShopTime(),
            lines = products.map { (number, line) -> line.toReceiptLine(number) },
            deposits = Money(deposits.sumOf { it.value.price - it.value.discount }),
            total = Money(total),
            discount =
                Money(
                    printed.receiptDiscount +
                        if (unprinted > 0 && unprinted == unpaid) unprinted else 0
                ),
        )
    }
}

/** @property receiptDiscount what was taken off the whole receipt instead of one line. */
internal class LidlLines(val lines: List<LidlLine>, val receiptDiscount: Long = 0)

/** @property price in grosze, of the whole amount before the [discount]. Negative for a return. */
internal class LidlLine(
    val name: String,
    val productNumber: String?,
    val amount: LidlAmount,
    val price: Long,
    val discount: Long,
) {
    fun toReceiptLine(number: Int) =
        ReceiptLine(
            number = number,
            name = name,
            barcode = null,
            // Some receipts fill them up with zeros, and others do not.
            productNumber = productNumber?.trim()?.trimStart('0')?.ifEmpty { null },
            // Returned food must not be added, whichever number has the minus.
            amount = if (price < 0) -amount.number.absoluteValue else amount.number,
            isWeighed = amount.isWeighed,
            price = Money(price),
            discount = Money(discount),
        )
}

/** In kilograms when [isWeighed], otherwise in pieces. */
internal class LidlAmount(val number: Double, val isWeighed: Boolean)

/** @param isWeighed null when the shop does not say it. */
internal fun lidlAmount(text: String, isWeighed: Boolean? = null): LidlAmount {
    val number = text.trim().toNumber()
    val isWhole = number % 1.0 == 0.0
    if (isWeighed == null) {
        // "1,000" can be one kilogram or one piece.
        require(!isWhole || text.none { it in ".," }) { "Weight or pieces" }
        return LidlAmount(number, isWeighed = !isWhole)
    }
    require(isWeighed || isWhole) { "Part of a piece" }
    return LidlAmount(number, isWeighed)
}

@Serializable
private class ItemNetwork(
    val name: String,
    val codeInput: JsonPrimitive? = null,
    val quantity: JsonPrimitive,
    val originalAmount: JsonPrimitive,
    val isWeight: Boolean? = null,
    val discounts: List<DiscountNetwork>? = null,
) {
    fun toLine() =
        LidlLine(
            name = name.trim(),
            productNumber = codeInput?.content,
            amount = lidlAmount(quantity.content, isWeight),
            price = originalAmount.toNumber().toGrosze(),
            discount = discounts.orEmpty().sumOf { it.amount.toNumber().toGrosze().absoluteValue },
        )
}

@Serializable private class DiscountNetwork(val amount: JsonPrimitive)
