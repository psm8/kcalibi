package io.github.psm8.kcalibi.shopreceipts

/** Why receipts of a connected shop are missing, as far as the user can do something about it. */
enum class ShopProblem {
    LoginExpired,
    NoConnection,
    ShopNotWorking,
}

fun ShopError.toShopProblem(): ShopProblem =
    when (this) {
        // Also the answer when the saved login cannot be decrypted.
        ShopError.NotConnected,
        ShopError.LoginRejected,
        ShopError.LoginNotSaved -> ShopProblem.LoginExpired
        ShopError.NoConnection,
        ShopError.ConnectionLost -> ShopProblem.NoConnection
        ShopError.BlockedByBotProtection,
        ShopError.UnknownAnswer,
        ShopError.NoReceipt,
        is ShopError.HttpStatus -> ShopProblem.ShopNotWorking
    }
