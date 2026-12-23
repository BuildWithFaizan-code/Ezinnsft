package com.ezinn.kiosk.hardware.hal

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import dalvik.system.InMemoryDexClassLoader
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.roundToLong

/**
 * Direct FTDI USB SSP/eSSP Bridge loaded from ITL's official pure-Java SDK dex (assets/itl_ssp_sdk.dex).
 * Drives ITL Spectral Payout / NV200 directly over VID=0x0403 PID=0x6001 when localhost:5000 REST APK is absent.
 */
class ItlSspUsbBridge(private val context: Context) {

    companion object {
        private const val TAG = "EZinnItlUsb"
        private const val FTDI_VID = 0x0403
        private const val ACTION_USB_PERMISSION = "com.ezinn.kiosk.ITL_USB_PERMISSION"
        private const val DEFAULT_ESSP_KEY = 0x0123456701234567L

        @Volatile
        private var cachedLoader: ClassLoader? = null

        @Synchronized
        private fun getSdkLoader(context: Context): ClassLoader? {
            cachedLoader?.let { return it }
            return try {
                val bytes = context.assets.open("itl_ssp_sdk.dex").use { it.readBytes() }
                val loader = InMemoryDexClassLoader(ByteBuffer.wrap(bytes), context.classLoader)
                cachedLoader = loader
                loader
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to load itl_ssp_sdk.dex: ${t.message}")
                null
            }
        }
    }

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
    private val eventQueue = ConcurrentLinkedQueue<ItlRestCashDriver.CashPollEvent>()

    @Volatile
    private var d2xxManager: Any? = null

    @Volatile
    private var ftDev: Any? = null

    @Volatile
    private var ssp: Any? = null

    @Volatile
    private var sspDevice: Any? = null

    @Volatile
    private var ioThread: Thread? = null

    @Volatile
    private var running = false

    @Volatile
    private var setupComplete = false

    @Volatile
    private var allowedCurrency: String = "USD"

    @Volatile
    private var inhibitedDenoms: Set<Long> = emptySet()

    @Volatile
    private var acceptorWanted: Boolean = false

    @Volatile
    private var payoutEnabled: Boolean = true

    @Volatile
    private var payoutLatch: CompletableFuture<Long>? = null

    @Volatile
    private var payoutLastError: String? = null

    @Volatile
    private var lastSummary: String = "Disconnected"

    @Volatile
    private var permissionRequestedForId: Int = -1

    fun lastPayoutError(): String? = payoutLastError

    val isConnected: Boolean
        get() = running && setupComplete && ftDev != null && ssp != null

    val isSetupReady: Boolean
        get() = isConnected && setupComplete

    fun summaryLabel(): String = lastSummary

    fun findFtdiDevice(): UsbDevice? =
        usbManager?.deviceList?.values?.firstOrNull { it.vendorId == FTDI_VID }

    fun hasUsbPermission(dev: UsbDevice): Boolean = usbManager?.hasPermission(dev) == true

