package com.ezinn.kiosk.hardware.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.RemoteCallbackList
import com.ezinn.kiosk.domain.model.DeviceHealthState
import com.ezinn.kiosk.domain.model.DeviceStatusSnapshot
import com.ezinn.kiosk.domain.model.DeviceType
import com.ezinn.kiosk.hardware.IHardwareEventListener
import com.ezinn.kiosk.hardware.IKioskHardwareService
import com.ezinn.kiosk.hardware.hal.ItlRestCashDriver
import com.ezinn.kiosk.hardware.hal.K750DispenserDriver
import com.ezinn.kiosk.hardware.hal.Kr160ScannerDriver
import com.ezinn.kiosk.hardware.hal.MasungPrinterDriver
import com.ezinn.kiosk.hardware.hal.SimulatorEngine
import com.ezinn.kiosk.hardware.hal.T603NfcDriver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/**
 * Isolated Android Foreground Service running in android:process=":hardware".
 * Isolates all native C++ JNI, USB bulk pipes, RS232 COM ports, and ITL REST polls from the Compose UI process.
 */
class KioskHardwareService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val listeners = RemoteCallbackList<IHardwareEventListener>()

    private lateinit var itlDriver: ItlRestCashDriver
    private lateinit var k750Driver: K750DispenserDriver
    private lateinit var t603Driver: T603NfcDriver
    private lateinit var printerDriver: MasungPrinterDriver
    private lateinit var kr160Driver: Kr160ScannerDriver
    private val simulator = SimulatorEngine()

    @Volatile
    private var simulationMode: Boolean = true // Auto-enabled until physical kiosk hardware is probed & connected

    @Volatile
    private var manualSimulationOverride: Boolean = false

    private val activeTxOps = AtomicInteger(0)

    private inline fun <T> withHardwareTx(block: () -> T): T {
        activeTxOps.incrementAndGet()
        return try {
            block()
        } finally {
            activeTxOps.decrementAndGet()
        }
    }

    private val probeMutex = Mutex()
    private var itlConnectJob: Job? = null
    private var healthPollJob: Job? = null
    private var cashPollJob: Job? = null
    private var nfcWatchJob: Job? = null
    private var idWatchJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        itlDriver = ItlRestCashDriver(context = applicationContext)
        k750Driver = K750DispenserDriver()
        t603Driver = T603NfcDriver(applicationContext)
        printerDriver = MasungPrinterDriver(applicationContext)
        kr160Driver = Kr160ScannerDriver(applicationContext)

        // Probe real peripherals automatically on boot; fall back seamlessly to simulator if disconnected
        serviceScope.launch {
            val anyRealConnected = probeRealHardwareInternal()
            if (anyRealConnected) {
                simulationMode = false
                emitLog("HAL", "Physical kiosk hardware detected — LIVE HARDWARE mode active")
            } else {
                simulationMode = true
                emitLog("HAL", "No physical cabinet attached — Real-Time Hardware SIMULATOR mode active")
            }
            notifyListeners { l -> l.onSimulationModeChanged(simulationMode) }
            broadcastSnapshots()

            // Early on cold boot external storage (/sdcard/AndroidWTone) may mount 1-3s after service start;
            // perform quick follow-up KR160 probes so the passport scanner comes online immediately.
            for (attempt in 1..3) {
                if (kr160Driver.snapshot().state == DeviceHealthState.READY) break
                delay(1800L)
                if (kr160Driver.probe()) {
                    if (!manualSimulationOverride && simulationMode) {
                        simulationMode = false
                        notifyListeners { l -> l.onSimulationModeChanged(false) }
                    }
                    emitLog("KR160_BOOT", "KR160 Passport & ID Scanner connected on boot")
                    broadcastSnapshots()
                    break
                }
            }
        }

        startHealthWatchdog()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        runCatching { startForegroundNotification() }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        healthPollJob?.cancel()
        itlConnectJob?.cancel()
        cashPollJob?.cancel()
        nfcWatchJob?.cancel()
        idWatchJob?.cancel()
        k750Driver.shutdown()
        t603Driver.shutdown()
        printerDriver.shutdown()
        itlDriver.shutdown()
        kr160Driver.shutdown()
        serviceScope.cancel()
        listeners.kill()
        super.onDestroy()
    }

    private fun startForegroundNotification() {
        val channelId = "ezinn_hal_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(channelId, "EZinn Hardware Daemon", NotificationManager.IMPORTANCE_LOW)
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(ch)
        }
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
                .setContentTitle("EZinn Kiosk Hardware Service")
                .setContentText("Isolated HAL drivers & watchdogs active")
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("EZinn Kiosk Hardware Service")
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .build()
        }
        startForeground(101, notif)
    }

    private fun startHealthWatchdog() {
        healthPollJob?.cancel()
        healthPollJob = serviceScope.launch {
            var tick = 0
            while (isActive) {
                delay(4000)
                tick++
                if (activeTxOps.get() == 0) {
                    if (!simulationMode) {
                        k750Driver.pollHealth()
                        printerDriver.pollStatus()
                        val prevKrState = kr160Driver.snapshot().state
                        kr160Driver.pollHealth()
                        if (prevKrState != DeviceHealthState.READY && kr160Driver.snapshot().state == DeviceHealthState.READY) {
                            emitLog("KR160_WATCHDOG", "KR160 scanner active & ready")
                        }
                        if (t603Driver.snapshot().state != DeviceHealthState.READY) {
                            t603Driver.probeAndOpen()
                        }
                        // BUSY means a cash session owns SSP. Reopening from the watchdog can
                        // reset the ITL REST connection while the validator is accepting notes.
                        // Run ITL reconnect in a single-flight background job so it never blocks
                        // the watchdog or piles up duplicate OpenConnection calls.
                        val itlState = itlDriver.snapshot().state
                        if (itlState != DeviceHealthState.READY &&
                            itlState != DeviceHealthState.BUSY &&
                            tick % 4 == 0 &&
                            itlConnectJob?.isActive != true
                        ) {
                            launchSingleFlightItlConnect("ITL_WATCHDOG")
                        }
                    } else if (!manualSimulationOverride && tick % 2 == 0) {
                        val anyReal = probeRealHardwareInternal()
                        if (anyReal) {
                            simulationMode = false
                            emitLog("HAL", "Kiosk hardware enumerated after boot — switched to LIVE HARDWARE mode")
                            notifyListeners { l -> l.onSimulationModeChanged(false) }
                        }
                    }
                }
                broadcastSnapshots()
            }
        }
    }

    /**
     * Strict sequential peripheral bring-up pipeline with USB bus settling delays.
     * Prevents concurrent USB interface claims on Bus 002 (NFC, KR160, FTDI/ITL)
     * and guarantees only one probe sequence runs at a time.
     */
    private suspend fun probeRealHardwareInternal(): Boolean {
        if (!probeMutex.tryLock()) {
            // Another probe sequence is already in progress; do not stack duplicate probes.
            return !simulationMode
        }
        return try {
            var anyReal = false

            // 1. K750 Card Dispenser (motherboard RS232 /dev/ttyS* only, never /dev/ttyUSB*)
            if (runCatching { k750Driver.probeAndOpen() }.getOrDefault(false)) anyReal = true
            broadcastSnapshots()
            delay(100L)

            // 2. Masung Thermal Printer (dedicated USB3 xHCI bus7)
            if (runCatching { printerDriver.probeAndOpen() }.getOrDefault(false)) anyReal = true
            broadcastSnapshots()
            delay(100L)

            // 3. CRT-285 NFC Reader (Bus 002)
            if (runCatching { t603Driver.probeAndOpen() }.getOrDefault(false)) anyReal = true
            broadcastSnapshots()
            delay(150L)

            // 4. KR160 Passport & ID Scanner (Bus 002; ensures /dev/bus/usb permissions first)
            if (runCatching { kr160Driver.probe() }.getOrDefault(false)) anyReal = true
            broadcastSnapshots()
            delay(300L)

            // 5. ITL Spectral Payout (Bus 002 FTDI via ITL REST API) — ALWAYS LAST and single-flight
            if (anyReal) {
                launchSingleFlightItlConnect("ITL_SEQ")
                true
            } else {
                val itlOk = runCatching { itlDriver.probeAndConnect() }.getOrDefault(false)
                broadcastSnapshots()
                itlOk
            }
        } finally {
            probeMutex.unlock()
        }
    }

    private fun launchSingleFlightItlConnect(logTag: String) {
        if (itlConnectJob?.isActive == true) return
        itlConnectJob = serviceScope.launch {
            val ok = runCatching { itlDriver.probeAndConnect() }.getOrDefault(false)
            if (ok) {
                if (!manualSimulationOverride && simulationMode) {
                    simulationMode = false
                    notifyListeners { l -> l.onSimulationModeChanged(false) }
                }
                emitLog(logTag, "ITL Spectral Payout connected (${itlDriver.snapshot().detail})")
            }
            broadcastSnapshots()
        }
    }

    private fun currentSnapshots(): List<DeviceStatusSnapshot> {
        return if (simulationMode) {
            simulator.getAllSnapshots()
        } else {
            listOf(
                kr160Driver.snapshot(),
                k750Driver.snapshot(),
                t603Driver.snapshot(),
                itlDriver.snapshot(),
                printerDriver.snapshot(),
                DeviceStatusSnapshot(DeviceType.QR_SCANNER, com.ezinn.kiosk.domain.model.DeviceHealthState.WARNING, "Reserved Slot"),
                DeviceStatusSnapshot(DeviceType.CAMERA_HELP, com.ezinn.kiosk.domain.model.DeviceHealthState.WARNING, "Reserved Slot")
            )
        }
    }

    private fun broadcastSnapshots() {
        for (snap in currentSnapshots()) {
            notifyListeners { l ->
                l.onDeviceStatusChanged(snap.device.name, snap.state.name, snap.detail)
            }
        }
    }

    private fun emitLog(tag: String, msg: String) {
        notifyListeners { l -> l.onHardwareLog(tag, msg) }
    }

    private inline fun notifyListeners(action: (IHardwareEventListener) -> Unit) {
        synchronized(listeners) {
            val count = listeners.beginBroadcast()
            try {
                for (i in 0 until count) {
                    try {
                        action(listeners.getBroadcastItem(i))
                    } catch (_: Exception) {
                    }
                }
            } finally {
                listeners.finishBroadcast()
            }
        }
    }

    private val binder = object : IKioskHardwareService.Stub() {
        override fun registerListener(listener: IHardwareEventListener?) {
            if (listener != null) {
                listeners.register(listener)
                broadcastSnapshots()
            }
        }

        override fun unregisterListener(listener: IHardwareEventListener?) {
            if (listener != null) listeners.unregister(listener)
        }

        override fun setSimulationMode(enabled: Boolean) {
            manualSimulationOverride = enabled
            simulationMode = enabled
            notifyListeners { l -> l.onSimulationModeChanged(enabled) }
            emitLog("HAL", if (enabled) "Switched to Hardware SIMULATOR mode" else "Switched to LIVE HARDWARE mode")
            if (!enabled) {
                serviceScope.launch {
                    probeRealHardwareInternal()
                    broadcastSnapshots()
                }
            } else {
                broadcastSnapshots()
            }
        }

        override fun isSimulationMode(): Boolean = simulationMode

        override fun probeAllDevices() {
            serviceScope.launch {
                // A manual USB re-probe must work while startup is still in simulator mode too.
                // Otherwise a scanner that appears after boot (or after its USB permission is
                // granted) cannot promote the HAL to live mode until some unrelated retry.
                val anyRealConnected = probeRealHardwareInternal()
                if (anyRealConnected && !manualSimulationOverride && simulationMode) {
                    simulationMode = false
                    emitLog("HAL", "Physical kiosk hardware detected during re-probe — LIVE HARDWARE mode active")
                    notifyListeners { l -> l.onSimulationModeChanged(false) }
                }
                broadcastSnapshots()
            }
        }

        override fun getSnapshotJson(): String {
            val arr = JSONArray()
            for (s in currentSnapshots()) {
                arr.put(
                    JSONObject().apply {
                        put("device", s.device.name)
                        put("state", s.state.name)
                        put("detail", s.detail)
                        put("flag", s.secondaryFlag)
                    }
                )
            }
            return arr.toString()
        }

        override fun startCashSession(currencyCode: String, inhibitedDenomsCents: LongArray): Boolean {
            return if (simulationMode) {
                val ok = simulator.startCashSession(currencyCode, inhibitedDenomsCents)
                broadcastSnapshots()
                emitLog("ITL_SIM", "Cash session started: currency=$currencyCode inhibited=${inhibitedDenomsCents.toList()}")
                ok
            } else {
                val ok = runBlocking { itlDriver.startCashAcceptance(currencyCode, inhibitedDenomsCents) }
                if (ok) {
                    cashPollJob?.cancel()
                    cashPollJob = serviceScope.launch {
                        while (isActive) {
                            val events = itlDriver.pollStatusEvents()
                            for (ev in events) {
                                notifyListeners { l ->
                                    l.onCashEvent(ev.type, ev.currencyCode, ev.valueCents, ev.message)
                                }
                            }
                            delay(200) // Exact ITL SDK manual 200ms poll interval
                        }
                    }
                }
                emitLog("ITL_REAL", "startCashSession($currencyCode) -> $ok")
                ok
            }
        }

        override fun stopCashSession() {
            cashPollJob?.cancel()
            if (simulationMode) {
                simulator.stopCashSession()
                broadcastSnapshots()
            } else {
                serviceScope.launch { itlDriver.stopCashAcceptance() }
            }
            emitLog("ITL", "Cash session disabled")
        }

        override fun dispenseCash(currencyCode: String, targetCents: Long): Long {
            return if (simulationMode) {
                val dispensed = simulator.dispenseCash(targetCents)
                emitLog("ITL_SIM", "Dispensed $dispensed $currencyCode (target=$targetCents)")
                dispensed
            } else {
                withHardwareTx {
                    val dispensed = runBlocking { itlDriver.dispenseCashCents(currencyCode, targetCents) }
                    val err = itlDriver.lastPayoutError()?.let { " err=$it" }.orEmpty()
                    emitLog("ITL_REAL", "DispenseValue($targetCents $currencyCode) -> $dispensed c$err")
                    broadcastSnapshots()
                    dispensed
                }
            }
        }

        override fun getCashRecyclerLevelsJson(): String {
            return try {
                val obj = JSONObject()
                if (!simulationMode) {
                    val levels = runBlocking { itlDriver.getAllLevels() }
                    levels.forEach { (k, v) -> obj.put(k, v) }
                }
                obj.toString()
            } catch (_: Throwable) {
                "{}"
            }
        }

        override fun setCashDispenseEnabled(enabled: Boolean) {
            serviceScope.launch {
                itlDriver.setPayoutEnabled(enabled)
                emitLog("ITL", "Cash dispense payout ${if (enabled) "ENABLED" else "DISABLED"}")
            }
        }

        override fun dispenseAndEncodeKey(bookingId: String, roomNumber: String, sector48Payload: ByteArray): String {
            return if (simulationMode) {
                val uid = simulator.dispenseAndEncodeNewCard(sector48Payload) ?: ""
                emitLog("K750_SIM", "Encode+Verify+Dispense Room $roomNumber -> UID=$uid")
                uid
            } else {
                withHardwareTx {
                    val out = runBlocking { k750Driver.dispenseAndEncodeCard(sector48Payload) }
                    emitLog("K750_REAL", "Dispense Room $roomNumber -> success=${out.success} uid=${out.cardUid} err=${out.error}")
                    if (out.success) out.cardUid else ""
                }
            }
        }

        override fun captureAndRevokeKey(expectedUid: String, revokedSector48: ByteArray): Boolean {
            return if (simulationMode) {
                val ok = simulator.captureAndRevokeCard(expectedUid, revokedSector48)
                emitLog("K750_SIM", "Capture & Revoke UID=$expectedUid -> $ok")
                ok
            } else {
                withHardwareTx {
                    val ok = runBlocking { k750Driver.intakeWipeAndCapture(expectedUid, revokedSector48) }
                    emitLog("K750_REAL", "Capture & Revoke UID=$expectedUid -> $ok")
                    ok
                }
            }
        }

        override fun startNfcTapWatch() {
            nfcWatchJob?.cancel()
            if (!simulationMode) {
                nfcWatchJob = serviceScope.launch {
                    while (isActive) {
                        val card = t603Driver.tryReadTappedCard()
                        if (card != null) {
                            val secHex = card.sectorBytes?.joinToString("") { "%02X".format(it) } ?: ""
                            notifyListeners { l -> l.onCardTapped(card.uidHex, secHex) }
                            delay(1500)
                        }
                        delay(300)
                    }
                }
            }
            emitLog("T603", "NFC tap watch active")
        }

        override fun stopNfcTapWatch() {
            nfcWatchJob?.cancel()
        }

        override fun reencodeTappedCard(expectedUid: String, newSector48: ByteArray): Boolean {
            return if (simulationMode) {
                val ok = simulator.reencodeCard(expectedUid, newSector48)
                emitLog("T603_SIM", "Re-encoded card $expectedUid -> $ok")
                ok
            } else {
                val ok = runBlocking { t603Driver.writeSectorOnTappedCard(expectedUid, newSector48) }
                emitLog("T603_REAL", "Re-encoded card $expectedUid -> $ok")
                ok
            }
        }

        override fun printReceipt(title: String, bodyText: String, qrPayload: String): Boolean {
            return if (simulationMode) {
                val ok = simulator.printReceipt()
                emitLog("PRINTER_SIM", "Print '$title' -> $ok")
                ok
            } else {
                withHardwareTx {
                    val ok = runBlocking { printerDriver.printReceipt(title, bodyText, qrPayload) }
                    emitLog("PRINTER_REAL", "Print '$title' -> $ok")
                    ok
                }
            }
        }

        override fun startIdScan() {
            idWatchJob?.cancel()
            if (!simulationMode) {
                idWatchJob = serviceScope.launch {
                    while (isActive) {
                        val cap = kr160Driver.captureDocument(forceCapture = false)
                        if (cap != null && (cap.payload.isNotBlank() || !cap.imagePath.isNullOrBlank())) {
                            emitLog("KR160_REAL", "Auto-captured ID image=${cap.imagePath}")
                            notifyListeners { l -> l.onIdDocumentCaptured(cap.payload, cap.imagePath.orEmpty()) }
                            broadcastSnapshots()
                            break
                        }
                        delay(500)
                    }
                }
            }
            emitLog("KR160", "ID Scanner armed")
        }

        override fun stopIdScan() {
            idWatchJob?.cancel()
        }

        override fun triggerIdScanNow() {
            if (simulationMode) {
                emitLog("KR160_SIM", "Manual scan trigger (use Simulator buttons below)")
                return
            }
            serviceScope.launch {
                val cap = kr160Driver.captureDocument(forceCapture = true)
                if (cap != null && (cap.payload.isNotBlank() || !cap.imagePath.isNullOrBlank())) {
                    idWatchJob?.cancel()
                    emitLog("KR160_REAL", "Manual-captured ID image=${cap.imagePath}")
                    notifyListeners { l -> l.onIdDocumentCaptured(cap.payload, cap.imagePath.orEmpty()) }
                } else {
                    emitLog("KR160_REAL", "No ID detected/captured on glass")
                }
                broadcastSnapshots()
            }
        }

        override fun simTriggerIdScan(mrzPayload: String) {
            emitLog("KR160_SIM", "Injected ID scan (${mrzPayload.length} chars)")
            notifyListeners { l -> l.onIdScanned(mrzPayload) }
        }

        override fun simInsertBanknote(currencyCode: String, valueCents: Long) {
            val (accepted, msg) = simulator.validateInsertedBill(currencyCode, valueCents)
            val eventType = if (accepted) "STORED" else "REJECTED"
            emitLog("ITL_SIM", "$eventType -> $msg")
            notifyListeners { l -> l.onCashEvent(eventType, currencyCode, valueCents, msg) }
        }

        override fun simTapCard(cardUidHex: String) {
            val clean = cardUidHex.trim().uppercase()
            val secHex = simulator.readVirtualCardSectorHex(clean)
            emitLog("T603_SIM", "Simulated NFC Tap UID=$clean (hasChip=${secHex.isNotEmpty()})")
            notifyListeners { l -> l.onCardTapped(clean, secHex) }
        }

        override fun simInsertCardToDispenser(cardUidHex: String) {
            val clean = cardUidHex.trim().uppercase()
            val secHex = simulator.readVirtualCardSectorHex(clean)
            emitLog("K750_SIM", "Simulated Front Card Insert UID=$clean")
            notifyListeners { l -> l.onCardTapped(clean, secHex) }
        }

        override fun simSetDeviceFault(deviceName: String, faulted: Boolean, reason: String) {
            val dev = runCatching { DeviceType.valueOf(deviceName) }.getOrNull() ?: return
            simulator.setDeviceFault(dev, faulted, reason)
            broadcastSnapshots()
            emitLog("SIM_FAULT", "${dev.name} faulted=$faulted ($reason)")
        }
    }
}
