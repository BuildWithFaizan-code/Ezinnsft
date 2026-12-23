package com.ezinn.kiosk.hardware.hal

import android.app.ActivityManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Environment
import android.util.Log
import com.ezinn.kiosk.domain.model.DeviceHealthState
import com.ezinn.kiosk.domain.model.DeviceType
import com.ezinn.kiosk.hardware.jni.NativeHalBridge
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.MlKit
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONArray
import org.json.JSONObject
import product.idcard.android.IDCardAPI
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * KR160 (Wintone / Sinosecu VID 0x0828 PID 0x1002) ID, Passport & Driving License Scanner Driver.
 * Captures high-res 5MP document images via Wintone IDCardAPI (`libAndroidIDCard.so`), extracts
 * Wintone template / MRZ / barcode fields, and runs offline ML Kit OCR + Barcode scanning as
 * fallback/enhancement so ANY document type yields its image and key details.
 */
class Kr160ScannerDriver(private val context: Context? = null) : BaseDeviceActor(DeviceType.KR160_ID_SCANNER) {

    data class CaptureOutput(
        val payload: String,
        val imagePath: String? = null
    )

    interface ExternalVendorSdkHook {
        fun isConnected(): Boolean
        fun triggerCaptureMrz(): String?
        fun triggerCaptureDocument(forceCapture: Boolean): CaptureOutput? =
            triggerCaptureMrz()?.let { CaptureOutput(it, null) }
    }

    @Volatile
    var vendorHook: ExternalVendorSdkHook? = null

    private var wintoneApi: IDCardAPI? = null
    private var wintoneInitialized = false
    private var mlKitInitialized = false
    private var kernelDirPath: String? = null
    private var lastInitError: Int = -1
    private var consecutiveOnlineMisses: Int = 0
    @Volatile private var lastFailedInitMs: Long = 0L
    private var healthTick: Int = 0
    private val promptedUsbIds = HashSet<Int>()

    companion object {
        private const val ACTION_KR160_USB_PERMISSION = "com.ezinn.kiosk.USB_PERMISSION"
        private const val WINTONE_VID = 0x0828
        private val COMPETING_SCANNER_PACKAGES = listOf(
            "demo.test.com.testidcard"
        )
    }

    private fun usbManager(): UsbManager? =
        context?.getSystemService(Context.USB_SERVICE) as? UsbManager

    private fun hasVendorCameraLibrary(): Boolean {
        val libDir = context?.applicationInfo?.nativeLibraryDir ?: return true
        return File(libDir, System.mapLibraryName("CamDll2")).isFile ||
            File(libDir, System.mapLibraryName("CamDll")).isFile ||
            File(libDir, System.mapLibraryName("AndroidIDCard")).isFile
    }

    private fun missingVendorCameraLibraryDetail(): String =
        "KR160 SDK dependency missing: libCamDll2.so / libCamDll.so (arm64-v8a)"

    private fun isPhysicalScannerAttached(): Boolean {
        val usb = usbManager() ?: return true
        val viaUsbManager = usb.deviceList.values.any { it.vendorId == WINTONE_VID }
        if (viaUsbManager) return true
        // Early in Android boot UsbManager can lag behind sysfs enumeration by 1-2s
        return runCatching {
            File("/sys/bus/usb/devices").listFiles()?.any { dir ->
                File(dir, "idVendor").takeIf { it.isFile }
                    ?.readText()?.trim()?.equals("0828", ignoreCase = true) == true
            } == true
        }.getOrDefault(false)
    }

    private fun releaseCompetingScannerHolders() {
        val am = context?.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
        for (pkg in COMPETING_SCANNER_PACKAGES) {
            runCatching { am.killBackgroundProcesses(pkg) }
        }
    }

