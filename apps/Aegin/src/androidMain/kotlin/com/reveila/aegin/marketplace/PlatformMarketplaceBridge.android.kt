package com.reveila.aegin.marketplace

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.google.android.play.core.splitinstall.SplitInstallManagerFactory
import com.google.android.play.core.splitinstall.SplitInstallRequest
import com.google.android.play.core.splitinstall.SplitInstallStateUpdatedListener
import com.google.android.play.core.splitinstall.model.SplitInstallSessionStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import java.util.UUID
import kotlin.coroutines.resume

/**
 * Android implementation backed by:
 * - Google Play Billing Library v7 (`BillingClient`) for Support Plan subscriptions & Skill IAPs.
 * - Google Play Feature Delivery (`SplitInstallManager`) for Type C native/compiled modules.
 */
actual object PlatformMarketplaceBridge {

    private const val PREFS_NAME = "aegin_marketplace_prefs"
    private const val KEY_DEVICE_ID = "device_id"
    private const val KEY_BASE_URL = "marketplace_base_url"

    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var activityRef: WeakReference<Activity>? = null
    @Volatile
    private var billingClient: BillingClient? = null
    @Volatile
    private var pendingPurchaseDeferred: CompletableDeferred<PlatformPurchaseOutcome>? = null
    @Volatile
    private var pendingPurchaseIsSub: Boolean = false

    fun attachActivity(activity: Activity) {
        appContext = activity.applicationContext
        activityRef = WeakReference(activity)
    }

    fun detachActivity(activity: Activity) {
        if (activityRef?.get() === activity) {
            activityRef = null
        }
    }

    private val purchasesUpdatedListener = PurchasesUpdatedListener { billingResult, purchases ->
        val deferred = pendingPurchaseDeferred
        pendingPurchaseDeferred = null
        if (deferred == null || deferred.isCompleted) return@PurchasesUpdatedListener

        when (billingResult.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                val purchase = purchases?.firstOrNull()
                if (purchase == null) {
                    deferred.complete(PlatformPurchaseOutcome(ok = false, message = "No purchase returned by Google Play."))
                    return@PurchasesUpdatedListener
                }
                if (purchase.purchaseState == Purchase.PurchaseState.PURCHASED && !purchase.isAcknowledged) {
                    val ackParams = AcknowledgePurchaseParams.newBuilder()
                        .setPurchaseToken(purchase.purchaseToken)
                        .build()
                    billingClient?.acknowledgePurchase(ackParams) { }
                }
                deferred.complete(
                    PlatformPurchaseOutcome(
                        ok = purchase.purchaseState == Purchase.PurchaseState.PURCHASED,
                        productId = purchase.products.firstOrNull().orEmpty(),
                        purchaseToken = purchase.purchaseToken,
                        isSubscription = pendingPurchaseIsSub,
                        message = if (purchase.purchaseState == Purchase.PurchaseState.PENDING) {
                            "Payment is pending confirmation from Google Play."
                        } else {
                            "Google Play purchase completed."
                        }
                    )
                )
            }
            BillingClient.BillingResponseCode.USER_CANCELED -> {
                deferred.complete(PlatformPurchaseOutcome(ok = false, cancelled = true, message = "Purchase cancelled."))
            }
            else -> {
                deferred.complete(
                    PlatformPurchaseOutcome(
                        ok = false,
                        message = "Google Play Billing error (${billingResult.responseCode}): ${billingResult.debugMessage}"
                    )
                )
            }
        }
    }

    private suspend fun ensureBillingConnected(): BillingClient? {
        val ctx = appContext ?: return null
        val existing = billingClient
        if (existing != null && existing.isReady) return existing

        val client = existing ?: BillingClient.newBuilder(ctx)
            .setListener(purchasesUpdatedListener)
            .enablePendingPurchases(
                PendingPurchasesParams.newBuilder()
                    .enableOneTimeProducts()
                    .enablePrepaidPlans()
                    .build()
            )
            .build()
            .also { billingClient = it }

        return suspendCancellableCoroutine { cont ->
            client.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) {
                    if (cont.isActive) {
                        cont.resume(if (result.responseCode == BillingClient.BillingResponseCode.OK) client else null)
                    }
                }

                override fun onBillingServiceDisconnected() {
                    if (cont.isActive) cont.resume(null)
                }
            })
        }
    }

    actual fun getDeviceId(): String {
        val ctx = appContext ?: return "android-device"
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_DEVICE_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val androidId = runCatching {
            Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull().orEmpty()
        val generated = if (androidId.isNotBlank()) "and-$androidId" else "and-${UUID.randomUUID()}"
        prefs.edit().putString(KEY_DEVICE_ID, generated).apply()
        return generated
    }

    actual fun getDefaultMarketplaceBaseUrl(): String {
        val ctx = appContext
        val saved = ctx?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)?.getString(KEY_BASE_URL, null)
        return saved?.takeIf { it.isNotBlank() } ?: "https://api.reveila.com"
    }

    actual fun isGooglePlayBillingSupported(): Boolean = true

    actual fun openExternalUrl(url: String): Boolean {
        val ctx = activityRef?.get() ?: appContext ?: return false
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    actual fun openSubscriptionManagement(): Boolean {
        val pkg = appContext?.packageName ?: "com.reveila.aegin"
        return openExternalUrl("https://play.google.com/store/account/subscriptions?package=$pkg")
    }

    actual suspend fun httpGet(url: String, bearerToken: String?): Pair<Int, String> =
        JvmMarketplaceHttp.get(url, bearerToken)

    actual suspend fun httpPostJson(url: String, jsonBody: String, bearerToken: String?): Pair<Int, String> =
        JvmMarketplaceHttp.postJson(url, jsonBody, bearerToken)

    actual suspend fun queryLocalizedPrices(
        productIds: List<String>,
        subscriptionIds: List<String>
    ): Map<String, String> {
        val client = ensureBillingConnected() ?: return emptyMap()
        val prices = linkedMapOf<String, String>()

        suspend fun queryType(ids: List<String>, productType: String) {
            val clean = ids.filter { it.isNotBlank() }.distinct()
            if (clean.isEmpty()) return
            val params = QueryProductDetailsParams.newBuilder()
                .setProductList(
                    clean.map { id ->
                        QueryProductDetailsParams.Product.newBuilder()
                            .setProductId(id)
                            .setProductType(productType)
                            .build()
                    }
                )
                .build()
            val details = suspendCancellableCoroutine { cont ->
                client.queryProductDetailsAsync(params) { result, list ->
                    if (cont.isActive) {
                        cont.resume(if (result.responseCode == BillingClient.BillingResponseCode.OK) list else emptyList())
                    }
                }
            }
            for (d in details) {
                val formatted = if (productType == BillingClient.ProductType.SUBS) {
                    d.subscriptionOfferDetails?.firstOrNull()?.pricingPhases?.pricingPhaseList?.firstOrNull()?.formattedPrice
                } else {
                    d.oneTimePurchaseOfferDetails?.formattedPrice
                }
                if (!formatted.isNullOrBlank()) {
                    prices[d.productId] = formatted
                }
            }
        }

        queryType(productIds, BillingClient.ProductType.INAPP)
        queryType(subscriptionIds, BillingClient.ProductType.SUBS)
        return prices
    }

    actual suspend fun launchPurchase(
        productId: String,
        isSubscription: Boolean,
        accountId: String,
        marketplaceBaseUrl: String
    ): PlatformPurchaseOutcome {
        val activity = activityRef?.get()
            ?: return PlatformPurchaseOutcome(ok = false, message = "Foreground Activity unavailable for Google Play checkout.")
        val client = ensureBillingConnected()
            ?: return PlatformPurchaseOutcome(ok = false, message = "Google Play Billing is unavailable on this device.")

        val productType = if (isSubscription) BillingClient.ProductType.SUBS else BillingClient.ProductType.INAPP
        val queryParams = QueryProductDetailsParams.newBuilder()
            .setProductList(
                listOf(
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(productId)
                        .setProductType(productType)
                        .build()
                )
            )
            .build()
        val details = suspendCancellableCoroutine<ProductDetails?> { cont ->
            client.queryProductDetailsAsync(queryParams) { result, list ->
                if (cont.isActive) {
                    cont.resume(if (result.responseCode == BillingClient.BillingResponseCode.OK) list.firstOrNull() else null)
                }
            }
        } ?: return PlatformPurchaseOutcome(
            ok = false,
            message = "Product '$productId' is not configured in Google Play Console yet."
        )

        val productParamsBuilder = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details)
        if (isSubscription) {
            val offerToken = details.subscriptionOfferDetails?.firstOrNull()?.offerToken
                ?: return PlatformPurchaseOutcome(ok = false, message = "No active subscription offer found for '$productId'.")
            productParamsBuilder.setOfferToken(offerToken)
        }

        val flowParamsBuilder = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productParamsBuilder.build()))
        val obfAccount = accountId.ifBlank { getDeviceId() }
        if (obfAccount.isNotBlank()) {
            flowParamsBuilder.setObfuscatedAccountId(obfAccount.take(64))
        }

        val deferred = CompletableDeferred<PlatformPurchaseOutcome>()
        pendingPurchaseIsSub = isSubscription
        pendingPurchaseDeferred = deferred

        val launchResult = withContext(Dispatchers.Main) {
            client.launchBillingFlow(activity, flowParamsBuilder.build())
        }
        if (launchResult.responseCode != BillingClient.BillingResponseCode.OK) {
            pendingPurchaseDeferred = null
            return PlatformPurchaseOutcome(
                ok = false,
                message = "Could not open Google Play checkout (${launchResult.responseCode}): ${launchResult.debugMessage}"
            )
        }
        return deferred.await()
    }

    actual suspend fun queryExistingPlayPurchases(): List<PlatformPurchaseOutcome> {
        val client = ensureBillingConnected() ?: return emptyList()
        val results = mutableListOf<PlatformPurchaseOutcome>()

        suspend fun queryType(type: String, isSub: Boolean) {
            val params = QueryPurchasesParams.newBuilder().setProductType(type).build()
            val list = suspendCancellableCoroutine { cont ->
                client.queryPurchasesAsync(params) { result, purchases ->
                    if (cont.isActive) {
                        cont.resume(if (result.responseCode == BillingClient.BillingResponseCode.OK) purchases else emptyList())
                    }
                }
            }
            for (p in list) {
                if (p.purchaseState == Purchase.PurchaseState.PURCHASED) {
                    results.add(
                        PlatformPurchaseOutcome(
                            ok = true,
                            productId = p.products.firstOrNull().orEmpty(),
                            purchaseToken = p.purchaseToken,
                            isSubscription = isSub
                        )
                    )
                }
            }
        }

        queryType(BillingClient.ProductType.SUBS, isSub = true)
        queryType(BillingClient.ProductType.INAPP, isSub = false)
        return results
    }

    actual suspend fun installDynamicFeatureModule(moduleName: String): MarketplaceActionResult {
        val ctx = appContext ?: return MarketplaceActionResult(ok = false, message = "Android context unavailable.")
        val manager = SplitInstallManagerFactory.create(ctx)
        if (manager.installedModules.contains(moduleName)) {
            return MarketplaceActionResult(ok = true, message = "Play Feature Module '$moduleName' already installed.")
        }
        val request = SplitInstallRequest.newBuilder().addModule(moduleName).build()
        return suspendCancellableCoroutine { cont ->
            var sessionId = -1
            val listener = object : SplitInstallStateUpdatedListener {
                override fun onStateUpdate(state: com.google.android.play.core.splitinstall.SplitInstallSessionState) {
                    if (sessionId != -1 && state.sessionId() != sessionId) return
                    when (state.status()) {
                        SplitInstallSessionStatus.INSTALLED -> {
                            manager.unregisterListener(this)
                            if (cont.isActive) cont.resume(MarketplaceActionResult(ok = true, message = "Installed Play module '$moduleName'."))
                        }
                        SplitInstallSessionStatus.FAILED -> {
                            manager.unregisterListener(this)
                            if (cont.isActive) cont.resume(
                                MarketplaceActionResult(ok = false, message = "Play Feature Delivery failed (code ${state.errorCode()}).")
                            )
                        }
                        SplitInstallSessionStatus.CANCELED -> {
                            manager.unregisterListener(this)
                            if (cont.isActive) cont.resume(MarketplaceActionResult(ok = false, message = "Module download cancelled."))
                        }
                        else -> Unit
                    }
                }
            }
            manager.registerListener(listener)
            manager.startInstall(request)
                .addOnSuccessListener { id -> sessionId = id }
                .addOnFailureListener { ex ->
                    manager.unregisterListener(listener)
                    if (cont.isActive) {
                        cont.resume(
                            MarketplaceActionResult(
                                ok = false,
                                message = "Play Feature Module '$moduleName' requires a Play Store AAB install (${ex.message})."
                            )
                        )
                    }
                }
        }
    }
}
