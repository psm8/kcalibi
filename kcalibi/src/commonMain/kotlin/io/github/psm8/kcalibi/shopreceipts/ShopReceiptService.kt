package io.github.psm8.kcalibi.shopreceipts

import co.touchlab.kermit.Logger
import com.maksimowiczm.foodyou.common.Result
import com.maksimowiczm.foodyou.common.domain.crypto.SoftwareCrypto
import com.maksimowiczm.foodyou.common.event.EventNotifier
import com.maksimowiczm.foodyou.common.event.EventStore
import com.maksimowiczm.foodyou.common.event.asEventSink
import com.maksimowiczm.foodyou.common.event.asHandler
import com.maksimowiczm.foodyou.common.load
import com.maksimowiczm.foodyou.common.observe
import com.maksimowiczm.foodyou.common.onSuccess
import com.maksimowiczm.foodyou.common.plus
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** One for all shops, because their receipts are shown together. */
internal const val RECEIPTS_STREAM = "ShopReceipts"

private val CHECK_INTERVAL = 5.minutes

/**
 * What the app needs of one shop. Its login has a lock of its own, so no shop waits for another.
 */
internal class ShopClient(
    api: ShopApi,
    repository: ShopConnectionRepository,
    crypto: SoftwareCrypto,
    logger: Logger,
) {
    val shop = api.shop
    val connection = ShopConnectionService(api, repository, crypto, logger)
    val downloader = ReceiptDownloader(api, connection)
}

/**
 * Downloads the receipts of all shops in the background, each on its own, and keeps them. Only one
 * instance may exist, because it holds the running downloads and the locks of the logins.
 */
