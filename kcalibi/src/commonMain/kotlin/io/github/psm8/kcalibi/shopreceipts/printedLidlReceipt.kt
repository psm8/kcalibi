package io.github.psm8.kcalibi.shopreceipts

// Possessive, because the other kind can run out of stack or time on a broken page.
private val SPAN = Regex("""<span\b((?:[^"'>]++|"[^"]*+"|'[^']*+')*+)>""", RegexOption.IGNORE_CASE)
private val SPAN_ENDS = listOf("</span", "<span")
private val ATTRIBUTE = Regex("""([\w-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
private val TAG = Regex("<[^>]*>")
private val ENTITY = Regex("&(#x?[0-9a-f]+|[a-z]+);", RegexOption.IGNORE_CASE)
private val PRINTED_PRICE = Regex("""-?\d+[.,]\d{2}(?!\d)""")
private val PRINTED_DISCOUNT = Regex("""-\s*(\d+[.,]\d{2})\s*$""")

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
            // Its name and its amount can be in spans of their own.
            val discount =
                PRINTED_DISCOUNT.find(span.text)?.groupValues?.get(1)?.toNumber()?.toGrosze() ?: 0
            val line = lines.lastOrNull()
            // One for the whole purchase is printed after the last line.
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
    val firstWord = text.takeWhile { !it.isWhitespace() }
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
    private val unitPrice = requireNotNull(attribute("data-unit-price")) { "No price" }.toNumber()

    private val amount: LidlAmount
        get() = attribute("data-art-quantity")?.let { lidlAmount(it) } ?: onePiece()

    val price: Long
        get() = (amount.number * unitPrice).toGrosze()

    /** Whether the [span] is more of this line, not the same product bought again. */
    fun isContinuedBy(span: Span): Boolean {
        val first = spans.first()
        if (span.productNumber != first.productNumber) return false
        val id = span.attributes["id"]
        if (id != null && id == first.attributes["id"]) return true
        // A row such as "2 x 2,99" has an id of its own, but only a new line starts like this one.
        return span.text.isEmpty() || span.firstWord != first.firstWord
    }

    fun add(span: Span) {
        spans += span
    }

    fun toLine() =
        LidlLine(name, spans.first().productNumber, amount, price = price, discount = discount)

    /** The shop can leave out the amount. It is not guessed, but told by what was paid. */
    private fun onePiece(): LidlAmount {
        val paid = spans.flatMap { PRINTED_PRICE.findAll(it.text) }.lastOrNull()?.value
        require(paid?.toNumber() == unitPrice) { "No amount" }
        return LidlAmount(1.0, isWeighed = false)
    }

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
            else -> ENTITIES[name] ?: entity.value
        }
    }

private val ENTITIES =
    mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ")
