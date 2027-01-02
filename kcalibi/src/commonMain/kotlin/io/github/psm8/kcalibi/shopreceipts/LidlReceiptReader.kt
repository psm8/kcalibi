package io.github.psm8.kcalibi.shopreceipts

import kotlin.math.absoluteValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * Null when the app does not know the form of the [answer]. Ported from home-assistant-lidlplus and
 * paragony, see THIRD_PARTY_NOTICES.md.
 */
internal fun readLidlReceipt(answer: String): Receipt? = readOrNull {
    val ticket = shopJson.decodeFromString<JsonObject>(answer).unwrapped()
    shopJson.decodeFromJsonElement<TicketNetwork>(ticket).toReceipt()
}

/** The names under which home-assistant-lidlplus also looks for a receipt. */
private val WRAPPERS = listOf("data", "ticket", "result", "payload")

internal fun JsonObject.unwrapped(): JsonObject {
    val wrapped = WRAPPERS.firstNotNullOfOrNull { this[it] as? JsonObject } ?: return this
    return JsonObject(wrapped + this)
}

/** @property totalDiscount includes the discounts of the lines. */
@Serializable
private class TicketNetwork(
    val date: String? = null,
    val dateTime: String? = null,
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
        val total = totalAmount.toLidlGrosze()

        // What the shop took off the whole receipt is known only from the sum of all discounts, and
        // only believed when the receipt adds up with it.
        val lineDiscounts = printed.lines.sumOf { it.discount }
        val allDiscounts = (totalDiscount?.toLidlGrosze() ?: 0L).absoluteValue
        val unprinted = allDiscounts - lineDiscounts - printed.receiptDiscount
        val unpaid =
            printed.lines.sumOf { it.price } - lineDiscounts - printed.receiptDiscount - total
        val believed = if (unprinted > 0 && unprinted == unpaid) unprinted else 0L
        // How the shop prints receipts is partly guessed, and a wrong guess would add wrong food.
        // The sum tells. The other form names each amount, so it is read like one of Biedronka.
        require(!itemsLine.isNullOrEmpty() || believed == unpaid) { "Does not add up" }
        return Receipt(
            date = requireNotNull(date ?: dateTime) { "No date" }.toShopTime(),
            lines = products.map { (number, line) -> line.toReceiptLine(number) },
            deposits = Money(deposits.sumOf { it.value.price - it.value.discount }),
            total = Money(total),
            discount = Money(printed.receiptDiscount + believed),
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
    val unit = UNIT.find(text)?.value.orEmpty()
    val number = text.removeSuffix(unit).toLidlNumber()
    val isWhole = number % 1.0 == 0.0
    val isInKilograms = if (unit.isEmpty()) isWeighed else unit.contains("kg", ignoreCase = true)
    if (isInKilograms == null) {
        // "1,000" can be one kilogram or one piece.
        require(!isWhole || text.none { it in ".," }) { "Weight or pieces" }
        return LidlAmount(number, isWeighed = !isWhole)
    }
    require(isWeighed == null || isWeighed == isInKilograms) { "Weight or pieces" }
    require(isInKilograms || isWhole) { "Part of a piece" }
    return LidlAmount(number, isInKilograms)
}

private val UNIT = Regex("""\s*(kg|szt\.?)\s*$""", RegexOption.IGNORE_CASE)

/** With spaces between thousands, also those that do not break a line. */
private val WITH_THOUSANDS = Regex("""-?\d{1,3}([ \u00A0\u202F]\d{3})+([.,]\d+)?""")

internal fun String.toLidlNumber(): Double {
    val number = trim()
    if (!WITH_THOUSANDS.matches(number)) return number.toNumber()
    return number.filterNot { it.isWhitespace() }.toNumber()
}

private fun JsonPrimitive.toLidlGrosze(): Long = content.toLidlNumber().toGrosze()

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
            price = originalAmount.toLidlGrosze(),
            discount = discounts.orEmpty().sumOf { it.amount.toLidlGrosze().absoluteValue },
        )
}

@Serializable private class DiscountNetwork(val amount: JsonPrimitive)
