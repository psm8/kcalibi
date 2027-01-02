package io.github.psm8.kcalibi.shopreceipts

import com.maksimowiczm.foodyou.common.Err
import com.maksimowiczm.foodyou.common.Ok
import com.maksimowiczm.foodyou.common.Result
import io.ktor.http.encodeURLPathPart
import kotlinx.serialization.json.JsonObject

/** One of the lists that a shop keeps receipts in. */
internal interface ReceiptList {
    /** The path of a page. The first [number] is 1. */
    fun page(number: Int): String

    /** The path of a receipt in this list. */
    fun receipt(encodedId: String): String

    /** Null when the app does not know the form of the [answer]. */
    fun readPage(answer: String): ReceiptPage?
}

/**
 * @property ids of receipts, the newest first.
 * @property pageCount how many pages the list has.
 */
internal class ReceiptPage(val ids: List<String>, val pageCount: Int)

/**
 * The errors that can belong to one receipt, which may never come. Any other one, such as 429,
 * concerns the shop or the app, so asking for the next receipt would only make it worse.
 */
private val ERRORS_OF_ONE_RECEIPT =
    listOf(400, 404, 410, 500).map(ShopError::HttpStatus) + ShopError.NoReceipt

/** How many receipts to start with when none is stored yet. */
private const val FIRST_RECEIPTS = 10

internal class ReceiptDownloader(
    private val api: ShopApi,
    private val connection: ShopConnectionService,
) {
    /**
     * Downloads the receipts newer than the oldest listed one that is [stored] or [missing], or the
     * newest few when none is. Starts with the oldest, so that a download that ends early leaves no
     * gap behind a newer receipt. The missing ones come last, so that they hold up no new one.
     *
     * @param missing ids given to [onMissing] before.
     * @param onReceipt gets the id of each receipt and what the shop sent.
     * @param onMissing gets the id of each receipt that the shop did not send, and why. It has to
     *   be remembered, because the shop may not list it again.
     * @return the id of the newest listed receipt, which may not have arrived, or null when none is
     *   listed. An error when a list could not be read or the login or connection was lost.
     */
    suspend fun downloadNew(
        stored: Set<String>,
        missing: Set<String>,
        onReceipt: suspend (String, String) -> Unit,
        onMissing: suspend (String, ShopError) -> Unit,
    ): Result<String?, ShopError> {
        val known = stored + missing
        val listed = linkedMapOf<String, ReceiptList>()
        var olderListError: ShopError? = null
        for (list in api.lists) {
            val error = addIds(listed, list, known) ?: continue
            // Once the newer receipts are stored, nothing asks for those between them and the known
            // ones.
            if (list == api.lists.first() || known.isNotEmpty()) return Err(error)
            olderListError = error
        }

        val ids = listed.keys.toList()
        val oldestKnown = ids.indexOfLast { it in known }
        val new = ids.take(if (oldestKnown < 0) FIRST_RECEIPTS else oldestKnown) - known
        for (id in new.asReversed() + (missing - stored)) {
            when (val answer = download(id, listed[id])) {
                is Result.Success -> onReceipt(id, answer.data)
                is Result.Error if answer.error in ERRORS_OF_ONE_RECEIPT ->
                    onMissing(id, answer.error)
                // The user has to know about a lost login or connection, whichever receipt was
                // asked for.
                is Result.Error if answer.error.toShopProblem() != ShopProblem.ShopNotWorking ->
                    return answer
                is Result.Error -> break
            }
        }
        return olderListError?.let(::Err) ?: Ok(ids.firstOrNull())
    }

    /** @param list null when the receipt is no longer listed. It can be in any list by now. */
    private suspend fun download(id: String, list: ReceiptList?): Result<String, ShopError> {
        val encodedId = id.encodeURLPathPart()
        val paths = (list?.let(::listOf) ?: api.lists).map { it.receipt(encodedId) }.distinct()
        var answer: Result<String, ShopError> = Err(ShopError.NoReceipt)
        for (path in paths) {
            answer = downloadFrom(path)
            if (answer !is Result.Error || answer.error !in ERRORS_OF_ONE_RECEIPT) break
        }
        return answer
    }

    private suspend fun downloadFrom(path: String): Result<String, ShopError> {
        val answer = connection.get(path)
        // Stored, it would take the place of the receipt.
        if (answer is Result.Success && !isReceipt(answer.data)) return Err(ShopError.NoReceipt)
        return answer
    }

    private fun isReceipt(answer: String): Boolean =
        shopJson.decodeOrNull<JsonObject>(answer)?.let(api::isReceipt) == true

    /**
     * Adds the ids in [list] until there is a [known] one, or enough to start with. Returns the
     * error that ended it early.
     */
    private suspend fun addIds(
        ids: MutableMap<String, ReceiptList>,
        list: ReceiptList,
        known: Set<String>,
    ): ShopError? {
        val idsOfList = mutableSetOf<String>()
        var page = 0
        while (ids.keys.none { it in known } && (known.isNotEmpty() || ids.size < FIRST_RECEIPTS)) {
            page++
            val answer =
                when (val answer = connection.get(list.page(page))) {
                    is Result.Error -> return answer.error
                    is Result.Success ->
                        list.readPage(answer.data) ?: return ShopError.UnknownAnswer
                }
            // The shop can count pages that are empty or repeat another one.
            if (!idsOfList.addAll(answer.ids)) break
            // An id already listed before stays in that list.
            answer.ids.forEach {
                val _ = ids.getOrPut(it) { list }
            }
            if (page >= answer.pageCount) break
        }
        return null
    }
}
