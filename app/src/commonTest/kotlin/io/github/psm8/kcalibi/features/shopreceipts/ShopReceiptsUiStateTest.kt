package io.github.psm8.kcalibi.features.shopreceipts

import com.maksimowiczm.foodyou.common.domain.crypto.SoftwareEncrypted
import com.maksimowiczm.foodyou.common.domain.food.FoodSnapshotQuantity
import com.maksimowiczm.foodyou.common.domain.food.MeasuredFoodSnapshot
import com.maksimowiczm.foodyou.common.domain.grams
import com.maksimowiczm.foodyou.userproduct.domain.toSnapshot
import io.github.psm8.kcalibi.features.assumedeating.UnchosenUsePeriod
import io.github.psm8.kcalibi.receiptmatching.NameSuggestion
import io.github.psm8.kcalibi.shopreceipts.Barcode
import io.github.psm8.kcalibi.shopreceipts.KnownLine
import io.github.psm8.kcalibi.shopreceipts.LineOutcome
import io.github.psm8.kcalibi.shopreceipts.Money
import io.github.psm8.kcalibi.shopreceipts.ProductMatch
import io.github.psm8.kcalibi.shopreceipts.Receipt
import io.github.psm8.kcalibi.shopreceipts.ReceiptFood
import io.github.psm8.kcalibi.shopreceipts.ReceiptId
import io.github.psm8.kcalibi.shopreceipts.ReceiptLine
import io.github.psm8.kcalibi.shopreceipts.ReceiptLineId
import io.github.psm8.kcalibi.shopreceipts.ReceiptOffer
import io.github.psm8.kcalibi.shopreceipts.Shop
import io.github.psm8.kcalibi.shopreceipts.ShopConnection
import io.github.psm8.kcalibi.shopreceipts.ShopError
import io.github.psm8.kcalibi.shopreceipts.ShopLogin
import io.github.psm8.kcalibi.shopreceipts.ShopProblem
import io.github.psm8.kcalibi.shopreceipts.ShopProduct
import io.github.psm8.kcalibi.shopreceipts.StoredReceipt
import io.github.psm8.kcalibi.stash.domain.Batch
import io.github.psm8.kcalibi.stash.domain.BatchId
import io.github.psm8.kcalibi.stash.domain.StashId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.LocalDateTime

class ShopReceiptsUiStateTest {
    private val connection =
        ShopConnection(
            ShopConnection.EncryptedTokens(
                access = SoftwareEncrypted(byteArrayOf(1)),
                refresh = SoftwareEncrypted(byteArrayOf(2)),
            )
        )

    @Test
    fun receipts_areNewestFirst_andUnreadableOnesOnlyCounted() {
        val stored =
            listOf(
                receipt("old", date = LocalDateTime(2026, 1, 2, 9, 0)),
                StoredReceipt(ReceiptId(Shop.Biedronka, "unreadable"), null, isNew = false),
                receipt("new", date = LocalDateTime(2026, 1, 10, 9, 0)),
            )

        val state = state(stored = stored)

        assertEquals(listOf("new", "old"), state.receipts.readable.map { it.id.number })
        assertEquals(1, state.receipts.unreadable)
    }

    @Test
    fun offeredReceipts_areTickedAndNotShownTwice_untilTheUserAnswers() {
        val open = ReceiptOffer.Open(isCountedAsToday = false)
        val old = receipt("old", date = LocalDateTime(2026, 1, 2, 9, 0)).copy(offer = open)
        val new = receipt("new", date = LocalDateTime(2026, 1, 10, 9, 0)).copy(offer = open)
        val answered =
            receipt("answered", date = LocalDateTime(2026, 1, 5, 9, 0))
                .copy(offer = ReceiptOffer.NotChosen)
        val checked = connection.copy(checkedAt = Instant.parse("2026-01-10T18:00:00Z"))

        val state = state(stored = listOf(old, new, answered), unticked = setOf(old.id))

        assertEquals(
            listOf("new" to true, "old" to false),
            state.receipts.offered.map { it.id.number to it.isTicked },
        )
        assertEquals(1, state.receipts.ticked)
        assertEquals(listOf("answered"), state.receipts.readable.map { it.id.number })
        assertFalse(shop(checked, stored = listOf(new)).hasNoReceipts)
    }

