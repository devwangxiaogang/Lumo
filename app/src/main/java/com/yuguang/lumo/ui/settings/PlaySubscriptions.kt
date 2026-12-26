package com.yuguang.lumo.ui.settings

import android.app.Activity
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClient.BillingResponseCode
import com.android.billingclient.api.BillingClient.ProductType
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.yuguang.lumo.R
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** The account screen owns this connection. All entitlement changes come from the gateway. */
class PlaySubscriptions @Inject constructor(@ApplicationContext private val app: Context) {
    private var client: BillingClient? = null
    private var identity: String? = null
    private var details: ProductDetails? = null
    private var offer: String? = null
    private var verifying = mutableSetOf<String>()
    private var deliver: ((String, String) -> Unit)? = null
    private var connecting = false
    var price by mutableStateOf<String?>(null)
        private set
    var message by mutableStateOf<Int?>(null)
        private set
    var processing by mutableStateOf(false)
        private set

    fun connect(accountId: String, callback: (String, String) -> Unit) {
        if (accountId.isBlank()) return
        if (identity == accountId && (connecting || client?.isReady == true)) return
        disconnect()
        identity = accountId
        deliver = callback
        connecting = true
        message = R.string.member_connecting
        try {
            val billing = BillingClient.newBuilder(app)
                .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
                .enableAutoServiceReconnection()
                .setListener { result, purchases ->
                    if (identity == accountId) {
                        processing = false
                        when (result.responseCode) {
                            BillingResponseCode.OK -> receive(purchases.orEmpty(), true)
                            BillingResponseCode.ITEM_ALREADY_OWNED -> restore()
                            BillingResponseCode.USER_CANCELED -> message = R.string.member_canceled
                            else -> message = R.string.member_store_failed
                        }
                    }
                }.build()
            client = billing
            billing.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) {
                    if (client !== billing) return
                    connecting = false
                    if (result.responseCode != BillingResponseCode.OK) {
                        message = R.string.member_store_failed
                        return
                    }
                    message = null
                    loadProduct(billing)
                    restore(false)
                }
                override fun onBillingServiceDisconnected() {
                    if (client !== billing) return
                    connecting = false
                    processing = false
                    message = R.string.member_store_failed
                }
            })
        } catch (_: RuntimeException) {
            connecting = false
            message = R.string.member_store_failed
        }
    }

    private fun loadProduct(billing: BillingClient) {
        val product = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(PRODUCT).setProductType(ProductType.SUBS).build()
        val params = QueryProductDetailsParams.newBuilder().setProductList(listOf(product)).build()
        billing.queryProductDetailsAsync(params) { status, result ->
            if (client !== billing) return@queryProductDetailsAsync
            val item = result.productDetailsList.firstOrNull { it.productId == PRODUCT }
            val base = item?.subscriptionOfferDetails?.firstOrNull {
                it.basePlanId == PLAN && it.offerId == null
            }
            val phase = base?.pricingPhases?.pricingPhaseList?.singleOrNull()
            if (status.responseCode != BillingResponseCode.OK || phase?.billingPeriod != "P1M" ||
                phase.recurrenceMode != ProductDetails.RecurrenceMode.INFINITE_RECURRING) {
                message = R.string.member_product_failed
                return@queryProductDetailsAsync
            }
            details = item
            offer = base.offerToken
            price = phase.formattedPrice
        }
    }

    fun restore(explicit: Boolean = true) {
        val billing = client ?: return
        if (!billing.isReady) {
            if (explicit) deliver?.let { connect(identity ?: return, it) }
            return
        }
        if (processing) return
        val params = QueryPurchasesParams.newBuilder().setProductType(ProductType.SUBS).build()
        billing.queryPurchasesAsync(params) { status, purchases ->
            if (client !== billing) return@queryPurchasesAsync
            if (status.responseCode == BillingResponseCode.OK) receive(purchases, explicit)
            else message = R.string.member_store_failed
        }
    }

    private fun receive(purchases: List<Purchase>, explicit: Boolean) {
        val accountId = identity ?: return
        val owned = purchases.filter { order -> order.productsList.any { it.productId == PRODUCT } }
        val matching = owned.filter { it.accountIdentifiers?.obfuscatedAccountId == accountId }
        val completed = matching.filter { it.purchaseState == Purchase.PurchaseState.PURCHASED }
        val newest = completed.maxByOrNull { it.purchaseTime }
        when {
            newest != null -> {
                if (!verifying.add(newest.purchaseToken)) return
                processing = true
                message = R.string.member_verifying
                deliver?.invoke(accountId, newest.purchaseToken)
            }
            matching.any { it.purchaseState == Purchase.PurchaseState.PENDING } -> message = R.string.member_pending
            owned.isNotEmpty() -> message = R.string.member_wrong_owner
            explicit -> message = R.string.member_none
        }
    }

    fun finishVerification(token: String) {
        if (verifying.remove(token)) {
            processing = verifying.isNotEmpty()
            if (!processing && message == R.string.member_verifying) message = null
        }
    }

    fun buy(activity: Activity) {
        val billing = client ?: return
        val item = details ?: return
        val offerToken = offer ?: return
        val id = identity ?: return
        if (processing || !billing.isReady) return
        val selected = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(item).setOfferToken(offerToken).build()
        val params = BillingFlowParams.newBuilder().setObfuscatedAccountId(id)
            .setProductDetailsParamsList(listOf(selected)).build()
        processing = true
        message = null
        val code = billing.launchBillingFlow(activity, params).responseCode
        if (code != BillingResponseCode.OK) {
            processing = false
            if (code == BillingResponseCode.ITEM_ALREADY_OWNED) restore()
            else message = R.string.member_store_failed
        }
    }

    fun disconnect() {
        val old = client
        client = null
        identity = null
        details = null
        offer = null
        price = null
        message = null
        connecting = false
        processing = false
        verifying.clear()
        deliver = null
        old?.endConnection()
    }

    companion object {
        const val PRODUCT = "lumo_plus"
        const val PLAN = "monthly"
    }
}
