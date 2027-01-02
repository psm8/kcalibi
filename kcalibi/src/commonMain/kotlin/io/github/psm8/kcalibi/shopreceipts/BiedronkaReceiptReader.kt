package io.github.psm8.kcalibi.shopreceipts

import kotlin.math.absoluteValue
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Null when the app does not know the form of the [answer]. Ported from ha-lidl-app, see
 * THIRD_PARTY_NOTICES.md.
 */
internal fun readBiedronkaReceipt(answer: String): Receipt? = readOrNull {
    shopJson.decodeFromString<ReceiptNetwork>(answer).toReceipt()
}

@Serializable
private class ReceiptNetwork(
    val date: String,
    @SerialName("total_price") val total: JsonPrimitive,
    val items: List<LineNetwork>,
    @SerialName("sold_returnable_packagings_value") val depositsPaid: JsonPrimitive? = null,
    @SerialName("collected_returnable_packagings_value")
    val depositsReturned: JsonPrimitive? = null,
) {
    fun toReceipt(): Receipt {
        val (depositLines, lines) = items.withIndex().partition { it.value.isDeposit }
        val deposits =
            if (depositLines.isEmpty())
                depositsPaid.toGrosze() - depositsReturned.toGrosze().absoluteValue
            else depositLines.sumOf { it.value.total.toGrosze() }
        return Receipt(
            date = date.toShopTime(),
            lines = lines.map { (number, line) -> line.toLine(number) },
            deposits = Money(deposits),
            total = Money(total.toNumber().toGrosze()),
        )
    }
}

@Serializable
private class LineNetwork(
    val name: String,
    val ean: JsonPrimitive? = null,
    val quantity: JsonPrimitive? = null,
    @SerialName("measure_unit") val unit: String? = null,
    @SerialName("total_price_without_discount") val price: JsonPrimitive? = null,
    @SerialName("total_discount") val discount: JsonPrimitive? = null,
    @SerialName("total_price") val total: JsonPrimitive? = null,
) {
    /**
     * Also one with another name first, when the shop left out its quantity or price. A product
     * that only mentions its deposit, such as "Coca-Cola z kaucją", has both.
     */
    val isDeposit: Boolean
        get() =
            isDepositName(name) ||
                (name.contains("kaucj", ignoreCase = true) && (quantity == null || price == null))

    fun toLine(number: Int) =
        ReceiptLine(
            number = number,
            name = name.trim(),
            barcode = ean?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let(::Barcode),
            amount = requireNotNull(quantity) { "No quantity" }.toNumber(),
            isWeighed = unit.equals("KG", ignoreCase = true),
            price = Money(requireNotNull(price) { "No price" }.toNumber().toGrosze()),
            discount = Money(discount.toGrosze().absoluteValue),
        )
}
