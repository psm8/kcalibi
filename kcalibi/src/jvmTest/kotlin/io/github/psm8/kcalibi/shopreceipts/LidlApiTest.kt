package io.github.psm8.kcalibi.shopreceipts

import com.maksimowiczm.foodyou.common.Ok
import com.maksimowiczm.foodyou.common.Result
import io.github.psm8.kcalibi.fakes.InMemoryPreferences
import io.github.psm8.kcalibi.fakes.ReversingCrypto
import io.ktor.http.parseQueryString
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest

/** All receipts here are made up. */
class LidlApiTest {
    private val repository = ShopConnectionRepository(InMemoryPreferences())
    private val http = shopHttpClient()
    private val answers = mutableMapOf<String, Answer>()

    /** The only ones the shop accepts. It replaces them at each login and refresh. */
    private var validAccess = "none"
    private var validRefresh = "none"
    private var logins = 0

    private val shop = FakeShop { request ->
        when {
            request.isForTokens -> newTokens(parseQueryString(request.body)["refresh_token"])
            request.authorization != "Bearer $validAccess" -> Answer(401)
            else -> answers[request.path] ?: Answer(404)
        }
    }
    private val client = shop.lidlClient(http, repository)

    @AfterTest
    fun tearDown() {
        http.close()
        shop.close()
    }

    @Test
    fun login_isExchangedAndStillWorksOnLaterDaysWithTheTokenReplacedEachTime() = runTest {
        answers["/v3/PL/tickets?yearOffset=0"] = Answer(200, "[]")
        val login = ShopLogin(Shop.Lidl, "verifier")

        assertEquals(Ok(Unit), client.connection.connect(login, LIDL_REDIRECT))

        val request = shop.requests.single()
        val fields = parseQueryString(request.body)
        assertEquals("made.up", fields["code"])
        assertEquals("verifier", fields["code_verifier"])
        assertEquals("com.lidlplus.app://callback", fields["redirect_uri"])
        val idAndSecret =
            Base64.getEncoder().encodeToString("LidlPlusNativeClient:secret".encodeToByteArray())
        assertEquals("Basic $idAndSecret", request.authorization)

        repeat(2) {
            // The next day.
            validAccess = "expired"
            assertEquals(Ok("[]"), client.connection.get("v3/PL/tickets?yearOffset=0"))
            assertEquals(validRefresh, savedRefreshToken())
        }
        assertEquals(
            listOf(null, "refresh1", "refresh2"),
            shop.tokenRequests.map { parseQueryString(it.body)["refresh_token"] },
        )
        assertEquals(
            listOf("Basic $idAndSecret"),
            shop.tokenRequests.map { it.authorization }.distinct(),
        )
    }

    @Test
    fun firstDownload_takesTheNewestTenOfThisYearAndTheLast_whateverTheirOrder() = runTest {
        connected()
        answers[year(0)] =
            Answer(200, """{"tickets": [${ticket(1, "2026-01-02")}, ${ticket(2, "2026-01-05")}]}""")
        val december = (1..12).map { ticket(100 + it, "2025-12-${it + 10}") }
        // In one list for each month.
        answers[year(1)] =
            Answer(
                200,
                """[{"tickets": [${ticket(99, "2025-11-30")}]}, {"tickets": [${december.joinToString()}]}]""",
            )

        assertEquals(Ok("2"), downloadNew())

        assertEquals((105..112).map(Int::toString) + listOf("1", "2"), downloaded)
    }

    @Test
    fun laterDownload_findsTheStoredOneWithoutAskingForTheYearBefore() = runTest {
        connected()
        answers[year(0)] = threeTickets()

        assertEquals(Ok("3"), downloadNew("1"))

        assertEquals(listOf("2", "3"), downloaded)
        assertEquals(1, shop.requests.count { "yearOffset" in it.path })
    }

    @Test
    fun oneReceiptNotSent_isMissingAndHoldsUpNoOther() = runTest {
        connected()
        answers[year(0)] = threeTickets()
        answers["/v3/PL/tickets/2"] = Answer(500)

        assertEquals(Ok("3"), downloadNew("1"))

        assertEquals(listOf("3"), downloaded)
        assertEquals(listOf("2"), missing)
    }

    @Test
    fun receiptThatIsOnlyPrinted_isOneAndAnErrorIsNone() = runTest {
        connected()
        answers[year(0)] = threeTickets()
        answers["/v3/PL/tickets/2"] = Answer(200, """{"id": "2", "htmlPrintedReceipt": ""}""")
        answers["/v3/PL/tickets/3"] = Answer(200, """{"code": 503, "message": "maintenance"}""")

        assertEquals(Ok("3"), downloadNew("1"))

        assertEquals(listOf("2"), downloaded)
        assertEquals(listOf("3"), missing)
    }

    @Test
    fun receiptInsideAnotherObject_isOne() = runTest {
        connected()
        answers[year(0)] = threeTickets()
        answers["/v3/PL/tickets/3"] = Answer(200, """{"data": {"itemsLine": []}}""")

        assertEquals(Ok("3"), downloadNew("1"))

        assertEquals(listOf("2", "3"), downloaded)
    }

    @Test
    fun unknownList_isAnErrorNotAnEmptyAccount() = runTest {
        connected()
        answers[year(1)] = Answer(200, "[]")
        for (list in listOf("""{"receipts": []}""", """["1"]""", "null", "<html>Welcome</html>")) {
            answers[year(0)] = Answer(200, list)
            assertEquals(Result.Error(ShopError.UnknownAnswer), downloadNew(), list)
        }
        answers[year(0)] = Answer(200, """{"tickets": []}""")
        assertEquals(Ok(null), downloadNew())
    }

    private val downloaded = mutableListOf<String>()
    private val missing = mutableListOf<String>()

    private suspend fun downloadNew(vararg stored: String) =
        client.downloader.downloadNew(
            stored.toSet(),
            missing = emptySet(),
            onReceipt = { id, _ -> downloaded += id },
            onMissing = { id, _ -> missing += id },
        )

    /** The newest has the highest number. */
    private fun threeTickets() =
        Answer(
            200,
            "[${ticket(3, "2026-01-07")}, ${ticket(2, "2026-01-05")}, ${ticket(1, "2026-01-02")}]",
        )

    /** In a list. The shop sends it on its own too, as long as the test says nothing else. */
    private fun ticket(id: Int, day: String): String {
        answers["/v3/PL/tickets/$id"] = Answer(200, """{"id": "$id", "itemsLine": []}""")
        return """{"id": "$id", "date": "${day}T12:00:00", "totalAmount": 1.0}"""
    }

    private fun year(yearsAgo: Int) = "/v3/PL/tickets?yearOffset=$yearsAgo"

    private suspend fun connected() =
        assertEquals(Ok(Unit), client.connection.connect(ShopLogin(Shop.Lidl), LIDL_REDIRECT))

    private fun newTokens(refreshToken: String?): Answer {
        if (refreshToken != null && refreshToken != validRefresh)
            return Answer(400, """{"error": "invalid_grant"}""")
        logins++
        validAccess = "access$logins"
        validRefresh = "refresh$logins"
        return Answer(
            200,
            """{"access_token": "$validAccess", "refresh_token": "$validRefresh"}""",
        )
    }

    private suspend fun savedRefreshToken() =
        repository.observe(Shop.Lidl).first()?.tokens?.decrypt(ReversingCrypto)?.refresh
}
