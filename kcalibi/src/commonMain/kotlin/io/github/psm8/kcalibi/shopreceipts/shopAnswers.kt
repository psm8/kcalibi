package io.github.psm8.kcalibi.shopreceipts

import kotlin.math.roundToLong
import kotlin.time.Instant
import kotlinx.datetime.DateTimeArithmeticException
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// What the answers of all shops have in common.

// The shops send many more fields, among them the card and the cashier.
internal val shopJson = Json { ignoreUnknownKeys = true }

/** Null for an unknown form. Not logged, because the message quotes what was read. */
internal inline fun <T> readOrNull(read: () -> T): T? =
    try {
        read()
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: DateTimeArithmeticException) {
        // The date is too far away.
        null
    }

internal inline fun <reified T> Json.decodeOrNull(answer: String): T? = readOrNull {
    decodeFromString<T>(answer)
}

internal val SHOP_TIME_ZONE = TimeZone.of("Europe/Warsaw")

private val OFFSET_WITHOUT_COLON = Regex("""([+-]\d{2})(\d{2})$""")

internal fun String.toShopTime(): LocalDateTime =
    Instant.parseOrNull(replace(OFFSET_WITHOUT_COLON, "$1:$2"))?.toLocalDateTime(SHOP_TIME_ZONE)
        // Without an offset it is the time in the shop already. Read up to the seconds.
        ?: LocalDateTime.parse(take(19))

/** Zero when the shop left the field out. */
internal fun JsonPrimitive?.toGrosze(): Long =
    if (this?.contentOrNull == null) 0 else toNumber().toGrosze()

/** Numbers can be texts, with a comma. */
internal fun JsonPrimitive.toNumber(): Double = content.toNumber()

internal fun String.toNumber(): Double =
    requireNotNull(replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }) { "Not a number" }

internal fun Double.toGrosze(): Long = (this * 100).roundToLong()

/** Not a product that only mentions its deposit, such as "Coca-Cola z kaucją". */
internal fun isDepositName(name: String): Boolean =
    name.contains("kaucj", ignoreCase = true) &&
        listOf("kaucj", "zwrot").any { name.trim().startsWith(it, ignoreCase = true) }
