package com.ezinn.kiosk.hardware.hal

import Crt288xurDrv.Crt288x
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import com.ezinn.kiosk.domain.model.DeviceHealthState
import com.ezinn.kiosk.domain.model.DeviceType
import com.ezinn.kiosk.hardware.jni.NativeHalBridge

/**
 * Dual-mode NFC Reader Driver supporting:
 * 1) Creator CRT-285 / CRT-288X USB HID (VID 0x23D8, PID 0x0285) via libcrt288xur_drv.so OpenHidDevice(fd)
 * 2) Creator CRT-603 / T-603 USB CCID (USB_CLASS_CSCID or VID 0x23A4) via C++ CCID bulk pipes
 */
class T603NfcDriver(private val context: Context) : BaseDeviceActor(DeviceType.T603_NFC_READER) {

    companion object {
        private const val ACTION_USB_PERMISSION = "com.ezinn.kiosk.CRT_USB_PERMISSION"
        private const val CREATOR_HID_VID = 0x23D8
        private const val CREATOR_HID_PID_CRT285 = 0x0285
        private const val CREATOR_CCID_VID = 0x23A4
        private val MIFARE_POWER_CMD = "4360304142".toByteArray(Charsets.US_ASCII)
    }

    private enum class TransportMode { NONE, CREATOR_HID, CCID_BULK }

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
    private var mode: TransportMode = TransportMode.NONE
    private var usbDevice: UsbDevice? = null
    private var usbInterface: UsbInterface? = null
    private var connection: UsbDeviceConnection? = null
    private var epIn: UsbEndpoint? = null
    private var epOut: UsbEndpoint? = null
    private var crtHid: Crt288x? = null
    private var seq: Int = 1

    @Volatile
    private var permissionRequestedForId: Int = -1

    data class TappedCardData(
        val uidHex: String,
        val sectorBytes: ByteArray?
    )

    suspend fun probeAndOpen(): Boolean = execute {
        val usb = usbManager ?: run {
            updateState(DeviceHealthState.DISCONNECTED, "USB host service unavailable")
            return@execute false
        }

        val hidCandidate = usb.deviceList.values.firstOrNull { dev ->
            dev.vendorId == CREATOR_HID_VID &&
                (dev.productId == CREATOR_HID_PID_CRT285 || dev.productId in 0x0280..0x029F)
        }
        val ccidCandidate = usb.deviceList.values.firstOrNull { dev ->
            (0 until dev.interfaceCount).any { idx ->
                dev.getInterface(idx).interfaceClass == UsbConstants.USB_CLASS_CSCID ||
                    dev.vendorId == CREATOR_CCID_VID
            }
        }
        val candidate = hidCandidate ?: ccidCandidate
        if (candidate == null) {
            updateState(DeviceHealthState.DISCONNECTED, "No CRT-285 HID or USB CCID NFC reader detected")
            return@execute false
        }
        if (!usb.hasPermission(candidate)) {
            requestPermissionOnce(usb, candidate)
            updateState(
                DeviceHealthState.WARNING,
                "USB permission pending for NFC reader (VID=%04X PID=%04X)".format(candidate.vendorId, candidate.productId)
            )
            return@execute false
        }

        if (hidCandidate != null) {
            return@execute openCreatorHid(usb, hidCandidate)
        }
        openCcidBulk(usb, ccidCandidate!!)
    }

