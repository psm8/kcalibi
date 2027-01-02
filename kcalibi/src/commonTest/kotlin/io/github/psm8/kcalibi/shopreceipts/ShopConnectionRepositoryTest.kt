package io.github.psm8.kcalibi.shopreceipts

import androidx.datastore.preferences.core.byteArrayPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.maksimowiczm.foodyou.common.domain.crypto.SoftwareEncrypted
import io.github.psm8.kcalibi.fakes.InMemoryPreferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest

class ShopConnectionRepositoryTest {
    private val preferences = InMemoryPreferences()
    private val repository = ShopConnectionRepository(preferences)

    /** The names can never change, so they are spelled out here. */
    @Test
    fun connectionStoredByAnEarlierVersion_isStillRead() = runTest {
        val connectedAt = Instant.parse("2026-01-01T10:00:00Z")
        val checkedAt = Instant.parse("2026-01-10T18:00:00Z")
        val access = byteArrayOf(1)
        val refresh = byteArrayOf(2)
        val _ = preferences.edit {
            it[byteArrayPreferencesKey("biedronka:accessToken")] = access
            it[byteArrayPreferencesKey("biedronka:refreshToken")] = refresh
            it[longPreferencesKey("biedronka:connectedAt")] = connectedAt.toEpochMilliseconds()
            it[longPreferencesKey("biedronka:checkedAt")] = checkedAt.toEpochMilliseconds()
            it[stringPreferencesKey("biedronka:problem")] = "ShopNotWorking"
            it[stringSetPreferencesKey("biedronka:missing")] = setOf("7")
        }

        assertEquals(
            mapOf(
                Shop.Biedronka to
                    ShopConnection(
                        ShopConnection.EncryptedTokens(
                            SoftwareEncrypted(access),
                            SoftwareEncrypted(refresh),
                        ),
                        connectedAt,
                        checkedAt,
                        ShopProblem.ShopNotWorking,
                        missing = setOf("7"),
                    )
            ),
            repository.observe().first(),
        )
    }
}
