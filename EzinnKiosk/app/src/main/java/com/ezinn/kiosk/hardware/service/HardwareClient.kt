package com.ezinn.kiosk.hardware.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import com.ezinn.kiosk.domain.model.DeviceHealthState
import com.ezinn.kiosk.domain.model.DeviceStatusSnapshot
import com.ezinn.kiosk.domain.model.DeviceType
import com.ezinn.kiosk.hardware.IHardwareEventListener
import com.ezinn.kiosk.hardware.IKioskHardwareService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CashHwEvent(
    val eventType: String,
    val currencyCode: String,
    val valueCents: Long,
    val message: String
)

data class CardTapHwEvent(
    val uidHex: String,
    val sectorHex: String
)

data class HalLogLine(
    val timestamp: String,
    val tag: String,
    val message: String
)

data class IdScanHwEvent(
    val rawPayload: String,
    val imagePath: String? = null
)

/**
 * UI-Process Binder Client to the isolated :hardware process.
 * Automatically re-binds & recovers if the :hardware daemon ever crashes or restarts.
 */
class HardwareClient(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Volatile
    private var service: IKioskHardwareService? = null

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _isSimulationMode = MutableStateFlow(true)
    val isSimulationMode: StateFlow<Boolean> = _isSimulationMode.asStateFlow()

    private val _deviceSnapshots = MutableStateFlow(
        DeviceType.entries.map {
            DeviceStatusSnapshot(it, DeviceHealthState.INITIALIZING, "Connecting to HAL service...")
        }
    )
    val deviceSnapshots: StateFlow<List<DeviceStatusSnapshot>> = _deviceSnapshots.asStateFlow()

    private val _cashEvents = MutableSharedFlow<CashHwEvent>(extraBufferCapacity = 32)
    val cashEvents: SharedFlow<CashHwEvent> = _cashEvents.asSharedFlow()

    private val _cardTapEvents = MutableSharedFlow<CardTapHwEvent>(extraBufferCapacity = 16)
    val cardTapEvents: SharedFlow<CardTapHwEvent> = _cardTapEvents.asSharedFlow()

    private val _idScanEvents = MutableSharedFlow<IdScanHwEvent>(extraBufferCapacity = 8)
    val idScanEvents: SharedFlow<IdScanHwEvent> = _idScanEvents.asSharedFlow()

    private val _logs = MutableStateFlow<List<HalLogLine>>(emptyList())
    val logs: StateFlow<List<HalLogLine>> = _logs.asStateFlow()

    private val listener = object : IHardwareEventListener.Stub() {
        override fun onDeviceStatusChanged(deviceName: String, stateName: String, detail: String) {
            val dev = runCatching { DeviceType.valueOf(deviceName) }.getOrNull() ?: return
            val st = runCatching { DeviceHealthState.valueOf(stateName) }.getOrDefault(DeviceHealthState.WARNING)
            val updated = _deviceSnapshots.value.toMutableList()
            val idx = updated.indexOfFirst { it.device == dev }
            val snap = DeviceStatusSnapshot(dev, st, detail, lastUpdatedMs = System.currentTimeMillis())
            if (idx >= 0) updated[idx] = snap else updated.add(snap)
            _deviceSnapshots.value = updated
        }

        override fun onHardwareLog(tag: String, message: String) {
            appendLog(tag, message)
        }

        override fun onCashEvent(eventType: String, currencyCode: String, valueCents: Long, message: String) {
            _cashEvents.tryEmit(CashHwEvent(eventType, currencyCode, valueCents, message))
        }

        override fun onCardTapped(uidHex: String, sectorHex: String) {
            _cardTapEvents.tryEmit(CardTapHwEvent(uidHex, sectorHex))
        }

        override fun onIdScanned(rawMrz: String) {
            _idScanEvents.tryEmit(IdScanHwEvent(rawMrz, null))
        }

        override fun onIdDocumentCaptured(rawPayload: String, imagePath: String) {
            _idScanEvents.tryEmit(IdScanHwEvent(rawPayload, imagePath.ifBlank { null }))
        }

        override fun onSimulationModeChanged(enabled: Boolean) {
            _isSimulationMode.value = enabled
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val svc = IKioskHardwareService.Stub.asInterface(binder)
            service = svc
            _isConnected.value = true
            try {
                svc.registerListener(listener)
                _isSimulationMode.value = svc.isSimulationMode
                refreshSnapshotFromJson(svc.snapshotJson)
                appendLog("BINDER", "Connected to isolated :hardware daemon")
            } catch (e: Exception) {
                appendLog("BINDER", "Error registering listener: ${e.message}")
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            _isConnected.value = false
            appendLog("BINDER", ":hardware process disconnected — auto-recovering...")
            scope.launch {
                delay(750)
                bind()
            }
        }
    }

    fun bind() {
        val intent = Intent(context, KioskHardwareService::class.java)
        context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    fun setSimulationMode(enabled: Boolean) {
        _isSimulationMode.value = enabled
        runCatching { service?.setSimulationMode(enabled) }
    }

    fun probeAllDevices() {
        runCatching { service?.probeAllDevices() }
    }

    fun startCashSession(currencyCode: String, inhibitedDenoms: LongArray): Boolean =
        runCatching { service?.startCashSession(currencyCode, inhibitedDenoms) ?: false }.getOrDefault(false)

    fun stopCashSession() {
        runCatching { service?.stopCashSession() }
    }

    fun dispenseCash(currencyCode: String, targetCents: Long): Long =
        runCatching { service?.dispenseCash(currencyCode, targetCents) ?: 0L }.getOrDefault(0L)

    fun getCashRecyclerLevels(): Map<String, Int> = runCatching {
        val raw = service?.cashRecyclerLevelsJson ?: return emptyMap()
        val obj = JSONObject(raw)
        val out = linkedMapOf<String, Int>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            out[k] = obj.optInt(k, 0)
        }
        out
    }.getOrDefault(emptyMap())

    fun setCashDispenseEnabled(enabled: Boolean) {
        runCatching { service?.setCashDispenseEnabled(enabled) }
    }

    fun dispenseAndEncodeKey(bookingId: String, roomNumber: String, sector48: ByteArray): String =
        runCatching { service?.dispenseAndEncodeKey(bookingId, roomNumber, sector48) ?: "" }.getOrDefault("")

    fun captureAndRevokeKey(expectedUid: String, revokedSector48: ByteArray): Boolean =
        runCatching { service?.captureAndRevokeKey(expectedUid, revokedSector48) ?: false }.getOrDefault(false)

    fun startNfcTapWatch() {
        runCatching { service?.startNfcTapWatch() }
    }

    fun stopNfcTapWatch() {
        runCatching { service?.stopNfcTapWatch() }
    }

    fun reencodeTappedCard(expectedUid: String, newSector48: ByteArray): Boolean =
        runCatching { service?.reencodeTappedCard(expectedUid, newSector48) ?: false }.getOrDefault(false)

    fun printReceipt(title: String, bodyText: String, qrPayload: String): Boolean =
        runCatching { service?.printReceipt(title, bodyText, qrPayload) ?: false }.getOrDefault(false)

    fun startIdScan() {
        runCatching { service?.startIdScan() }
    }

    fun stopIdScan() {
        runCatching { service?.stopIdScan() }
    }

    fun triggerIdScanNow() {
        runCatching { service?.triggerIdScanNow() }
    }

    // Simulator triggers
    fun simTriggerIdScan(mrzPayload: String) = runCatching { service?.simTriggerIdScan(mrzPayload) }
    fun simInsertBanknote(currencyCode: String, valueCents: Long) = runCatching { service?.simInsertBanknote(currencyCode, valueCents) }
    fun simTapCard(uidHex: String) = runCatching { service?.simTapCard(uidHex) }
    fun simInsertCardToDispenser(uidHex: String) = runCatching { service?.simInsertCardToDispenser(uidHex) }
    fun simSetDeviceFault(device: DeviceType, faulted: Boolean, reason: String) =
        runCatching { service?.simSetDeviceFault(device.name, faulted, reason) }

    fun appendLog(tag: String, message: String) {
        val ts = timeFmt.format(Date())
        val line = HalLogLine(ts, tag, message)
        _logs.value = (listOf(line) + _logs.value).take(120)
    }

    private fun refreshSnapshotFromJson(json: String) {
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return
        val out = mutableListOf<DeviceStatusSnapshot>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val dev = runCatching { DeviceType.valueOf(o.optString("device")) }.getOrNull() ?: continue
            val st = runCatching { DeviceHealthState.valueOf(o.optString("state")) }.getOrDefault(DeviceHealthState.WARNING)
            out.add(DeviceStatusSnapshot(dev, st, o.optString("detail"), o.optString("flag")))
        }
        if (out.isNotEmpty()) _deviceSnapshots.value = out
    }
}
