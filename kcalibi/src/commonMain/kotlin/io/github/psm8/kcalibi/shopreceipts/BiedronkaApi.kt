package io.github.psm8.kcalibi.shopreceipts

import io.ktor.client.HttpClient
import io.ktor.client.request.accept
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.userAgent
import kotlin.concurrent.Volatile
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive

private const val API_ADDRESS = "https://api.prod.biedronka.cloud/api"

/** The shop names a newer one when it no longer accepts this one. */
private const val FIRST_APP_VERSION = "2.27.0"

internal val BIEDRONKA_LOGIN =
    LoginClient(
        address = "https://konto.biedronka.pl",
        pagePath = "/realms/loyalty/protocol/openid-connect/auth",
        tokenPath = "/realms/loyalty/protocol/openid-connect/token",
        clientId = "cma20",
        redirectAddress = "app://cma20.biedronka.pl",
    )

/**
 * Ported from home-assistant-mojabiedronka and ha-lidl-app, see THIRD_PARTY_NOTICES.md. Every path
 * starts with the version of the interface.
 */
internal class BiedronkaApi(
    client: HttpClient,
    loginAddress: String = BIEDRONKA_LOGIN.address,
    private val apiAddress: String = API_ADDRESS,
) : ShopApi(Shop.Biedronka, client, loginAddress) {
    @Volatile private var appVersion = FIRST_APP_VERSION

    override val lists: List<ReceiptList> = BiedronkaReceiptList.entries

    override suspend fun request(path: String, accessToken: String): HttpResponse {
        suspend fun request() =
            client.get("$apiAddress/$path") {
                bearerAuth(accessToken)
                userAgent("Android/$appVersion")
                header(HttpHeaders.AcceptLanguage, "pl-PL")
                accept(ContentType.Application.Json)
            }

        val response = request()
        if (response.status != HttpStatusCode.UpgradeRequired) return response
        appVersion = response.requiredVersion() ?: return response
        return request()
    }

    private suspend fun HttpResponse.requiredVersion(): String? =
        headers["min-supported-version-android"]?.trim()?.takeIf(VERSION::matches)
            ?: VERSION.find(bodyText())?.value

    private companion object {
        val VERSION = Regex("""\d+(\.\d+)+""")
    }
}

/** @property details where a receipt of this list is, before its id. */
private enum class BiedronkaReceiptList(val address: String, val details: String) : ReceiptList {
    Fresh("v8/transactions/", "v8/transactions/"),

    /** Only version 7 is known to have this list and its receipts. */
    Archived("v7/transactions/archived/", "v7/transactions/");

    override fun page(number: Int) = "$address?page=$number"

    override fun receipt(encodedId: String) = "$details$encodedId/"

    override fun readPage(answer: String): ReceiptPage? =
        shopJson.decodeOrNull<PageNetwork>(answer)?.let { page ->
            ReceiptPage(page.receipts.map { it.id.content }, page.pageCount)
        }
}

@Serializable
private class PageNetwork(
    @SerialName("transactions") val receipts: List<ReceiptIdNetwork>,
    @SerialName("page_count") val pageCount: Int,
)

@Serializable private class ReceiptIdNetwork(val id: JsonPrimitive)
