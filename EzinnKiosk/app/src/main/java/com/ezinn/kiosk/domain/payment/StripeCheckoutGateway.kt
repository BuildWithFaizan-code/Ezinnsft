package com.ezinn.kiosk.domain.payment

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class StripeSessionResult(
    val ok: Boolean,
    val sessionId: String = "",
    val checkoutUrl: String = "",
    val isSimulated: Boolean = false,
    val errorMessage: String? = null
)

/**
 * Stripe Checkout Session gateway for QR-based phone payments (Apple Pay, Google Pay, Card).
 * Uses a configured Stripe Secret Key (sk_test_... / sk_live_...) persisted in SharedPreferences,
 * or falls back cleanly to an offline simulated session when no key is configured yet.
 */
class StripeCheckoutGateway(
    context: Context,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .build()
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getSecretKey(): String {
        val saved = prefs.getString(KEY_SECRET, null)?.trim()
        return if (!saved.isNullOrEmpty()) saved else DEFAULT_TEST_KEY
    }

    fun saveSecretKey(key: String) {
        prefs.edit().putString(KEY_SECRET, key.trim()).apply()
    }

    fun hasConfiguredKey(): Boolean {
        val k = getSecretKey()
        return k.startsWith("sk_test_") || k.startsWith("sk_live_") || k.startsWith("rk_")
    }

    fun keyModeLabel(): String {
        val k = getSecretKey()
        return when {
            k.startsWith("sk_live_") -> "LIVE KEY CONFIGURED"
            k.startsWith("sk_test_") -> "TEST KEY CONFIGURED"
            k.startsWith("rk_") -> "RESTRICTED KEY CONFIGURED"
            else -> "DEMO MODE (NO STRIPE KEY)"
        }
    }

    suspend fun createCheckoutSession(
        txId: String,
        description: String,
        currencyCode: String,
        amountCents: Long,
        forceSimulate: Boolean = false
    ): StripeSessionResult = withContext(Dispatchers.IO) {
        val secretKey = getSecretKey()
        if (forceSimulate || !hasConfiguredKey()) {
            val simId = "cs_sim_${txId.lowercase()}"
            return@withContext StripeSessionResult(
                ok = true,
                sessionId = simId,
                checkoutUrl = "https://checkout.stripe.com/c/pay/$simId?amount=$amountCents&currency=${currencyCode.lowercase()}",
                isSimulated = true
            )
        }

        try {
            val form = FormBody.Builder()
                .add("mode", "payment")
                .add("success_url", "https://ezinn.kiosk/stripe-success?tx=$txId")
                .add("cancel_url", "https://ezinn.kiosk/stripe-cancel?tx=$txId")
                .add("line_items[0][price_data][currency]", currencyCode.lowercase())
                .add("line_items[0][price_data][unit_amount]", amountCents.coerceAtLeast(50L).toString())
                .add("line_items[0][price_data][product_data][name]", description.ifBlank { "EZinn Hotel Stay" })
                .add("line_items[0][quantity]", "1")
                .add("metadata[tx_id]", txId)
                .build()

            val req = Request.Builder()
                .url("https://api.stripe.com/v1/checkout/sessions")
                .header("Authorization", "Bearer $secretKey")
                .post(form)
                .build()

            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(raw) }.getOrNull()
                if (!resp.isSuccessful) {
                    val errMsg = json?.optJSONObject("error")?.optString("message")
                        ?.takeIf { it.isNotBlank() }
                        ?: "Stripe HTTP ${resp.code}"
                    return@withContext StripeSessionResult(ok = false, errorMessage = errMsg)
                }
                val id = json?.optString("id").orEmpty()
                val url = json?.optString("url").orEmpty()
                if (id.isBlank() || url.isBlank()) {
                    return@withContext StripeSessionResult(ok = false, errorMessage = "Stripe returned empty session URL")
                }
                Log.i("StripeQR", "Created session=$id tx=$txId amount=$amountCents $currencyCode")
                StripeSessionResult(
                    ok = true,
                    sessionId = id,
                    checkoutUrl = url,
                    isSimulated = false
                )
            }
        } catch (e: Exception) {
            StripeSessionResult(ok = false, errorMessage = e.message ?: "Stripe network error")
        }
    }

    /**
     * Polls Stripe Checkout Session status. Returns true once payment_status == "paid".
     */
    suspend fun isSessionPaid(sessionId: String): Boolean = withContext(Dispatchers.IO) {
        if (sessionId.isBlank() || sessionId.startsWith("cs_sim_")) return@withContext false
        val secretKey = getSecretKey()
        if (!hasConfiguredKey()) return@withContext false

        return@withContext try {
            val req = Request.Builder()
                .url("https://api.stripe.com/v1/checkout/sessions/$sessionId")
                .header("Authorization", "Bearer $secretKey")
                .get()
                .build()

            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w("StripeQR", "Poll session=$sessionId HTTP ${resp.code}")
                    return@use false
                }
                val json = JSONObject(resp.body?.string().orEmpty())
                val paymentStatus = json.optString("payment_status", "")
                val status = json.optString("status", "")
                Log.i("StripeQR", "Poll session=$sessionId status=$status payment_status=$paymentStatus")
                paymentStatus.equals("paid", ignoreCase = true) ||
                    (status.equals("complete", ignoreCase = true) && paymentStatus.equals("no_payment_required", ignoreCase = true))
            }
        } catch (e: Exception) {
            Log.w("StripeQR", "Poll session=$sessionId failed: ${e.message}")
            false
        }
    }

    companion object {
        private const val PREFS_NAME = "ezinn_stripe_prefs"
        private const val KEY_SECRET = "stripe_secret_key"
        private const val DEFAULT_TEST_KEY = ""
    }
}