    /**
     * Wintone's native libCamDll2.so / libIDCard.so opens /dev/bus/usb/%03u/%03u directly via POSIX open()
     * rather than accepting an Android UsbDeviceConnection FD. On every reboot or USB re-enumeration,
     * ueventd resets /dev/bus/usb nodes to 0660 (root:usb), causing InitIDCard() to fail with rc=2.
     * Matching Wintone's official TestIdcard SDK implementation for rooted kiosk boards, unlock the
     * USB bus nodes via factory `su` whenever the KR160 node is not yet rw-accessible to our UID.
     */
    private fun ensureKioskUsbNodesAccessible() {
        val wintoneNodes = usbManager()?.deviceList?.values
            ?.filter { it.vendorId == WINTONE_VID }
            ?.map { File(it.deviceName) }
            .orEmpty()

        val alreadyAccessible = wintoneNodes.isNotEmpty() && wintoneNodes.all { it.canRead() && it.canWrite() }
        if (alreadyAccessible) return

        val suPath = listOf("/system/xbin/su", "/system/bin/su", "su")
            .firstOrNull { path -> path == "su" || File(path).exists() } ?: return

        runCatching {
            val proc = Runtime.getRuntime().exec(suPath)
            DataOutputStream(proc.outputStream).use { os ->
                os.writeBytes("chmod -R 777 /dev/bus/usb/\n")
                os.flush()
                os.writeBytes("exit\n")
                os.flush()
            }
            proc.waitFor(2, TimeUnit.SECONDS)
        }.onFailure { e ->
            Log.w("KR160", "Kiosk USB node chmod via su skipped/failed: ${e.message}")
        }
    }

    private fun checkAndRequestUsbPermissionsIfNeeded(): UsbDevice? {
        val ctx = context ?: return null
        val usb = usbManager() ?: return null
        val unpermitted = usb.deviceList.values.firstOrNull { dev ->
            dev.vendorId == WINTONE_VID && !usb.hasPermission(dev)
        } ?: return null
        if (promptedUsbIds.add(unpermitted.deviceId)) {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pi = PendingIntent.getBroadcast(
                ctx,
                4200 + (unpermitted.deviceId and 0xFF),
                Intent(ACTION_KR160_USB_PERMISSION).setPackage(ctx.packageName),
                flags
            )
            runCatching { usb.requestPermission(unpermitted, pi) }
        }
        return unpermitted
    }

    private fun onlineReadyLabel(): String {
        val api = wintoneApi
        val devName = runCatching { api?.GetCurrentDevice().orEmpty() }.getOrDefault("")
        val sn = runCatching { api?.GetDeviceSN().orEmpty() }.getOrDefault("")
        val suffix = listOf(devName, sn).filter { it.isNotBlank() }.joinToString(" • ")
        return if (suffix.isNotBlank()) "KR160 Online ($suffix)" else "KR160 Wintone Scanner ready"
    }

    suspend fun probe(): Boolean = execute {
        val hook = vendorHook
        if (hook != null) {
            val ok = hook.isConnected()
            if (ok) updateState(DeviceHealthState.READY, "KR160 Passport Scanner online (Hook)")
            else updateState(DeviceHealthState.DISCONNECTED, "KR160 waiting for USB/SDK hook")
            return@execute ok
        }

        if (!IDCardAPI.isNativeLoaded()) {
            updateState(DeviceHealthState.DISCONNECTED, "KR160 Wintone .so unavailable on this ABI")
            return@execute false
        }

        if (!hasVendorCameraLibrary()) {
            updateState(DeviceHealthState.DISCONNECTED, missingVendorCameraLibraryDetail())
            return@execute false
        }

        if (!isPhysicalScannerAttached()) {
            if (wintoneInitialized) {
                runCatching { wintoneApi?.FreeIDCard() }
                wintoneInitialized = false
            }
            updateState(DeviceHealthState.DISCONNECTED, "KR160 scanner unplugged (VID 0x0828 not on USB bus)")
            return@execute false
        }

        // Reset backoff on explicit boot/manual probe so scanner connects immediately
        lastFailedInitMs = 0L
        val ok = ensureWintoneInitialized(verifyOnline = true)
        if (ok) {
            consecutiveOnlineMisses = 0
            updateState(DeviceHealthState.READY, onlineReadyLabel())
        } else {
            // Wintone opens /dev/bus/usb directly via native libusb on kiosk ROMs;
            // only request Android UsbManager permission if direct native init failed.
            val pendingDev = checkAndRequestUsbPermissionsIfNeeded()
            if (pendingDev != null && kernelDirPath != null) {
                updateState(
                    DeviceHealthState.WARNING,
                    "Grant USB permission for KR160 Scanner (VID=%04X PID=%04X)".format(pendingDev.vendorId, pendingDev.productId)
                )
                return@execute false
            }
            val msg = when {
                kernelDirPath == null -> "KR160 resource folder missing (/sdcard/AndroidWTone/IDCardProdTest)"
                lastInitError != 0 -> "KR160 InitIDCard error ($lastInitError) or scanner busy"
                else -> "KR160 scanner offline (VID 0x0828)"
            }
            updateState(DeviceHealthState.DISCONNECTED, msg)
        }
        ok
    }