    private fun openCreatorHid(usb: UsbManager, dev: UsbDevice): Boolean {
        if (!Crt288x.isNativeLoaded()) {
            updateState(DeviceHealthState.FAULTED, "libcrt288xur_drv.so not loaded for CRT-285 HID")
            return false
        }
        // Close any prior handle cleanly before re-opening
        closeHandles()

        val conn = usb.openDevice(dev) ?: run {
            updateState(DeviceHealthState.FAULTED, "Failed to open CRT-285 USB handle")
            return false
        }
        val fd = conn.fileDescriptor
        val crt = Crt288x.getInstance()
        val preferUsb = dev.productId == CREATOR_HID_PID_CRT285
        val firstRc = if (preferUsb) crt.OpenUsbDevice(fd) else crt.OpenHidDevice(fd)
        val rc = if (firstRc == Crt288x.CRT_SUCCESS) {
            firstRc
        } else {
            if (preferUsb) crt.OpenHidDevice(fd) else crt.OpenUsbDevice(fd)
        }
        if (rc != Crt288x.CRT_SUCCESS) {
            conn.close()
            updateState(DeviceHealthState.FAULTED, "CRT open(fd=$fd, pid=0x${dev.productId.toString(16)}) failed rc=$rc (first=$firstRc)")
            return false
        }
        usbDevice = dev
        connection = conn
        crtHid = crt
        mode = TransportMode.CREATOR_HID
        val rf = crt.GetRFType()
        updateState(
            DeviceHealthState.READY,
            "CRT-285 NFC ready (VID=%04X PID=%04X rf=$rf)".format(dev.vendorId, dev.productId)
        )
        return true
    }

    private fun openCcidBulk(usb: UsbManager, candidate: UsbDevice): Boolean {
        if (!NativeHalBridge.isLoaded) {
            updateState(DeviceHealthState.DISCONNECTED, "Native HAL .so unavailable")
            return false
        }
        closeHandles()
        val intf = (0 until candidate.interfaceCount)
            .map { candidate.getInterface(it) }
            .firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_CSCID }
            ?: candidate.getInterface(0)

