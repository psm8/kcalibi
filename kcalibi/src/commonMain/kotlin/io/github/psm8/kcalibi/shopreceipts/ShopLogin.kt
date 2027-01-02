package io.github.psm8.kcalibi.shopreceipts

import io.ktor.http.URLBuilder
import io.ktor.http.parseQueryString
import io.ktor.http.parseUrl
import kotlin.uuid.Uuid
import okio.ByteString.Companion.encodeUtf8

/**
 * How a shop's own app logs in with OAuth.
 *
 * @property clientSecret null when the shop wants none.
 * @property pageParameters what the login page gets besides the usual, made for each login.
 */
internal class LoginClient(
    val address: String,
    val pagePath: String,
    val tokenPath: String,
    val clientId: String,
    val redirectAddress: String,
    val clientSecret: String? = null,
    val pageParameters: () -> Map<String, String> = { emptyMap() },
)

internal val Shop.loginClient: LoginClient
    get() =
        when (this) {
            Shop.Biedronka -> BIEDRONKA_LOGIN
            Shop.Lidl -> LIDL_LOGIN
        }

/**
 * One login on the page of the [shop]. Not a data class, because its text would show the
 * [verifier].
 *
 * @property verifier proves to the shop that the app that exchanges the code asked for it.
 */
class ShopLogin internal constructor(val shop: Shop, internal val verifier: String) {
    constructor(shop: Shop) : this(shop, randomText())

    val pageAddress: String =
        URLBuilder(shop.loginClient.address + shop.loginClient.pagePath)
            .apply {
                parameters.append("response_type", "code")
                parameters.append("client_id", shop.loginClient.clientId)
                parameters.append("redirect_uri", shop.loginClient.redirectAddress)
                parameters.append("code_challenge", pkceChallenge(verifier))
                parameters.append("code_challenge_method", "S256")
                shop.loginClient.pageParameters().forEach(parameters::append)
            }
            .buildString()

    /** Whether the page has finished and sends the user back to the shop's own app. */
    fun isRedirect(address: String): Boolean =
        address.startsWith(shop.loginClient.redirectAddress, ignoreCase = true)
}

/** Two of them, because a shop expects at least 43 characters in a verifier. */
internal fun randomText(): String = Uuid.random().toHexString() + Uuid.random().toHexString()

internal fun pkceChallenge(verifier: String): String =
    verifier.encodeUtf8().sha256().base64Url().trimEnd('=')

/** Null when the shop did not let the user in. */
internal fun loginCodeOrNull(redirect: String): String? {
    val url = parseUrl(redirect) ?: return null
    // Both ported clients look in the fragment too.
    return url.parameters["code"] ?: parseQueryString(url.encodedFragment)["code"]
}
