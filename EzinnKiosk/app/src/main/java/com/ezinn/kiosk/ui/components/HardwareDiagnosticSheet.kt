package com.ezinn.kiosk.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ezinn.kiosk.domain.model.DeviceHealthState
import com.ezinn.kiosk.domain.model.DeviceType
import com.ezinn.kiosk.domain.model.KioskCurrency
import com.ezinn.kiosk.orchestrator.KioskOrchestrator
import com.ezinn.kiosk.ui.theme.EzinnColors

object SampleMrzPresets {
    const val VALID_US_PASSPORT =
        "P<USADOE<<JANE<<<<<<<<<<<<<<<<<<<<<<<<<<<<<<\n" +
            "5429812344USA8807146F3112010<<<<<<<<<<<<<<00"

    const val VALID_EU_PASSPORT =
        "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<\n" +
            "L898902C36UTO7408122F3204153ZE184226B<<<<<16"

    const val VALID_US_DRIVING_LICENSE =
        "@\n\u001E\rANSI 636014090002DL00410268\n" +
            "DLDAQD82940173\n" +
            "DCSSAMPLE\n" +
            "DACALEX\n" +
            "DADROBERT\n" +
            "DBB07141988\n" +
            "DBA07142031\n" +
            "DBC1\n" +
            "DAJCA\n" +
            "DCGUSA"

    const val VALID_EU_DRIVING_LICENSE =
        "DLDEUD918402159<<<<<<<<<<<<<<<\n" +
            "8905215M3308154DEU<<<<<<<<<<<2\n" +
            "WEBER<<LUKAS<<<<<<<<<<<<<<<<<<"

    const val EXPIRED_PASSPORT =
        "P<USASMITH<<JOHN<<<<<<<<<<<<<<<<<<<<<<<<<<<<\n" +
            "5429812344USA8807146M2101015<<<<<<<<<<<<<<00"

    const val CORRUPT_MRZ =
        "P<USABROWN<<ALEX<<<<<<<<<<<<<<<<<<<<<<<<<<<<\n" +
            "5429812349USA8807142M3112018<<<<<<<<<<<<<<02"
}

