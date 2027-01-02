package io.github.psm8.kcalibi.shopreceipts

import com.maksimowiczm.foodyou.common.di.applicationCoroutineScope
import com.maksimowiczm.foodyou.common.event.di.eventHandlerOf
import org.koin.core.module.Module
import org.koin.core.module.dsl.factoryOf
import org.koin.core.qualifier.named
import org.koin.dsl.onClose

private val httpClientQualifier = named("ShopHttpClient")

internal fun Module.shopReceipts() {
    single(httpClientQualifier) { shopHttpClient() }.onClose { it?.close() }
    factoryOf(::ShopConnectionRepository)
    factoryOf(::ReceiptSettingsRepository)
    // Not a factory: the running downloads, the locks of the logins and the app version that
    // Biedronka named live in the instance.
    single {
        val apis = listOf(BiedronkaApi(get(httpClientQualifier)), LidlApi(get(httpClientQualifier)))
        ShopReceiptService(
            apis.map { ShopClient(it, get(), get(), get()) },
            get(),
            get(),
            get(),
            get(),
            applicationCoroutineScope(),
            get(),
            get(),
        )
    }
    factoryOf(::BarcodeFoodFinder)
    factoryOf(::NameSuggester)
    // Not a factory: the lock and the running lookups live in the instance.
    single {
        ReceiptFoodService(
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            get(),
            applicationCoroutineScope(),
            get(),
            get(),
        )
    }
    eventHandlerOf(::AddReceiptFoodHandler)
    eventHandlerOf(::TeachPhotoServerHandler)
}
