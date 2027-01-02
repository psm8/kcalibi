package io.github.psm8.kcalibi.shopreceipts

import io.ktor.http.parseUrl
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ShopLoginTest {
    /** The example in appendix B of RFC 7636. */
    @Test
    fun pkceChallenge_verifierOfTheStandard_isItsChallenge() {
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            pkceChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
        )
    }

    @Test
    fun lidl_pageAsksForALoginThatCanBeRefreshed_andEndsAtTheShopsOwnApp() {
        val login = ShopLogin(Shop.Lidl, "verifier")
        val page = parseUrl(login.pageAddress)!!

        assertEquals("https://accounts.lidl.com/connect/authorize", "$page".substringBefore('?'))
        assertEquals("LidlPlusNativeClient", page.parameters["client_id"])
        assertEquals("com.lidlplus.app://callback", page.parameters["redirect_uri"])
        assertEquals(pkceChallenge("verifier"), page.parameters["code_challenge"])
        assertEquals("PL", page.parameters["Country"])
        assertContains(page.parameters["scope"]!!.split(" "), "offline_access")
        assertNotEquals(page.parameters["state"], page.parameters["nonce"])

        val redirect = "com.lidlplus.app://callback?code=made.up&state=1"
        assertTrue(login.isRedirect(redirect))
        assertFalse(login.isRedirect("https://accounts.lidl.com/Account/Login"))
        assertFalse(ShopLogin(Shop.Biedronka).isRedirect(redirect))
        assertEquals("made.up", loginCodeOrNull(redirect))
    }

    @Test
    fun loginCodeOrNull_redirect_takesTheCodeFromTheQueryElseTheFragment() {
        fun code(rest: String) = loginCodeOrNull("app://cma20.biedronka.pl$rest")

        assertEquals("made.up", code("?session_state=1&code=made.up"))
        assertEquals("made.up", code("#session_state=1&code=made.up"))
        assertEquals("query", code("/?code=query#code=fragment"))
        assertEquals(null, code("?error=access_denied"))
    }
}
