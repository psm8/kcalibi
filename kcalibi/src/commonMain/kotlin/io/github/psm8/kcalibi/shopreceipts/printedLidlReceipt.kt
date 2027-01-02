package io.github.psm8.kcalibi.shopreceipts

import kotlin.math.absoluteValue

// Possessive, because the other kind can run out of stack or time on a broken page.
private val SPAN = Regex("""<span\b((?:[^"'>]++|"[^"]*+"|'[^']*+')*+)>""", RegexOption.IGNORE_CASE)
private val SPAN_ENDS = listOf("</span", "<span")
private val ATTRIBUTE = Regex("""([\w-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
private val TAG = Regex("<[^>]*>")
private val ENTITY = Regex("&(#x?[0-9a-f]+|[a-z]+);", RegexOption.IGNORE_CASE)

/** "4.5" is 4.50. */
private val PRINTED_PRICE = Regex("""(?<![\d.,])-?\d+[.,]\d{1,2}(?![\d.,])""")

/** Such as "3 * 1.50" or "1,486kg x 12.99". */
private val PRINTED_AMOUNT =
    Regex(
        """(?<![\d.,])(\d+(?:[.,]\d+)?\s*(?:kg|szt\.?)?)\s*[x*×]\s*(\d+[.,]\d{1,2})(?![\d.,])""",
        RegexOption.IGNORE_CASE,
    )

/** The letter of a tax can follow. */
private val PRINTED_DISCOUNT = Regex("""-\s*(\d+[.,]\d{1,2})(?:\s+[A-Z])?\s*$""")

/** Anything else that can be money. The name of a discount can hold a percentage. */
private val MAYBE_PRICE = Regex("""\d[.,]\d++(?!\s*%)|-\s*\d++(?!\s*[%.,])""")

/**
 * The lines of a receipt that the shop sends only as it was printed. Each has one or more spans,
 * which say in attributes what the product is.
 *
 * @throws IllegalArgumentException when something on it is not understood.
 */
internal fun readPrintedLidlReceipt(html: String): LidlLines {
    val lines = mutableListOf<PrintedLine>()
    var receiptDiscount = 0L
    for (span in spansOf(html)) {
        if ("discount" in span.classes) {
            val discount = span.discount()
            val line = lines.lastOrNull()
            // The receipt does not say what a discount is for. One that is not larger than the
            // price of the line before counts as its own, even if it was for the whole purchase.
            if (line != null && line.discount + discount <= line.price) line.discount += discount
            else receiptDiscount += discount
        }
        if ("article" in span.classes) {
            val line = lines.lastOrNull()
            if (line?.isContinuedBy(span) == true) line.add(span) else lines += PrintedLine(span)
        }
    }
    require(lines.isNotEmpty()) { "No lines" }
    return LidlLines(lines.map { it.toLine() }, receiptDiscount)
}

private class Span(val attributes: Map<String, String>, val text: String) {
    val classes = attributes["class"].orEmpty().lowercase().split(' ')
    val productNumber = attributes["data-art-id"]
    val id = attributes["id"]
    val firstWord = text.takeWhile { !it.isWhitespace() }

    /** In grosze. Zero for a name without a price, because each can be in a span of its own. */
    fun discount(): Long {
        val price = PRINTED_DISCOUNT.find(text)?.groupValues?.get(1)
        require(price != null || !MAYBE_PRICE.containsMatchIn(text)) { "Unknown discount" }
        return price?.toNumber()?.toGrosze() ?: 0
    }
}

private fun spansOf(html: String): Sequence<Span> =
    SPAN.findAll(html).map { tag ->
        val start = tag.range.last + 1
        val end = html.indexOfAny(SPAN_ENDS, start, ignoreCase = true)
        val text = html.substring(start, if (end < 0) html.length else end)
        Span(
            attributes =
                ATTRIBUTE.findAll(tag.groupValues[1]).associate {
                    val (name, quoted, singleQuoted) = it.destructured
                    name.lowercase() to (quoted + singleQuoted).withoutEntities().trim()
                },
            text = text.replace(TAG, " ").withoutEntities().trim(),
        )
    }

private class PrintedLine(first: Span) {
    private val spans = mutableListOf(first)
    var discount = 0L

    private val name = requireNotNull(attribute("data-art-description")) { "No name" }
    private val unitPrice =
        requireNotNull(attribute("data-unit-price")) { "No price" }.toLidlNumber()

    private val text
        get() = spans.joinToString(" ") { it.text }

    /** What is printed comes first, because only it says "kg". */
    private val amount: LidlAmount
        get() =
            (printedAmountIn(text)?.groupValues?.get(1) ?: attribute("data-art-quantity"))?.let {
                lidlAmount(it)
            } ?: onePiece()

    /** As printed when that is found, because the shop can round another way and prints returns. */
    val price: Long
        get() {
            val calculated = (amount.number * unitPrice).toGrosze()
            fun distance(printed: Long) =
                (printed.absoluteValue - calculated.absoluteValue).absoluteValue
            return pricesIn(text).filter { distance(it) <= 1 }.minByOrNull(::distance) ?: calculated
        }

    /** Whether the [span] is more of this line, not the same product bought again. */
    fun isContinuedBy(span: Span): Boolean {
        if (span.productNumber != spans.first().productNumber) return false
        if (span.id != null && spans.any { it.id == span.id }) return true
        // The row of an amount has an id of its own. It can start like a name such as "3 Bit".
        val isAmount = printedAmountIn(span.text)?.range?.first == 0
        val isName = span.text.any { it.isLetter() } && span.firstWord == spans.first().firstWord
        return isAmount || !isName
    }

    fun add(span: Span) {
        spans += span
    }

    fun toLine() =
        LidlLine(name, spans.first().productNumber, amount, price = price, discount = discount)

    /** The shop can leave out the amount. It is not guessed, but told by what was paid. */
    private fun onePiece(): LidlAmount {
        require(pricesIn(text).lastOrNull()?.absoluteValue == unitPrice.toGrosze()) { "No amount" }
        return LidlAmount(1.0, isWeighed = false)
    }

    /** Only with the price of this product, because a name can hold "6 x 1,5 l". */
    private fun printedAmountIn(text: String): MatchResult? =
        PRINTED_AMOUNT.findAll(text).lastOrNull { it.groupValues[2].toNumber() == unitPrice }

    private fun pricesIn(text: String): List<Long> =
        PRINTED_PRICE.findAll(text).map { it.value.toNumber().toGrosze() }.toList()

    private fun attribute(name: String): String? = spans.firstNotNullOfOrNull { span ->
        span.attributes[name]?.ifEmpty { null }
    }
}

private fun String.withoutEntities(): String =
    replace(ENTITY) { entity ->
        val name = entity.groupValues[1].lowercase()
        when {
            name.startsWith("#x") -> name.drop(2).toInt(radix = 16).toChar().toString()
            name.startsWith("#") -> name.drop(1).toInt().toChar().toString()
            else -> {
                val character = ENTITIES[name] ?: return@replace entity.value
                if (entity.groupValues[1].first().isUpperCase()) character.uppercase()
                else character
            }
        }
    }

/** By their names in lower case, with the Polish letters. */
private val ENTITIES =
    mapOf(
        "amp" to "&",
        "lt" to "<",
        "gt" to ">",
        "quot" to "\"",
        "apos" to "'",
        "nbsp" to " ",
        "aogon" to "ą",
        "cacute" to "ć",
        "eogon" to "ę",
        "lstrok" to "ł",
        "nacute" to "ń",
        "oacute" to "ó",
        "sacute" to "ś",
        "zacute" to "ź",
        "zdot" to "ż",
    )