    @Test
    fun offeredReceipts_sayWhichOnesCountAsToday() {
        fun offered(number: String, isCountedAsToday: Boolean) =
            receipt(number, date = LocalDateTime(2026, 1, 2, 9, 0))
                .copy(offer = ReceiptOffer.Open(isCountedAsToday))
        val old = offered("old", isCountedAsToday = true)
        val recent = offered("recent", isCountedAsToday = false)

        val state = state(stored = listOf(old, recent))

        assertEquals(
            mapOf("old" to true, "recent" to false),
            state.receipts.offered.associate { it.id.number to it.isCountedAsToday },
        )
    }

    @Test
    fun lines_sayWhatBecameOfThem() {
        val added = LineOutcome.Added(BatchId(), food)
        val id = ReceiptId(Shop.Biedronka, "1")
        val known =
            KnownLine(ShopProduct.Public(Barcode(CODE)), added, decidedAt = Instant.DISTANT_PAST)
        val lines = listOf(line(4, CODE), line(5, CODE), line(6, barcode = null))
        val receipt = Receipt(LocalDateTime(2026, 1, 2, 9, 0), lines, Money(0), Money(0))
        val batch = Batch(added.batchId, StashId(), food, addedAt = Instant.DISTANT_PAST)
        val unchosen = UnchosenUsePeriod(batch, usePlan = null)

        val state =
            receiptsUiState(
                listOf(StoredReceipt(id, receipt, isNew = true)),
                ReceiptFood(mapOf(ReceiptLineId(id, 4) to known)),
                LineOutcome.NotLookedUp.OpenFoodFactsOff,
                unchosenUsePeriods = mapOf(added.batchId to unchosen),
                unticked = emptySet(),
                lineTicks = emptyMap(),
            )

        assertEquals(
            listOf(
                LineUiState(
                    ReceiptLineId(id, 4),
                    lines[0],
                    added,
                    found = ProductMatch.Food(food.snapshot, null, null),
                    unchosenUsePeriod = unchosen,
                ),
                LineUiState(
                    ReceiptLineId(id, 5),
                    lines[1],
                    LineOutcome.NotLookedUp.OpenFoodFactsOff,
                ),
                LineUiState(ReceiptLineId(id, 6), lines[2], LineOutcome.NoPublicBarcode),
            ),
            state.readable.single().lines,
        )
        assertEquals(1, state.readable.single().unmatched)
    }

    @Test
    fun suggestion_isOnlyShownWhileTheUserHasToSayWhatTheLineIs() {
        val id = ReceiptId(Shop.Biedronka, "1")
        val outcomes =
            listOf(
                LineOutcome.NoFood,
                LineOutcome.NoCalories(ProductMatch.Food(food.snapshot, null, null)),
                LineOutcome.NoPackSize(ProductMatch.Food(food.snapshot, null, null)),
                LineOutcome.Added(BatchId(), food),
                LineOutcome.NotFood,
            )
        val product = ShopProduct.Public(Barcode(CODE))
        val suggestion = NameSuggestion.NameOnly("Yoghurt", isUnsure = true)
        val known =
            outcomes.withIndex().associate { (number, outcome) ->
                ReceiptLineId(id, number) to KnownLine(product, outcome, Instant.DISTANT_PAST)
            }
        val lines = outcomes.indices.map { line(it, CODE) }
        val receipt = Receipt(LocalDateTime(2026, 1, 2, 9, 0), lines, Money(0), Money(0))

        val state =
            receiptsUiState(
                listOf(StoredReceipt(id, receipt, isNew = true)),
                ReceiptFood(known, suggestions = mapOf(product to suggestion)),
                LineOutcome.NotLookedUp.OpenFoodFactsOff,
                unchosenUsePeriods = emptyMap(),
                unticked = emptySet(),
                lineTicks = emptyMap(),
            )

        assertEquals(
            listOf(suggestion, suggestion, null, null, null),
            state.readable.single().lines.map { it.suggestion },
        )
    }

