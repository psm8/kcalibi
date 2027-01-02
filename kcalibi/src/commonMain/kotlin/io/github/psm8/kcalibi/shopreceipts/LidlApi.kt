package io.github.psm8.kcalibi.shopreceipts

import io.ktor.client.HttpClient
import io.ktor.client.request.accept
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.userAgent
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private const val API_ADDRESS = "https://tickets.lidlplus.com/api"

/** Only Poland, like the texts on the receipts that the app understands. */
private const val TICKETS = "v3/PL/tickets"

internal val LIDL_LOGIN =
    LoginClient(
        address = "https://accounts.lidl.com",
        pagePath = "/connect/authorize",
        tokenPath = "/connect/token",
        clientId = "LidlPlusNativeClient",
        redirectAddress = "com.lidlplus.app://callback",
        // The same in every copy of the shop's own app.
        clientSecret = "secret",
        pageParameters = {
            mapOf(
                "scope" to "openid profile offline_access lpprofile lpapis",
                "Country" to "PL",
                "language" to "pl-PL",
                // Both ported clients send them. The verifier already ties the code to this login.
                "state" to randomText(),
                "nonce" to randomText(),
            )
        },
    )

/** Ported from home-assistant-lidlplus and paragony, see THIRD_PARTY_NOTICES.md. */
internal class LidlApi(
    client: HttpClient,
    loginAddress: String = LIDL_LOGIN.address,
    private val apiAddress: String = API_ADDRESS,
) : ShopApi(Shop.Lidl, client, loginAddress) {
    /** Receipts from before last year are not looked for. */
    override val lists: List<ReceiptList> = listOf(LidlYear(yearsAgo = 0), LidlYear(yearsAgo = 1))

    override suspend fun request(path: String, accessToken: String): HttpResponse =
        client.get("$apiAddress/$path") {
            bearerAuth(accessToken)
            userAgent(BROWSER_USER_AGENT)
            header("App", "com.lidl.eci.lidlplus")
            header("App-Version", "17.9.3")
            header("Operating-System", "Android")
            header("OS-Version", "14")
            header("Country", "PL")
            header(HttpHeaders.AcceptLanguage, "pl")
            accept(ContentType.Application.Json)
        }

    /** One of the forms has only the printed receipt. */
    override fun isReceipt(answer: JsonObject): Boolean =
        answer.unwrapped().let { super.isReceipt(it) || "htmlPrintedReceipt" in it }
}

/** The shop sends the receipts of a year at once. */
private class LidlYear(private val yearsAgo: Int) : ReceiptList {
    override fun page(number: Int) = "$TICKETS?yearOffset=$yearsAgo"

    override fun receipt(encodedId: String) = "$TICKETS/$encodedId"

    override fun readPage(answer: String): ReceiptPage? {
        val tickets = shopJson.decodeOrNull<JsonElement>(answer)?.tickets() ?: return null
        val ids = tickets.map { it.text("id") ?: return null }
        val dates = tickets.map {
            it.text("date")?.let { date -> readOrNull { date.toShopTime() } }
        }
        return ReceiptPage(ids.newestFirst(dates), pageCount = 1)
    }

    /** As the shop sent them when it is not known when each was. */
    private fun List<String>.newestFirst(dates: List<LocalDateTime?>): List<String> =
        if (null in dates) this
        else zip(dates.filterNotNull()).sortedByDescending { it.second }.map { it.first }
}

/** Those that home-assistant-lidlplus looks for. */
private val LIST_NAMES = listOf("tickets", "items", "data", "results")

/** In one list or in one for each month. Null for an unknown form, which is no empty account. */
private fun JsonElement.tickets(): List<JsonObject>? =
    when (this) {
        is JsonArray -> flatMap { it.tickets() ?: return null }
        is JsonObject ->
            if ("id" in this) listOf(this)
            else LIST_NAMES.firstNotNullOfOrNull { this[it] }?.tickets()
        is JsonPrimitive -> null
    }

private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