    suspend fun pollHealth() = execute {
        if (isBusyInTransaction || vendorHook != null || !IDCardAPI.isNativeLoaded()) return@execute
        if (!hasVendorCameraLibrary()) {
            updateState(DeviceHealthState.DISCONNECTED, missingVendorCameraLibraryDetail())
            return@execute
        }
        if (!isPhysicalScannerAttached()) {
            if (wintoneInitialized) {
                runCatching { wintoneApi?.FreeIDCard() }
                wintoneInitialized = false
            }
            updateState(DeviceHealthState.DISCONNECTED, "KR160 scanner unplugged (VID 0x0828)")
            return@execute
        }
        if (!wintoneInitialized) {
            if (ensureWintoneInitialized(verifyOnline = true)) {
                consecutiveOnlineMisses = 0
                updateState(DeviceHealthState.READY, onlineReadyLabel())
            } else {
                val pendingDev = checkAndRequestUsbPermissionsIfNeeded()
                if (pendingDev != null && kernelDirPath != null) {
                    updateState(
                        DeviceHealthState.WARNING,
                        "Grant USB permission for KR160 Scanner (VID=%04X PID=%04X)".format(pendingDev.vendorId, pendingDev.productId)
                    )
                }
            }
            return@execute
        }
        // Keep KR160 awake without dropping state on a single transient USB status glitch
        healthTick++
        if (healthTick % 3 == 0) {
            val api = wintoneApi ?: return@execute
            val st = runCatching { api.CheckDeviceOnlineEx() }.getOrDefault(1)
            if (st == 2 || st == 3) {
                consecutiveOnlineMisses++
                if (consecutiveOnlineMisses >= 3) {
                    Log.w("KR160", "CheckDeviceOnlineEx=$st x$consecutiveOnlineMisses — silently re-initializing handle")
                    runCatching { api.FreeIDCard() }
                    wintoneInitialized = false
                    if (ensureWintoneInitialized(verifyOnline = false)) {
                        consecutiveOnlineMisses = 0
                        updateState(DeviceHealthState.READY, "KR160 Wintone Scanner ready")
                    } else {
                        updateState(DeviceHealthState.DISCONNECTED, "KR160 scanner offline (re-init rc=$lastInitError)")
                    }
                }
            } else {
                consecutiveOnlineMisses = 0
                runCatching { api.SetIOStatus(5, 1) }
                if (snapshot().state != DeviceHealthState.READY) {
                    updateState(DeviceHealthState.READY, "KR160 Wintone Scanner ready")
                }
            }
        }
    }

    suspend fun captureDocument(forceCapture: Boolean = false): CaptureOutput? = execute {
        isBusyInTransaction = true
        try {
            val hook = vendorHook
            if (hook != null) {
                return@execute hook.triggerCaptureDocument(forceCapture)
            }
            captureViaWintone(forceCapture)
        } finally {
            isBusyInTransaction = false
        }
    }

    suspend fun captureRawMrz(): String? = captureDocument(false)?.payload

    fun parseMrzNative(rawMrz: String) = NativeHalBridge.parseMrz(rawMrz)

    private fun resolveKernelDir(): String? {
        val extRoot = runCatching { Environment.getExternalStorageDirectory().absolutePath }.getOrNull()
        val candidates = buildList {
            add("/sdcard/androidWTone/IDCardProdTest")
            add("/sdcard/AndroidWTone/IDCardProdTest")
            if (!extRoot.isNullOrBlank()) {
                add("$extRoot/androidWTone/IDCardProdTest")
                add("$extRoot/AndroidWTone/IDCardProdTest")
            }
            context?.let {
                add(File(it.filesDir, "idcardocr").absolutePath)
                add(File(it.getExternalFilesDir(null), "IDCardProdTest").absolutePath)
            }
        }.distinct()

        return candidates.firstOrNull { dir ->
            val f = File(dir)
            f.exists() && f.isDirectory && File(f, "IDCardConfig.ini").exists()
        }
    }

