package io.github.psm8.kcalibi.features.shopreceipts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import foodyou.app.generated.resources.*
import io.github.psm8.kcalibi.shopreceipts.Shop
import io.github.psm8.kcalibi.shopreceipts.ShopProblem
import org.jetbrains.compose.resources.stringResource

/** Not one of the cards the user orders, because it is only there while receipts are missing. */
@Composable
fun ShopProblemCard(
    shop: Shop,
    problem: ShopProblem,
    contentPadding: PaddingValues,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onOpen,
        modifier = modifier.padding(contentPadding).fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        ShopProblemText(shop, problem, Modifier.padding(16.dp))
    }
}

/** @param isOfNewLogin whether the user just tried to log in, instead of an old login expiring. */
@Composable
internal fun ShopProblemText(
    shop: Shop,
    problem: ShopProblem,
    modifier: Modifier = Modifier,
    isOfNewLogin: Boolean = false,
) {
    val (title, description) =
        when (problem) {
            ShopProblem.LoginExpired ->
                if (isOfNewLogin) Res.string.error_shop_login_failed to null
                else shop.texts.loginExpired to Res.string.description_shop_login_expired
            ShopProblem.NoConnection ->
                shop.texts.noConnection to Res.string.description_shop_no_connection
            ShopProblem.ShopNotWorking ->
                shop.texts.notWorking to Res.string.description_shop_not_working
        }
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(imageVector = Icons.Outlined.Warning, contentDescription = null)
        Column {
            Text(text = stringResource(title), style = MaterialTheme.typography.titleMedium)
            if (description != null)
                Text(
                    text = stringResource(description),
                    style = MaterialTheme.typography.bodyMedium,
                )
        }
    }
}
