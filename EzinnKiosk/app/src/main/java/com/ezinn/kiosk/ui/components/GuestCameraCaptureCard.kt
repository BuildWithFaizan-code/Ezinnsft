package com.ezinn.kiosk.ui.components

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.ezinn.kiosk.ui.theme.EzinnColors
import java.io.File
import java.io.FileOutputStream

private data class KioskCameraOption(
    val id: String,
    val label: String,
    val sensorOrientation: Int,
    val previewSize: Size
)

/**
 * Compact live camera verification card displayed on Check-In Confirm Details.
 * Opens the kiosk front/USB Camera2 stream automatically, captures a JPEG guest photo,
 * and allows retaking or switching lenses if multiple USB cameras are attached.
 */
@Composable
fun GuestCameraCaptureCard(
    capturedPhotoPath: String?,
    isSimulationMode: Boolean,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    onPhotoCaptured: (String) -> Unit,
    onClearPhoto: () -> Unit,
    onCamerasDetected: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val cameraManager = remember(context) {
        context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    }

    val cameras = remember(cameraManager) {
        discoverKioskCameras(cameraManager)
    }

    LaunchedEffect(cameras.size) {
        onCamerasDetected(cameras.isNotEmpty())
    }

    var hasCameraPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasCameraPerm = granted
    }
    LaunchedEffect(Unit) {
        if (!hasCameraPerm) {
            permLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    var selectedCameraIndex by remember(cameras) { mutableIntStateOf(0) }
    var isCapturing by remember { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var triggerCaptureFn by remember { mutableStateOf<(() -> Unit)?>(null) }

    val activeCamera = cameras.getOrNull(selectedCameraIndex)
    val capturedBitmap = remember(capturedPhotoPath) {
        capturedPhotoPath?.let { path ->
            runCatching { BitmapFactory.decodeFile(path)?.asImageBitmap() }.getOrNull()
        }
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        color = EzinnColors.SurfaceElevated,
        border = BorderStroke(
            1.5.dp,
            if (capturedBitmap != null) EzinnColors.EmeraldOk else EzinnColors.CyanGlow
        )
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(if (compact) 14.dp else 18.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (capturedBitmap != null) "GUEST PHOTO VERIFIED"
                        else "LIVE GUEST CAMERA",
                        color = if (capturedBitmap != null) EzinnColors.EmeraldOk else EzinnColors.CyanGlow,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        if (capturedBitmap != null) {
                            "Guest face picture attached."
                        } else if (activeCamera != null) {
                            "Look at ${activeCamera.label} & tap Take Photo."
                        } else {
                            "No hardware camera detected — attach snapshot."
                        },
                        color = EzinnColors.TextSecondary,
                        fontSize = if (compact) 11.sp else 13.sp
                    )
                }

                if (capturedBitmap == null && cameras.size > 1) {
                    OutlinedButton(
                        onClick = {
                            cameraError = null
                            selectedCameraIndex = (selectedCameraIndex + 1) % cameras.size
                        },
                        border = BorderStroke(1.dp, EzinnColors.BorderBright)
                    ) {
                        Icon(Icons.Default.Cameraswitch, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Cam ${activeCamera?.id ?: ""}", fontSize = 11.sp)
                    }
                }
            }

            // Compact Portrait Camera Preview / Captured Image Window (matches upright USB sensor portrait framing)
            val previewW = if (compact) 195.dp else 225.dp
            val previewH = if (compact) 260.dp else 300.dp
            Box(
                modifier = Modifier
                    .width(previewW)
                    .height(previewH)
                    .align(Alignment.CenterHorizontally)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.Black)
                    .border(
                        1.5.dp,
                        if (capturedBitmap != null) EzinnColors.EmeraldOk else EzinnColors.CyanGlow.copy(alpha = 0.6f),
                        RoundedCornerShape(14.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                when {
                    capturedBitmap != null -> {
                        Image(
                            bitmap = capturedBitmap,
                            contentDescription = "Captured Guest Picture",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(10.dp)
                                .clip(RoundedCornerShape(50))
                                .background(EzinnColors.SuccessBg)
                                .border(1.dp, EzinnColors.EmeraldOk, RoundedCornerShape(50))
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = EzinnColors.EmeraldOk, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("PHOTO VERIFIED", color = EzinnColors.EmeraldOk, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    !hasCameraPerm -> {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Camera permission needed for guest photo capture", color = EzinnColors.AmberGold, fontSize = 13.sp)
                            Button(onClick = { permLauncher.launch(Manifest.permission.CAMERA) }) {
                                Text("Grant Camera Permission")
                            }
                        }
                    }

                    activeCamera != null -> {
                        Camera2LiveTexturePreview(
                            cameraManager = cameraManager,
                            cameraOption = activeCamera,
                            context = context,
                            onCaptureReady = { fn -> triggerCaptureFn = fn },
                            onCapturingChanged = { capturing -> isCapturing = capturing },
                            onError = { msg -> cameraError = msg },
                            onPhotoSaved = { path ->
                                cameraError = null
                                onPhotoCaptured(path)
                            }
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(10.dp)
                                .clip(RoundedCornerShape(50))
                                .background(Color(0xAA041A16))
                                .border(1.dp, EzinnColors.CyanGlow, RoundedCornerShape(50))
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("LIVE CAMERA • ${activeCamera.label}", color = EzinnColors.CyanGlow, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    else -> {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Default.CameraAlt, contentDescription = null, tint = EzinnColors.TextMuted, modifier = Modifier.size(44.dp))
                            Text(
                                if (isSimulationMode) "Simulator Camera Ready" else "USB Camera Not Found",
                                color = EzinnColors.TextSecondary,
                                fontSize = 14.sp
                            )
                        }
                    }
                }
            }

            cameraError?.let { err ->
                Text(err, color = EzinnColors.CoralError, fontSize = 12.sp)
            }

            // Action Buttons
            if (capturedBitmap != null) {
                OutlinedButton(
                    onClick = {
                        cameraError = null
                        onClearPhoto()
                    },
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, EzinnColors.BorderBright)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Retake Guest Picture", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
            } else if (activeCamera != null && hasCameraPerm) {
                Button(
                    onClick = { triggerCaptureFn?.invoke() },
                    enabled = !isCapturing && triggerCaptureFn != null,
                    modifier = Modifier.fillMaxWidth().height(54.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.EmeraldOk, contentColor = Color(0xFF041A16))
                ) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (isCapturing) "Capturing Guest Photo..." else "Take Guest Photo",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            } else if (activeCamera == null) {
                Button(
                    onClick = {
                        val path = saveSyntheticTestPhoto(context)
                        if (path != null) onPhotoCaptured(path)
                    },
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.SkyAccent, contentColor = Color(0xFF041827))
                ) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Attach Test Guest Snapshot", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@SuppressLint("MissingPermission")
@Composable
private fun Camera2LiveTexturePreview(
    cameraManager: CameraManager,
    cameraOption: KioskCameraOption,
    context: Context,
    onCaptureReady: ((() -> Unit)?) -> Unit,
    onCapturingChanged: (Boolean) -> Unit,
    onError: (String) -> Unit,
    onPhotoSaved: (String) -> Unit
) {
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }

    DisposableEffect(cameraOption.id, textureViewRef) {
        val tv = textureViewRef
        if (tv == null) {
            onDispose { }
        } else {
            val thread = HandlerThread("KioskCamera-${cameraOption.id}").apply { start() }
            val handler = Handler(thread.looper)
            var closed = false
            var cameraDevice: CameraDevice? = null
            var captureSession: CameraCaptureSession? = null
            var imageReader: ImageReader? = null

            fun cleanup() {
                if (closed) return
                closed = true
                onCaptureReady(null)
                runCatching { captureSession?.close() }
                runCatching { cameraDevice?.close() }
                runCatching { imageReader?.close() }
                captureSession = null
                cameraDevice = null
                imageReader = null
                thread.quitSafely()
            }

            fun applyPreviewTransform(viewW: Int, viewH: Int) {
                if (viewW <= 0 || viewH <= 0) return
                val bufW = cameraOption.previewSize.width.toFloat()
                val bufH = cameraOption.previewSize.height.toFloat()
                val matrix = Matrix()
                val centerX = viewW / 2f
                val centerY = viewH / 2f
                // Kiosk USB camera (1280x720) is mounted rotated 90 deg relative to portrait screen;
                // scale pre-rotation dimensions to fill portrait box and rotate 270 deg CW (-90 deg) upright.
                val scale = maxOf(viewW / bufH, viewH / bufW)
                matrix.setScale((bufW * scale) / viewW, (bufH * scale) / viewH, centerX, centerY)
                matrix.postRotate(270f, centerX, centerY)
                tv.post { tv.setTransform(matrix) }
            }

            fun openCameraNow(st: SurfaceTexture) {
                if (closed) return
                st.setDefaultBufferSize(cameraOption.previewSize.width, cameraOption.previewSize.height)
                applyPreviewTransform(tv.width, tv.height)

                val reader = ImageReader.newInstance(
                    cameraOption.previewSize.width,
                    cameraOption.previewSize.height,
                    ImageFormat.JPEG,
                    2
                )
                imageReader = reader
                reader.setOnImageAvailableListener({ r ->
                    val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                    try {
                        val buf = img.planes[0].buffer
                        val bytes = ByteArray(buf.remaining())
                        buf.get(bytes)
                        val savedPath = saveGuestJpeg(context, bytes, cameraOption.sensorOrientation)
                        tv.post {
                            onCapturingChanged(false)
                            if (savedPath != null) onPhotoSaved(savedPath)
                            else onError("Failed to save guest photo")
                        }
                    } finally {
                        img.close()
                    }
                }, handler)

                runCatching {
                    cameraManager.openCamera(cameraOption.id, object : CameraDevice.StateCallback() {
                        override fun onOpened(cam: CameraDevice) {
                            if (closed) {
                                cam.close()
                                return
                            }
                            cameraDevice = cam
                            val previewSurface = Surface(st)
                            val stillSurface = reader.surface
                            runCatching {
                                @Suppress("DEPRECATION")
                                cam.createCaptureSession(
                                    listOf(previewSurface, stillSurface),
                                    object : CameraCaptureSession.StateCallback() {
                                        override fun onConfigured(session: CameraCaptureSession) {
                                            if (closed) {
                                                session.close()
                                                return
                                            }
                                            captureSession = session
                                            runCatching {
                                                val previewReq = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                                    addTarget(previewSurface)
                                                    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                                }.build()
                                                session.setRepeatingRequest(previewReq, null, handler)
                                            }.onFailure { err ->
                                                tv.post { onError("Preview error: ${err.message}") }
                                            }

                                            tv.post {
                                                onCaptureReady {
                                                    val s = captureSession ?: return@onCaptureReady
                                                    val c = cameraDevice ?: return@onCaptureReady
                                                    onCapturingChanged(true)
                                                    handler.post {
                                                        runCatching {
                                                            val stillReq = c.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                                                                addTarget(stillSurface)
                                                                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                                            }.build()
                                                            s.capture(stillReq, null, handler)
                                                        }.onFailure { err ->
                                                            tv.post {
                                                                onCapturingChanged(false)
                                                                onError("Capture error: ${err.message}")
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }

                                        override fun onConfigureFailed(session: CameraCaptureSession) {
                                            tv.post { onError("Camera session configure failed (ID ${cameraOption.id})") }
                                        }
                                    },
                                    handler
                                )
                            }.onFailure { err ->
                                tv.post { onError("Camera session error: ${err.message}") }
                            }
                        }

                        override fun onDisconnected(cam: CameraDevice) {
                            cam.close()
                            cameraDevice = null
                        }

                        override fun onError(cam: CameraDevice, error: Int) {
                            cam.close()
                            cameraDevice = null
                            tv.post { onError("Camera ${cameraOption.id} hardware error ($error)") }
                        }
                    }, handler)
                }.onFailure { err ->
                    tv.post { onError("Unable to open camera ${cameraOption.id}: ${err.message}") }
                }
            }

            tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                    openCameraNow(surface)
                }

                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                    applyPreviewTransform(width, height)
                }

                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                    cleanup()
                    return true
                }

                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
            }

            if (tv.isAvailable) {
                tv.surfaceTexture?.let { openCameraNow(it) }
            }

            onDispose { cleanup() }
        }
    }

    AndroidView(
        factory = { ctx ->
            TextureView(ctx).also { textureViewRef = it }
        },
        modifier = Modifier.fillMaxSize()
    )
}

private fun discoverKioskCameras(manager: CameraManager): List<KioskCameraOption> {
    val ids = runCatching { manager.cameraIdList.toList() }.getOrDefault(emptyList())
    val parsed = ids.mapNotNull { id ->
        runCatching {
            val chars = manager.getCameraCharacteristics(id)
            val facing = chars.get(CameraCharacteristics.LENS_FACING) ?: CameraCharacteristics.LENS_FACING_EXTERNAL
            val sensorOrient = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
            val streamMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = streamMap?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
            val chosenSize = sizes
                .filter { it.width in 640..1920 && it.height in 480..1080 }
                .minByOrNull { kotlin.math.abs(it.width - 1280) }
                ?: sizes.firstOrNull()
                ?: Size(1280, 720)
            val label = when (facing) {
                CameraCharacteristics.LENS_FACING_FRONT -> "Front ($id)"
                CameraCharacteristics.LENS_FACING_BACK -> "Rear/Aux ($id)"
                else -> "USB Cam ($id)"
            }
            Triple(facing, KioskCameraOption(id, label, sensorOrient, chosenSize), id)
        }.getOrNull()
    }
    return parsed.sortedWith(
        compareBy<Triple<Int, KioskCameraOption, String>> {
            when (it.first) {
                CameraCharacteristics.LENS_FACING_FRONT -> 0
                CameraCharacteristics.LENS_FACING_EXTERNAL -> 1
                else -> 2
            }
        }.thenBy { it.third }
    ).map { it.second }
}

private fun saveGuestJpeg(context: Context, jpegBytes: ByteArray, sensorOrientation: Int): String? {
    return runCatching {
        val dir = File(context.filesDir, "guest_photos").apply { mkdirs() }
        val file = File(dir, "guest_${System.currentTimeMillis()}.jpg")
        val rawBitmap = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size)
        if (rawBitmap != null) {
            val rotateDeg = if (sensorOrientation == 180) 90f else 270f
            val m = Matrix().apply { postRotate(rotateDeg) }
            val finalBitmap = Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, m, true).also {
                if (it !== rawBitmap) rawBitmap.recycle()
            }
            FileOutputStream(file).use { out ->
                finalBitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
            finalBitmap.recycle()
        } else {
            FileOutputStream(file).use { it.write(jpegBytes) }
        }
        file.absolutePath
    }.getOrNull()
}

private fun saveSyntheticTestPhoto(context: Context): String? {
    return runCatching {
        val dir = File(context.filesDir, "guest_photos").apply { mkdirs() }
        val file = File(dir, "guest_sim_${System.currentTimeMillis()}.jpg")
        val bmp = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.rgb(16, 42, 46))
        FileOutputStream(file).use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 90, out) }
        bmp.recycle()
        file.absolutePath
    }.getOrNull()
}