    private fun ensureWintoneInitialized(verifyOnline: Boolean = false): Boolean {
        val dir = resolveKernelDir()
        kernelDirPath = dir
        if (dir == null) return false

        val api = wintoneApi ?: IDCardAPI().also { wintoneApi = it }
        if (wintoneInitialized) {
            if (!verifyOnline) return true
            val st = runCatching { api.CheckDeviceOnlineEx() }.getOrDefault(1)
            if (st != 2 && st != 3) {
                consecutiveOnlineMisses = 0
                return true
            }
            if (isPhysicalScannerAttached() && consecutiveOnlineMisses < 2) {
                consecutiveOnlineMisses++
                return true
            }
            runCatching { api.FreeIDCard() }
            wintoneInitialized = false
        }

        // Back off briefly after a failed background init so we do not hammer the USB bus
        val sinceFail = System.currentTimeMillis() - lastFailedInitMs
        if (lastInitError != 0 && lastFailedInitMs > 0L && sinceFail < 6_000L) return false

        releaseCompetingScannerHolders()
        ensureKioskUsbNodesAccessible()

        val dirWithSlash = if (dir.endsWith("/")) dir else "$dir/"
        var rc = runCatching { api.InitIDCard("", 1, dirWithSlash) }.getOrDefault(-1)
        if (rc != 0) {
            Log.w("KR160", "InitIDCard($dirWithSlash) returned rc=$rc — unlocking USB & releasing competing holders, retrying")
            runCatching { api.FreeIDCard() }
            releaseCompetingScannerHolders()
            ensureKioskUsbNodesAccessible()
            Thread.sleep(450)
            rc = runCatching { api.InitIDCard("", 1, dirWithSlash) }.getOrDefault(-1)
        }
        lastInitError = rc
        if (rc != 0) {
            lastFailedInitMs = System.currentTimeMillis()
            Log.w("KR160", "InitIDCard($dirWithSlash) failed rc=$rc (needs /dev/bus/usb access for UID — see USB perms)")
            return false
        }
        lastFailedInitMs = 0L

        runCatching {
            api.SetConfigByFile("$dir/IDCardConfig.ini")
            api.SetLanguage(1)
            api.SetIOStatus(5, 1)
        }
        val online = runCatching { api.CheckDeviceOnlineEx() }.getOrDefault(1)
        if (online == 2 && !isPhysicalScannerAttached()) {
            runCatching { api.FreeIDCard() }
            wintoneInitialized = false
            return false
        }
        consecutiveOnlineMisses = 0
        wintoneInitialized = true
        return true
    }

