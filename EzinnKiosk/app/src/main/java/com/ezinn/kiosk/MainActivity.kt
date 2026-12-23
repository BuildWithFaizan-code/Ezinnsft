package com.ezinn.kiosk

import android.Manifest
import android.content.BroadcastReceiver
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.ezinn.kiosk.hardware.kiosk.KioskLockManager
import com.ezinn.kiosk.ui.screens.KioskRootApp
import com.ezinn.kiosk.ui.theme.EzinnKioskTheme

class MainActivity : ComponentActivity() {

    private var usbReceiver: BroadcastReceiver? = null
    private lateinit var app: EzinnKioskApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as EzinnKioskApp

        setContent {
            EzinnKioskTheme {
                KioskRootApp(orchestrator = app.orchestrator)
            }
        }

        KioskLockManager.applyImmersiveKioskMode(this)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 4001)
        }
        usbReceiver = KioskLockManager.registerUsbReceiver(this) {
            KioskLockManager.requestMissingUsbPermissions(this)
            app.hardwareClient.probeAllDevices()
        }
        // Register before requesting USB access so a fast permission result on boot is not lost.
        KioskLockManager.requestMissingUsbPermissions(this)
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (::app.isInitialized) {
            app.orchestrator.touchActivity()
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            KioskLockManager.applyImmersiveKioskMode(this)
            KioskLockManager.requestMissingUsbPermissions(this)
            if (::app.isInitialized) {
                app.hardwareClient.probeAllDevices()
            }
        }
    }

    override fun onDestroy() {
        usbReceiver?.let { runCatching { unregisterReceiver(it) } }
        super.onDestroy()
    }
}
