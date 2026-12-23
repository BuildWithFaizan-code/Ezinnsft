package com.ezinn.kiosk.hardware.hal

import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.ezinn.kiosk.domain.cash.ChangeCalculator
import com.ezinn.kiosk.domain.model.DenominationStock
import com.ezinn.kiosk.domain.model.DeviceHealthState
import com.ezinn.kiosk.domain.model.DeviceType
import com.ezinn.kiosk.domain.model.KioskCurrency
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dual-transport ITL Spectral Payout / NV200 Cash Module Driver:
 * 1) Primary: ITL Android REST API (http://127.0.0.1:5000/api) when installed and listening.
 * 2) Direct USB Fallback: Native FTDI D2XX + ITL SSP/eSSP (VID=0x0403 PID=0x6001) via ItlSspUsbBridge.
 * Enforces strict single-currency channel inhibits (USD or EUR only).
 */
class ItlRestCashDriver(
    private val baseUrl: String = "http://127.0.0.1:5000/api/v2",
    private val username: String = "admin",
    private val password: String = "password",
    context: Context? = null
) : BaseDeviceActor(DeviceType.ITL_CASH_MODULE) {

    companion object {
        const val RECYCLER_MAX_NOTES = 80
        const val CASHBOX_MAX_NOTES = 1000
        val USD_DENOMS_CENTS = listOf(100L, 200L, 500L, 1000L, 2000L, 5000L, 10000L)
        val EUR_DENOMS_CENTS = listOf(500L, 1000L, 2000L, 5000L, 10000L, 20000L, 50000L)
    }

    private val appContext: Context? = context?.applicationContext
    private val restCallLock = Any()

    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    private val dispenseClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    private val connectClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val usbBridge: ItlSspUsbBridge? = appContext?.let { ItlSspUsbBridge(it) }

    @Volatile
    private var resolvedBaseUrl: String = baseUrl.trimEnd('/')

    @Volatile
    private var isApiV2: Boolean = baseUrl.contains("/v2", ignoreCase = true)

    @Volatile
    private var bearerToken: String? = null

    @Volatile
    private var deviceId: String? = null

    @Volatile
    private var usingDirectUsb: Boolean = false

    @Volatile
    private var activeAcceptCurrency: String? = null

    @Volatile
    private var activeInhibitSig: String? = null

    @Volatile
    private var lastRestConnectionError: String? = null

    @Volatile
    private var restOpenRetryAtMs: Long = 0L

    @Volatile
    private var restOpenFailureCount: Int = 0

    private val probeInFlight = AtomicBoolean(false)

    data class CashPollEvent(
        val type: String, // STORED | STACKED | ESCROW | REJECTED | FRAUD_ATTEMPT | DISPENSED | INCOMPLETE_PAYOUT | JAMMED | STATUS
        val currencyCode: String,
        val valueCents: Long,
        val message: String
    )

    suspend fun probeAndConnect(): Boolean {
        // Strict single-flight guard: never queue overlapping OpenConnection / probe calls.
        if (!probeInFlight.compareAndSet(false, true)) {
            return deviceId != null || (usingDirectUsb && usbBridge?.isConnected == true)
        }
        return try {
            execute {
                // Never re-authenticate/re-open SSP while the bill validator is in a live session.
                if (isBusyInTransaction || activeAcceptCurrency != null) {
                    return@execute deviceId != null || (usingDirectUsb && usbBridge?.isConnected == true)
                }
                probeAndConnectLocked()
            }
        } finally {
            probeInFlight.set(false)
        }
    }

    private fun probeAndConnectLocked(): Boolean {
        if (usingDirectUsb && usbBridge?.isConnected == true) {
            updateState(DeviceHealthState.READY, usbBridge.summaryLabel())
            return true
        }
        val restInstalled = isItlRestAppInstalled()
        try {
            var authed = authenticate()
            if (!authed && restInstalled) {
                ensureItlRestServiceStarted()
                repeat(7) {
                    if (authed) return@repeat
                    Thread.sleep(500L)
                    authed = authenticate()
                }
            }
            if (authed) {
                // Always query GetAllCashDevices FIRST (matching ITL Cash Device Manager)
                // so we adopt any already-open Spectral Payout without ever reopening or disconnecting it.
                val openDevices = getAllOpenCashDevices()
                val adoptedId = openDevices.firstOrNull()
                if (adoptedId != null) {
                    val isBrokenUnknown = adoptedId.startsWith("UNKNOWN", ignoreCase = true)
                    if (!isBrokenUnknown) {
                        // NEVER disconnect a live named device (e.g. SPECTRAL_PAYOUT-0) on a transient
                        // GetAllLevels 503 — adopt it directly and leave its SSP session intact.
                        deviceId = adoptedId
                        usingDirectUsb = false
                        restOpenFailureCount = 0
                        restOpenRetryAtMs = 0L
                        updateState(DeviceHealthState.READY, "Connected ITL Spectral Payout ($adoptedId • 80-note recycler)")
                        return true
                    }
                    // Half-initialized UNKNOWN-0 stub: StopDevice BEFORE DisconnectDevice (per ITL spec)
                    Log.w("EZinnITL", "Stopping & disconnecting uninitialized ITL stub '$adoptedId' before clean reopen")
                    postNoBody("/CashDevice/StopDevice?deviceID=$adoptedId")
                    Thread.sleep(300L)
                    postNoBody("/CashDevice/DisconnectDevice?deviceID=$adoptedId")
                    deviceId = null
                    Thread.sleep(2000L)
                }

                val existingId = deviceId
                if (existingId != null) {
                    // Device was not in GetAllCashDevices anymore; clear stale id before attempting a single clean open
                    deviceId = null
                }

                val now = System.currentTimeMillis()
                if (now < restOpenRetryAtMs) {
                    updateState(DeviceHealthState.DISCONNECTED, "ITL OpenConnection retry delayed after the last failure")
                    return false
                }
                val usbPorts = getConnectedUsbPorts()
                val port = usbPorts.firstOrNull()
                if (port == null) {
                    updateState(DeviceHealthState.DISCONNECTED, "ITL REST reports no connected USB/FTDI port")
                    return false
                }
                if (!openConnection(port)) {
                    // A failed OpenConnection can leave an UNKNOWN-0 half-open SSP
                    // session in the ITL service. Clear only that failed stub before
                    // retrying, so the next attempt does not compete with its old poller.
                    cleanupFailedRestOpen()
                    restOpenFailureCount++
                    val timedOut = lastRestConnectionError?.contains("HTTP 0", ignoreCase = true) == true
                    // Give ITL time to release the USB handle between failed attempts.
                    val initialDelaySeconds = if (timedOut) 45L else 30L
                    val retrySeconds = (initialDelaySeconds * (1L shl (restOpenFailureCount - 1).coerceAtMost(2)))
                        .coerceAtMost(120L)
                    restOpenRetryAtMs = System.currentTimeMillis() + retrySeconds * 1_000L
                    updateState(DeviceHealthState.FAULTED, lastRestConnectionError ?: "ITL OpenConnection failed on USB port $port")
                    return false
                }
                restOpenFailureCount = 0
                restOpenRetryAtMs = 0L
                usingDirectUsb = false
                updateState(DeviceHealthState.READY, "Connected ITL Spectral Payout (${deviceId ?: "REST"} • 80-note recycler)")
                return true
            }
        } catch (e: Exception) {
            Log.w("EZinnITL", "REST probe failed: ${e.javaClass.simpleName}: ${e.message}")
            if (restInstalled) {
                updateState(DeviceHealthState.DISCONNECTED, "ITL REST service starting @ 127.0.0.1:5000")
                return false
            }
        }

        if (restInstalled) {
            updateState(DeviceHealthState.DISCONNECTED, "ITL REST offline @ 127.0.0.1:5000")
            return false
        }

        val bridge = usbBridge
        if (bridge == null) {
            updateState(DeviceHealthState.DISCONNECTED, "ITL REST offline @ 127.0.0.1:5000")
            return false
        }
        val usbRes = bridge.connectAndStart()
        return usbRes.fold(
            onSuccess = { summary ->
                usingDirectUsb = true
                updateState(DeviceHealthState.READY, summary)
                true
            },
            onFailure = { err ->
                usingDirectUsb = false
                val msg = err.message ?: "ITL USB SSP unavailable"
                val state = when {
                    err is SecurityException -> DeviceHealthState.WARNING
                    msg.contains("no SSP reply", ignoreCase = true) ||
                        msg.contains("exited", ignoreCase = true) ||
                        msg.contains("not open", ignoreCase = true) -> DeviceHealthState.FAULTED
                    else -> DeviceHealthState.DISCONNECTED
                }
                updateState(state, msg)
                false
            }
        )
    }

    suspend fun startCashAcceptance(currencyCode: String, inhibitedDenomsCents: LongArray): Boolean = execute {
        // Connection discovery and OpenConnection can take many seconds. The hardware
        // watchdog owns that work; a payment tap must fail fast while it is disconnected.
        if (!usingDirectUsb && deviceId == null && usbBridge?.isConnected != true) {
            isBusyInTransaction = false
            updateState(
                DeviceHealthState.DISCONNECTED,
                "Cash acceptor is not connected yet; keep Stripe available while ITL reconnects"
            )
            return@execute false
        }
        isBusyInTransaction = true
        try {
            if (usbBridge?.isConnected == true) {
                usingDirectUsb = true
                val ok = usbBridge.startAcceptance(currencyCode, inhibitedDenomsCents)
                if (ok) {
                    updateState(DeviceHealthState.BUSY, "Accepting $currencyCode banknotes (green bezel active)")
                } else {
                    isBusyInTransaction = false
                    updateState(DeviceHealthState.FAULTED, "ITL USB SSP enable failed")
                }
                return@execute ok
            }

            val dev = deviceId ?: run {
                isBusyInTransaction = false
                updateState(DeviceHealthState.DISCONNECTED, "Cash acceptor disconnected before session start")
                return@execute false
            }
            val cur = currencyCode.uppercase()
            val inhibitSet = inhibitedDenomsCents.toSet()
            val inhibitSig = inhibitSet.sorted().joinToString(",")
            if (isBusyInTransaction && activeAcceptCurrency == cur && activeInhibitSig == inhibitSig) {
                return@execute true
            }
            val levelEntries = fetchRestLevelEntries(dev).orEmpty()
            val supportedCurrencies = levelEntries.map { it.currency }.toSet()
                .ifEmpty { setOf("USD", "EUR") }

            if (isApiV2) {
                val denomsToApply = if (levelEntries.isNotEmpty()) {
                    levelEntries.map { it.currency to it.valueCents }.distinct()
                } else {
                    buildList {
                        if ("USD" in supportedCurrencies) USD_DENOMS_CENTS.forEach { add("USD" to it) }
                        if ("EUR" in supportedCurrencies) EUR_DENOMS_CENTS.forEach { add("EUR" to it) }
                    }
                }
                for ((entryCur, valCents) in denomsToApply) {
                    val shouldInhibit = (entryCur != cur) || (valCents in inhibitSet)
                    setDenominationInhibitV2(dev, valCents, entryCur, shouldInhibit)
                }
            } else {
                val toInhibit = mutableListOf<String>()
                val toAllow = mutableListOf<String>()

                if ("USD" in supportedCurrencies) {
                    USD_DENOMS_CENTS.forEach { v ->
                        val token = "$v USD"
                        if (cur != "USD" || v in inhibitSet) toInhibit.add(token) else toAllow.add(token)
                    }
                }
                if ("EUR" in supportedCurrencies) {
                    EUR_DENOMS_CENTS.forEach { v ->
                        val token = "$v EUR"
                        if (cur != "EUR" || v in inhibitSet) toInhibit.add(token) else toAllow.add(token)
                    }
                }

                if (toInhibit.isNotEmpty()) setDenominationInhibits(dev, toInhibit, inhibit = true)
                if (toAllow.isNotEmpty()) setDenominationInhibits(dev, toAllow, inhibit = false)
            }

            // Drain stale buffered events before enabling acceptance for a new session.
            // Per ITL SDK Manual v.7 (p.35, p.45, p.92): OpenConnection already ran StartDevice;
            // NEVER call StartDevice again on an open device (it spawns a duplicate SSP thread).
            get("/CashDevice/GetDeviceStatus?deviceID=$dev")
            val acceptorStatus = postNoBody("/CashDevice/EnableAcceptor?deviceID=$dev")
            if (acceptorStatus !in 200..299) {
                isBusyInTransaction = false
                activeAcceptCurrency = null
                activeInhibitSig = null
                updateState(
                    DeviceHealthState.FAULTED,
                    "ITL did not confirm acceptor enable (EnableAcceptor=$acceptorStatus)"
                )
                return@execute false
            }
            activeAcceptCurrency = cur
            activeInhibitSig = inhibitSig
            updateState(DeviceHealthState.BUSY, "Accepting $cur banknotes")
            true
        } catch (e: Exception) {
            isBusyInTransaction = false
            updateState(DeviceHealthState.FAULTED, "ITL start failed: ${e.message}")
            false
        }
    }

    suspend fun stopCashAcceptance(): Unit = execute {
        try {
            if (usingDirectUsb && usbBridge != null) {
                usbBridge.stopAcceptance()
                updateState(DeviceHealthState.READY, "Acceptor idle (direct USB SSP)")
                return@execute
            }
            val dev = deviceId ?: return@execute
            postNoBody("/CashDevice/DisableAcceptor?deviceID=$dev")
            updateState(DeviceHealthState.READY, "Acceptor idle ($dev)")
        } catch (_: Exception) {
        } finally {
            isBusyInTransaction = false
            activeAcceptCurrency = null
            activeInhibitSig = null
        }
    }

    suspend fun pollStatusEvents(): List<CashPollEvent> = execute {
        if (usingDirectUsb && usbBridge != null) {
            return@execute usbBridge.drainEvents()
        }
        val dev = deviceId ?: return@execute emptyList()
        val resBody = get("/CashDevice/GetDeviceStatus?deviceID=$dev")?.trimStart('\uFEFF')?.trim()
            ?: return@execute emptyList()
        val out = mutableListOf<CashPollEvent>()
        try {
            val sanitized = sanitizeRestJson(resBody)
            val arr = when {
                sanitized.startsWith("[") -> JSONArray(sanitized)
                sanitized.startsWith("{") -> {
                    val root = JSONObject(sanitized)
                    root.optJSONArray("PollBuffer")
                        ?: root.optJSONArray("pollBuffer")
                        ?: root.optJSONArray("Events")
                        ?: root.optJSONArray("events")
                        ?: JSONArray()
                }
                else -> JSONArray()
            }
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val respType = obj.optStr("Type", "type")
                if (respType == "CashEventResponse") {
                    out.add(
                        CashPollEvent(
                            type = obj.optStr("EventTypeAsString", "eventTypeAsString").uppercase(),
                            currencyCode = obj.optStr("CountryCode", "countryCode").uppercase(),
                            valueCents = obj.optLong("Value", obj.optLong("value", 0L)),
                            message = obj.optStr("Message", "message")
                        )
                    )
                } else if (respType == "DeviceStatusResponse") {
                    val st = obj.optStr("StateAsString", "stateAsString").uppercase()
                    val mappedType = if (st == "REJECTED") "REJECTED" else "STATUS:$st"
                    out.add(
                        CashPollEvent(
                            type = mappedType,
                            currencyCode = obj.optStr("CountryCode", "countryCode").uppercase(),
                            valueCents = obj.optLong("Value", obj.optLong("value", 0L)),
                            message = obj.optStr("Message", "message").ifBlank { st }
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        out
    }

    @Volatile
    private var payoutEnabled: Boolean = true

    @Volatile
    private var lastRestPayoutError: String? = null

    fun setPayoutEnabled(enabled: Boolean) {
        payoutEnabled = enabled
        usbBridge?.setPayoutEnabled(enabled)
        if (!usingDirectUsb) {
            val dev = deviceId ?: return
            runCatching {
                if (enabled) enablePayoutDevice(dev)
                else disablePayoutDevice(dev)
            }
        }
    }

    fun lastPayoutError(): String? =
        if (usingDirectUsb) usbBridge?.lastPayoutError() else lastRestPayoutError

    suspend fun dispenseAmount(currencyCode: String, targetCents: Long): Boolean =
        dispenseCashCents(currencyCode, targetCents) >= targetCents

    data class RestLevelEntry(
        val currency: String,
        val valueCents: Long,
        val storedInPayout: Int,
        val storedInCashbox: Int,
        val acceptRoute: String
    )

    suspend fun dispenseCashCents(currencyCode: String, targetCents: Long): Long = execute {
        lastRestPayoutError = null
        val cur = currencyCode.uppercase()
        if (targetCents <= 0L) return@execute 0L
        if (!payoutEnabled) {
            lastRestPayoutError = "Cash payout disabled in kiosk settings"
            return@execute 0L
        }
        val kioskCur = if (cur == "EUR") KioskCurrency.EUR else KioskCurrency.USD
        if (usingDirectUsb && usbBridge != null) {
            val usbLevels = usbBridge.getAllLevels()
            val payableTarget = resolvePayableTarget(
                cur = cur,
                kioskCur = kioskCur,
                targetCents = targetCents,
                supportedCurrencies = usbLevels.keys.map { it.substringBefore('_') }.toSet(),
                payoutCountsByDenom = usbLevels.filterKeys { it.startsWith("${cur}_") }
                    .mapKeys { (k, _) -> k.substringAfter('_').toLongOrNull() ?: 0L },
                cashboxTotalForCur = 0
            ) ?: return@execute 0L
            return@execute usbBridge.dispenseCashSync(cur, payableTarget)
        }
        var dev = deviceId ?: run {
            if (probeInline()) deviceId else null
        } ?: run {
            lastRestPayoutError = "ITL REST deviceId unavailable"
            return@execute 0L
        }

        // Inspect live GetAllLevels BEFORE firing DispenseValue so we never send unsupported EUR or unpayable exact amounts.
        var levelEntries = fetchRestLevelEntries(dev)
        if (levelEntries == null && probeInline()) {
            dev = deviceId ?: dev
            levelEntries = fetchRestLevelEntries(dev)
        }
        val actualTarget = if (!levelEntries.isNullOrEmpty()) {
            val payoutCounts = levelEntries
                .filter { it.currency == cur && it.valueCents > 0L }
                .associate { it.valueCents to it.storedInPayout }
            val cashboxNotesForCur = levelEntries
                .filter { it.currency == cur }
                .sumOf { it.storedInCashbox }
            resolvePayableTarget(
                cur = cur,
                kioskCur = kioskCur,
                targetCents = targetCents,
                supportedCurrencies = levelEntries.map { it.currency }.toSet(),
                payoutCountsByDenom = payoutCounts,
                cashboxTotalForCur = cashboxNotesForCur
            ) ?: return@execute 0L
        } else {
            targetCents
        }

        // Per ITL SDK Manual v.7 (p.35, p.45, p.128): NEVER call StartDevice on an already-open device.
        // Payout is already enabled via OpenConnection(EnablePayout=true); only re-enable on DISABLED retry.
        val body = JSONObject().apply {
            put("Value", actualTarget)
            put("CountryCode", cur)
        }.toString()
        var (code, respBody) = postJson("/CashDevice/DispenseValue?deviceID=$dev", body, useDispenseTimeout = true)
        if (respBody.contains("not found", ignoreCase = true) && probeInline()) {
            val freshDev = deviceId ?: dev
            val retry = postJson("/CashDevice/DispenseValue?deviceID=$freshDev", body, useDispenseTimeout = true)
            code = retry.first
            respBody = retry.second
        } else if (code !in 200..299 &&
            (respBody.contains("BUSY", ignoreCase = true) || respBody.contains("DISABLED", ignoreCase = true))
        ) {
            enablePayoutDevice(dev)
            Thread.sleep(400L)
            val retry = postJson("/CashDevice/DispenseValue?deviceID=$dev", body, useDispenseTimeout = true)
            code = retry.first
            respBody = retry.second
        }

        if (code !in 200..299) {
            lastRestPayoutError = formatDispenseFailure(respBody, "REST DispenseValue HTTP $code")
            return@execute 0L
        }
        val trimmed = respBody.trimStart('\uFEFF').trim()
        if (trimmed.startsWith("{")) {
            val j = runCatching { JSONObject(sanitizeRestJson(trimmed)) }.getOrNull()
            if (j != null) {
                val dispenseResult = j.optStr("DispenseResult", "dispenseResult").uppercase()
                if (dispenseResult == "ERROR" || dispenseResult == "FAIL" || dispenseResult == "FAILED") {
                    lastRestPayoutError = formatDispenseFailure(trimmed, "ITL Payout $dispenseResult")
                    return@execute 0L
                }
                val paid = j.optLong("ValuePaid", j.optLong("valuePaid", j.optLong("Dispensed", -1L)))
                if (paid >= 0L) return@execute paid
                if (j.has("Success") && !j.optBoolean("Success", true)) {
                    lastRestPayoutError = j.optString("Message", j.optString("Error", trimmed.take(120)))
                    return@execute 0L
                }
            }
        }
        if (trimmed.contains("ERROR", ignoreCase = true) || trimmed.contains("NOT_ENOUGH_VALUE", ignoreCase = true)) {
            lastRestPayoutError = trimmed.take(120)
            return@execute 0L
        }
        actualTarget
    }

    /**
     * Queries ITL Spectral Payout /CashDevice/GetAllLevels or USB SSPDevice levels so local recycler stays synced.
     */
    suspend fun getAllLevels(): Map<String, Int> = execute {
        if (usingDirectUsb && usbBridge != null) {
            return@execute usbBridge.getAllLevels()
        }
        val dev = deviceId ?: return@execute emptyMap()
        val entries = fetchRestLevelEntries(dev) ?: return@execute emptyMap()
        val levels = linkedMapOf<String, Int>()
        for (e in entries) {
            levels["${e.currency}_${e.valueCents}"] = e.storedInPayout
        }
        levels
    }

    private fun fetchRestLevelEntries(initialDev: String): List<RestLevelEntry>? {
        val first = fetchRestLevelEntriesRaw(initialDev)
        if (first != null) return first
        if (!probeInline()) return null
        val freshDev = deviceId ?: return null
        return fetchRestLevelEntriesRaw(freshDev)
    }

    private fun resolvePayableTarget(
        cur: String,
        kioskCur: KioskCurrency,
        targetCents: Long,
        supportedCurrencies: Set<String>,
        payoutCountsByDenom: Map<Long, Int>,
        cashboxTotalForCur: Int
    ): Long? {
        if (supportedCurrencies.isNotEmpty() && cur !in supportedCurrencies) {
            lastRestPayoutError = "ITL hardware dataset supports ${supportedCurrencies.joinToString("/")} only (not $cur)"
            return null
        }
        val stock = payoutCountsByDenom.entries
            .filter { it.key > 0L && it.value > 0 }
            .map { (denom, count) ->
                DenominationStock(
                    currency = kioskCur,
                    valueCents = denom,
                    recyclerCount = count,
                    cashboxCount = 0
                )
            }
        if (stock.isEmpty()) {
            lastRestPayoutError = if (cashboxTotalForCur > 0) {
                "ITL payout recycler empty for $cur ($cashboxTotalForCur stacked in cashbox cannot be dispensed)"
            } else {
                "ITL payout recycler holds 0 $cur notes"
            }
            return null
        }
        val maxPlan = ChangeCalculator.solveMaxPayablePlan(targetCents, stock)
        if (maxPlan.totalCents <= 0L) {
            val availDesc = stock.sortedBy { it.valueCents }
                .joinToString(", ") { "${kioskCur.formatCents(it.valueCents)}x${it.recyclerCount}" }
            lastRestPayoutError = "ITL payout notes ($availDesc) cannot pay ${kioskCur.formatCents(targetCents)} — using Front Desk Voucher"
            return null
        }
        if (maxPlan.totalCents < targetCents) {
            lastRestPayoutError = "Partial payout ${kioskCur.formatCents(maxPlan.totalCents)} of ${kioskCur.formatCents(targetCents)} from available notes"
        }
        return maxPlan.totalCents
    }

    private fun formatDispenseFailure(respBody: String, fallback: String): String {
        val clean = sanitizeRestJson(respBody.trimStart('\uFEFF').trim())
        val j = runCatching { JSONObject(clean) }.getOrNull()
        val reason = j?.optStr("Reason", "reason").orEmpty().ifBlank { clean.take(80) }
        return when (reason.uppercase()) {
            "CANNOT_PAY_EXACT_AMOUNT" -> "Recycler cannot form exact note combination for requested amount"
            "NOT_ENOUGH_VALUE" -> "Not enough stored notes in ITL payout recycler"
            "INVALID_INPUT" -> "Requested currency/amount not supported by ITL validator dataset"
            "DEVICE_BUSY", "BUSY" -> "ITL payout device busy"
            "DEVICE_DISABLED", "DISABLED" -> "ITL payout device disabled"
            else -> "$fallback: $reason"
        }
    }

    override fun shutdown() {
        val openDev = deviceId
        if (!usingDirectUsb && !openDev.isNullOrBlank()) {
            // Keep the ITL REST session alive across app restarts (only disable acceptance)
            // so we never wedge com.itl.Android_REST_API with DisconnectDevice.
            runCatching { postNoBody("/CashDevice/DisableAcceptor?deviceID=$openDev") }
            deviceId = null
        }
        usbBridge?.disconnect()
        super.shutdown()
    }

    private fun isItlRestAppInstalled(): Boolean {
        val pm = appContext?.packageManager ?: return false
        return runCatching {
            @Suppress("DEPRECATION")
            pm.getPackageInfo("com.itl.Android_REST_API", 0)
            true
        }.getOrDefault(false)
    }

    private fun ensureItlRestServiceStarted() {
        val ctx = appContext ?: return
        runCatching {
            val svcIntent = Intent("com.itl.START_SERVER_SERVICE").apply {
                setClassName("com.itl.Android_REST_API", "com.itl.Android_REST_API.ServerService")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(svcIntent)
            } else {
                ctx.startService(svcIntent)
            }
        }
    }

    private fun fetchRestLevelEntriesRaw(dev: String): List<RestLevelEntry>? {
        val resBody = get("/CashDevice/GetAllLevels?deviceID=$dev")?.trimStart('\uFEFF')?.trim() ?: return null
        if (resBody.contains("not found", ignoreCase = true) || resBody.contains("Error", ignoreCase = true)) {
            return null
        }
        val sanitized = sanitizeRestJson(resBody)
        val arr = when {
            sanitized.startsWith("[") -> JSONArray(sanitized)
            sanitized.startsWith("{") -> {
                val root = JSONObject(sanitized)
                root.optJSONArray("AllLevels") ?: root.optJSONArray("levels") ?: root.optJSONArray("Levels") ?: JSONArray()
            }
            else -> JSONArray()
        }
        val result = mutableListOf<RestLevelEntry>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val country = obj.optStr("CountryCode", "countryCode").uppercase()
            val value = obj.optLong("Value", obj.optLong("value", 0L))
            val stored = obj.optInt(
                "StoredInPayout",
                obj.optInt("Stored", obj.optInt("stored", obj.optInt("storedInPayout", obj.optInt("level", 0))))
            )
            val cashbox = obj.optInt("StoredInCashbox", obj.optInt("storedInCashbox", 0))
            val route = obj.optStr("AcceptRoute", "acceptRoute").uppercase()
            if (country.isNotBlank() && value > 0L) {
                result.add(RestLevelEntry(country, value, stored, cashbox, route))
            }
        }
        return result
    }

    private fun probeInline(): Boolean {
        return try {
            if (!authenticate()) return false
            val openDevices = getAllOpenCashDevices()
            val adopted = openDevices.firstOrNull()
            if (adopted != null) {
                if (!adopted.startsWith("UNKNOWN", ignoreCase = true)) {
                    deviceId = adopted
                    return true
                }
                postNoBody("/CashDevice/StopDevice?deviceID=$adopted")
                Thread.sleep(300L)
                postNoBody("/CashDevice/DisconnectDevice?deviceID=$adopted")
                Thread.sleep(2000L)
            }
            deviceId = null
            val port = getConnectedUsbPorts().firstOrNull() ?: return false
            openConnection(port)
        } catch (_: Exception) {
            false
        }
    }

    private fun authenticate(): Boolean = synchronized(restCallLock) {
        val body = JSONObject().apply {
            put("Username", username)
            put("Password", password)
        }.toString()
        val rootBase = baseUrl.trimEnd('/').removeSuffix("/v2")
        val candidates = listOf(
            "$rootBase/v2" to true,
            rootBase to false
        )
        for ((candidateBase, v2Flag) in candidates) {
            val req = Request.Builder()
                .url("$candidateBase/Users/Authenticate")
                .post(body.toRequestBody(jsonMedia))
                .build()
            val ok = try {
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use false
                    val text = resp.body?.string().orEmpty().trimStart('\uFEFF').trim()
                    val parsed = try {
                        val j = JSONObject(text)
                        j.optString("token").ifEmpty { j.optString("jwtToken") }
                    } catch (_: Exception) {
                        text.removeSurrounding("\"")
                    }
                    if (parsed.isNotBlank()) {
                        bearerToken = parsed
                        resolvedBaseUrl = candidateBase
                        isApiV2 = v2Flag
                        true
                    } else false
                }
            } catch (_: Exception) {
                false
            }
            if (ok) return@synchronized true
        }
        false
    }

    private fun getAllOpenCashDevices(): List<String> {
        val body = get("/CashDevice/GetAllCashDevices")?.trimStart('\uFEFF')?.trim() ?: return emptyList()
        if (body.isBlank() || body == "[]") return emptyList()
        return try {
            val sanitized = sanitizeRestJson(body)
            val arr = if (sanitized.startsWith("[")) JSONArray(sanitized) else return emptyList()
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.optJSONObject(i)
                val id = if (obj != null) {
                    obj.optStr("DeviceID", "deviceID").ifEmpty { obj.optStr("DeviceId", "deviceId") }
                } else {
                    arr.optString(i).trim()
                }
                id.takeIf { it.isNotBlank() && it != "null" }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun cleanupFailedRestOpen() {
        val failedStubs = getAllOpenCashDevices()
            .filter { it.startsWith("UNKNOWN", ignoreCase = true) }
        for (stubId in failedStubs) {
            Log.w("EZinnITL", "Releasing failed ITL open stub '$stubId' before retry")
            postNoBody("/CashDevice/StopDevice?deviceID=$stubId")
            Thread.sleep(300L)
            postNoBody("/CashDevice/DisconnectDevice?deviceID=$stubId")
            Thread.sleep(500L)
        }
    }

    private fun getConnectedUsbPorts(): List<Int> {
        val body = get("/CashDevice/GetConnectedUSBDevices")?.trimStart('\uFEFF') ?: return emptyList()
        return try {
            val arr = JSONArray(body)
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.optJSONObject(i)
                if (obj != null && obj.has("Port")) {
                    obj.optInt("Port", i)
                } else {
                    Regex("\\d+").find(arr.optString(i))?.value?.toIntOrNull() ?: i
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun openConnection(comPortIndex: Int): Boolean {
        lastRestConnectionError = null
        // Exact ITL SDK Package Manual v.7 OpenConnection contract (p.15, p.35-37):
        // Includes InitialiseDevice -> OpenDevice -> ConnectDevice -> StartDevice automatically.
        // Do NOT call StartDevice again afterwards.
        val payload = JSONObject().apply {
            put("ComPort", comPortIndex)
            put("SspAddress", 0)
            put("SetRoutes", JSONArray().apply {
                listOf("100 USD", "500 USD", "1000 USD", "2000 USD", "5000 USD", "10000 USD").forEach { denom ->
                    put(JSONObject().apply {
                        put("Denomination", denom)
                        put("Route", 7) // 7 = Payout (Manual v.7 p.36)
                    })
                }
            })
            put("EnableAcceptor", true)
            put("EnableAutoAcceptEscrow", true)
            put("EnablePayout", true)
        }.toString()
        val token = bearerToken ?: return false
        val req = Request.Builder()
            .url("$resolvedBaseUrl/CashDevice/OpenConnection")
            .addHeader("Authorization", "Bearer $token")
            .post(payload.toRequestBody(jsonMedia))
            .build()
        val (code, body) = synchronized(restCallLock) {
            try {
                connectClient.newCall(req).execute().use { resp ->
                    resp.code to (resp.body?.string().orEmpty())
                }
            } catch (e: Exception) {
                0 to (e.message ?: "timeout")
            }
        }
        if (code !in 200..299) {
            lastRestConnectionError = "ITL OpenConnection HTTP $code: ${body.replace('\n', ' ').take(400)}"
            Log.w("EZinnITL", lastRestConnectionError!!)
            return false
        }
        val cleanBody = sanitizeRestJson(body.trimStart('\uFEFF'))
        deviceId = runCatching {
            JSONObject(cleanBody).optStr("DeviceID", "deviceID").ifEmpty { null }
        }.getOrNull() ?: Regex("\"DeviceID\"\\s*:\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
            .find(body)?.groupValues?.getOrNull(1)
        deviceId?.let { dev ->
            // Keep acceptor disabled while idle; per Manual v.7 p.94, DisableAcceptor leaves
            // the payout module enabled and ready to dispense.
            postNoBody("/CashDevice/DisableAcceptor?deviceID=$dev")
        }
        return deviceId != null
    }

    private fun sanitizeRestJson(raw: String): String {
        val sb = StringBuilder(raw.length)
        var inString = false
        var escaped = false
        for (ch in raw) {
            if (escaped) {
                sb.append(ch)
                escaped = false
                continue
            }
            when (ch) {
                '\\' -> {
                    sb.append(ch)
                    escaped = true
                }
                '"' -> {
                    sb.append(ch)
                    inString = !inString
                }
                '\n' -> sb.append(if (inString) "\\n" else ' ')
                '\r' -> if (!inString) sb.append(' ')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun ensurePayoutRoutesForLevels(dev: String, currencyCode: String, levelEntries: List<RestLevelEntry>) {
        if (!payoutEnabled) return
        val cur = currencyCode.uppercase()
        if (levelEntries.isNotEmpty()) {
            val supportedForCur = levelEntries.filter { it.currency == cur && it.valueCents != 200L }
            for (entry in supportedForCur) {
                if (entry.acceptRoute != "PAYOUT") {
                    val routeBody = JSONObject().apply {
                        put("Value", entry.valueCents)
                        put("CountryCode", cur)
                        put("Route", 1) // 1 = RECYCLER / Smart Payout (Manual v.7 p.117)
                    }.toString()
                    postJson("/CashDevice/SetDenominationRoute?deviceID=$dev", routeBody)
                }
            }
            return
        }
        ensurePayoutRoutes(dev, cur)
    }

    private fun ensurePayoutRoutes(dev: String, currencyCode: String) {
        val denoms = when (currencyCode.uppercase()) {
            "EUR" -> listOf(500L, 1000L, 2000L, 5000L, 10000L)
            else -> listOf(100L, 500L, 1000L, 2000L, 5000L, 10000L)
        }
        for (v in denoms) {
            val routeBody = JSONObject().apply {
                put("Value", v)
                put("CountryCode", currencyCode.uppercase())
                put("Route", 1) // 1 = RECYCLER / Smart Payout (Manual v.7 p.117)
            }.toString()
            postJson("/CashDevice/SetDenominationRoute?deviceID=$dev", routeBody)
        }
    }

    private fun JSONObject.optStr(pascalKey: String, camelKey: String): String =
        optString(pascalKey).ifEmpty { optString(camelKey) }

    private fun enablePayoutDevice(dev: String) {
        if (isApiV2) {
            // Exact Android REST API v2.1.0.0 contract (verified from ITL Cash Device Manager):
            // POST /api/v2/CashDevice/EnablePayout?deviceID=... with JSON body 0
            postJson("/CashDevice/EnablePayout?deviceID=$dev", "0")
        } else {
            postNoBody("/CashDevice/EnablePayoutDevice?deviceID=$dev")
        }
    }

    private fun disablePayoutDevice(dev: String) {
        if (isApiV2) {
            postNoBody("/CashDevice/DisablePayout?deviceID=$dev")
        } else {
            postNoBody("/CashDevice/DisablePayoutDevice?deviceID=$dev")
        }
    }

    private fun setDenominationInhibitV2(dev: String, valueCents: Long, currencyCode: String, inhibit: Boolean) {
        val body = JSONObject().apply {
            put("Value", valueCents)
            put("CountryCode", currencyCode.uppercase())
            put("Inhibit", inhibit)
        }.toString()
        postJson("/CashDevice/SetDenominationInhibit?deviceID=$dev", body)
    }

    private fun setDenominationInhibits(dev: String, denoms: List<String>, inhibit: Boolean) {
        val body = JSONObject().apply {
            put("ValueCountryCodes", JSONArray(denoms))
            put("Inhibit", inhibit)
        }.toString()
        postJson("/CashDevice/SetDenominationInhibits?deviceID=$dev", body)
    }

    private fun get(path: String): String? = synchronized(restCallLock) {
        val token = bearerToken ?: return@synchronized null
        val req = Request.Builder()
            .url("$resolvedBaseUrl$path")
            .addHeader("Authorization", "Bearer $token")
            .get()
            .build()
        try {
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    Log.w("EZinnITL", "GET $path -> HTTP ${resp.code}: ${body.replace('\n', ' ').take(400)}")
                    null
                } else body
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun postJson(path: String, json: String, useDispenseTimeout: Boolean = false): Pair<Int, String> = synchronized(restCallLock) {
        val token = bearerToken ?: return@synchronized 401 to ""
        val req = Request.Builder()
            .url("$resolvedBaseUrl$path")
            .addHeader("Authorization", "Bearer $token")
            .post(json.toRequestBody(jsonMedia))
            .build()
        val http = if (useDispenseTimeout) dispenseClient else client
        try {
            http.newCall(req).execute().use { resp ->
                val responseBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    Log.w("EZinnITL", "POST $path -> HTTP ${resp.code}: ${responseBody.replace('\n', ' ').take(400)}")
                }
                resp.code to responseBody
            }
        } catch (e: Exception) {
            0 to (e.message ?: "connection error")
        }
    }

    private fun postNoBody(path: String): Int = synchronized(restCallLock) {
        val token = bearerToken ?: return@synchronized 401
        val req = Request.Builder()
            .url("$resolvedBaseUrl$path")
            .addHeader("Authorization", "Bearer $token")
            .post("".toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            .build()
        try {
            client.newCall(req).execute().use { resp ->
                val responseBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    Log.w("EZinnITL", "POST $path -> HTTP ${resp.code}: ${responseBody.replace('\n', ' ').take(400)}")
                }
                resp.code
            }
        } catch (_: Exception) {
            0
        }
    }
}
