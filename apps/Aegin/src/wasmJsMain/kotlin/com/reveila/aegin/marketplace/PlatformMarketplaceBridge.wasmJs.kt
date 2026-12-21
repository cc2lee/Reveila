package com.reveila.aegin.marketplace

actual object PlatformMarketplaceBridge {
    actual fun getDeviceId(): String = "web-client"
    actual fun getDefaultMarketplaceBaseUrl(): String = "https://api.reveila.com"
    actual fun isGooglePlayBillingSupported(): Boolean = false
    actual fun openExternalUrl(url: String): Boolean = false
    actual fun openSubscriptionManagement(): Boolean = false
    actual suspend fun httpGet(url: String, bearerToken: String?): Pair<Int, String> = 0 to "Use Reveila server proxy"
    actual suspend fun httpPostJson(url: String, jsonBody: String, bearerToken: String?): Pair<Int, String> = 0 to "Use Reveila server proxy"
    actual suspend fun queryLocalizedPrices(productIds: List<String>, subscriptionIds: List<String>): Map<String, String> = emptyMap()
    actual suspend fun launchPurchase(
        productId: String,
        isSubscription: Boolean,
        accountId: String,
        marketplaceBaseUrl: String
    ): PlatformPurchaseOutcome = PlatformPurchaseOutcome(ok = false, message = "Web billing via Stripe Checkout.")
    actual suspend fun queryExistingPlayPurchases(): List<PlatformPurchaseOutcome> = emptyList()
    actual suspend fun installDynamicFeatureModule(moduleName: String): MarketplaceActionResult =
        MarketplaceActionResult(ok = false, message = "Dynamic modules are Android-only.")
}