    fun requestUsbPermissionOnce(dev: UsbDevice) {
        val usb = usbManager ?: return
        if (permissionRequestedForId == dev.deviceId) return
        permissionRequestedForId = dev.deviceId
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(
            context,
            4103,
            Intent(ACTION_USB_PERMISSION).setPackage(context.packageName),
            flags
        )
        try {
            usb.requestPermission(dev, pi)
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun connectAndStart(): Result<String> {
        if (isConnected) {
            return Result.success(lastSummary)
        }
        val usb = usbManager ?: return Result.failure(IllegalStateException("UsbManager unavailable"))
        val ftdiDev = findFtdiDevice()
            ?: return Result.failure(IllegalStateException("No FTDI USB (0403:*) cash interface detected"))
        if (!usb.hasPermission(ftdiDev)) {
            requestUsbPermissionOnce(ftdiDev)
            return Result.failure(SecurityException("USB permission pending for ITL FTDI (${ftdiDev.deviceName})"))
        }

        val loader = getSdkLoader(context)
            ?: return Result.failure(IllegalStateException("itl_ssp_sdk.dex missing"))

        return try {
            val d2xxCls = loader.loadClass("com.ftdi.j2xx.D2xxManager")
            val ftDevCls = loader.loadClass("com.ftdi.j2xx.FT_Device")
            val sspCls = loader.loadClass("device.itl.sspcoms.SSPSystem")

            val d2xx = d2xxManager ?: d2xxCls.getMethod("getInstance", Context::class.java).invoke(null, context)
            d2xxManager = d2xx

            val devCount = d2xxCls.getMethod("createDeviceInfoList", Context::class.java).invoke(d2xx, context) as Int
            if (devCount <= 0) {
                return Result.failure(IllegalStateException("FTDI D2XX found 0 devices"))
            }

            // Pick FTDI device matching VID=0403 / PID=6001 directly via openByUsbDevice, fallback openByIndex(0)
            val openedFt = d2xxCls.getMethod("openByUsbDevice", Context::class.java, UsbDevice::class.java)
                .invoke(d2xx, context, ftdiDev)
                ?: d2xxCls.getMethod("openByIndex", Context::class.java, Int::class.javaPrimitiveType)
                    .invoke(d2xx, context, 0)
                ?: return Result.failure(IllegalStateException("D2xx openByUsbDevice/openByIndex returned null"))

            val isOpen = ftDevCls.getMethod("isOpen").invoke(openedFt) as Boolean
            if (!isOpen) {
                return Result.failure(IllegalStateException("FTDI handle not open"))
            }

            // Initial ITL UART config: 9600 8N2 + purge TX|RX + start reader
            applyUartConfig(ftDevCls, openedFt, 9600, 8.toByte(), 2.toByte(), 0.toByte(), 0.toByte())
            ftDevCls.getMethod("purge", Byte::class.javaPrimitiveType).invoke(openedFt, 3.toByte())
            ftDevCls.getMethod("restartInTask").invoke(openedFt)

            val sspInst = sspCls.getConstructor().newInstance()
            attachListeners(loader, sspCls, sspInst)
            sspCls.getMethod("SetAddress", Int::class.javaPrimitiveType).invoke(sspInst, 0)
            sspCls.getMethod("EscrowMode", Boolean::class.javaPrimitiveType).invoke(sspInst, false)
            sspCls.getMethod("SetESSPMode", Boolean::class.javaPrimitiveType, Long::class.javaPrimitiveType)
                .invoke(sspInst, true, DEFAULT_ESSP_KEY)

            ftDev = openedFt
            ssp = sspInst
            setupComplete = false
            running = true
            lastSummary = "Connecting ITL SSP over FTDI USB (${ftdiDev.deviceName})"
            startIoThread(loader, ftDevCls, sspCls, openedFt, sspInst)

            // Wait up to 4.5s for SSP encryption handshake + OnNewDeviceSetup callback
            val deadline = System.currentTimeMillis() + 4500L
            while (!setupComplete && running && System.currentTimeMillis() < deadline) {
                Thread.sleep(100)
            }
            if (setupComplete) {
                Result.success(lastSummary)
            } else {
                val msg = "ITL Spectral no SSP reply on ${ftdiDev.deviceName} (0403:6001) — check 24V power, door switch & SSP cable"
                lastSummary = msg
                disconnect()
                Result.failure(IllegalStateException(msg))
            }
        } catch (t: Throwable) {
            var root: Throwable = t
            while (root is InvocationTargetException && root.cause != null) {
                root = root.cause!!
            }
            Log.e(TAG, "ITL USB connect failed: ${root.javaClass.simpleName}: ${root.message}", root)
            disconnect()
            Result.failure(IllegalStateException("${root.javaClass.simpleName}: ${root.message ?: "unknown"}", root))
        }
    }

    fun setPayoutEnabled(enabled: Boolean) {
        payoutEnabled = enabled
        val sspInst = ssp ?: return
        if (!running || !setupComplete) return
        try {
            applyChannelInhibitsAndEscrow(sspInst, allowedCurrency, inhibitedDenoms, escrowMode = false)
            if (enabled || acceptorWanted) {
                sspInst.javaClass.getMethod("EnableDevice").invoke(sspInst)
            } else {
                sspInst.javaClass.getMethod("DisableDevice").invoke(sspInst)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "setPayoutEnabled($enabled) warning: ${t.message}")
        }
    }

    fun startAcceptance(currencyCode: String, inhibitedCents: LongArray): Boolean {
        val sspInst = ssp ?: return false
        if (!running || !setupComplete) return false
        allowedCurrency = currencyCode
        inhibitedDenoms = inhibitedCents.toSet()
        acceptorWanted = true
        return try {
            applyChannelInhibitsAndEscrow(sspInst, currencyCode, inhibitedDenoms, escrowMode = false)
            sspInst.javaClass.getMethod("EnableDevice").invoke(sspInst)
            true
        } catch (t: Throwable) {
            Log.e(TAG, "startAcceptance error: ${t.message}")
            false
        }
    }

    fun stopAcceptance() {
        acceptorWanted = false
        val sspInst = ssp ?: return
        try {
            applyChannelInhibitsAndEscrow(sspInst, allowedCurrency, inhibitedDenoms, escrowMode = false)
            if (!payoutEnabled) {
                sspInst.javaClass.getMethod("DisableDevice").invoke(sspInst)
            }
        } catch (_: Throwable) {
        }
    }

    fun dispenseAmount(currencyCode: String, targetCents: Long): Boolean =
        dispenseCashSync(currencyCode, targetCents) >= targetCents

    /**
     * Triggers an eSSP PayoutAmount in cents (matching SSPDevice.SetBillSetupData scaling),
     * awaits SSPPayoutEvent completion up to 20s, and returns exact cents dispensed.
     */
    @Synchronized
    fun dispenseCashSync(currencyCode: String, targetCents: Long): Long {
        payoutLastError = null
        if (targetCents <= 0L) return 0L
        if (!payoutEnabled) {
            payoutLastError = "Cash payout is disabled in kiosk settings"
            return 0L
        }
        if (!isConnected) {
            val conn = connectAndStart()
            if (conn.isFailure) {
                payoutLastError = conn.exceptionOrNull()?.message ?: "ITL USB not connected"
                return 0L
            }
        }
        val loader = cachedLoader ?: return 0L
        val sspInst = ssp ?: return 0L

        return try {
            allowedCurrency = currencyCode.uppercase()
            // Keep bill acceptance inhibited if user isn't actively in a cash-in session, while keeping payout armed
            applyChannelInhibitsAndEscrow(sspInst, allowedCurrency, inhibitedDenoms, escrowMode = false)
            sspInst.javaClass.getMethod("EnableDevice").invoke(sspInst)
            Thread.sleep(150)

            val latch = CompletableFuture<Long>()
            payoutLatch = latch

            val curCls = loader.loadClass("device.itl.sspcoms.ItlCurrency")
            val cur = curCls.getConstructor().newInstance()
            curCls.getField("country").set(cur, allowedCurrency)
            curCls.getField("value").setInt(cur, targetCents.toInt())
            curCls.getField("realvalue").setDouble(cur, targetCents / 100.0)
            sspInst.javaClass.getMethod("PayoutAmount", curCls).invoke(sspInst, cur)

            val paidCents = runCatching { latch.get(20L, TimeUnit.SECONDS) }
                .onFailure {
                    payoutLastError = "ITL payout timeout waiting for Spectral Payout (${it.javaClass.simpleName})"
                }
                .getOrDefault(0L)
            payoutLatch = null
            paidCents.coerceAtLeast(0L)
        } catch (t: Throwable) {
            payoutLatch = null
            payoutLastError = t.message ?: t.javaClass.simpleName
            Log.e(TAG, "dispenseCashSync error: ${payoutLastError}", t)
            0L
        }
    }

    fun getAllLevels(): Map<String, Int> {
        val dev = sspDevice ?: return emptyMap()
        return try {
            @Suppress("UNCHECKED_CAST")
            val list = dev.javaClass.getField("currency").get(dev) as? ArrayList<Any> ?: return emptyMap()
            val out = linkedMapOf<String, Int>()
            for (item in list) {
                val c = item.javaClass
                val country = (c.getField("country").get(item) as? String).orEmpty().uppercase()
                val cents = c.getField("value").getInt(item).toLong()
                val stored = runCatching { c.getField("storedLevel").getInt(item) }.getOrDefault(0)
                val fallbackLevel = runCatching { c.getField("level").getInt(item) }.getOrDefault(0)
                val count = if (stored > 0) stored else fallbackLevel
                if (country.isNotBlank() && cents > 0L) {
                    out["${country}_$cents"] = count
                }
            }
            out
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    fun drainEvents(): List<ItlRestCashDriver.CashPollEvent> {
        val out = mutableListOf<ItlRestCashDriver.CashPollEvent>()
        while (true) {
            val ev = eventQueue.poll() ?: break
            out.add(ev)
        }
        return out
    }

    @Synchronized
    fun disconnect() {
        running = false
        setupComplete = false
        try {
            ssp?.let { it.javaClass.getMethod("Close").invoke(it) }
        } catch (_: Throwable) {
        }
        try {
            ioThread?.interrupt()
        } catch (_: Throwable) {
        }
        try {
            ftDev?.let { it.javaClass.getMethod("close").invoke(it) }
        } catch (_: Throwable) {
        }
        ssp = null
        sspDevice = null
        ftDev = null
        ioThread = null
        lastSummary = "Disconnected"
    }

    private fun applyChannelInhibitsAndEscrow(
        sspInst: Any,
        currencyCode: String,
        inhibitSet: Set<Long>,
        escrowMode: Boolean
    ) {
        sspInst.javaClass.getMethod("EscrowMode", Boolean::class.javaPrimitiveType).invoke(sspInst, escrowMode)
        val dev = sspDevice ?: return
        val loader = cachedLoader ?: return
        @Suppress("UNCHECKED_CAST")
        val list = dev.javaClass.getField("currency").get(dev) as? ArrayList<Any> ?: return
        val routeCls = runCatching { loader.loadClass("device.itl.sspcoms.PayoutRoute") }.getOrNull()
        val payoutStore = runCatching { routeCls?.getField("PayoutStore")?.get(null) }.getOrNull()
        val curCls = runCatching { loader.loadClass("device.itl.sspcoms.ItlCurrency") }.getOrNull()
        val mSetRoute = if (curCls != null && routeCls != null) {
            runCatching { sspInst.javaClass.getMethod("SetPayoutRoute", curCls, routeCls) }.getOrNull()
        } else null

        var queuedRoutes = 0
        for (item in list) {
            val c = item.javaClass
            val country = (c.getField("country").get(item) as? String).orEmpty().uppercase()
            val cents = c.getField("value").getInt(item).toLong()
            val enableAccept = acceptorWanted && (country == currencyCode.uppercase()) && (cents !in inhibitSet)
            c.getField("enabled").setBoolean(item, enableAccept)

            // Route standard payout denominations ($1..$100 / €5..€100) to PayoutStore so bills recycle & can dispense
            if (payoutEnabled && payoutStore != null && mSetRoute != null &&
                country == currencyCode.uppercase() && cents in 100L..10000L
            ) {
                val curRoute = runCatching { c.getField("route").get(item) }.getOrNull()
                if (curRoute != payoutStore) {
                    runCatching {
                        mSetRoute.invoke(sspInst, item, payoutStore)
                        queuedRoutes++
                    }
                }
            }
        }
        if (queuedRoutes > 0) {
            runCatching { sspInst.javaClass.getMethod("RunRouteQueue").invoke(sspInst) }
        }
    }

    private fun attachListeners(loader: ClassLoader, sspCls: Class<*>, sspInst: Any) {
        val setupIf = loader.loadClass("device.itl.sspcoms.DeviceSetupListener")
        val eventIf = loader.loadClass("device.itl.sspcoms.DeviceEventListener")
        val payoutIf = loader.loadClass("device.itl.sspcoms.DevicePayoutEventListener")

        val setupProxy = Proxy.newProxyInstance(loader, arrayOf(setupIf)) { _, method, args ->
            val dev = args?.firstOrNull()
            when (method.name) {
                "OnNewDeviceSetup" -> {
                    sspDevice = dev
                    setupComplete = true
                    val typeName = runCatching { dev?.javaClass?.getField("type")?.get(dev)?.toString() }.getOrNull() ?: "SSP"
                    val fw = runCatching { dev?.javaClass?.getField("shortFirmwareVersion")?.get(dev) as? String }.getOrNull().orEmpty()
                    lastSummary = "Connected ITL $typeName USB $fw (direct eSSP)".trim()
                    eventQueue.add(
                        ItlRestCashDriver.CashPollEvent("STATUS:READY", allowedCurrency, 0L, lastSummary)
                    )
                    dev?.let {
                        applyChannelInhibitsAndEscrow(sspInst, allowedCurrency, inhibitedDenoms, escrowMode = false)
                        if (acceptorWanted || payoutEnabled) {
                            runCatching { sspInst.javaClass.getMethod("EnableDevice").invoke(sspInst) }
                        }
                    }
                }
                "OnDeviceDisconnect" -> {
                    setupComplete = false
                    lastSummary = "ITL SSP disconnected"
                    eventQueue.add(
                        ItlRestCashDriver.CashPollEvent("STATUS:DISCONNECTED", allowedCurrency, 0L, lastSummary)
                    )
                }
            }
            null
        }

        val eventProxy = Proxy.newProxyInstance(loader, arrayOf(eventIf)) { _, method, args ->
            if (method.name == "OnDeviceEvent") {
                val ev = args?.firstOrNull() ?: return@newProxyInstance null
                handleSdkDeviceEvent(loader, sspInst, ev)
            }
            null
        }

        val payoutProxy = Proxy.newProxyInstance(loader, arrayOf(payoutIf)) { _, method, args ->
            if (method.name == "OnNewPayoutEvent") {
                val ev = args?.firstOrNull() ?: return@newProxyInstance null
                handleSdkPayoutEvent(ev)
            }
            null
        }

        sspCls.getMethod("setOnDeviceSetupListener", setupIf).invoke(sspInst, setupProxy)
        sspCls.getMethod("setOnEventUpdateListener", eventIf).invoke(sspInst, eventProxy)
        sspCls.getMethod("setOnPayoutEventListener", payoutIf).invoke(sspInst, payoutProxy)
    }

    private fun handleSdkDeviceEvent(loader: ClassLoader, sspInst: Any, ev: Any) {
        val c = ev.javaClass
        val rawKind = c.getField("event").get(ev)?.toString().orEmpty()
        val country = (c.getField("currency").get(ev) as? String).orEmpty().uppercase().ifBlank { allowedCurrency }
        val majorVal = c.getField("value").getDouble(ev)
        val cents = (majorVal * 100.0).roundToLong()

        val mappedType = when (rawKind) {
            "BillCredit", "BillStacked", "RefillBillCredit" -> "STACKED"
            "BillStoredInPayout" -> "STORED"
            "BillEscrow" -> {
                if (acceptorWanted && country == allowedCurrency && cents !in inhibitedDenoms) {
                    setEscrowDecision(loader, sspInst, accept = true)
                } else {
                    setEscrowDecision(loader, sspInst, accept = false)
                }
                "ESCROW"
            }
            "BillReject" -> "REJECTED"
            "BillFraud" -> "FRAUD_ATTEMPT"
            "BillJammed", "PayoutJammed" -> "JAMMED"
            "Dispensed" -> "DISPENSED"
            "IncompletePayout", "ErrorDuringPayout", "PayoutHalted" -> "INCOMPLETE_PAYOUT"
            "CashboxRemoved" -> "STATUS:CASHBOX_REMOVED"
            "CommunicationsFailure", "OutOfService" -> "STATUS:FAULTED"
            else -> "STATUS:$rawKind"
        }

        eventQueue.add(
            ItlRestCashDriver.CashPollEvent(
                type = mappedType,
                currencyCode = country,
                valueCents = cents,
                message = "$rawKind $country ${majorVal}"
            )
        )
    }

    private fun handleSdkPayoutEvent(ev: Any) {
        val c = ev.javaClass
        val rawKind = c.getField("event").get(ev)?.toString().orEmpty()
        val country = (c.getField("country").get(ev) as? String).orEmpty().uppercase().ifBlank { allowedCurrency }
        val rawValue = c.getField("value").getInt(ev).toLong()
        val realValue = runCatching { c.getField("realvalue").getDouble(ev) }.getOrDefault(0.0)
        val cents = if (rawValue > 0L) rawValue else (realValue * 100.0).roundToLong()

        when (rawKind) {
            "CashPaidOut" -> payoutLatch?.complete(cents)
            "PayoutEnded" -> if (payoutLatch?.isDone == false && cents > 0L) payoutLatch?.complete(cents)
            "IncompletePayout",
            "ErrorDuringPayout",
            "InsufficientValueInDevice",
            "PayoutRequestFail",
            "Halted",
            "PayoutJammed",
            "PayoutAmountInvalid",
            "PayoutConfigurationFail",
            "PayoutDeviceDisabled",
            "PayoutDeviceEmpty",
            "PayoutDeviceNotConnected" -> {
                payoutLastError = "$rawKind $country ($cents c)"
                payoutLatch?.complete(cents.coerceAtLeast(0L))
            }
        }

        val mapped = when (rawKind) {
            "CashPaidOut", "PayoutEnded" -> "DISPENSED"
            "CashStoreInPayout", "BillStored", "CashPaidIn" -> "STORED"
            "PayoutJammed" -> "JAMMED"
            "IncompletePayout",
            "ErrorDuringPayout",
            "InsufficientValueInDevice",
            "PayoutRequestFail",
            "Halted",
            "PayoutAmountInvalid",
            "PayoutConfigurationFail",
            "PayoutDeviceDisabled",
            "PayoutDeviceEmpty",
            "PayoutDeviceNotConnected" -> "INCOMPLETE_PAYOUT"
            else -> return
        }
        eventQueue.add(
            ItlRestCashDriver.CashPollEvent(mapped, country, cents, "$rawKind $country ($cents)")
        )
    }

    private fun setEscrowDecision(loader: ClassLoader, sspInst: Any, accept: Boolean) {
        try {
            val actionCls = loader.loadClass("device.itl.sspcoms.SSPSystem\$BillAction")
            val enumName = if (accept) "Accept" else "Reject"
            val enumVal = actionCls.getField(enumName).get(null)
            sspInst.javaClass.getMethod("SetBillEscrowAction", actionCls).invoke(sspInst, enumVal)
        } catch (_: Throwable) {
        }
    }

    private fun startIoThread(
        loader: ClassLoader,
        ftDevCls: Class<*>,
        sspCls: Class<*>,
        openedFt: Any,
        sspInst: Any
    ) {
        val wbuf = ByteArray(4096)
        val rbuf = ByteArray(256)
        val mGetNewData = sspCls.getMethod("GetNewData", ByteArray::class.java)
        val mGetDownloadState = sspCls.getMethod("GetDownloadState")
        val mSetWritten = sspCls.getMethod("SetComsBufferWritten", Boolean::class.javaPrimitiveType)
        val mGetQueueStatus = ftDevCls.getMethod("getQueueStatus")
        val mPurge = ftDevCls.getMethod("purge", Byte::class.javaPrimitiveType)
        val mWrite = ftDevCls.getMethod("write", ByteArray::class.java, Int::class.javaPrimitiveType)
        val mRead = ftDevCls.getMethod("read", ByteArray::class.java, Int::class.javaPrimitiveType)
        val mProcResp = sspCls.getMethod("ProcessResponse", ByteArray::class.java, Int::class.javaPrimitiveType)
        val mGetCfg = sspCls.getMethod("GetComsConfig")
        val cfgCls = loader.loadClass("device.itl.sspcoms.SSPComsConfig")
        val cfgStateCls = loader.loadClass("device.itl.sspcoms.SSPComsConfig\$ComsConfigChangeState")
        val stateNew = cfgStateCls.getField("ccNewConfig").get(null)
        val stateUpdated = cfgStateCls.getField("ccUpdated").get(null)
        val fCfgState = cfgCls.getField("configUpdate")
        val fBaud = cfgCls.getField("baud")
        val fDataBits = cfgCls.getField("dataBits")
        val fStopBits = cfgCls.getField("stopBits")
        val fParity = cfgCls.getField("parity")
        val fFlow = cfgCls.getField("flowControl")

        ioThread = thread(start = true, isDaemon = true, name = "ItlSspUsbIo") {
            try {
                sspCls.getMethod("Run").invoke(sspInst)
                while (running) {
                    var didIo = false
                    synchronized(openedFt) {
                        val wlen = mGetNewData.invoke(sspInst, wbuf) as Int
                        if (wlen > 0) {
                            didIo = true
                            val dlState = mGetDownloadState.invoke(sspInst)?.toString()
                            if (dlState != "active") {
                                mPurge.invoke(openedFt, 1.toByte())
                            }
                            mWrite.invoke(openedFt, wbuf, wlen)
                            mSetWritten.invoke(sspInst, true)
                        }
                        val q = mGetQueueStatus.invoke(openedFt) as Int
                        if (q > 0) {
                            didIo = true
                            val toRead = q.coerceAtMost(rbuf.size)
                            val readLen = mRead.invoke(openedFt, rbuf, toRead) as Int
                            if (readLen > 0) {
                                mProcResp.invoke(sspInst, rbuf, readLen)
                            }
                        }
                    }

                    val cfg = mGetCfg.invoke(sspInst)
                    if (cfg != null && fCfgState.get(cfg) == stateNew) {
                        applyUartConfig(
                            ftDevCls,
                            openedFt,
                            fBaud.getInt(cfg),
                            fDataBits.getByte(cfg),
                            fStopBits.getByte(cfg),
                            fParity.getByte(cfg),
                            fFlow.getByte(cfg)
                        )
                        fCfgState.set(cfg, stateUpdated)
                    }
                    Thread.sleep(if (didIo) 15L else 38L)
                }
            } catch (_: InterruptedException) {
            } catch (t: Throwable) {
                Log.e(TAG, "ITL IO loop error: ${t.message}")
            } finally {
                running = false
            }
        }
    }

    private fun applyUartConfig(
        ftDevCls: Class<*>,
        openedFt: Any,
        baud: Int,
        dataBits: Byte,
        stopBits: Byte,
        parity: Byte,
        flowControl: Byte
    ) {
        ftDevCls.getMethod("setBitMode", Byte::class.javaPrimitiveType, Byte::class.javaPrimitiveType)
            .invoke(openedFt, 0.toByte(), 0.toByte())
        ftDevCls.getMethod("setBaudRate", Int::class.javaPrimitiveType)
            .invoke(openedFt, baud)

        val mappedData: Byte = if (dataBits.toInt() == 7) 7 else 8
        val mappedStop: Byte = if (stopBits.toInt() == 2) 2 else 0
        val mappedParity: Byte = when (parity.toInt()) {
            1, 2, 3, 4 -> parity
            else -> 0
        }
        ftDevCls.getMethod(
            "setDataCharacteristics",
            Byte::class.javaPrimitiveType,
            Byte::class.javaPrimitiveType,
            Byte::class.javaPrimitiveType
        ).invoke(openedFt, mappedData, mappedStop, mappedParity)

        val mappedFlow: Short = when (flowControl.toInt()) {
            1 -> 0x0100
            2 -> 0x0200
            3 -> 0x0400
            else -> 0
        }
        ftDevCls.getMethod(
            "setFlowControl",
            Short::class.javaPrimitiveType,
            Byte::class.javaPrimitiveType,
            Byte::class.javaPrimitiveType
        ).invoke(openedFt, mappedFlow, 0x0b.toByte(), 0x0d.toByte())
        runCatching { ftDevCls.getMethod("setDtr").invoke(openedFt) }
        runCatching { ftDevCls.getMethod("setRts").invoke(openedFt) }
    }
}