    @Test
    fun linesToConfirm_startTickedUnlessTheProductWasLastNotMine_andComeFirst() {
        val id = ReceiptId(Shop.Biedronka, "unconfirmed")
        val lines = listOf(line(1, CODE), line(2, OTHER), line(3, OTHER), line(4, barcode = null))
        val receipt = Receipt(LocalDateTime(2026, 1, 2, 9, 0), lines, Money(0), Money(0))
        val unconfirmed = StoredReceipt(id, receipt, isNew = true)
        fun known(number: Int, code: String) =
            ReceiptLineId(id, number) to
                KnownLine(
                    ShopProduct.Public(Barcode(code)),
                    LineOutcome.Unconfirmed(food),
                    Instant.DISTANT_PAST,
                )

        val state =
            receiptsUiState(
                listOf(
                    receipt("older", date = LocalDateTime(2026, 1, 9, 9, 0)),
                    receipt("newer", date = LocalDateTime(2026, 1, 10, 9, 0)),
                    unconfirmed,
                ),
                ReceiptFood(
                    mapOf(known(1, CODE), known(2, OTHER), known(3, OTHER)),
                    notMine = setOf(ShopProduct.Public(Barcode(OTHER))),
                ),
                LineOutcome.NotLookedUp.BeingLookedUp,
                unchosenUsePeriods = emptyMap(),
                unticked = emptySet(),
                lineTicks = mapOf(ReceiptLineId(id, 3) to true),
            )

        assertEquals(listOf("unconfirmed", "newer", "older"), state.readable.map { it.id.number })
        assertEquals(mapOf(1 to true, 2 to false, 3 to true), state.readable.first().ticks)
        assertEquals(2, state.readable.first().ticked)
        assertEquals("newer", state.opened?.number)
    }

    @Test
    fun receiptWithOneLineToConfirm_isUnconfirmed() {
        val id = ReceiptId(Shop.Biedronka, "1")
        val lines = listOf(line(1, CODE), line(2, barcode = null))
        val receipt = Receipt(LocalDateTime(2026, 1, 2, 9, 0), lines, Money(0), Money(0))
        val known =
            KnownLine(
                ShopProduct.Public(Barcode(CODE)),
                LineOutcome.Unconfirmed(food),
                Instant.DISTANT_PAST,
            )

        val state =
            receiptsUiState(
                listOf(StoredReceipt(id, receipt, isNew = true)),
                ReceiptFood(mapOf(ReceiptLineId(id, 1) to known)),
                LineOutcome.NotLookedUp.BeingLookedUp,
                unchosenUsePeriods = emptyMap(),
                unticked = emptySet(),
                lineTicks = emptyMap(),
            )

        assertTrue(state.readable.single().isUnconfirmed)
    }

    @Test
    fun check_isShownWhileItRunsWithWhatIsKnownFromTheLastOne() {
        val checkedAt = Instant.parse("2026-01-10T18:00:00Z")
        val checked = connection.copy(checkedAt = checkedAt, missing = setOf("1", "2"))

        val state = shop(checked, isDownloading = true)

        assertTrue(state.isBusy)
        assertEquals(checkedAt, state.checkedAt)
        assertEquals(2, state.missing)
        assertFalse(shop(checked).isBusy)
    }

    @Test
    fun shops_eachHaveTheirOwnStateOnly() {
        val checked = connection.copy(checkedAt = Instant.parse("2026-01-10T18:00:00Z"))
        val page = ShopLogin(Shop.Lidl)

        val state =
            state(
                logins = mapOf(Shop.Lidl to LoginUiState(page)),
                connections =
                    mapOf(
                        Shop.Biedronka to checked,
                        Shop.Lidl to
                            checked.copy(
                                problem = ShopProblem.LoginExpired,
                                missing = setOf("1"),
                            ),
                    ),
                downloading = setOf(Shop.Lidl),
                stored =
                    listOf(StoredReceipt(ReceiptId(Shop.Lidl, "1"), receipt = null, isNew = false)),
            )

        val (biedronka, lidl) = state.shops
        assertEquals(ShopProblem.LoginExpired, lidl.problem)
        assertEquals(listOf(true, true), listOf(lidl.needsLogin, lidl.isBusy))
        assertEquals(1, lidl.missing)
        assertEquals(null, biedronka.problem)
        assertEquals(listOf(false, false), listOf(biedronka.needsLogin, biedronka.isBusy))
        assertEquals(0, biedronka.missing)
        // The only receipt is from the other one.
        assertTrue(biedronka.hasNoReceipts)
        assertEquals(page, state.loginPage)
    }

