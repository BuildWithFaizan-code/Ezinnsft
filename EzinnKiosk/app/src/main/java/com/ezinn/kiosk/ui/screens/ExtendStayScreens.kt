package com.ezinn.kiosk.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Contactless
import androidx.compose.material.icons.filled.Nfc
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import com.ezinn.kiosk.orchestrator.KioskOrchestrator
import com.ezinn.kiosk.orchestrator.KioskUiState
import com.ezinn.kiosk.ui.components.KioskPaymentPanel
import com.ezinn.kiosk.ui.components.PulsingHardwareBeacon
import com.ezinn.kiosk.ui.components.ReceiptCardWidget
import com.ezinn.kiosk.ui.theme.EzinnColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

@Composable
fun TapOrLookupStayScreen(
    title: String,
    subtitle: String,
    uiState: KioskUiState,
    orchestrator: KioskOrchestrator
) {
    var query by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        PulsingHardwareBeacon(
            icon = Icons.Default.Contactless,
            title = title,
            subtitle = subtitle,
            accentColor = EzinnColors.AmberGold
        )

        if (!uiState.lookupError.isNullOrBlank()) {
            Surface(shape = RoundedCornerShape(14.dp), color = EzinnColors.ErrorBg, border = BorderStroke(1.dp, EzinnColors.CoralError)) {
                Text(uiState.lookupError, modifier = Modifier.padding(16.dp), color = EzinnColors.CoralError, fontWeight = FontWeight.Medium)
            }
        }

        // Manual Booking / Room Lookup
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = EzinnColors.SurfaceElevated,
            border = BorderStroke(1.dp, EzinnColors.BorderSubtle)
        ) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Or Enter 4-Digit Receipt Key Code / Room Number", style = MaterialTheme.typography.titleLarge, color = EzinnColors.TextPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("4-Digit Key Code (e.g. 4829) or Room #") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        colors = fieldColors()
                    )
                    Button(
                        onClick = { orchestrator.lookupStayManually(query) },
                        modifier = Modifier.height(56.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.CyanGlow, contentColor = Color(0xFF041A16))
                    ) {
                        Text("Find Stay", fontWeight = FontWeight.Bold)
                    }
                }

                // Quick Simulator Tap Chips
                Text("SIMULATOR NFC TAP TESTERS (T-603)", color = EzinnColors.TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = { orchestrator.hardware.simTapCard("A47B2C19") }, modifier = Modifier.weight(1f)) {
                        Text("Tap Card A47B2C19 (Rm 103)", fontSize = 12.sp)
                    }
                    OutlinedButton(onClick = { orchestrator.hardware.simTapCard("D90E3F81") }, modifier = Modifier.weight(1f)) {
                        Text("Tap Card D90E3F81 (Rm 203)", fontSize = 12.sp)
                    }
                    uiState.issuedCardUid?.let { uid ->
                        Button(onClick = { orchestrator.hardware.simTapCard(uid) }, modifier = Modifier.weight(1f)) {
                            Text("Tap New Card $uid", fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ExtendStaySummaryScreen(uiState: KioskUiState, orchestrator: KioskOrchestrator) {
    val stay = uiState.activeStay ?: return
    val dtFmt = remember { SimpleDateFormat("EEE, MMM d yyyy • HH:mm", Locale.US) }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Text("Verify Your Current Stay", style = MaterialTheme.typography.headlineLarge, color = EzinnColors.TextPrimary)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = EzinnColors.SurfaceElevated,
            border = BorderStroke(1.dp, EzinnColors.CyanGlow.copy(alpha = 0.45f))
        ) {
            Column(modifier = Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Room ${stay.roomNumber} • ${stay.roomTypeName}", style = MaterialTheme.typography.headlineMedium, color = EzinnColors.CyanGlow)
                Text("Guest: ${stay.guest.fullName}", fontSize = 18.sp, color = EzinnColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                HorizontalDivider(color = EzinnColors.BorderSubtle)
                SummaryRow("Confirmation", stay.confirmationCode)
                SummaryRow("Active Card UID", stay.activeCardUid ?: "None")
                SummaryRow("Current Nights", "${stay.nights}")
                SummaryRow("Current Check-Out", dtFmt.format(Date(stay.checkOutEpochMs)))
                SummaryRow("Nightly Rate", stay.currency.formatCents(stay.nightlyRateCents))
                if (stay.depositCollected) {
                    SummaryRow("Security Deposit", "${stay.currency.formatCents(stay.depositRequiredCents)} (Already Held — Not Charged Again)")
                }
            }
        }

        Button(
            onClick = { orchestrator.confirmStayForExtension() },
            modifier = Modifier.fillMaxWidth().height(64.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.CyanGlow, contentColor = Color(0xFF041A16))
        ) {
            Text("Yes, Extend This Stay", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun ExtendDurationScreen(uiState: KioskUiState, orchestrator: KioskOrchestrator) {
    val stay = uiState.activeStay ?: return
    val cur = stay.currency
    val extra = uiState.extendExtraNights
    val addedTotal = stay.nightlyRateCents * extra

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        Text("Select Extra Nights", style = MaterialTheme.typography.headlineLarge, color = EzinnColors.TextPrimary)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            listOf(1, 2, 3, 5, 7).forEach { n ->
                val sel = extra == n
                Button(
                    onClick = { orchestrator.setExtendNights(n) },
                    modifier = Modifier.weight(1f).height(76.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (sel) EzinnColors.CyanGlow else EzinnColors.SurfaceElevated,
                        contentColor = if (sel) Color(0xFF041A16) else EzinnColors.TextPrimary
                    )
                ) {
                    Text("+$n ${if (n == 1) "Night" else "Nights"}", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
            }
        }

        Surface(shape = RoundedCornerShape(18.dp), color = EzinnColors.SurfaceElevated, border = BorderStroke(1.dp, EzinnColors.BorderBright)) {
            Row(modifier = Modifier.fillMaxWidth().padding(22.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { orchestrator.setExtendNights(extra - 1) }) { Icon(Icons.Default.Remove, null) }
                    Text("  +$extra Nights  ", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = EzinnColors.CyanGlow)
                    OutlinedButton(onClick = { orchestrator.setExtendNights(extra + 1) }) { Icon(Icons.Default.Add, null) }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("Extension Total", color = EzinnColors.TextSecondary)
                    Text(cur.formatCents(addedTotal), fontSize = 28.sp, fontWeight = FontWeight.Bold, color = EzinnColors.TextPrimary)
                }
            }
        }

        Button(
            onClick = { orchestrator.proceedToExtendReview() },
            modifier = Modifier.fillMaxWidth().height(64.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.CyanGlow, contentColor = Color(0xFF041A16))
        ) {
            Text("Review Extension Charges", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun ExtendReviewScreen(uiState: KioskUiState, orchestrator: KioskOrchestrator) {
    val stay = uiState.activeStay ?: return
    val cur = stay.currency
    val extra = uiState.extendExtraNights
    val addedCost = stay.nightlyRateCents * extra
    val projectedCheckout = stay.checkOutEpochMs + TimeUnit.DAYS.toMillis(extra.toLong())
    val dtFmt = remember { SimpleDateFormat("EEE, MMM d yyyy • HH:mm", Locale.US) }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Text("Confirm Extension Summary", style = MaterialTheme.typography.headlineLarge, color = EzinnColors.TextPrimary)
        Surface(shape = RoundedCornerShape(20.dp), color = EzinnColors.SurfaceElevated, border = BorderStroke(1.dp, EzinnColors.BorderBright)) {
            Column(modifier = Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SummaryRow("Room", "${stay.roomNumber} (${stay.roomTypeName})")
                SummaryRow("Extra Nights", "+$extra")
                SummaryRow("New Check-Out Date", dtFmt.format(Date(projectedCheckout)))
                SummaryRow("Room Extension Cost", cur.formatCents(addedCost))
                SummaryRow("Additional Security Deposit", "${cur.formatCents(0L)} (One-time deposit rule)")
                HorizontalDivider(color = EzinnColors.BorderSubtle)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("AMOUNT DUE NOW", fontWeight = FontWeight.Bold, color = EzinnColors.TextPrimary, fontSize = 18.sp)
                    Text(cur.formatCents(addedCost), fontWeight = FontWeight.Bold, color = EzinnColors.CyanGlow, fontSize = 24.sp)
                }
            }
        }

        Button(
            onClick = { orchestrator.startExtendPayment() },
            modifier = Modifier.fillMaxWidth().height(64.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.CyanGlow, contentColor = Color(0xFF041A16))
        ) {
            Text("Proceed to Cash Payment (${cur.formatCents(addedCost)})", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun ExtendPaymentScreen(uiState: KioskUiState, orchestrator: KioskOrchestrator) {
    val stay = uiState.activeStay ?: return
    val cur = uiState.cashState.selectedCurrency
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp)) {
        KioskPaymentPanel(
            paymentMethod = uiState.paymentMethod,
            onSelectPaymentMethod = { orchestrator.switchPaymentMethod(it) },
            stripeState = uiState.stripeState,
            cashState = uiState.cashState,
            allowCurrencySwitch = false,
            onSwitchCurrency = {},
            breakdownLines = listOf(
                "Extend Room ${stay.roomNumber} (+${uiState.extendExtraNights} Nights)" to cur.formatCents(uiState.cashState.dueCents),
                "Deposit Fee (Skipped on Extend)" to cur.formatCents(0L)
            ),
            onRefreshStripeQr = { orchestrator.refreshStripeQrSession() },
            onCheckStripePaid = { orchestrator.checkStripePaymentNow() },
            onSimulateStripePaid = { orchestrator.simulateStripePaymentSuccess() },
            onConfirmCashSettlement = { orchestrator.confirmCashSettlementAndDispenseChange() },
            onCancelAndRefund = { orchestrator.cancelCurrentFlow("Guest cancelled extension payment") },
            simInsertNote = { c, amt -> orchestrator.hardware.simInsertBanknote(c.code, amt) },
            simInsertForbiddenCurrency = { orchestrator.hardware.simInsertBanknote("GBP", 2000L) }
        )
    }
}

@Composable
fun ExtendReencodeKeyScreen(uiState: KioskUiState, orchestrator: KioskOrchestrator) {
    val stay = uiState.activeStay ?: return
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        PulsingHardwareBeacon(
            icon = Icons.Default.Nfc,
            title = "Keep Card on T-603 NFC Reader to Update Access",
            subtitle = "Hold card ${stay.activeCardUid.orEmpty()} on the tap pad to write your extended checkout timestamp.",
            accentColor = EzinnColors.CyanGlow
        )
        Button(
            onClick = { orchestrator.executeExtendReencodeOrFinish() },
            modifier = Modifier.fillMaxWidth().height(64.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.CyanGlow, contentColor = Color(0xFF041A16))
        ) {
            Text("Write Updated Checkout Date to Card", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun ExtendCompleteScreen(uiState: KioskUiState, orchestrator: KioskOrchestrator) {
    val stay = uiState.activeStay
    val dtFmt = remember { SimpleDateFormat("EEE, MMM d yyyy • HH:mm", Locale.US) }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = EzinnColors.SuccessBg,
            border = BorderStroke(1.5.dp, EzinnColors.EmeraldOk)
        ) {
            Column(modifier = Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = EzinnColors.EmeraldOk, modifier = Modifier.size(54.dp))
                Spacer(Modifier.height(10.dp))
                Text("Stay Extension Confirmed!", style = MaterialTheme.typography.headlineLarge, color = EzinnColors.TextPrimary)
                Spacer(Modifier.height(6.dp))
                Text(
                    "New Check-Out: ${stay?.let { dtFmt.format(Date(it.checkOutEpochMs)) }.orEmpty()}",
                    color = EzinnColors.CyanGlow,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                )
                if (uiState.keyOperationStatus.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(uiState.keyOperationStatus, color = EzinnColors.TextSecondary)
                }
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
            colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.CyanGlow, contentColor = Color(0xFF041A16))
        ) {
            Text("Done — Enjoy Your Extended Stay!", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
internal fun SummaryRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = EzinnColors.TextSecondary, fontSize = 15.sp)
        Text(value, color = EzinnColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, fontSize = 15.sp)
    }
}
