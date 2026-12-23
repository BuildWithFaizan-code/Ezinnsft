package com.ezinn.kiosk.ui.screens

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.DoorFront
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ezinn.kiosk.domain.model.IdDocumentType
import com.ezinn.kiosk.domain.model.KioskCurrency
import com.ezinn.kiosk.domain.model.RoomStatus
import com.ezinn.kiosk.orchestrator.KioskOrchestrator
import com.ezinn.kiosk.orchestrator.KioskUiState
import com.ezinn.kiosk.ui.components.GuestCameraCaptureCard
import com.ezinn.kiosk.ui.components.KioskPaymentPanel
import com.ezinn.kiosk.ui.components.PulsingHardwareBeacon
import com.ezinn.kiosk.ui.components.ReceiptCardWidget
import com.ezinn.kiosk.ui.components.SampleMrzPresets
import com.ezinn.kiosk.ui.theme.EzinnColors

@Composable
fun CheckInRoomTypeScreen(
    uiState: KioskUiState,
    orchestrator: KioskOrchestrator
) {
    val cur = uiState.selectedCurrency
    val selected = uiState.selectedRoomType

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column {
                Text("Select Room Type", style = MaterialTheme.typography.headlineLarge, color = EzinnColors.TextPrimary)
                Text("Real-time hotel inventory • Choose currency & nights", color = EzinnColors.TextSecondary)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KioskCurrency.entries.forEach { c ->
                    val active = c == cur
                    Button(
                        onClick = { orchestrator.selectCurrencyAndRefreshRooms(c) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (active) EzinnColors.CyanGlow else EzinnColors.SurfaceElevated,
                            contentColor = if (active) Color(0xFF041A16) else EzinnColors.TextPrimary
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("${c.symbol} ${c.code}", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Room Types List
        uiState.roomTypes.forEach { type ->
            val isSelected = selected?.typeId == type.typeId
            val avail = type.availableCount > 0
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (avail) 1f else 0.45f)
                    .clip(RoundedCornerShape(18.dp))
                    .clickable(enabled = avail) { orchestrator.selectRoomTypeAndNights(type, uiState.checkInNights) },
                shape = RoundedCornerShape(18.dp),
                color = if (isSelected) EzinnColors.SurfaceHighlight else EzinnColors.SurfaceElevated,
                border = BorderStroke(if (isSelected) 2.dp else 1.dp, if (isSelected) EzinnColors.CyanGlow else EzinnColors.BorderSubtle)
            ) {
                Row(
                    modifier = Modifier.padding(20.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(type.name, style = MaterialTheme.typography.titleLarge, color = EzinnColors.TextPrimary)
                            Spacer(Modifier.width(10.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(if (avail) EzinnColors.SuccessBg else EzinnColors.ErrorBg)
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    if (avail) "${type.availableCount} AVAILABLE" else "SOLD OUT",
                                    color = if (avail) EzinnColors.EmeraldOk else EzinnColors.CoralError,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(type.subtitle, color = EzinnColors.TextSecondary, fontSize = 14.sp)
                        Spacer(Modifier.height(4.dp))
                        Text("${type.bedSummary} • ${type.amenities.joinToString(" • ")}", color = EzinnColors.TextMuted, fontSize = 12.sp)
                    }

                    Column(horizontalAlignment = Alignment.End) {
                        Text(cur.formatCents(type.rateFor(cur)), fontSize = 24.sp, fontWeight = FontWeight.Bold, color = EzinnColors.CyanGlow)
                        Text("per night", color = EzinnColors.TextMuted, fontSize = 12.sp)
                    }
                }
            }
        }

        // Nights Selector & Continue
        if (selected != null) {
            val roomTotal = selected.rateFor(cur) * uiState.checkInNights
            val deposit = if (uiState.enableSecurityDeposit) KioskOrchestrator.computeSecurityDepositCents(roomTotal, cur) else 0L
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = EzinnColors.SurfaceElevated,
                border = BorderStroke(1.dp, EzinnColors.BorderBright)
            ) {
                Row(
                    modifier = Modifier.padding(20.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Stay Duration:", color = EzinnColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Spacer(Modifier.width(14.dp))
                        OutlinedButton(onClick = { orchestrator.selectRoomTypeAndNights(selected, uiState.checkInNights - 1) }) {
                            Icon(Icons.Default.Remove, contentDescription = null)
                        }
                        Text("  ${uiState.checkInNights} ${if (uiState.checkInNights == 1) "Night" else "Nights"}  ", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = EzinnColors.CyanGlow)
                        OutlinedButton(onClick = { orchestrator.selectRoomTypeAndNights(selected, uiState.checkInNights + 1) }) {
                            Icon(Icons.Default.Add, contentDescription = null)
                        }
                    }

                    Column(horizontalAlignment = Alignment.End) {
                        Text("Estimated Total: ${cur.formatCents(roomTotal)}", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = EzinnColors.TextPrimary)
                        if (deposit > 0L) {
                            Text("Includes refundable cash deposit (${cur.formatCents(deposit)})", color = EzinnColors.AmberGold, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        Button(
            onClick = { orchestrator.proceedToScanId() },
            enabled = selected != null && selected.availableCount > 0,
            modifier = Modifier.fillMaxWidth().height(64.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.CyanGlow, contentColor = Color(0xFF041A16))
        ) {
            Text("Continue to Passport / ID Scan", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun CheckInScanIdScreen(
    uiState: KioskUiState,
    orchestrator: KioskOrchestrator
) {
    var showManual by remember { mutableStateOf(false) }
    var manualName by remember { mutableStateOf("") }
    var manualDoc by remember { mutableStateOf("") }
    var manualNat by remember { mutableStateOf("USA") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        PulsingHardwareBeacon(
            icon = Icons.Default.Badge,
            title = "Place Any Passport, ID Card or Driving License on Scanner",
            subtitle = "Place your document face-down on the KR160 glass. Auto-detection runs continuously, or tap Scan Now below.",
            accentColor = EzinnColors.CyanGlow
        )

        Button(
            onClick = { orchestrator.triggerManualHardwareIdScan() },
            modifier = Modifier.fillMaxWidth().height(60.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.CyanGlow, contentColor = Color(0xFF041A16))
        ) {
            Icon(Icons.Default.DocumentScanner, contentDescription = null)
            Spacer(Modifier.width(10.dp))
            Text("Scan Document on KR160 Hardware Now", fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }

        if (!uiState.idErrorMessage.isNullOrBlank()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = EzinnColors.ErrorBg,
                border = BorderStroke(1.5.dp, EzinnColors.CoralError)
            ) {
                Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = EzinnColors.CoralError)
                    Spacer(Modifier.width(12.dp))
                    Text(uiState.idErrorMessage, color = EzinnColors.TextPrimary, fontWeight = FontWeight.Medium)
                }
            }
        }

        // Simulator Quick-Test Strip for Instant Verification
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = EzinnColors.SurfaceDark,
            border = BorderStroke(1.dp, EzinnColors.BorderSubtle)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text("HARDWARE CHECKPOINT TESTER (KR160 PASSPORT & DRIVING LICENSE)", color = EzinnColors.TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { orchestrator.hardware.simTriggerIdScan(SampleMrzPresets.VALID_US_PASSPORT) },
                        modifier = Modifier.weight(1f)
                    ) { Text("US Passport", fontSize = 13.sp) }
                    Button(
                        onClick = { orchestrator.hardware.simTriggerIdScan(SampleMrzPresets.VALID_EU_PASSPORT) },
                        modifier = Modifier.weight(1f)
                    ) { Text("EU Passport", fontSize = 13.sp) }
                    Button(
                        onClick = { orchestrator.hardware.simTriggerIdScan(SampleMrzPresets.VALID_US_DRIVING_LICENSE) },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.SkyAccent, contentColor = Color(0xFF041827))
                    ) { Text("US Driving License", fontSize = 13.sp, fontWeight = FontWeight.Bold) }
                    Button(
                        onClick = { orchestrator.hardware.simTriggerIdScan(SampleMrzPresets.VALID_EU_DRIVING_LICENSE) },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.SkyAccent, contentColor = Color(0xFF041827))
                    ) { Text("EU Driving License", fontSize = 13.sp, fontWeight = FontWeight.Bold) }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { orchestrator.hardware.simTriggerIdScan(SampleMrzPresets.EXPIRED_PASSPORT) },
                        modifier = Modifier.weight(1f)
                    ) { Text("Test Expired Doc ❌", color = EzinnColors.AmberGold, fontSize = 13.sp) }
                    OutlinedButton(
                        onClick = { orchestrator.hardware.simTriggerIdScan(SampleMrzPresets.CORRUPT_MRZ) },
                        modifier = Modifier.weight(1f)
                    ) { Text("Test Bad Checksum ❌", color = EzinnColors.CoralError, fontSize = 13.sp) }
                }
            }
        }

        // Manual Entry Fallback (Always available if scanner fails or retries >= 3)
        OutlinedButton(
            onClick = { showManual = !showManual },
            modifier = Modifier.fillMaxWidth().height(54.dp),
            border = BorderStroke(1.dp, EzinnColors.BorderBright)
        ) {
            Text(if (showManual) "Hide Manual Entry" else "Cannot Scan ID? Enter Details Manually")
        }

        if (showManual || uiState.idRetryCount >= 3) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = EzinnColors.SurfaceElevated,
                border = BorderStroke(1.dp, EzinnColors.BorderBright)
            ) {
                Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Manual Guest Identification", style = MaterialTheme.typography.titleLarge, color = EzinnColors.TextPrimary)
                    OutlinedTextField(
                        value = manualName,
                        onValueChange = { manualName = it },
                        label = { Text("Full Legal Name") },
                        modifier = Modifier.fillMaxWidth(),
                        colors = fieldColors()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(
                            value = manualDoc,
                            onValueChange = { manualDoc = it },
                            label = { Text("Passport / License Number") },
                            modifier = Modifier.weight(1f),
                            colors = fieldColors()
                        )
                        OutlinedTextField(
                            value = manualNat,
                            onValueChange = { manualNat = it },
                            label = { Text("Nationality (ISO)") },
                            modifier = Modifier.weight(0.6f),
                            colors = fieldColors()
                        )
                    }
                    Button(
                        onClick = { orchestrator.enterIdManuallyFallback(manualName, manualDoc, manualNat, IdDocumentType.DRIVING_LICENSE) },
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.CyanGlow, contentColor = Color(0xFF041A16))
                    ) {
                        Text("Confirm Manual ID Details", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
fun CheckInEnterDetailsScreen(
    uiState: KioskUiState,
    orchestrator: KioskOrchestrator
) {
    val scan = uiState.scannedId
    var name by remember(uiState.guestFullName) { mutableStateOf(uiState.guestFullName) }
    var docNumber by remember(uiState.guestDocNumber) { mutableStateOf(uiState.guestDocNumber) }
    var nationality by remember(uiState.guestNationality) { mutableStateOf(uiState.guestNationality) }
    var dob by remember(scan?.dateOfBirth) { mutableStateOf(scan?.dateOfBirth.orEmpty()) }
    var expiry by remember(scan?.expiryDate) { mutableStateOf(scan?.expiryDate.orEmpty()) }
    var phone by remember(uiState.guestPhone) { mutableStateOf(uiState.guestPhone) }
    var email by remember(uiState.guestEmail) { mutableStateOf(uiState.guestEmail) }
    var confirmedAccurate by remember(scan) { mutableStateOf(true) }
    var hasCameraHardware by remember { mutableStateOf(false) }
    val isSimulationMode by orchestrator.hardware.isSimulationMode.collectAsState()

    val docLabel = when (scan?.documentType) {
        IdDocumentType.DRIVING_LICENSE -> "DRIVING LICENSE"
        IdDocumentType.NATIONAL_ID -> "NATIONAL ID CARD"
        else -> "PASSPORT"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        // Scanned Document Extraction & Verification Banner
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = EzinnColors.SuccessBg,
            border = BorderStroke(1.5.dp, EzinnColors.EmeraldOk)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.Verified, contentDescription = null, tint = EzinnColors.EmeraldOk, modifier = Modifier.size(32.dp))
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            "$docLabel Scanned & Verified (${scan?.validationNote ?: "Validated"})",
                            color = EzinnColors.EmeraldOk,
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp
                        )
                        Text(
                            "Please review every extracted detail from your $docLabel below and confirm before proceeding.",
                            color = EzinnColors.TextPrimary,
                            fontSize = 13.sp
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(EzinnColors.SurfaceHighlight)
                        .border(1.dp, EzinnColors.CyanGlow, RoundedCornerShape(50))
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(docLabel, color = EzinnColors.CyanGlow, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // Side-by-Side Verification Row: Scanned Passport / ID Image (Left) + Live Guest Camera / Photo (Right)
        val docBitmap = remember(scan?.scannedImagePath) {
            scan?.scannedImagePath?.let { path ->
                runCatching { BitmapFactory.decodeFile(path)?.asImageBitmap() }.getOrNull()
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Top
        ) {
            Surface(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(20.dp),
                color = EzinnColors.SurfaceElevated,
                border = BorderStroke(1.dp, EzinnColors.CyanGlow.copy(alpha = 0.6f))
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "SCANNED ${scan?.documentTitle?.ifBlank { docLabel } ?: docLabel}",
                        color = EzinnColors.CyanGlow,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (docBitmap != null) {
                        Image(
                            bitmap = docBitmap,
                            contentDescription = "Scanned Passport or ID Document",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(260.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.Black)
                                .border(1.dp, EzinnColors.BorderBright, RoundedCornerShape(12.dp))
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(200.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(EzinnColors.SurfaceDark)
                                .border(1.dp, EzinnColors.BorderSubtle, RoundedCornerShape(12.dp))
                                .padding(14.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(Icons.Default.Badge, contentDescription = null, tint = EzinnColors.CyanGlow, modifier = Modifier.size(40.dp))
                                Text(docLabel, color = EzinnColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                Text(name.ifBlank { "Guest Identity" }, color = EzinnColors.CyanGlow, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                Text("${docNumber.ifBlank { "-" }} • ${nationality.ifBlank { "-" }}", color = EzinnColors.TextSecondary, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                            }
                        }
                    }

                    if (scan?.extractedFields?.isNotEmpty() == true) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "EXTRACTED HARDWARE DATA",
                                color = EzinnColors.SkyAccent,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                            scan.extractedFields.entries.take(6).forEach { (k, v) ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(k, color = EzinnColors.TextSecondary, fontSize = 11.sp, modifier = Modifier.weight(0.45f))
                                    Text(v, color = EzinnColors.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(0.55f))
                                }
                            }
                        }
                    }
                }
            }

            GuestCameraCaptureCard(
                modifier = Modifier.weight(1f),
                capturedPhotoPath = uiState.guestPhotoPath,
                isSimulationMode = isSimulationMode,
                compact = true,
                onPhotoCaptured = { path -> orchestrator.setGuestPhoto(path) },
                onClearPhoto = { orchestrator.setGuestPhoto(null) },
                onCamerasDetected = { found -> hasCameraHardware = found }
            )
        }

        // Extracted Document Details Review Grid
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = EzinnColors.SurfaceElevated,
            border = BorderStroke(1.dp, EzinnColors.BorderBright)
        ) {
            Column(modifier = Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Review & Confirm Extracted Identity Details", style = MaterialTheme.typography.titleLarge, color = EzinnColors.TextPrimary)
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Full Legal Name (Extracted from $docLabel)") },
                    modifier = Modifier.fillMaxWidth(),
                    colors = fieldColors()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = docNumber,
                        onValueChange = { docNumber = it },
                        label = { Text("$docLabel Number") },
                        modifier = Modifier.weight(1.2f),
                        colors = fieldColors()
                    )
                    OutlinedTextField(
                        value = nationality,
                        onValueChange = { nationality = it },
                        label = { Text("Issuing Country / State") },
                        modifier = Modifier.weight(0.8f),
                        colors = fieldColors()
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = dob,
                        onValueChange = { dob = it },
                        label = { Text("Date of Birth (YYYY-MM-DD)") },
                        modifier = Modifier.weight(1f),
                        colors = fieldColors()
                    )
                    OutlinedTextField(
                        value = expiry,
                        onValueChange = { expiry = it },
                        label = { Text("Expiry Date (YYYY-MM-DD)") },
                        modifier = Modifier.weight(1f),
                        colors = fieldColors()
                    )
                    Box(
                        modifier = Modifier
                            .height(56.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(EzinnColors.SurfaceDark)
                            .border(1.dp, EzinnColors.BorderSubtle, RoundedCornerShape(8.dp))
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Sex: ${scan?.sex ?: "X"}", color = EzinnColors.TextPrimary, fontWeight = FontWeight.Bold)
                    }
                }
                OutlinedTextField(
                    value = phone,
                    onValueChange = { phone = it },
                    label = { Text("Mobile Phone (Optional — for digital key/receipt)") },
                    modifier = Modifier.fillMaxWidth(),
                    colors = fieldColors()
                )
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text("Email Address (Optional — for digital folio)") },
                    modifier = Modifier.fillMaxWidth(),
                    colors = fieldColors()
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(EzinnColors.SurfaceDark)
                        .clickable { confirmedAccurate = !confirmedAccurate }
                        .padding(10.dp)
                ) {
                    Checkbox(
                        checked = confirmedAccurate,
                        onCheckedChange = { confirmedAccurate = it },
                        colors = CheckboxDefaults.colors(checkedColor = EzinnColors.CyanGlow, checkmarkColor = Color(0xFF041A16))
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "I have reviewed the scanned details above and confirm they match my $docLabel.",
                        color = EzinnColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        val photoReady = !hasCameraHardware || !uiState.guestPhotoPath.isNullOrBlank()
        if (!photoReady) {
            Text(
                "Please capture guest photo in the camera window above to unlock confirmation.",
                color = EzinnColors.AmberGold,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { orchestrator.proceedToScanId() },
                modifier = Modifier.weight(0.75f).height(64.dp),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, EzinnColors.BorderBright)
            ) {
                Text("Re-Scan ID", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
            Button(
                onClick = { orchestrator.updateGuestDetailsAndLoadRooms(name, phone, email, docNumber, nationality, dob, expiry) },
                enabled = name.isNotBlank() && docNumber.isNotBlank() && confirmedAccurate && photoReady,
                modifier = Modifier.weight(1.4f).height(64.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.CyanGlow, contentColor = Color(0xFF041A16))
            ) {
                Text("Confirm Details & Select Room", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun CheckInSelectRoomScreen(
    uiState: KioskUiState,
    orchestrator: KioskOrchestrator
) {
    val cur = uiState.selectedCurrency
    val type = uiState.selectedRoomType
    val nights = uiState.checkInNights
    val chosenRoom = uiState.availableRooms.firstOrNull { it.roomNumber == uiState.selectedRoomNumber }
    val selectedRate = chosenRoom?.rateFor(cur)?.takeIf { it > 0L } ?: (type?.rateFor(cur) ?: 0L)
    val selectedRoomStayTotal = selectedRate * nights
    val deposit = if (uiState.enableSecurityDeposit) KioskOrchestrator.computeSecurityDepositCents(selectedRoomStayTotal, cur) else 0L
    val grandTotal = selectedRoomStayTotal

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Text("Select Your Room (${type?.name.orEmpty()})", style = MaterialTheme.typography.headlineLarge, color = EzinnColors.TextPrimary)
        Text("Each room below displays its live nightly rate and $nights-${if (nights == 1) "night" else "nights"} total in ${cur.code}.", color = EzinnColors.TextSecondary)

        uiState.availableRooms.chunked(2).forEach { rowRooms ->
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.fillMaxWidth()) {
                rowRooms.forEach { room ->
                    val available = room.status == RoomStatus.AVAILABLE && !room.isLockedByAnother
                    val isSelected = available && uiState.selectedRoomNumber == room.roomNumber
                    val statusColor = when {
                        isSelected -> EzinnColors.EmeraldOk
                        available -> EzinnColors.CyanGlow
                        else -> EzinnColors.CoralError
                    }
                    val roomNightRate = room.rateFor(cur).takeIf { it > 0L } ?: (type?.rateFor(cur) ?: 0L)
                    val roomTotalPrice = roomNightRate * nights
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .height(162.dp)
                            .alpha(if (available) 1f else 0.45f)
                            .clip(RoundedCornerShape(18.dp))
                            .clickable(enabled = available) { orchestrator.highlightCheckInRoom(room.roomNumber) },
                        shape = RoundedCornerShape(18.dp),
                        color = if (isSelected) EzinnColors.SurfaceHighlight else EzinnColors.SurfaceElevated,
                        border = BorderStroke(if (isSelected) 2.5.dp else 1.5.dp, statusColor.copy(alpha = if (isSelected) 1f else 0.55f))
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.DoorFront, contentDescription = null, tint = statusColor)
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        when {
                                            isSelected -> "SELECTED"
                                            room.isLockedByAnother -> "LOCKED"
                                            else -> room.status.name
                                        },
                                        color = statusColor,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Text(
                                    "${cur.formatCents(roomNightRate)}/night",
                                    color = EzinnColors.CyanGlow,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                                Column {
                                    Text("Room ${room.roomNumber}", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = EzinnColors.TextPrimary)
                                    Text("Floor ${room.floor} • ${room.wingLabel}", color = EzinnColors.TextSecondary, fontSize = 12.sp)
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text("$nights-${if (nights == 1) "Night" else "Nights"} Total", color = EzinnColors.TextMuted, fontSize = 11.sp)
                                    Text(cur.formatCents(roomTotalPrice), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = EzinnColors.TextPrimary)
                                }
                            }
                        }
                    }
                }
                if (rowRooms.size == 1) Spacer(Modifier.weight(1f))
            }
        }

        // Selected Room Price & Confirm to Pay Summary Bar
        if (chosenRoom != null) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = EzinnColors.SurfaceElevated,
                border = BorderStroke(1.5.dp, EzinnColors.CyanGlow)
            ) {
                Row(
                    modifier = Modifier.padding(22.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            "Selected: Room ${chosenRoom.roomNumber} (${chosenRoom.wingLabel})",
                            style = MaterialTheme.typography.titleLarge,
                            color = EzinnColors.TextPrimary
                        )
                        Text(
                            "$nights ${if (nights == 1) "Night" else "Nights"} × ${cur.formatCents(selectedRate)}" +
                                if (deposit > 0L) " (Refundable Cash Deposit: ${cur.formatCents(deposit)})" else "",
                            color = EzinnColors.TextSecondary,
                            fontSize = 14.sp
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("EXACT AMOUNT TO PAY", color = EzinnColors.TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Text(cur.formatCents(grandTotal), fontSize = 28.sp, fontWeight = FontWeight.Bold, color = EzinnColors.CyanGlow)
                    }
                }
            }
        }

        Button(
            onClick = { chosenRoom?.let { orchestrator.selectRoomAndStartPayment(it.roomNumber) } },
            enabled = chosenRoom != null && chosenRoom.status == RoomStatus.AVAILABLE && !chosenRoom.isLockedByAnother,
            modifier = Modifier.fillMaxWidth().height(64.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.CyanGlow, contentColor = Color(0xFF041A16))
        ) {
            val payLabel = if (chosenRoom != null) {
                "Confirm Room ${chosenRoom.roomNumber} Price (${cur.formatCents(grandTotal)}) & Proceed to Pay"
            } else {
                "Select an Available Room Above"
            }
            Text(payLabel, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun CheckInPaymentScreen(
    uiState: KioskUiState,
    orchestrator: KioskOrchestrator
) {
    val cur = uiState.cashState.selectedCurrency
    val type = uiState.selectedRoomType
    val chosenRoom = uiState.availableRooms.firstOrNull { it.roomNumber == uiState.selectedRoomNumber }
    val nightlyRate = chosenRoom?.rateFor(cur)?.takeIf { it > 0L } ?: (type?.rateFor(cur) ?: 0L)
    val roomStayTotal = nightlyRate * uiState.checkInNights
    val deposit = if (uiState.enableSecurityDeposit) KioskOrchestrator.computeSecurityDepositCents(roomStayTotal, cur) else 0L
    val netRoomCharge = (roomStayTotal - deposit).coerceAtLeast(0L)

    val breakdown = buildList {
        if (deposit > 0L) {
            add("Room ${uiState.selectedRoomNumber.orEmpty()} (${type?.name.orEmpty()} • Room Charge)" to cur.formatCents(netRoomCharge))
            add("Refundable Cash Deposit (Returned at Check-Out)" to cur.formatCents(deposit))
        } else {
            add("Room ${uiState.selectedRoomNumber.orEmpty()} (${type?.name.orEmpty()} • ${cur.formatCents(nightlyRate)} × ${uiState.checkInNights}n)" to cur.formatCents(roomStayTotal))
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(28.dp)
    ) {
        KioskPaymentPanel(
            paymentMethod = uiState.paymentMethod,
            onSelectPaymentMethod = { orchestrator.switchPaymentMethod(it) },
            stripeState = uiState.stripeState,
            cashState = uiState.cashState,
            allowCurrencySwitch = true,
            onSwitchCurrency = { orchestrator.switchCheckInPaymentCurrency(it) },
            breakdownLines = breakdown,
            onRefreshStripeQr = { orchestrator.refreshStripeQrSession() },
            onCheckStripePaid = { orchestrator.checkStripePaymentNow() },
            onSimulateStripePaid = { orchestrator.simulateStripePaymentSuccess() },
            onConfirmCashSettlement = { orchestrator.confirmCashSettlementAndDispenseChange() },
            onCancelAndRefund = { orchestrator.cancelCurrentFlow("Guest cancelled at payment confirmation") },
            simInsertNote = { c, amt -> orchestrator.hardware.simInsertBanknote(c.code, amt) },
            simInsertForbiddenCurrency = { orchestrator.hardware.simInsertBanknote("GBP", 2000L) }
        )
    }
}

@Composable
fun CheckInIssuingKeyScreen(uiState: KioskUiState) {
    Box(modifier = Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.8f),
            shape = RoundedCornerShape(24.dp),
            color = EzinnColors.SurfaceElevated,
            border = BorderStroke(1.5.dp, EzinnColors.CyanGlow)
        ) {
            Column(modifier = Modifier.padding(36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = EzinnColors.CyanGlow, modifier = Modifier.size(64.dp), strokeWidth = 5.dp)
                Spacer(Modifier.height(24.dp))
                Text("Payment Confirmed — Issuing Receipt & Room Key", style = MaterialTheme.typography.headlineMedium, color = EzinnColors.TextPrimary)
                Spacer(Modifier.height(8.dp))
                Text(uiState.keyOperationStatus, color = EzinnColors.TextSecondary, fontSize = 16.sp)
            }
        }
    }
}

@Composable
fun CheckInCompleteScreen(
    uiState: KioskUiState,
    orchestrator: KioskOrchestrator
) {
    val stay = uiState.activeStay
    val cur = stay?.currency ?: uiState.selectedCurrency
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        if (uiState.awaitingTapToBindCard) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = EzinnColors.SurfaceElevated,
                border = BorderStroke(2.dp, EzinnColors.AmberGold)
            ) {
                Row(
                    modifier = Modifier.padding(22.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Icon(Icons.Default.CreditCard, contentDescription = null, tint = EzinnColors.AmberGold, modifier = Modifier.size(44.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "STEP REQUIRED: TAP DISPENSED WHITE RFID CARD ON NFC READER",
                            color = EzinnColors.AmberGold,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 15.sp
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Take the plain white RFID card dispensed below and hold it flat on the NFC reader pad for 1 second to encode Room ${stay?.roomNumber.orEmpty()} & Key ${stay?.roomAccessKey.orEmpty()} onto Sector 1 Block 4.",
                            color = EzinnColors.TextPrimary,
                            fontSize = 15.sp
                        )
                    }
                }
            }
        } else {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = EzinnColors.SuccessBg,
                border = BorderStroke(1.5.dp, EzinnColors.EmeraldOk)
            ) {
                Column(modifier = Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.CheckCircle, contentDescription = null, tint = EzinnColors.EmeraldOk, modifier = Modifier.size(56.dp))
                    Spacer(Modifier.height(10.dp))
                    Text("Check-In & RFID Card Encoding Complete! Room ${stay?.roomNumber.orEmpty()}", style = MaterialTheme.typography.headlineLarge, color = EzinnColors.TextPrimary)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Encoded Key (Block 4): ${stay?.roomAccessKey.orEmpty()}  •  Card UID: ${uiState.issuedCardUid ?: stay?.activeCardUid ?: "Bound"}",
                        color = EzinnColors.CyanGlow,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(uiState.keyOperationStatus, color = EzinnColors.TextPrimary)
                }
            }
        }

        if (stay != null) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = EzinnColors.SurfaceElevated,
                border = BorderStroke(1.dp, EzinnColors.BorderBright)
            ) {
                Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("ENCODED ROOM & BOOKING PAYLOAD (SECTOR 1 BLOCKS 4–6)", color = EzinnColors.CyanGlow, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    SummaryRow("Room & Type", "Room ${stay.roomNumber} (${stay.roomTypeName})")
                    SummaryRow("Encoded Card Key", stay.roomAccessKey.ifBlank { "Generating..." })
                    SummaryRow("Card Chip UID", uiState.issuedCardUid ?: if (uiState.awaitingTapToBindCard) "Tap white card on NFC pad to bind" else (stay.activeCardUid ?: "Digital"))
                    SummaryRow("Guest & ID", "${stay.guest.fullName} (${stay.guest.documentType.name} • ${stay.guest.documentNumber})")
                    SummaryRow("Total Paid", cur.formatCents(stay.totalPaidCents))
                    if (stay.depositCollected && stay.depositRequiredCents > 0L) {
                        SummaryRow("Cash Deposit Held", "${cur.formatCents(stay.depositRequiredCents)} (Returned in Cash on Card Return at Check-Out)")
                    }
                }
            }
        }

        if (!uiState.keyOperationError.isNullOrBlank()) {
            Surface(shape = RoundedCornerShape(14.dp), color = EzinnColors.ErrorBg, border = BorderStroke(1.dp, EzinnColors.CoralError)) {
                Text(uiState.keyOperationError, modifier = Modifier.padding(16.dp), color = EzinnColors.CoralError, fontWeight = FontWeight.Bold)
            }
        }

        uiState.lastReceipt?.let { receipt ->
            ReceiptCardWidget(
                receipt = receipt,
                digitalOnlyWarning = uiState.preflight.digitalReceiptOnly,
                digitalSentTo = uiState.digitalReceiptSentTo,
                onSendDigital = { orchestrator.sendDigitalReceiptCopy(it) }
            )
        }

        Button(
            onClick = { orchestrator.finishFlowToIdle() },
            modifier = Modifier.fillMaxWidth().height(64.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (uiState.awaitingTapToBindCard) EzinnColors.SurfaceElevated else EzinnColors.CyanGlow,
                contentColor = if (uiState.awaitingTapToBindCard) EzinnColors.TextPrimary else Color(0xFF041A16)
            )
        ) {
            Text(
                if (uiState.awaitingTapToBindCard) "Skip Card Tap / Done" else "Done — Enjoy Your Stay!",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
internal fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = EzinnColors.CyanGlow,
    unfocusedBorderColor = EzinnColors.BorderBright,
    focusedLabelColor = EzinnColors.CyanGlow,
    unfocusedLabelColor = EzinnColors.TextSecondary,
    focusedTextColor = EzinnColors.TextPrimary,
    unfocusedTextColor = EzinnColors.TextPrimary
)