    @Test
    fun noReceipts_isOnlySaidWhenACheckWorkedAndFoundNone() {
        val checked = connection.copy(checkedAt = Instant.parse("2026-01-10T18:00:00Z"))
        val unreadable = StoredReceipt(ReceiptId(Shop.Biedronka, "1"), null, isNew = false)

        assertTrue(shop(checked).hasNoReceipts)
        assertFalse(shop(connection).hasNoReceipts)
        assertFalse(shop(checked, isDownloading = true).hasNoReceipts)
        assertFalse(shop(checked.copy(problem = ShopProblem.ShopNotWorking)).hasNoReceipts)
        assertFalse(shop(checked.copy(missing = setOf("1"))).hasNoReceipts)
        assertFalse(shop(checked, stored = listOf(unreadable)).hasNoReceipts)
    }

    @Test
    fun expiredLogin_asksToLogInAgain_alsoAfterAFailedAttempt() {
        val expired = connection.copy(problem = ShopProblem.LoginExpired)
        assertEquals(ShopProblem.LoginExpired, shop(expired).problem)
        assertTrue(shop(expired).needsLogin)

        val failedAgain = shop(expired, LoginUiState(error = ShopError.ConnectionLost))
        assertEquals(ShopProblem.NoConnection, failedAgain.problem)
        assertTrue(failedAgain.needsLogin)
    }

    @Test
    fun otherProblem_canBeCheckedAgainWithoutALogin() {
        assertFalse(shop(connection.copy(problem = ShopProblem.NoConnection)).needsLogin)
        assertFalse(shop(connection.copy(problem = ShopProblem.ShopNotWorking)).needsLogin)
    }

    @Test
    fun failedLogin_saysWhetherTheLoginOrTheShopIsToBlame() {
        fun problemAfter(error: ShopError) =
            shop(connection = null, LoginUiState(error = error)).problem

        assertEquals(ShopProblem.LoginExpired, problemAfter(ShopError.LoginRejected))
        assertEquals(ShopProblem.NoConnection, problemAfter(ShopError.NoConnection))
        assertEquals(
            ShopProblem.ShopNotWorking,
            problemAfter(ShopError.BlockedByBotProtection),
        )
    }

    @Test
    fun moneyText_hasTwoDecimalsAndTheSignOfReturnedDeposits() {
        assertEquals("5.09 zł", Money(509).text())
        assertEquals("-0.50 zł", Money(-50).text())
    }

    private fun shop(
        connection: ShopConnection? = this.connection,
        login: LoginUiState = LoginUiState(),
        isDownloading: Boolean = false,
        stored: List<StoredReceipt> = emptyList(),
    ) =
        state(
                logins = mapOf(Shop.Biedronka to login),
                connections = connection?.let { mapOf(Shop.Biedronka to it) }.orEmpty(),
                downloading = if (isDownloading) setOf(Shop.Biedronka) else emptySet(),
                stored = stored,
            )
            .shops
            .single { it.shop == Shop.Biedronka }

    private fun state(
        logins: Map<Shop, LoginUiState> = emptyMap(),
        connections: Map<Shop, ShopConnection> = emptyMap(),
        downloading: Set<Shop> = emptySet(),
        stored: List<StoredReceipt> = emptyList(),
        unticked: Set<ReceiptId> = emptySet(),
    ) =
        shopReceiptsUiState(
            logins,
            connections,
            downloading,
            receiptsUiState(
                stored,
                ReceiptFood(),
                LineOutcome.NotLookedUp.BeingLookedUp,
                unchosenUsePeriods = emptyMap(),
                unticked,
                lineTicks = emptyMap(),
            ),
            asksBeforeAdding = false,
        )

    private fun receipt(number: String, date: LocalDateTime) =
        StoredReceipt(
            ReceiptId(Shop.Biedronka, number),
            Receipt(date, emptyList(), Money(0), Money(0)),
            isNew = false,
        )

    private val food =
        MeasuredFoodSnapshot(
            ownYoghurt.toSnapshot(),
            FoodSnapshotQuantity.Weight(400.grams, null, null),
        )

    private fun line(number: Int, barcode: String?) =
        ReceiptLine(
            number = number,
            name = "Line",
            barcode = barcode?.let(::Barcode),
            amount = 1.0,
            isWeighed = false,
            price = Money(100),
            discount = Money(0),
        )

    private companion object {
        const val CODE = "5900000000001"
        const val OTHER = "5900000000002"
    }
}
