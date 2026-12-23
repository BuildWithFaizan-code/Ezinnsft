package com.ezinn.kiosk.hardware.hal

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
 * Masung 80mm Thermal Receipt Printer Driver (USB VID 0x0519 PID 0x2013/0x2015 + COM fallback).
 * Uses C++ ESC/POS builder & 4-byte sensor status decoder in libezinn_hal.so.
 */
class MasungPrinterDriver(private val context: Context) : BaseDeviceActor(DeviceType.MASUNG_PRINTER) {

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
    private var connection: UsbDeviceConnection? = null
    private var usbInterface: UsbInterface? = null
    private var epOut: UsbEndpoint? = null
    private var epIn: UsbEndpoint? = null
    private var serialPortFallback: String? = null
    private var permissionRequestedForDeviceId: Int = -1

    suspend fun probeAndOpen(): Boolean = execute {
        val usb = usbManager ?: run {
            updateState(DeviceHealthState.DISCONNECTED, "USB host service unavailable")
            return@execute false
        }
        if (!NativeHalBridge.isLoaded) {
            updateState(DeviceHealthState.DISCONNECTED, "Native HAL .so unavailable")
            return@execute false
        }
        val usbPrinter = usb.deviceList.values.firstOrNull { dev ->
            (dev.vendorId == 0x0519 && (dev.productId == 0x2013 || dev.productId == 0x2015)) ||
                hasPrinterInterface(dev)
        }
        if (usbPrinter != null) {
            if (!usb.hasPermission(usbPrinter)) {
                requestPermissionOnce(usb, usbPrinter)
                updateState(
                    DeviceHealthState.WARNING,
                    "Masung printer (${usbPrinter.vendorId.toString(16)}:${usbPrinter.productId.toString(16)}) awaiting USB permission"
                )
                return@execute false
            }
            if (openUsb(usb, usbPrinter)) {
                pollStatusInternal()
                return@execute true
            }
        }
        updateState(
            DeviceHealthState.DISCONNECTED,
            "Masung USB printer (0519:2013/2015) not detected — check printer USB cable & 24V power"
        )
        false
    }

    private fun hasPrinterInterface(dev: UsbDevice): Boolean {
        for (i in 0 until dev.interfaceCount) {
            if (dev.getInterface(i).interfaceClass == UsbConstants.USB_CLASS_PRINTER) return true
        }
        return false
    }

    private fun requestPermissionOnce(usb: UsbManager, dev: UsbDevice) {
        if (permissionRequestedForDeviceId == dev.deviceId) return
        permissionRequestedForDeviceId = dev.deviceId
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(context, 0x519, Intent("com.ezinn.kiosk.MASUNG_USB_PERM"), flags)
        usb.requestPermission(dev, pi)
    }

    suspend fun pollStatus() = execute {
        if (isBusyInTransaction || !NativeHalBridge.isLoaded) return@execute
        pollStatusInternal()
    }

    suspend fun printReceipt(title: String, bodyText: String, qrPayload: String): Boolean = execute {
        if (!NativeHalBridge.isLoaded) return@execute false
        isBusyInTransaction = true
        try {
            val statusCode = pollStatusInternal()
            if (statusCode == 7 || statusCode == 3 || statusCode == 4 || statusCode == 5) {
                return@execute false
            }
            val bytes = NativeHalBridge.nativeMasungBuildReceiptBytes(title, bodyText, qrPayload)
            val conn = connection
            val out = epOut
            if (conn != null && out != null) {
                var offset = 0
                while (offset < bytes.size) {
                    val chunk = minOf(4096, bytes.size - offset)
                    val slice = bytes.copyOfRange(offset, offset + chunk)
                    val written = conn.bulkTransfer(out, slice, chunk, 3000)
                    if (written <= 0) return@execute false
                    offset += written
                }
                return@execute true
            }
            val serial = serialPortFallback
            if (!serial.isNullOrBlank()) {
                return@execute NativeHalBridge.nativeMasungSerialPrint(serial, 115200, bytes) == 0
            }
            false
        } finally {
            isBusyInTransaction = false
        }
    }

    private fun openUsb(usb: UsbManager, device: UsbDevice): Boolean {
        if (device.interfaceCount == 0) return false
        runCatching {
            usbInterface?.let { connection?.releaseInterface(it) }
            connection?.close()
        }
        connection = null
        usbInterface = null
        val intf = device.getInterface(0)
        var inEp: UsbEndpoint? = null
        var outEp: UsbEndpoint? = null
        for (i in 0 until intf.endpointCount) {
            val ep = intf.getEndpoint(i)
            if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (ep.direction == UsbConstants.USB_DIR_OUT) outEp = ep
                else inEp = ep
            }
        }
        val conn = usb.openDevice(device) ?: return false
        if (!conn.claimInterface(intf, true) || outEp == null) {
            conn.close()
            return false
        }
        connection = conn
        usbInterface = intf
        epOut = outEp
        epIn = inEp
        return true
    }

    private fun pollStatusInternal(): Int {
        val conn = connection ?: return 1
        val out = epOut ?: return 1
        val inp = epIn ?: run {
            updateState(DeviceHealthState.READY, "Masung USB connected (write-only)")
            return 0
        }
        val query = NativeHalBridge.nativeMasungStatusQuery()
        if (conn.bulkTransfer(out, query, query.size, 800) <= 0) {
            updateState(DeviceHealthState.FAULTED, "Printer write timeout")
            return 1
        }
        val rx = ByteArray(16)
        val n = conn.bulkTransfer(inp, rx, rx.size, 500)
        if (n < 4) {
            updateState(DeviceHealthState.READY, "Masung USB ready")
            return 0
        }
        val code = NativeHalBridge.nativeMasungDecodeStatus(rx.copyOf(4))
        when (code) {
            0 -> updateState(DeviceHealthState.READY, "Masung 80mm ready (Paper OK)")
            3 -> updateState(DeviceHealthState.FAULTED, "Printer cover is open", "COVER_OPEN")
            4 -> updateState(DeviceHealthState.FAULTED, "Printer cutter jam", "CUTTER_JAM")
            5 -> updateState(DeviceHealthState.FAULTED, "Print head overheated", "OVERHEAT")
            7 -> updateState(DeviceHealthState.FAULTED, "Paper roll empty — Digital receipt fallback active", "PAPER_OUT")
            8 -> updateState(DeviceHealthState.WARNING, "Paper near end — Schedule refill", "PAPER_LOW")
            else -> updateState(DeviceHealthState.WARNING, "Printer status code $code")
        }
        return code
    }

    override fun shutdown() {
        try {
            usbInterface?.let { connection?.releaseInterface(it) }
            connection?.close()
        } catch (_: Exception) {
        }
        super.shutdown()
    }
}
