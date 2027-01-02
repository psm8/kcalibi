package io.github.psm8.kcalibi.features.shopreceipts

import foodyou.app.generated.resources.*
import io.github.psm8.kcalibi.shopreceipts.Shop
import org.jetbrains.compose.resources.StringResource

/** The texts that name a shop. Whole sentences, because Polish changes the name within them. */
internal class ShopTexts(
    val name: StringResource,
    val logIn: StringResource,
    val whyConnect: StringResource,
    val questionDisconnect: StringResource,
    val noReceipts: StringResource,
    val loginExpired: StringResource,
    val noConnection: StringResource,
    val notWorking: StringResource,
)

internal val Shop.texts: ShopTexts
    get() =
        when (this) {
            Shop.Biedronka ->
                ShopTexts(
                    name = Res.string.headline_biedronka,
                    logIn = Res.string.headline_log_in_to_biedronka,
                    whyConnect = Res.string.description_connect_biedronka,
                    questionDisconnect = Res.string.question_disconnect_biedronka,
                    noReceipts = Res.string.neutral_no_biedronka_receipts,
                    loginExpired = Res.string.error_biedronka_login_expired,
                    noConnection = Res.string.error_biedronka_no_connection,
                    notWorking = Res.string.error_biedronka_not_working,
                )
            Shop.Lidl ->
                ShopTexts(
                    name = Res.string.headline_lidl,
                    logIn = Res.string.headline_log_in_to_lidl,
                    whyConnect = Res.string.description_connect_lidl,
                    questionDisconnect = Res.string.question_disconnect_lidl,
                    noReceipts = Res.string.neutral_no_lidl_receipts,
                    loginExpired = Res.string.error_lidl_login_expired,
                    noConnection = Res.string.error_lidl_no_connection,
                    notWorking = Res.string.error_lidl_not_working,
                )
        }
