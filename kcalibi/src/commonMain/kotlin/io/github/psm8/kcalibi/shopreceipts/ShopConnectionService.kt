package io.github.psm8.kcalibi.shopreceipts

import co.touchlab.kermit.Logger
import com.maksimowiczm.foodyou.common.Err
import com.maksimowiczm.foodyou.common.Ok
import com.maksimowiczm.foodyou.common.Result
import com.maksimowiczm.foodyou.common.domain.crypto.SoftwareCrypto
import com.maksimowiczm.foodyou.common.map
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Keeps the login to one shop valid. Only one instance may exist for it, because it holds the lock.
 */
internal class ShopConnectionService(
    private val api: ShopApi,
    private val repository: ShopConnectionRepository,
    private val crypto: SoftwareCrypto,
    private val logger: Logger,
) {
    /** Held while tokens change: a second refresh would send a token that is no longer valid. */
    private val changingTokens = Mutex()

    /** @param redirect where the shop's page sent the user after [login]. */
    suspend fun connect(login: ShopLogin, redirect: String): Result<Unit, ShopError> {
        val code = loginCodeOrNull(redirect) ?: return Err(ShopError.LoginRejected)
        return changeTokens {
            val old = repository.observe(api.shop).first()
            when (val answer = api.exchange(code, login)) {
                is Result.Error -> answer
                is Result.Success ->
                    save { current ->
                        // Null when the user disconnected in the meantime.
                        if (old != null && current == null) null
                        else
                            ShopConnection(
                                answer.data.encrypt(crypto),
                                connectedAt = current?.connectedAt,
                                missing = current?.missing.orEmpty(),
                            )
                    }
            }
        }
    }

    /** Does not wait for a login or refresh that is running. Its new tokens are not saved. */
    suspend fun disconnect(): Result<Unit, ShopError> =
        withContext(NonCancellable) { save { null } }

    /** Refreshes the login once when the shop does not accept it. */
    suspend fun get(path: String): Result<String, ShopError> {
        val connection = repository.observe(api.shop).first()
        val tokens = connection?.decryptOrNull() ?: return Err(ShopError.NotConnected)
        val answer = api.get(path, tokens.access)
        if (answer != Err(ShopError.LoginRejected)) return answer

        return when (val refreshed = refresh(rejected = tokens)) {
            is Result.Error -> refreshed
            is Result.Success -> api.get(path, refreshed.data.access)
        }
    }

    /** @param rejected not refreshed again when another request has already replaced them. */
    private suspend fun refresh(rejected: ShopTokens): Result<ShopTokens, ShopError> =
        changeTokens {
            val old = repository.observe(api.shop).first()
            val tokens = old?.decryptOrNull() ?: return@changeTokens Err(ShopError.NotConnected)
            if (rejected.access != tokens.access) return@changeTokens Ok(tokens)

            val new =
                when (val answer = api.refresh(tokens.refresh)) {
                    is Result.Error -> return@changeTokens answer
                    is Result.Success -> answer.data
                }
            save { current ->
                // Null after the user disconnected in the meantime.
                current?.copy(tokens = new.encrypt(crypto))
            }
                .map { new }
        }

    private suspend fun save(
        transform: (ShopConnection?) -> ShopConnection?
    ): Result<Unit, ShopError> =
        try {
            Ok(repository.update(api.shop, transform))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Only its type is logged, because the message could hold a token.
            logger.e { "Could not change the saved login of ${api.shop}: ${e::class.simpleName}" }
            Err(ShopError.LoginNotSaved)
        }

    /** Not cancelled halfway: the only valid token would be lost with the answer. */
    private suspend fun <T> changeTokens(block: suspend () -> T): T =
        withContext(NonCancellable) { changingTokens.withLock { block() } }

    private fun ShopConnection.decryptOrNull(): ShopTokens? =
        try {
            tokens.decrypt(crypto)
        } catch (e: Exception) {
            // A backup restores them on another phone, but not the key they are encrypted with.
            logger.e { "Could not decrypt the login of ${api.shop}: ${e::class.simpleName}" }
            null
        }
}
