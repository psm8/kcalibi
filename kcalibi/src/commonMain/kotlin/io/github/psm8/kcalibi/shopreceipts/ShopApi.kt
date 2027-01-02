package io.github.psm8.kcalibi.shopreceipts

import com.maksimowiczm.foodyou.common.Err
import com.maksimowiczm.foodyou.common.Ok
import com.maksimowiczm.foodyou.common.Result
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.basicAuth
import io.ktor.client.request.forms.submitForm
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import io.ktor.http.parameters
import io.ktor.http.userAgent
import kotlin.time.Duration.Companion.seconds
import kotlinx.io.IOException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * For the addresses where tokens are requested, whose bot protection rejects clients that do not
 * look like a browser. Lidl also gets it with requests for receipts, because
 * home-assistant-lidlplus sends it there.
 */
internal const val BROWSER_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

/** Enough for a slow connection. A refresh cannot be cancelled, so it also has to end soon. */
private val TIMEOUT = 30.seconds

sealed interface ShopError {
    data object NotConnected : ShopError

    /** The user has to log in again. */
    data object LoginRejected : ShopError

    /** The user has to log in again, because the shop no longer accepts the login saved before. */
    data object LoginNotSaved : ShopError

    data object BlockedByBotProtection : ShopError

    /** The shop was not asked. */
    data object NoConnection : ShopError

    /** The shop may have been asked, but no answer arrived. */
    data object ConnectionLost : ShopError

    data class HttpStatus(val code: Int) : ShopError

    data object UnknownAnswer : ShopError

    /** Something else came in place of one receipt, such as a page about maintenance. */
    data object NoReceipt : ShopError
}

internal fun shopHttpClient() = HttpClient {
    // On by default. A redirect would send the login to another address.
    followRedirects = false
    install(HttpTimeout) {
        connectTimeoutMillis = TIMEOUT.inWholeMilliseconds
        socketTimeoutMillis = TIMEOUT.inWholeMilliseconds
        requestTimeoutMillis = TIMEOUT.inWholeMilliseconds
    }
}

/**
 * The private interface of a shop's own app. What differs between the shops is here, in their
 * [LoginClient] and in how their receipts are read. Nothing here is logged: answers hold tokens and
 * personal data.
 */
internal abstract class ShopApi(
    val shop: Shop,
    protected val client: HttpClient,
    private val loginAddress: String,
) {
    private val loginClient = shop.loginClient

    /** All lists of receipts, the one with the newest first. */
    abstract val lists: List<ReceiptList>

    protected abstract suspend fun request(path: String, accessToken: String): HttpResponse

    /** Also in a form the app does not know. A receipt has a list of lines, unlike an error. */
    open fun isReceipt(answer: JsonObject): Boolean = answer.values.any { it is JsonArray }

    suspend fun exchange(
        code: String,
        login: ShopLogin,
    ): Result<ShopTokens, ShopError> =
        requestTokens(
            mapOf(
                "grant_type" to "authorization_code",
                "code" to code,
                "code_verifier" to login.verifier,
            ),
            oldRefreshToken = null,
        )

    /**
     * The shop no longer accepts [refreshToken] once it has sent a new one. OAuth lets it send
     * none, and then the old one stays valid (RFC 6749, section 6).
     */
    suspend fun refresh(refreshToken: String): Result<ShopTokens, ShopError> =
        requestTokens(
            mapOf("grant_type" to "refresh_token", "refresh_token" to refreshToken),
            oldRefreshToken = refreshToken,
        )

    suspend fun get(path: String, accessToken: String): Result<String, ShopError> = call {
        val response = request(path, accessToken)
        if (response.status.isSuccess()) Ok(response.bodyText()) else Err(response.toError())
    }

    private suspend fun requestTokens(
        fields: Map<String, String>,
        oldRefreshToken: String?,
    ): Result<ShopTokens, ShopError> = call {
        val response =
            client.submitForm(
                url = loginAddress + loginClient.tokenPath,
                formParameters =
                    parameters {
                        append("client_id", loginClient.clientId)
                        append("redirect_uri", loginClient.redirectAddress)
                        fields.forEach { (name, value) -> append(name, value) }
                    },
            ) {
                userAgent(BROWSER_USER_AGENT)
                loginClient.clientSecret?.let { basicAuth(loginClient.clientId, it) }
            }
        when {
            response.status.isSuccess() -> parseTokens(response.bodyText(), oldRefreshToken)
            // How OAuth says that a code or a refresh token is not valid.
            response.status == HttpStatusCode.BadRequest -> Err(ShopError.LoginRejected)
            else -> Err(response.toError())
        }
    }

    private fun parseTokens(
        answer: String,
        oldRefreshToken: String?,
    ): Result<ShopTokens, ShopError> {
        val tokens =
            shopJson.decodeOrNull<TokensNetwork>(answer) ?: return Err(ShopError.UnknownAnswer)
        val refresh =
            tokens.refresh.orEmpty().ifEmpty { oldRefreshToken }
                ?: return Err(ShopError.UnknownAnswer)
        if (tokens.access.isEmpty()) return Err(ShopError.UnknownAnswer)
        // No header can hold another character, and the error about it would show the token.
        if (!tokens.access.all { it in '!'..'~' }) return Err(ShopError.UnknownAnswer)
        return Ok(ShopTokens(tokens.access, refresh))
    }

    private suspend fun <T> call(block: suspend () -> Result<T, ShopError>): Result<T, ShopError> =
        try {
            block()
        } catch (e: IOException) {
            // By name, because common code does not know the class that a phone without a network
            // throws.
            Err(
                if (e::class.simpleName == "UnknownHostException") ShopError.NoConnection
                else ShopError.ConnectionLost
            )
        }

    private fun HttpResponse.toError(): ShopError =
        when (status) {
            HttpStatusCode.Unauthorized -> ShopError.LoginRejected
            HttpStatusCode.Forbidden -> ShopError.BlockedByBotProtection
            else -> ShopError.HttpStatus(status.value)
        }

    /** Ignores the content type: ktor throws at a malformed one, and new tokens would be lost. */
    protected suspend fun HttpResponse.bodyText(): String = bodyAsBytes().decodeToString()
}

@Serializable
private class TokensNetwork(
    @SerialName("access_token") val access: String,
    @SerialName("refresh_token") val refresh: String? = null,
)