        var inEp: UsbEndpoint? = null
        var outEp: UsbEndpoint? = null
        for (i in 0 until intf.endpointCount) {
            val ep = intf.getEndpoint(i)
            if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (ep.direction == UsbConstants.USB_DIR_IN) inEp = ep
                else outEp = ep
            }
        }
        if (inEp == null || outEp == null) {
            updateState(DeviceHealthState.FAULTED, "T-603 missing bulk endpoints")
            return false
        }
        val conn = usb.openDevice(candidate) ?: run {
            updateState(DeviceHealthState.FAULTED, "Failed to open T-603 USB")
            return false
        }
        if (!conn.claimInterface(intf, true)) {
            conn.close()
            updateState(DeviceHealthState.FAULTED, "Failed to claim T-603 interface")
            return false
        }
        usbDevice = candidate
        usbInterface = intf
        connection = conn
        epIn = inEp
        epOut = outEp
        mode = TransportMode.CCID_BULK

        transceiveCcid(NativeHalBridge.nativeCrt603BuildPowerOn(nextSeq()))
        updateState(DeviceHealthState.READY, "T-603 CCID NFC Reader ready (${candidate.deviceName})")
        return true
    }

    private fun requestPermissionOnce(usb: UsbManager, dev: UsbDevice) {
        if (permissionRequestedForId == dev.deviceId) return
        permissionRequestedForId = dev.deviceId
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(context, 4102, Intent(ACTION_USB_PERMISSION).setPackage(context.packageName), flags)
        try {
            usb.requestPermission(dev, pi)
        } catch (_: Exception) {
        }
    }

    suspend fun tryReadTappedCard(): TappedCardData? = execute {
        when (mode) {
            TransportMode.CREATOR_HID -> readTappedCardHid()
            TransportMode.CCID_BULK -> readTappedCardCcid()
            TransportMode.NONE -> null
        }
    }

    private fun readTappedCardHid(): TappedCardData? {
        val crt = crtHid ?: return null
        val rfType = crt.GetRFType()
        // 100 = No RF card present; 199 = error / multiple cards
        if (rfType <= 100 || rfType == 199) return null

        val uidHex = readHidUid(crt, rfType) ?: return null

        // Read Sector 1 (Blocks 4, 5, 6) first; fall back to legacy Sector 2 if Sector 1 is blank
        val sector1Data = readHidSectorBlocks(crt, MifareKeyConfig.HOTEL_SECTOR)
        val hasPayloadInSector1 = sector1Data != null && sector1Data.any { it != 0.toByte() && it != 0xFF.toByte() }
        if (hasPayloadInSector1) {
            return TappedCardData(uidHex, sector1Data)
        }
        val legacySector2 = readHidSectorBlocks(crt, MifareKeyConfig.LEGACY_HOTEL_SECTOR, tryAltKeys = false)
        val hasPayloadInSector2 = legacySector2 != null && legacySector2.any { it != 0.toByte() && it != 0xFF.toByte() }
        return TappedCardData(uidHex, if (hasPayloadInSector2) legacySector2 else sector1Data)
    }

    private fun readHidSectorBlocks(
        crt: Crt288x,
        sector: Int,
        preferredAuth: Pair<Int, ByteArray>? = null,
        tryAltKeys: Boolean = true
    ): ByteArray? {
        val authed = if (preferredAuth != null && crt.MifareKeyProcess(1, preferredAuth.first, sector, preferredAuth.second.size, preferredAuth.second) == 0) {
            preferredAuth
        } else {
            authSectorWithKnownKeyHid(crt, sector, tryAltKeys) ?: return null
        }
        val assembled = ByteArray(48)
        var block0Read = false
        var allThreeRead = true
        for (relBlock in 0 until 3) {
            val absBlock = sector * 4 + relBlock
            if (!MifareKeyConfig.isSafeDataBlock(absBlock)) continue
            val outLen = IntArray(4)
            val blockBuf = ByteArray(64)
            val rc = crt.MifareCardProcess(1, sector, relBlock, 1, outLen, blockBuf)
            if (rc == 0 && outLen[0] >= 16) {
                System.arraycopy(blockBuf, 0, assembled, relBlock * 16, 16)
                if (relBlock == 0) block0Read = true
            } else {
                allThreeRead = false
            }
        }
        if (allThreeRead || block0Read) {
            return assembled
        }
        val outLen = IntArray(4)
        val multiBuf = ByteArray(64)
        val rcMulti = crt.MifareCardProcess(1, sector, 0, 3, outLen, multiBuf)
        return if (rcMulti == 0 && outLen[0] >= 16) {
            val out = ByteArray(48)
            System.arraycopy(multiBuf, 0, out, 0, minOf(outLen[0], 48))
            out
        } else null
    }

    private fun readHidUid(crt: Crt288x, rfType: Int): String? {
        // Always try Creator Mifare RF activate ("4360304142") first so S50/S70 plain cards power up cleanly
        val outLen = IntArray(16)
        val outData = ByteArray(128)
        val sw = ByteArray(8)
        val exRc = crt.ExeCommand(MIFARE_POWER_CMD.size, MIFARE_POWER_CMD, outLen, outData, sw)
        if (exRc == 0 && outLen[0] > 0) {
            val raw = outData.copyOf(outLen[0].coerceAtMost(outData.size))
            // Extract 4-byte or 7-byte UID cleanly if Creator wraps [ATQA_H, ATQA_L, SAK, UID_LEN, UID...]
            val uidSlice = when {
                raw.size >= 8 && raw[3].toInt() == 4 -> raw.copyOfRange(4, 8)
                raw.size >= 11 && raw[3].toInt() == 7 -> raw.copyOfRange(4, 11)
                raw.size in listOf(4, 7) -> raw
                raw.size > 4 -> raw.copyOfRange(raw.size - 4, raw.size)
                else -> raw
            }
            return uidSlice.joinToString("") { "%02X".format(it) }
        }
        val atrLen = IntArray(8)
        val atrData = ByteArray(256)
        val rc = crt.ChipPower(rfType, 2, atrData, atrLen)
        if (rc == 0 && atrLen[0] > 0) {
            return atrData.copyOf(atrLen[0].coerceAtMost(atrData.size)).joinToString("") { "%02X".format(it) }
        }
        return null
    }

    private fun authSectorWithKnownKeyHid(
        crt: Crt288x,
        sector: Int,
        tryAltKeys: Boolean = true
    ): Pair<Int, ByteArray>? {
        val candidateKeys = if (tryAltKeys) {
            listOf(
                MifareKeyConfig.DEFAULT_KEY_A,
                byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00),
                byteArrayOf(0xA0.toByte(), 0xA1.toByte(), 0xA2.toByte(), 0xA3.toByte(), 0xA4.toByte(), 0xA5.toByte()),
                byteArrayOf(0xD3.toByte(), 0xF7.toByte(), 0xD3.toByte(), 0xF7.toByte(), 0xD3.toByte(), 0xF7.toByte())
            )
        } else {
            listOf(MifareKeyConfig.DEFAULT_KEY_A)
        }
        for (keyBytes in candidateKeys) {
            // 0 = Key A, 1 = Key B; libcrt288xur_drv.so accepts raw 6-byte keys directly without duplicate retries.
            for (keyType in 0..1) {
                if (crt.MifareKeyProcess(1, keyType, sector, keyBytes.size, keyBytes) == 0) {
                    return keyType to keyBytes
                }
            }
        }
        return null
    }

    private fun readTappedCardCcid(): TappedCardData? {
        if (connection == null || !NativeHalBridge.isLoaded) return null
        val uidApduResp = transceiveCcid(NativeHalBridge.nativeCrt603BuildGetUid(nextSeq())) ?: return null
        if (uidApduResp.size < 4 || uidApduResp[uidApduResp.size - 2] != 0x90.toByte()) {
            return null
        }
        val uidBytes = uidApduResp.copyOfRange(0, uidApduResp.size - 2)
        val uidHex = uidBytes.joinToString("") { "%02X".format(it) }

        val loadKey = byteArrayOf(0xFF.toByte(), 0x82.toByte(), 0x00.toByte(), 0x00, 0x06) + MifareKeyConfig.DEFAULT_KEY_A
        transceiveCcid(NativeHalBridge.nativeCrt603BuildXfr(nextSeq(), loadKey))

        val sectorData = ByteArray(48)
        for (rel in 0 until 3) {
            val absBlock = (MifareKeyConfig.HOTEL_SECTOR * 4 + rel).toByte()
            val authApdu = byteArrayOf(0xFF.toByte(), 0x86.toByte(), 0x00, 0x00, 0x05, 0x01, 0x00, absBlock, 0x60, 0x00)
            val authRx = transceiveCcid(NativeHalBridge.nativeCrt603BuildXfr(nextSeq(), authApdu))
            if (authRx == null || authRx.size < 2 || authRx[authRx.size - 2] != 0x90.toByte()) {
                return TappedCardData(uidHex, null)
            }
            val readApdu = byteArrayOf(0xFF.toByte(), 0xB0.toByte(), 0x00, absBlock, 0x10)
            val readRx = transceiveCcid(NativeHalBridge.nativeCrt603BuildXfr(nextSeq(), readApdu))
            if (readRx == null || readRx.size < 18) {
                return TappedCardData(uidHex, null)
            }
            System.arraycopy(readRx, 0, sectorData, rel * 16, 16)
        }
        return TappedCardData(uidHex, sectorData)
    }

    suspend fun writeSectorOnTappedCard(expectedUid: String, sector48: ByteArray): Boolean = execute {
        if (sector48.size < 48) return@execute false
        if (mode == TransportMode.CREATOR_HID) {
            val crt = crtHid ?: return@execute false
            val rfType = crt.GetRFType()
            if (rfType <= 100 || rfType == 199) return@execute false
            val tappedUid = readHidUid(crt, rfType) ?: return@execute false
            if (expectedUid.isNotBlank() && !tappedUid.equals(expectedUid, ignoreCase = true)) return@execute false
            val sector = MifareKeyConfig.HOTEL_SECTOR
            val authedKey = authSectorWithKnownKeyHid(crt, sector, tryAltKeys = true) ?: return@execute false

            // libcrt288xur_drv.so crt288x_MifareCardProcess(cmd=2) writes ONE 16-byte block per call
            // and parses 32 uppercase ASCII HEX characters via IsAscData + Asc2Bcd.
            // Strictly write only relative data blocks 0, 1, 2 (Sector 1 Blocks 4, 5, 6 — NEVER Trailer Block 7!).
            var block4Written = false
            for (relBlock in 0 until 3) {
                val absBlock = sector * 4 + relBlock
                if (!MifareKeyConfig.isSafeDataBlock(absBlock)) return@execute false
                val block16 = sector48.copyOfRange(relBlock * 16, relBlock * 16 + 16)
                val hex32 = block16.joinToString("") { "%02X".format(it) }.toByteArray(Charsets.US_ASCII)
                val lenArg = IntArray(12).also { it[0] = hex32.size }
                val rc = crt.MifareCardProcess(2, sector, relBlock, 1, lenArg, hex32)
                if (rc != 0) {
                    android.util.Log.w("T603", "CRT-285 write sector=$sector relBlock=$relBlock (abs=$absBlock) failed rc=$rc")
                    if (relBlock == 0) return@execute false
                } else if (relBlock == 0) {
                    block4Written = true
                }
            }
            if (!block4Written) return@execute false

            // Immediate read-back verification of Sector 1 Block 4 (unique 16-byte room key)
            val verifySector = readHidSectorBlocks(crt, sector, preferredAuth = authedKey)
            val verified = verifySector != null &&
                verifySector.copyOfRange(0, 16).contentEquals(sector48.copyOfRange(0, 16))
            if (verified) {
                crt.BeeControl(1, 15)
            }
            return@execute verified
        }

        if (connection == null || !NativeHalBridge.isLoaded) return@execute false
        val tapped = tryReadTappedCardInternal() ?: return@execute false
        if (expectedUid.isNotBlank() && !tapped.equals(expectedUid, ignoreCase = true)) return@execute false

        val loadKey = byteArrayOf(0xFF.toByte(), 0x82.toByte(), 0x00, 0x00, 0x06) + MifareKeyConfig.DEFAULT_KEY_A
        transceiveCcid(NativeHalBridge.nativeCrt603BuildXfr(nextSeq(), loadKey))

        for (rel in 0 until 3) {
            val absBlockInt = MifareKeyConfig.HOTEL_SECTOR * 4 + rel
            if (!MifareKeyConfig.isSafeDataBlock(absBlockInt)) return@execute false
            val absBlock = absBlockInt.toByte()
            val authApdu = byteArrayOf(0xFF.toByte(), 0x86.toByte(), 0x00, 0x00, 0x05, 0x01, 0x00, absBlock, 0x60, 0x00)
            val authRx = transceiveCcid(NativeHalBridge.nativeCrt603BuildXfr(nextSeq(), authApdu))
            if (authRx == null || authRx.size < 2 || authRx[authRx.size - 2] != 0x90.toByte()) return@execute false

            val block16 = sector48.copyOfRange(rel * 16, rel * 16 + 16)
            val writeApdu = byteArrayOf(0xFF.toByte(), 0xD6.toByte(), 0x00, absBlock, 0x10) + block16
            val writeRx = transceiveCcid(NativeHalBridge.nativeCrt603BuildXfr(nextSeq(), writeApdu))
            if (writeRx == null || writeRx.size < 2 || writeRx[writeRx.size - 2] != 0x90.toByte()) return@execute false
        }
        true
    }

    private fun tryReadTappedCardInternal(): String? {
        val uidResp = transceiveCcid(NativeHalBridge.nativeCrt603BuildGetUid(nextSeq())) ?: return null
        if (uidResp.size < 4 || uidResp[uidResp.size - 2] != 0x90.toByte()) return null
        return uidResp.copyOfRange(0, uidResp.size - 2).joinToString("") { "%02X".format(it) }
    }

    private fun transceiveCcid(txPacket: ByteArray): ByteArray? {
        val conn = connection ?: return null
        val out = epOut ?: return null
        val inp = epIn ?: return null
        val sent = conn.bulkTransfer(out, txPacket, txPacket.size, 800)
        if (sent <= 0) return null
        val rxBuf = ByteArray(270)
        val rec = conn.bulkTransfer(inp, rxBuf, rxBuf.size, 1000)
        if (rec < 10) return null
        return NativeHalBridge.nativeCrt603ParseResponse(rxBuf.copyOf(rec))
    }

    private fun nextSeq(): Int {
        seq = (seq + 1) and 0xFF
        return seq
    }

    private fun closeHandles() {
        try {
            crtHid?.CloseDevice()
            usbInterface?.let { connection?.releaseInterface(it) }
            connection?.close()
        } catch (_: Exception) {
        } finally {
            crtHid = null
            usbInterface = null
            connection = null
            usbDevice = null
            epIn = null
            epOut = null
            mode = TransportMode.NONE
        }
    }

    override fun shutdown() {
        closeHandles()
        super.shutdown()
    }
}
