package io.github.psm8.kcalibi.shopreceipts

import co.touchlab.kermit.Logger
import com.maksimowiczm.foodyou.common.Ok
import com.maksimowiczm.foodyou.common.event.InMemoryEventNotifier
import io.github.psm8.kcalibi.assumedeating.FakeEventStore
import io.github.psm8.kcalibi.fakes.InMemoryPreferences
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Biedronka and Lidl connected at once. All receipts here are made up. */
class TwoShopsTest {
    private val preferences = InMemoryPreferences()
    private val repository = ShopConnectionRepository(preferences)
    private val http = shopHttpClient()
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    /** What each shop answers instead of its receipt. */
    private val failures = mutableMapOf<Shop, (Request) -> Answer>()
    private var boughtAtBiedronka = "2026-01-10T10:00:00"
    private val biedronka = FakeShop { failures[Shop.Biedronka]?.invoke(it) ?: biedronkaAnswer(it) }
    private val lidl = FakeShop { failures[Shop.Lidl]?.invoke(it) ?: lidlAnswer(it) }

    private val service =
        ShopReceiptService(
            listOf(biedronka.biedronkaClient(http, repository), lidl.lidlClient(http, repository)),
            repository,
            ReceiptSettingsRepository(preferences),
            FakeEventStore(),
            InMemoryEventNotifier(),
            scope,
            object : Clock {
                override fun now() = Instant.parse("2026-01-10T18:00:00Z")
            },
            Logger,
        )

    @AfterTest
    fun tearDown() {
        scope.cancel()
        http.close()
        biedronka.close()
        lidl.close()
    }

    @Test
    fun receiptsWithTheSameNumber_areBothKept() = runBlocking {
        connected()

        downloadOneAfterTheOther()

        assertEquals(
            setOf(Shop.Biedronka to "Milk", Shop.Lidl to "Rolls"),
            receipts().map { it.id.shop to it.receipt!!.lines.single().name }.toSet(),
        )
        assertEquals(emptyMap(), problems())
    }

    @Test
    fun oneShopHangs_theOtherDownloadsAndOffersMeanwhile() = runBlocking {
        for (hanging in Shop.entries) {
            connected()
            val answered = CountDownLatch(1)
            failures[hanging] = {
                answered.await(10, TimeUnit.SECONDS)
                Answer(503)
            }

            service.downloadIfDue()

            val _ = withTimeout(5.seconds) { service.downloading.first { it == setOf(hanging) } }
            val other = Shop.entries.single { it != hanging }
            val offer = receipts().find { it.id.shop == other }?.offer
            assertEquals(ReceiptOffer.Open(isCountedAsToday = false), offer)

            answered.countDown()
            finishDownloads()
            failures.clear()
        }
    }

    @Test
    fun oneShopFailsOrWantsANewLogin_onlyItHasAProblem() = runBlocking {
        for (failing in Shop.entries) {
            for ((status, problem) in
                listOf(503 to ShopProblem.ShopNotWorking, 401 to ShopProblem.LoginExpired)) {
                connected()
                failures[failing] = { Answer(status) }

                service.downloadIfDue()
                finishDownloads()

                assertEquals(mapOf(failing to problem), problems())
                failures.clear()
            }
        }
    }

    @Test
    fun offers_dependOnlyOnTheReceiptsOfTheSameShop() = runBlocking {
        boughtAtBiedronka = "2025-12-01T10:00:00"
        connected()

        downloadOneAfterTheOther()

        assertEquals(
            mapOf<Shop, ReceiptOffer?>(
                Shop.Biedronka to ReceiptOffer.Open(isCountedAsToday = true),
                Shop.Lidl to ReceiptOffer.Open(isCountedAsToday = false),
            ),
            receipts().associate { it.id.shop to it.offer },
        )
    }

    @Test
    fun disconnect_deletesOnlyTheLoginOfThatShop() = runBlocking {
        connected()
        service.downloadIfDue()
        finishDownloads()
        val before = repository.observe().first()

        service.disconnect(Shop.Lidl)

        assertEquals(before - Shop.Lidl, repository.observe().first())
        assertEquals(2, receipts().size)
    }

    @Test
    fun connectingLidl_downloadsOnlyItsReceipts() = runBlocking {
        connected()

        assertEquals(Ok(Unit), service.connect(ShopLogin(Shop.Lidl), LIDL_REDIRECT))
        finishDownloads()

        assertEquals(listOf(Shop.Lidl), receipts().map { it.id.shop })
        assertEquals(0, biedronka.requests.size)
    }

    private suspend fun connected() =
        Shop.entries.forEach { shop ->
            repository.update(shop) { connection("access of $shop", "refresh") }
        }

    private suspend fun downloadOneAfterTheOther() =
        listOf(Shop.Lidl, Shop.Biedronka).forEach {
            service.download(it)
            finishDownloads()
        }

    private suspend fun finishDownloads() {
        val _ = service.downloading.first { it.isEmpty() }
    }

    private suspend fun receipts() = service.observeReceipts().first()

    private suspend fun problems() =
        repository
            .observe()
            .first()
            .mapNotNull { (shop, it) -> it.problem?.let { shop to it } }
            .toMap()

    private fun biedronkaAnswer(request: Request) =
        when (request.path) {
            "/v8/transactions/?page=1" ->
                Answer(200, """{"transactions": [{"id": "1"}], "page_count": 1}""")
            "/v7/transactions/archived/?page=1" ->
                Answer(200, """{"transactions": [], "page_count": 0}""")
            "/v8/transactions/1/" ->
                Answer(
                    200,
                    """{"date": "$boughtAtBiedronka", "total_price": 3.0, "items":
                        [{"name": "Milk", "quantity": 1, "total_price_without_discount": 3.0}]}""",
                )
            else -> Answer(400)
        }

    private fun lidlAnswer(request: Request) =
        when (request.path) {
            "/v3/PL/tickets?yearOffset=0" ->
                Answer(200, """{"tickets": [{"id": "1", "date": "2026-01-10T10:00:00"}]}""")
            "/v3/PL/tickets?yearOffset=1" -> Answer(200, """{"tickets": []}""")
            "/v3/PL/tickets/1" ->
                Answer(
                    200,
                    """{"date": "2026-01-10T10:00:00", "totalAmount": 2.0, "itemsLine":
                        [{"name": "Rolls", "quantity": "1", "originalAmount": "2,00"}]}""",
                )
            LIDL_LOGIN.tokenPath ->
                Answer(200, """{"access_token": "new", "refresh_token": "new-refresh"}""")
            else -> Answer(404)
        }
}