class ShopReceiptService
internal constructor(
    clients: List<ShopClient>,
    private val connectionRepository: ShopConnectionRepository,
    private val settingsRepository: ReceiptSettingsRepository,
    private val eventStore: EventStore,
    eventNotifier: EventNotifier,
    private val scope: CoroutineScope,
    private val clock: Clock,
    private val logger: Logger,
) {
    private val clients = clients.associateBy { it.shop }

    private val commandHandler =
        receiptDecider.asHandler(eventStore, eventStore + eventNotifier.asEventSink())

    // An answer to an offer can come twice or during a download.
    private val changing = Mutex()

    private val running = MutableStateFlow(emptyMap<Shop, Job>())

    /** The shops that are being asked for receipts. */
    val downloading: Flow<Set<Shop>> = running.map { it.keys }

    /** Read again each time, so an update of the app can read more of them. */
    fun observeReceipts(): Flow<List<StoredReceipt>> =
        eventStore.observe<ReceiptEvent>(RECEIPTS_STREAM).map { it.toStoredReceipts() }

    fun observeAskBeforeAdding(): Flow<Boolean> = settingsRepository.observeAskBeforeAdding()

    /** @param redirect where the shop's page sent the user after [login]. */
    suspend fun connect(login: ShopLogin, redirect: String): Result<Unit, ShopError> =
        clients.getValue(login.shop).connection.connect(login, redirect).onSuccess {
            // It could still report a problem of the login before.
            stopDownload(login.shop)
            download(login.shop)
        }

    /** Keeps the receipts. */
    suspend fun disconnect(shop: Shop) {
        stopDownload(shop)
        // When it fails, the user still sees the shop connected.
        val _ = clients.getValue(shop).connection.disconnect()
    }

    /** For a user who asks for new receipts. */
    fun download(shop: Shop) = start(clients.getValue(shop)) { true }

    /** For the app being opened, which can happen many times in a row. */
    fun downloadIfDue() =
        clients.values.forEach { client ->
            start(client) { connection ->
                val checkedAt = connection.checkedAt
                // The clock of the phone can also be set back.
                checkedAt == null || clock.now() - checkedAt !in Duration.ZERO..<CHECK_INTERVAL
            }
        }

    /**
     * Adds the food of the [chosen] receipts that are offered, and never that of the [notChosen].
     * In the scope of the app, because it must not end when the user leaves the screen.
     */
    fun chooseOffered(chosen: Set<ReceiptId>, notChosen: Set<ReceiptId>) {
        val _ = scope.launch {
            // After a failure they stay offered.
            logFailure("the receipts") {
                handle(ReceiptCommand.Choose(chosen, notChosen, clock.now()))
            }
        }
    }

    /** Only for new receipts that arrive later, so turning it off adds none that came before. */
    fun setAskBeforeAdding(isOn: Boolean) {
        val _ = scope.launch {
            logFailure("the settings") { settingsRepository.setAskBeforeAdding(isOn) }
        }
    }

    private fun start(client: ShopClient, isDue: (ShopConnection) -> Boolean) {
        val shop = client.shop
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                // Fails when the settings cannot be read or saved, so neither can a problem.
                logFailure("the receipts of $shop") {
                    val connection = connectionRepository.observe(shop).first()
                    if (connection != null && isDue(connection))
                        downloadNew(client, connection.missing)
                }
            }
        val before = running.getAndUpdate { if (shop in it) it else it + (shop to job) }
        if (shop in before) {
            job.cancel()
            return
        }
        val _ = job.invokeOnCompletion {
            running.update { if (it[shop] == job) it - shop else it }
        }
        val _ = job.start()
    }

    private fun stopDownload(shop: Shop) {
        running.getAndUpdate { it - shop }[shop]?.cancel()
    }

    private suspend fun downloadNew(client: ShopClient, missing: Set<String>) {
        val shop = client.shop
        // Before the first request, so that it counts even if the app is killed on the way.
        val now = clock.now()
        connectionRepository.update(shop) {
            it?.copy(connectedAt = it.connectedAt ?: now, checkedAt = now)
        }
        val connectedAt = connectionRepository.observe(shop).first()?.connectedAt
        val error = downloadAndStore(client, missing, connectedAt)
        connectionRepository.update(shop) { connection ->
            connection?.copy(
                // The next opening of the app may try again at once when the shop was not asked.
                checkedAt = connection.checkedAt.takeIf { error != ShopError.NoConnection },
                problem = error?.toShopProblem(),
            )
        }
    }

    private suspend fun downloadAndStore(
        client: ShopClient,
        missing: Set<String>,
        connectedAt: Instant?,
    ): ShopError? {
        val shop = client.shop
        return try {
            val newest =
                client.downloader.downloadNew(
                    stored = loadReceipts(shop).keys,
                    missing = missing,
                    onReceipt = { id, content ->
                        handle(
                            ReceiptCommand.Store(
                                ReceiptId(shop, id),
                                content,
                                connectedAt,
                                needsConfirmation = observeAskBeforeAdding().first(),
                            )
                        )
                    },
                    onMissing = { id, error ->
                        logger.w { "$shop did not send a receipt: $error" }
                        updateMissing(shop) { it + id }
                    },
                )
            val stored = loadReceipts(shop)
            updateMissing(shop) { it - stored.keys }
            if (newest is Result.Success && hasArrivedOrIsMissing(shop, newest.data, stored.keys))
                offerReceipts(stored.values.toList())
            when (newest) {
                is Result.Error -> newest.error
                // At each check, so that it is said until the newest receipt is there and readable.
                is Result.Success ->
                    ShopError.UnknownAnswer.takeIf {
                        newest.data != null && stored[newest.data]?.receipt == null
                    }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The rest of the app has to keep working.
            logFailure("the receipts of $shop", e)
            ShopError.UnknownAnswer
        }
    }

    /** By their ids. */
    private suspend fun loadReceipts(shop: Shop): Map<String, StoredReceipt> =
        eventStore
            .load<ReceiptEvent>(RECEIPTS_STREAM)
            .toStoredReceipts()
            .filter { it.id.shop == shop }
            .associateBy { it.id.number }

    /**
     * Receipts arrive oldest first, so without the [newest] listed one the shop was not asked for
     * all of them. A missing one may never come, so it does not hold up the offer.
     */
    private suspend fun hasArrivedOrIsMissing(
        shop: Shop,
        newest: String?,
        stored: Set<String>,
    ): Boolean =
        newest in stored || newest in connectionRepository.observe(shop).first()?.missing.orEmpty()

    /**
     * After each check, because a receipt that was missing or unreadable can arrive later. Those
     * offered before are left out.
     */
    private suspend fun offerReceipts(stored: List<StoredReceipt>) {
        val today = clock.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        handle(stored.toOffer(today))
    }

    private suspend fun handle(command: ReceiptCommand) = changing.withLock {
        val _ = commandHandler(RECEIPTS_STREAM, command)
    }

    private suspend fun updateMissing(shop: Shop, change: (Set<String>) -> Set<String>) =
        connectionRepository.update(shop) {
            it?.copy(missing = change(it.missing))
        }

    /** @param what of the user failed, for the log. */
    private suspend fun logFailure(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logFailure(what, e)
        }
    }

    /** Only the type, because the message could hold a receipt. */
    private fun logFailure(what: String, e: Exception) = logger.e {
        "Could not get or change $what: ${e::class.simpleName}"
    }
}