    private fun captureViaWintone(forceCapture: Boolean): CaptureOutput? {
        if (!IDCardAPI.isNativeLoaded()) return null
        if (!ensureWintoneInitialized(verifyOnline = false)) return null
        val api = wintoneApi ?: return null

        val detected = if (forceCapture) 1 else runCatching { api.DetectDocument() }.getOrDefault(0)
        if (detected < 0) {
            consecutiveOnlineMisses++
            if (consecutiveOnlineMisses >= 4) {
                runCatching { api.FreeIDCard() }
                wintoneInitialized = false
                ensureWintoneInitialized(verifyOnline = false)
            }
            return null
        }
        consecutiveOnlineMisses = 0
        if (detected != 1) return null

        updateState(DeviceHealthState.BUSY, "Scanning document image & extracting data...")
        runCatching {
            api.SetIOStatus(5, 0)
            api.SetIOStatus(6, 0)
        }

        val cacheRoot = context?.cacheDir ?: File("/data/local/tmp")
        val outImg = File(cacheRoot, "kr160_scan_${System.currentTimeMillis()}.jpg")
        outImg.parentFile?.mkdirs()

        val cardTypeFlags = IntArray(1) { -1 }
        var mainId = runCatching { api.AutoProcessIDCard(cardTypeFlags) }.getOrDefault(-1)

        if (mainId <= 0 && forceCapture) {
            runCatching { api.AcquireImage(0) }
            mainId = runCatching { api.AutoProcessIDCard(cardTypeFlags) }.getOrDefault(-1)
        }

        val docTitle = if (mainId > 0) runCatching { api.GetIDCardName().orEmpty() }.getOrDefault("") else ""
        val fieldsMap = linkedMapOf<String, String>()

        if (mainId > 0 && mainId != 10000) {
            for (i in 1 until 50) {
                val fname = runCatching { api.GetFieldName(i) }.getOrNull() ?: break
                val fval = runCatching { api.GetRecogResult(i) }.getOrNull().orEmpty().trim()
                if (fname.isNotBlank() && fval.isNotBlank()) {
                    fieldsMap[fname.trim()] = fval
                }
            }
        }

        val barcodes = mutableListOf<String>()
        if ((cardTypeFlags[0] and 4) > 0 || mainId <= 0) {
            val count = runCatching { api.GetBarcodeCount() }.getOrDefault(0)
            for (i in 0 until count) {
                val bc = runCatching { api.GetBarcodeRecogResult(i) }.getOrNull().orEmpty().trim()
                if (bc.isNotBlank()) barcodes.add(bc)
            }
            if (barcodes.isEmpty()) {
                val singleBc = runCatching { api.RecogBarCode() }.getOrNull().orEmpty().trim()
                if (singleBc.isNotBlank()) barcodes.add(singleBc)
            }
        }

        // Save visible RGB document image (31 = white + IR + UV + head; white writes to outImg directly)
        var saved = runCatching { api.SaveImageEx(outImg.absolutePath, 31) }.getOrDefault(-1)
        if (!outImg.exists() || outImg.length() == 0L) {
            saved = runCatching { api.SaveImageEx(outImg.absolutePath, 1) }.getOrDefault(-1)
        }
        if (!outImg.exists() || outImg.length() == 0L) {
            saved = runCatching { api.SaveImage(outImg.absolutePath) }.getOrDefault(-1)
        }
        if (outImg.exists() && outImg.length() > 0L) {
            outImg.setReadable(true, false)
        }

        // Always extract ML Kit OCR & 2D/1D Barcodes from captured image for universal ID/DL support
        var ocrText = ""
        val mlBarcodes = mutableListOf<String>()
        if (outImg.exists() && outImg.length() > 0L) {
            val ml = runMlKitOnImage(outImg)
            ocrText = ml.first
            mlBarcodes.addAll(ml.second)
        }

        runCatching { api.SetIOStatus(5, 1) }
        updateState(DeviceHealthState.READY, "KR160 ready (${if (mainId > 0) docTitle.ifBlank { "ID #$mainId" } else "Image + OCR"})")

        val allBarcodes = (barcodes + mlBarcodes).distinct()
        val hasReadableData = mainId > 0 || fieldsMap.isNotEmpty() || allBarcodes.isNotEmpty() || ocrText.trim().length >= 12
        if (!hasReadableData) {
            if (outImg.exists()) outImg.delete()
            return if (forceCapture) {
                CaptureOutput("""{"source":"KR160_EMPTY"}""", null)
            } else {
                null
            }
        }

        val json = JSONObject().apply {
            put("source", "KR160_WINTONE")
            put("mainId", mainId)
            put("docTitle", docTitle)
            put("imageSaved", saved)
            put("imagePath", if (outImg.exists() && outImg.length() > 0L) outImg.absolutePath else "")
            put("fields", JSONObject().apply {
                fieldsMap.forEach { (k, v) -> put(k, v) }
            })
            put("barcodes", JSONArray(allBarcodes))
            put("ocrText", ocrText)
        }.toString()

        return CaptureOutput(
            payload = json,
            imagePath = if (outImg.exists() && outImg.length() > 0L) outImg.absolutePath else null
        )
    }

    private fun runMlKitOnImage(imageFile: File): Pair<String, List<String>> {
        return try {
            val ctx = context ?: return "" to emptyList()
            if (!mlKitInitialized) {
                runCatching { MlKit.initialize(ctx) }
                mlKitInitialized = true
            }
            val bmp = BitmapFactory.decodeFile(imageFile.absolutePath) ?: return "" to emptyList()
            val input = InputImage.fromBitmap(bmp, 0)

            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            val textResult = Tasks.await(recognizer.process(input), 6, TimeUnit.SECONDS)
            val ocrText = textResult?.text.orEmpty()
            recognizer.close()

            val scanner = BarcodeScanning.getClient()
            val bcList = Tasks.await(scanner.process(input), 4, TimeUnit.SECONDS)
                ?.mapNotNull { it.rawValue?.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
            scanner.close()

            bmp.recycle()
            ocrText to bcList
        } catch (e: Exception) {
            Log.w("KR160", "ML Kit OCR/Barcode failed: ${e.message}")
            "" to emptyList()
        }
    }

    override fun shutdown() {
        runCatching {
            if (wintoneInitialized) {
                wintoneApi?.SetIOStatus(5, 0)
                wintoneApi?.FreeIDCard()
                wintoneInitialized = false
            }
        }
        super.shutdown()
    }
}
