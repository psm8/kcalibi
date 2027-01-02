package io.github.psm8.kcalibi.shopreceipts

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.byteArrayPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.maksimowiczm.foodyou.common.domain.crypto.SoftwareEncrypted
import com.maksimowiczm.foodyou.common.extension.set
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Keeps the login to each shop, and what is known about its receipts. */
class ShopConnectionRepository(private val dataStore: DataStore<Preferences>) {
    /** Only the shops the user has logged in to. */
    fun observe(): Flow<Map<Shop, ShopConnection>> =
        dataStore.data
            .map { preferences ->
                Shop.entries
                    .mapNotNull { shop -> preferences.connection(shop.keys)?.let { shop to it } }
                    .toMap()
            }
            .distinctUntilChanged()

    /** Null when the user has not logged in. */
    fun observe(shop: Shop): Flow<ShopConnection?> =
        dataStore.data.map { it.connection(shop.keys) }.distinctUntilChanged()

    /** Nothing else changes the connection between reading and storing it. */
    internal suspend fun update(shop: Shop, transform: (ShopConnection?) -> ShopConnection?) {
        val _ = dataStore.edit { it.store(shop.keys, transform(it.connection(shop.keys))) }
    }

    private fun Preferences.connection(keys: Keys): ShopConnection? {
        return ShopConnection(
            ShopConnection.EncryptedTokens(
                access = SoftwareEncrypted(this[keys.accessToken] ?: return null),
                refresh = SoftwareEncrypted(this[keys.refreshToken] ?: return null),
            ),
            connectedAt = this[keys.connectedAt]?.let(Instant::fromEpochMilliseconds),
            checkedAt = this[keys.checkedAt]?.let(Instant::fromEpochMilliseconds),
            problem =
                this[keys.problem]?.let { name -> ShopProblem.entries.find { it.name == name } },
            missing = this[keys.missing].orEmpty(),
        )
    }

    private fun MutablePreferences.store(keys: Keys, connection: ShopConnection?) {
        this[keys.accessToken] = connection?.tokens?.access?.data
        this[keys.refreshToken] = connection?.tokens?.refresh?.data
        this[keys.connectedAt] = connection?.connectedAt?.toEpochMilliseconds()
        this[keys.checkedAt] = connection?.checkedAt?.toEpochMilliseconds()
        this[keys.problem] = connection?.problem?.name
        this[keys.missing] = connection?.missing
    }

    /** @param shop can never change, because logins are stored under it. */
    private class Keys(shop: String) {
        val accessToken = byteArrayPreferencesKey("$shop:accessToken")
        val refreshToken = byteArrayPreferencesKey("$shop:refreshToken")
        val connectedAt = longPreferencesKey("$shop:connectedAt")
        val checkedAt = longPreferencesKey("$shop:checkedAt")
        val problem = stringPreferencesKey("$shop:problem")
        val missing = stringSetPreferencesKey("$shop:missing")
    }

    private companion object {
        val Shop.keys: Keys
            get() =
                when (this) {
                    Shop.Biedronka -> Keys("biedronka")
                    Shop.Lidl -> Keys("lidl")
                }
    }
}