@Composable
fun HardwareDiagnosticSheet(
    orchestrator: KioskOrchestrator,
    onClose: () -> Unit
) {
    val uiState by orchestrator.state.collectAsState()
    val snapshots by orchestrator.hardware.deviceSnapshots.collectAsState()
    val isSim by orchestrator.hardware.isSimulationMode.collectAsState()
    val logs by orchestrator.hardware.logs.collectAsState()
    val cashInv by orchestrator.cashInventoryFlow.collectAsState(initial = emptyList())
    val txWals by orchestrator.txWalFlow.collectAsState(initial = emptyList())
    val vouchers by orchestrator.escrowVouchersFlow.collectAsState(initial = emptyList())
    val bookings by orchestrator.allBookingsFlow.collectAsState(initial = emptyList())

    var selectedTab by remember { mutableIntStateOf(0) }
    var stripeKeyInput by remember { mutableStateOf(orchestrator.getStripeSecretKey()) }
    var stripeSavedNotice by remember { mutableStateOf<String?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.85f)),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .fillMaxHeight(0.90f)
                .border(1.5.dp, EzinnColors.CyanGlow.copy(alpha = 0.6f), RoundedCornerShape(22.dp)),
            shape = RoundedCornerShape(22.dp),
            color = EzinnColors.BgObsidian
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(20.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            "EZINN HARDWARE & CHECKPOINT TEST BENCH",
                            style = MaterialTheme.typography.titleLarge,
                            color = EzinnColors.CyanGlow
                        )
                        Text(
                            "Isolated :hardware Binder • C++17 NDK/JNI HAL • Local Room WAL",
                            color = EzinnColors.TextSecondary,
                            fontSize = 13.sp
                        )
                    }
                    IconButton(onClick = onClose) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = EzinnColors.TextPrimary)
                    }
                }

                Spacer(Modifier.height(10.dp))

                // Mode Switch Bar
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = EzinnColors.SurfaceElevated,
                    border = BorderStroke(1.dp, EzinnColors.BorderSubtle)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Simulation Mode", color = EzinnColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.width(8.dp))
                            Switch(checked = isSim, onCheckedChange = { orchestrator.hardware.setSimulationMode(it) })
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Future Deposit Policy", color = EzinnColors.AmberGold, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.width(8.dp))
                            Switch(
                                checked = uiState.enableSecurityDeposit,
                                onCheckedChange = { orchestrator.toggleFutureDepositMode(it) }
                            )
                        }
                        OutlinedButton(onClick = { orchestrator.hardware.probeAllDevices() }) {
                            Text("Re-Probe USB/COM")
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                var payoutCurrency by remember { mutableStateOf(uiState.selectedCurrency) }
                var customPayoutAmount by remember { mutableStateOf("") }
                val tabs = listOf("Simulator & Faults", "Cash Payout", "8 Checkpoints", "Cash & DB WAL", "Live HAL Logs (${logs.size})")
                LaunchedEffect(selectedTab) {
                    if (selectedTab == 1 || selectedTab == 3) {
                        orchestrator.syncCashInventoryFromHardware()
                    }
                }
                TabRow(
                    selectedTabIndex = selectedTab,
                    containerColor = EzinnColors.SurfaceDark,
                    contentColor = EzinnColors.CyanGlow
                ) {
                    tabs.forEachIndexed { idx, label ->
                        Tab(
                            selected = selectedTab == idx,
                            onClick = { selectedTab = idx },
                            text = { Text(label, fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                when (selectedTab) {
                    0 -> LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.weight(1f)) {
                        item {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = EzinnColors.SurfaceElevated,
                                border = BorderStroke(1.dp, EzinnColors.CyanGlow.copy(alpha = 0.45f))
                            ) {
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("Stripe QR Checkout Gateway", color = EzinnColors.CyanGlow, fontWeight = FontWeight.Bold)
                                        Text(orchestrator.stripeKeyModeLabel(), color = EzinnColors.EmeraldOk, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        OutlinedTextField(
                                            value = stripeKeyInput,
                                            onValueChange = {
                                                stripeKeyInput = it
                                                stripeSavedNotice = null
                                            },
                                            modifier = Modifier.weight(1f),
                                            singleLine = true,
                                            label = { Text("Stripe Secret Key (sk_test_... or sk_live_...)") }
                                        )
                                        Button(
                                            onClick = {
                                                orchestrator.saveStripeSecretKey(stripeKeyInput)
                                                stripeSavedNotice = "Saved (${orchestrator.stripeKeyModeLabel()})"
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.CyanGlow, contentColor = Color(0xFF041C18))
                                        ) {
                                            Text("Save Key", fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    stripeSavedNotice?.let {
                                        Text(it, color = EzinnColors.EmeraldOk, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                        item {
                            Text("Device Health Matrix", color = EzinnColors.TextPrimary, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(6.dp))
                            snapshots.forEach { snap ->
                                val col = when (snap.state) {
                                    DeviceHealthState.READY -> EzinnColors.EmeraldOk
                                    DeviceHealthState.SIMULATED -> EzinnColors.CyanGlow
                                    DeviceHealthState.WARNING -> EzinnColors.AmberGold
                                    DeviceHealthState.BUSY -> EzinnColors.SkyAccent
                                    else -> EzinnColors.CoralError
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 3.dp)
                                        .border(1.dp, EzinnColors.BorderSubtle, RoundedCornerShape(10.dp))
                                        .padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(snap.device.label, color = EzinnColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                        Text(snap.detail, color = EzinnColors.TextSecondary, fontSize = 12.sp)
                                    }
                                    Text(snap.state.name, color = col, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                }
                            }
                        }
                        item {
                            HorizontalDivider(color = EzinnColors.BorderSubtle)
                            Text("1. KR160 ID / Passport / Driving License Simulator", color = EzinnColors.CyanGlow, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                Button(onClick = { orchestrator.hardware.simTriggerIdScan(SampleMrzPresets.VALID_US_PASSPORT) }, modifier = Modifier.weight(1f)) {
                                    Text("US Passport", fontSize = 12.sp)
                                }
                                Button(onClick = { orchestrator.hardware.simTriggerIdScan(SampleMrzPresets.VALID_EU_PASSPORT) }, modifier = Modifier.weight(1f)) {
                                    Text("EU Passport", fontSize = 12.sp)
                                }
                                Button(onClick = { orchestrator.hardware.simTriggerIdScan(SampleMrzPresets.VALID_US_DRIVING_LICENSE) }, modifier = Modifier.weight(1f)) {
                                    Text("US Driver Lic", fontSize = 12.sp)
                                }
                                Button(onClick = { orchestrator.hardware.simTriggerIdScan(SampleMrzPresets.VALID_EU_DRIVING_LICENSE) }, modifier = Modifier.weight(1f)) {
                                    Text("EU Driver Lic", fontSize = 12.sp)
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                OutlinedButton(onClick = { orchestrator.hardware.simTriggerIdScan(SampleMrzPresets.EXPIRED_PASSPORT) }, modifier = Modifier.weight(1f)) {
                                    Text("Test Expired ❌", color = EzinnColors.AmberGold, fontSize = 12.sp)
                                }
                                OutlinedButton(onClick = { orchestrator.hardware.simTriggerIdScan(SampleMrzPresets.CORRUPT_MRZ) }, modifier = Modifier.weight(1f)) {
                                    Text("Test Bad Checksum ❌", color = EzinnColors.CoralError, fontSize = 12.sp)
                                }
                            }
                        }
                        item {
                            Text("2. T-603 NFC Card Tap & K750 Intake", color = EzinnColors.CyanGlow, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                Button(onClick = { orchestrator.hardware.simTapCard("A47B2C19") }, modifier = Modifier.weight(1f)) {
                                    Text("Tap EZ103 (EUR+Dep)", fontSize = 12.sp)
                                }
                                Button(onClick = { orchestrator.hardware.simTapCard("D90E3F81") }, modifier = Modifier.weight(1f)) {
                                    Text("Tap EZ203 (USD Due)", fontSize = 12.sp)
                                }
                                uiState.issuedCardUid?.let { uid ->
                                    Button(
                                        onClick = { orchestrator.hardware.simTapCard(uid) },
                                        modifier = Modifier.weight(1f),
                                        colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.EmeraldOk, contentColor = Color.Black)
                                    ) {
                                        Text("Tap New $uid", fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                        item {
                            Text("3. Hardware Fault Injection (Pre-Flight & Fallback Tests)", color = EzinnColors.AmberGold, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                val printerFaulted = snapshots.firstOrNull { it.device == DeviceType.MASUNG_PRINTER }?.state == DeviceHealthState.FAULTED
                                OutlinedButton(
                                    onClick = { orchestrator.hardware.simSetDeviceFault(DeviceType.MASUNG_PRINTER, !printerFaulted, "PAPER_OUT (Simulated)") },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(if (printerFaulted) "Restore Printer" else "Fault: Paper Out", fontSize = 12.sp)
                                }
                                val k750Faulted = snapshots.firstOrNull { it.device == DeviceType.K750_CARD_DISPENSER }?.state == DeviceHealthState.FAULTED
                                OutlinedButton(
                                    onClick = { orchestrator.hardware.simSetDeviceFault(DeviceType.K750_CARD_DISPENSER, !k750Faulted, "Hopper Empty (Simulated)") },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(if (k750Faulted) "Restore K750" else "Fault: Cards Empty", fontSize = 12.sp)
                                }
                                val cashFaulted = snapshots.firstOrNull { it.device == DeviceType.ITL_CASH_MODULE }?.state == DeviceHealthState.FAULTED
                                OutlinedButton(
                                    onClick = { orchestrator.hardware.simSetDeviceFault(DeviceType.ITL_CASH_MODULE, !cashFaulted, "ITL Jam (Simulated)") },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(if (cashFaulted) "Restore ITL Cash" else "Fault: Cash Jam", fontSize = 12.sp)
                                }
                            }
                        }
                    }

                    1 -> LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.weight(1f)) {
                        item {
                            val itlSnap = snapshots.firstOrNull { it.device == DeviceType.ITL_CASH_MODULE }
                            val curRows = cashInv.filter { it.currency == payoutCurrency.code }.sortedBy { it.valueCents }
                            val totalAvailableCents = curRows.sumOf { it.valueCents * it.recyclerCount }
                            val totalNotes = curRows.sumOf { it.recyclerCount }
                            val quickAmounts = if (payoutCurrency == KioskCurrency.EUR) {
                                listOf(500L, 1000L, 2000L, 5000L, 10000L)
                            } else {
                                listOf(100L, 500L, 1000L, 2000L, 5000L, 10000L)
                            }

                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = EzinnColors.SurfaceElevated,
                                border = BorderStroke(1.5.dp, EzinnColors.EmeraldOk.copy(alpha = 0.6f))
                            ) {
                                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                "DIRECT CASH PAYOUT SETUP (ITL SPECTRAL PAYOUT)",
                                                color = EzinnColors.EmeraldOk,
                                                fontWeight = FontWeight.ExtraBold,
                                                fontSize = 15.sp
                                            )
                                            Text(
                                                itlSnap?.detail ?: "ITL Spectral Payout",
                                                color = EzinnColors.TextSecondary,
                                                fontSize = 12.sp
                                            )
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedButton(
                                                onClick = { orchestrator.syncCashInventoryFromHardware() },
                                                enabled = !uiState.cashDispenseInProgress
                                            ) {
                                                Text("Sync Live Levels", fontSize = 12.sp)
                                            }
                                            Switch(
                                                checked = uiState.enableCashDispense,
                                                onCheckedChange = { orchestrator.toggleCashDispenseEnabled(it) }
                                            )
                                        }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            listOf(KioskCurrency.USD, KioskCurrency.EUR).forEach { c ->
                                                val active = payoutCurrency == c
                                                Button(
                                                    onClick = { payoutCurrency = c },
                                                    colors = ButtonDefaults.buttonColors(
                                                        containerColor = if (active) EzinnColors.CyanGlow else EzinnColors.SurfaceDark,
                                                        contentColor = if (active) Color(0xFF041A16) else EzinnColors.TextPrimary
                                                    )
                                                ) {
                                                    Text("${c.symbol} ${c.code}", fontWeight = FontWeight.Bold)
                                                }
                                            }
                                        }
                                        Column(horizontalAlignment = Alignment.End) {
                                            Text("AVAILABLE IN PAYOUT RECYCLER", color = EzinnColors.TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                            Text(
                                                "${payoutCurrency.formatCents(totalAvailableCents)} ($totalNotes notes)",
                                                color = EzinnColors.EmeraldOk,
                                                fontWeight = FontWeight.ExtraBold,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 18.sp
                                            )
                                        }
                                    }

                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                        curRows.forEach { r ->
                                            Surface(
                                                modifier = Modifier.weight(1f),
                                                shape = RoundedCornerShape(10.dp),
                                                color = if (r.recyclerCount > 0) EzinnColors.SuccessBg else EzinnColors.SurfaceDark,
                                                border = BorderStroke(
                                                    1.dp,
                                                    if (r.recyclerCount > 0) EzinnColors.EmeraldOk.copy(alpha = 0.6f) else EzinnColors.BorderSubtle
                                                )
                                            ) {
                                                Column(
                                                    modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                                                    horizontalAlignment = Alignment.CenterHorizontally
                                                ) {
                                                    Text(
                                                        payoutCurrency.formatCents(r.valueCents).removeSuffix(".00"),
                                                        color = EzinnColors.TextPrimary,
                                                        fontWeight = FontWeight.Bold,
                                                        fontFamily = FontFamily.Monospace,
                                                        fontSize = 13.sp
                                                    )
                                                    Text(
                                                        "×${r.recyclerCount}",
                                                        color = if (r.recyclerCount > 0) EzinnColors.EmeraldOk else EzinnColors.TextMuted,
                                                        fontWeight = FontWeight.ExtraBold,
                                                        fontFamily = FontFamily.Monospace,
                                                        fontSize = 14.sp
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    HorizontalDivider(color = EzinnColors.BorderSubtle)

                                    Text("Quick One-Tap Payout", color = EzinnColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                        quickAmounts.forEach { amt ->
                                            Button(
                                                onClick = { orchestrator.testCashDispense(payoutCurrency, amt) },
                                                enabled = uiState.enableCashDispense && !uiState.cashDispenseInProgress,
                                                modifier = Modifier.weight(1f).height(50.dp),
                                                colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.CyanGlow, contentColor = Color(0xFF041A16))
                                            ) {
                                                Text(
                                                    payoutCurrency.formatCents(amt).removeSuffix(".00"),
                                                    fontSize = 14.sp,
                                                    fontWeight = FontWeight.ExtraBold
                                                )
                                            }
                                        }
                                    }

                                    Text("Custom Payout Amount (${payoutCurrency.code})", color = EzinnColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        OutlinedTextField(
                                            value = customPayoutAmount,
                                            onValueChange = { input -> customPayoutAmount = input.filter { it.isDigit() }.take(5) },
                                            modifier = Modifier.weight(1f),
                                            singleLine = true,
                                            enabled = !uiState.cashDispenseInProgress,
                                            label = { Text("Enter amount in ${payoutCurrency.code} (e.g. 10, 30, 100)") }
                                        )
                                        Button(
                                            onClick = {
                                                val whole = customPayoutAmount.toLongOrNull() ?: 0L
                                                if (whole > 0L) {
                                                    orchestrator.testCashDispense(payoutCurrency, whole * 100L)
                                                }
                                            },
                                            enabled = uiState.enableCashDispense && !uiState.cashDispenseInProgress && (customPayoutAmount.toLongOrNull() ?: 0L) > 0L,
                                            modifier = Modifier.height(56.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.EmeraldOk, contentColor = Color(0xFF041A16))
                                        ) {
                                            Text(
                                                if (uiState.cashDispenseInProgress) "Dispensing..." else "Dispense Cash Now",
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.ExtraBold
                                            )
                                        }
                                    }

                                    uiState.cashDispenseTestStatus?.let { status ->
                                        Surface(
                                            modifier = Modifier.fillMaxWidth(),
                                            shape = RoundedCornerShape(10.dp),
                                            color = EzinnColors.SurfaceDark,
                                            border = BorderStroke(1.dp, EzinnColors.AmberGold.copy(alpha = 0.5f))
                                        ) {
                                            Text(
                                                status,
                                                modifier = Modifier.padding(12.dp),
                                                color = EzinnColors.AmberGold,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    2 -> Column(modifier = Modifier.weight(1f)) {
                        Button(
                            onClick = { orchestrator.runAllCheckpointSelfTests() },
                            modifier = Modifier.fillMaxWidth().height(54.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.CyanGlow, contentColor = Color(0xFF041A16))
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("RUN ALL 8 HARDWARE & CORE CHECKPOINT TESTS", fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.height(12.dp))
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(uiState.checkpointAuditResults) { item ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (item.passed) EzinnColors.SuccessBg else EzinnColors.ErrorBg,
                                    border = BorderStroke(1.dp, if (item.passed) EzinnColors.EmeraldOk else EzinnColors.CoralError)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            if (item.passed) Icons.Default.CheckCircle else Icons.Default.Error,
                                            contentDescription = null,
                                            tint = if (item.passed) EzinnColors.EmeraldOk else EzinnColors.CoralError
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(item.name, color = EzinnColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                            Text(item.detail, color = EzinnColors.TextSecondary, fontSize = 13.sp)
                                        }
                                        Text("${item.durationMs} ms", color = EzinnColors.CyanGlow, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }

                    3 -> LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f)) {
                        item {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = EzinnColors.SurfaceElevated,
                                border = BorderStroke(1.dp, EzinnColors.EmeraldOk.copy(alpha = 0.45f))
                            ) {
                                val cur = uiState.selectedCurrency
                                val testAmounts = listOf(500L, 1000L, 2000L, 5000L)
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column {
                                            Text("ITL Cash Dispense (Spectral Payout)", color = EzinnColors.EmeraldOk, fontWeight = FontWeight.Bold)
                                            Text(
                                                if (uiState.enableCashDispense) "ACTIVE • Change & Refund Payout Enabled" else "DISABLED • Issues Escrow Vouchers",
                                                color = EzinnColors.TextSecondary,
                                                fontSize = 12.sp
                                            )
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedButton(onClick = { orchestrator.syncCashInventoryFromHardware() }) {
                                                Text("Sync ITL Levels", fontSize = 12.sp)
                                            }
                                            Switch(
                                                checked = uiState.enableCashDispense,
                                                onCheckedChange = { orchestrator.toggleCashDispenseEnabled(it) }
                                            )
                                        }
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                        testAmounts.forEach { amt ->
                                            Button(
                                                onClick = { orchestrator.testCashDispense(cur, amt) },
                                                enabled = uiState.enableCashDispense,
                                                modifier = Modifier.weight(1f),
                                                colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.CyanGlow, contentColor = Color(0xFF041A16))
                                            ) {
                                                Text("Dispense ${cur.formatCents(amt)}", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                    uiState.cashDispenseTestStatus?.let { status ->
                                        Text(status, color = EzinnColors.AmberGold, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                        item {
                            val totalRecycler = cashInv.sumOf { it.recyclerCount }
                            val totalCashbox = cashInv.sumOf { it.cashboxCount }
                            Column {
                                Text("ITL Spectral Payout (USB / Open Collector RS232)", color = EzinnColors.CyanGlow, fontWeight = FontWeight.Bold)
                                Text(
                                    "Circulation Box: $totalRecycler / 80 mixed notes  |  Cashbox: $totalCashbox / 1000 sheets",
                                    color = EzinnColors.AmberGold,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    "EUR: €5, €10, €20, €50, €100, €200, €500  |  USD: \$1, \$2, \$5, \$10, \$20, \$50, \$100",
                                    color = EzinnColors.TextSecondary,
                                    fontSize = 12.sp
                                )
                            }
                        }
                        items(cashInv) { row ->
                            val cur = KioskCurrency.valueOf(row.currency)
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("${row.currency} ${cur.formatCents(row.valueCents)}", color = EzinnColors.TextPrimary, fontFamily = FontFamily.Monospace)
                                Text("Recycler: ${row.recyclerCount}  |  Cashbox: ${row.cashboxCount}", color = EzinnColors.TextSecondary, fontFamily = FontFamily.Monospace)
                            }
                        }
                        item {
                            HorizontalDivider(color = EzinnColors.BorderSubtle)
                            Text("Escrow Vouchers (${vouchers.size})", color = EzinnColors.AmberGold, fontWeight = FontWeight.Bold)
                        }
                        items(vouchers) { v ->
                            Text("${v.voucherCode} • ${v.owedCents} ${v.currency} • ${v.reason}", color = EzinnColors.AmberGold, fontSize = 12.sp)
                        }
                        item {
                            HorizontalDivider(color = EzinnColors.BorderSubtle)
                            Text("Transaction WAL (${txWals.size})", color = EzinnColors.SkyAccent, fontWeight = FontWeight.Bold)
                        }
                        items(txWals) { w ->
                            Text("${w.txId} [${w.sessionType}] ${w.state} • Due:${w.amountDueCents} In:${w.amountInsertedCents} Chg:${w.changeDispensedCents}", color = EzinnColors.TextSecondary, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                        }
                        item {
                            HorizontalDivider(color = EzinnColors.BorderSubtle)
                            Text("Local Temp PMS Bookings (${bookings.size})", color = EzinnColors.EmeraldOk, fontWeight = FontWeight.Bold)
                        }
                        items(bookings) { b ->
                            Text("${b.confirmationCode} • Room ${b.roomNumber} • ${b.status} • ${b.nights}n • DepPaid=${b.depositCollected}", color = EzinnColors.TextSecondary, fontSize = 12.sp)
                        }
                    }

                    4 -> LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
                        items(logs) { l ->
                            Text(
                                "[${l.timestamp}] [${l.tag}] ${l.message}",
                                color = EzinnColors.TextPrimary,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }
        }
    }
}
