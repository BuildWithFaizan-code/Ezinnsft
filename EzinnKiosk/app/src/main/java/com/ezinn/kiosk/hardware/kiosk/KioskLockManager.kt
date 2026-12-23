package com.ezinn.kiosk.hardware.kiosk

import android.app.Activity
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager

/**
 * Hardens Android UI into full-bleed Kiosk mode:
 *  - Hides Android bottom navigation bar & status bar (unlike the test bench photo)
 *  - Keeps screen awake 24/7
 *  - Requests & handles USB device permissions cleanly without interrupting guest flows
 */
import java.util.Collections

object KioskLockManager {

    const val ACTION_USB_PERMISSION = "com.ezinn.kiosk.USB_PERMISSION"
    private val promptedDeviceIds = Collections.synchronizedSet(HashSet<Int>())

    fun applyImmersiveKioskMode(activity: Activity) {
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.window.setDecorFitsSystemWindows(false)
            activity.window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            activity.window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                )
        }

        // Enable Android LockTask if device owner is configured on the kiosk cabinet
        try {
            val dpm = activity.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            if (dpm.isLockTaskPermitted(activity.packageName)) {
                activity.startLockTask()
            }
        } catch (_: Exception) {
        }
    }

    fun requestMissingUsbPermissions(context: Context, forceReset: Boolean = false) {
        if (forceReset) promptedDeviceIds.clear()
        val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val itlRestInstalled = runCatching {
            context.packageManager.getPackageInfo("com.itl.Android_REST_API", 0) != null
        }.getOrDefault(false)
        // Leave FTDI 0x0403 to com.itl.Android_REST_API and Wintone 0x0828 to Kr160ScannerDriver's direct native libusb init
        val kioskVids = if (itlRestInstalled) {
            setOf(0x0519, 0x23D8)
        } else {
            setOf(0x0519, 0x0403, 0x23D8)
        }
        runCatching {
            for (dev in usbManager.deviceList.values) {
                if (dev.vendorId in kioskVids && !usbManager.hasPermission(dev) && promptedDeviceIds.add(dev.deviceId)) {
                    val permIntent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
                    val pi = PendingIntent.getBroadcast(context, dev.deviceId, permIntent, flags)
                    usbManager.requestPermission(dev, pi)
                    break
                }
            }
        }
    }

    fun registerUsbReceiver(context: Context, onChanged: () -> Unit): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                when (intent.action) {
                    ACTION_USB_PERMISSION -> onChanged()
                    UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                        promptedDeviceIds.clear()
                        onChanged()
                    }
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> onChanged()
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // RECEIVER_EXPORTED is required so system_server UsbService can deliver ACTION_USB_PERMISSION PendingIntent
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
        return receiver
    }
}
