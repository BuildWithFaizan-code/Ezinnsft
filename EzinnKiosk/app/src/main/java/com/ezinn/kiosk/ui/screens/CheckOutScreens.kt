package com.ezinn.kiosk.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CreditCardOff
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ezinn.kiosk.orchestrator.KioskOrchestrator
import com.ezinn.kiosk.orchestrator.KioskUiState
import com.ezinn.kiosk.ui.components.KioskPaymentPanel
import com.ezinn.kiosk.ui.components.PulsingHardwareBeacon
import com.ezinn.kiosk.ui.components.ReceiptCardWidget
import com.ezinn.kiosk.ui.theme.EzinnColors

@Composable
fun CheckOutReviewScreen(uiState: KioskUiState, orchestrator: KioskOrchestrator) {
    val stay = uiState.activeStay ?: return
    val cur = stay.currency
    val net = stay.checkoutNetSettlementCents

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Text("RFID Card Retrieved — Confirm Room & Check-Out", style = MaterialTheme.typography.headlineLarge, color = EzinnColors.TextPrimary)

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = EzinnColors.SuccessBg,
            border = BorderStroke(1.5.dp, EzinnColors.EmeraldOk)
        ) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    if (uiState.tappedCardVerification != null) "EXACT CHECK-IN DETAILS RETRIEVED FROM RFID SECTOR 1" else "CHECK-IN STAY RECORD",
                    color = EzinnColors.EmeraldOk,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )
                SummaryRow("Room Number & Type", "Room ${stay.roomNumber} (${stay.roomTypeName})")
                if (stay.roomAccessKey.isNotBlank()) {
                    SummaryRow("Encoded Key (Block 4)", stay.roomAccessKey)
                }
                SummaryRow("Physical Card UID", uiState.tappedCardVerification?.cardUid ?: stay.activeCardUid ?: "N/A")
                SummaryRow("Guest Full Name", stay.guest.fullName)
                SummaryRow("ID / Passport", "${stay.guest.documentType.name} • ${stay.guest.documentNumber} (${stay.guest.nationality})")
                SummaryRow("Confirmation & Nights", "${stay.confirmationCode} • ${stay.nights} ${if (stay.nights == 1) "Night" else "Nights"}")
                uiState.tappedCardVerification?.let { v ->
                    SummaryRow("Chip Verification", "${v.status} — ${v.reason}")
                }
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = EzinnColors.SurfaceElevated,
            border = BorderStroke(1.dp, EzinnColors.BorderBright)
        ) {
            Column(modifier = Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Payment & Cash Deposit Summary", style = MaterialTheme.typography.titleLarge, color = EzinnColors.CyanGlow)
                HorizontalDivider(color = EzinnColors.BorderSubtle)
                stay.folioLines.forEach { line ->
                    val signAmt = if (line.amountCents < 0L) "-${cur.formatCents(-line.amountCents)}" else cur.formatCents(line.amountCents)
                    SummaryRow(line.description, signAmt)
                }
                HorizontalDivider(color = EzinnColors.BorderSubtle)
                SummaryRow("Total Paid at Check-In", cur.formatCents(stay.totalPaidCents))
                if (stay.depositCollected && !stay.depositRefunded) {
                    SummaryRow("Refundable Cash Deposit Held", cur.formatCents(stay.depositRequiredCents))
                }
                HorizontalDivider(color = EzinnColors.BorderSubtle)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    val label = when {
                        net > 0L -> "REMAINING BALANCE DUE"
                        net < 0L -> "CASH DEPOSIT REFUND (AFTER CARD RETURN)"
                        else -> "SETTLED IN FULL"
                    }
                    val color = when {
                        net > 0L -> EzinnColors.AmberGold
                        net < 0L -> EzinnColors.EmeraldOk
                        else -> EzinnColors.CyanGlow
                    }
                    Text(label, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = color)
                    Text(cur.formatCents(kotlin.math.abs(net)), fontWeight = FontWeight.Bold, fontSize = 24.sp, color = color)
                }
            }
        }

        Button(
            onClick = { orchestrator.startCheckOutSettlement() },
            modifier = Modifier.fillMaxWidth().height(64.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.EmeraldOk, contentColor = Color(0xFF041A16))
        ) {
            val btnLabel = when {
                net > 0L -> "Pay Remaining Balance (${cur.formatCents(net)})"
                net < 0L -> "Confirm Details & Return Card to Collect ${cur.formatCents(-net)} Cash"
                else -> "Confirm Details & Return Room Card"
            }
            Text(btnLabel, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun CheckOutPaymentOrRefundScreen(uiState: KioskUiState, orchestrator: KioskOrchestrator) {
    val stay = uiState.activeStay ?: return
    if (uiState.cashState.isDispensingOrRefunding || uiState.cashState.dueCents == 0L) {
        Box(modifier = Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            Surface(
                modifier = Modifier.fillMaxWidth(0.8f),
                shape = RoundedCornerShape(24.dp),
                color = EzinnColors.SurfaceElevated,
                border = BorderStroke(1.5.dp, EzinnColors.EmeraldOk)
            ) {
                Column(modifier = Modifier.padding(36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.Payments, contentDescription = null, tint = EzinnColors.EmeraldOk, modifier = Modifier.size(56.dp))
                    Spacer(Modifier.height(16.dp))
                    CircularProgressIndicator(color = EzinnColors.EmeraldOk)
                    Spacer(Modifier.height(16.dp))
                    Text(uiState.cashState.lastCashEventMessage, style = MaterialTheme.typography.titleLarge, color = EzinnColors.TextPrimary)
                }
            }
        }
    } else {
        Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp)) {
            KioskPaymentPanel(
                paymentMethod = uiState.paymentMethod,
                onSelectPaymentMethod = { orchestrator.switchPaymentMethod(it) },
                stripeState = uiState.stripeState,
                cashState = uiState.cashState,
                allowCurrencySwitch = false,
                onSwitchCurrency = {},
                breakdownLines = listOf(
                    "Check-Out Balance for Room ${stay.roomNumber}" to uiState.cashState.selectedCurrency.formatCents(uiState.cashState.dueCents)
                ),
                onRefreshStripeQr = { orchestrator.refreshStripeQrSession() },
                onCheckStripePaid = { orchestrator.checkStripePaymentNow() },
                onSimulateStripePaid = { orchestrator.simulateStripePaymentSuccess() },
                onConfirmCashSettlement = { orchestrator.confirmCashSettlementAndDispenseChange() },
                onCancelAndRefund = { orchestrator.cancelCurrentFlow("Guest cancelled check-out settlement") },
                simInsertNote = { c, amt -> orchestrator.hardware.simInsertBanknote(c.code, amt) },
                simInsertForbiddenCurrency = { orchestrator.hardware.simInsertBanknote("GBP", 2000L) }
            )
        }
    }
}

@Composable
fun CheckOutReturnAndWipeKeyScreen(uiState: KioskUiState, orchestrator: KioskOrchestrator) {
    val stay = uiState.activeStay
    val cur = stay?.currency ?: com.ezinn.kiosk.domain.model.KioskCurrency.USD
    val refundTarget = stay?.let { maxOf(0L, -it.checkoutNetSettlementCents) } ?: 0L
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        PulsingHardwareBeacon(
            icon = Icons.Default.CreditCardOff,
            title = "Step 1 of 2: Insert Room Card Back Into Dispenser First",
            subtitle = if (refundTarget > 0L) {
                "Slide your Room ${stay?.roomNumber ?: ""} card (Key: ${stay?.roomAccessKey ?: ""}) into the K750 card dispenser front slot. As soon as the card is returned inside, your ${cur.formatCents(refundTarget)} cash deposit will dispense automatically!"
            } else {
                "Slide your Room ${stay?.roomNumber ?: ""} card (Key: ${stay?.roomAccessKey ?: ""}) into the K750 card dispenser front slot to wipe, retract, and make Room ${stay?.roomNumber ?: ""} AVAILABLE again."
            },
            accentColor = EzinnColors.EmeraldOk
        )

        if (refundTarget > 0L) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = EzinnColors.SurfaceElevated,
                border = BorderStroke(1.5.dp, EzinnColors.AmberGold)
            ) {
                Row(
                    modifier = Modifier.padding(20.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("STEP 2: CASH DEPOSIT READY TO DISPENSE", color = EzinnColors.AmberGold, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                        Text("Releases automatically right after card enters dispenser", color = EzinnColors.TextSecondary, fontSize = 14.sp)
                    }
                    Text(cur.formatCents(refundTarget), color = EzinnColors.EmeraldOk, fontWeight = FontWeight.Bold, fontSize = 28.sp)
                }
            }
        }

        if (uiState.keyOperationStatus.isNotBlank()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = EzinnColors.SurfaceElevated,
                border = BorderStroke(1.dp, EzinnColors.CyanGlow)
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (uiState.hardwareBusyFreeze) {
                        CircularProgressIndicator(color = EzinnColors.CyanGlow, modifier = Modifier.size(24.dp), strokeWidth = 3.dp)
                    }
                    Text(uiState.keyOperationStatus, color = EzinnColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

        if (!uiState.keyOperationError.isNullOrBlank()) {
            Surface(shape = RoundedCornerShape(14.dp), color = EzinnColors.ErrorBg, border = BorderStroke(1.dp, EzinnColors.CoralError)) {
                Text(uiState.keyOperationError, modifier = Modifier.padding(16.dp), color = EzinnColors.CoralError, fontWeight = FontWeight.Bold)
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = { orchestrator.returnAndInvalidatePhysicalKey(cardLostOrSkipped = false) },
                enabled = !uiState.hardwareBusyFreeze,
                modifier = Modifier.weight(1.4f).height(64.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.EmeraldOk, contentColor = Color(0xFF041A16))
            ) {
                val actionLbl = if (uiState.hardwareBusyFreeze) {
                    "Dispenser Slot Open — Slide Card In Now..."
                } else if (refundTarget > 0L) {
                    "Insert Card & Dispense ${cur.formatCents(refundTarget)} Cash"
                } else {
                    "Insert Card, Wipe & Finish"
                }
                Text(actionLbl, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                onClick = { orchestrator.returnAndInvalidatePhysicalKey(cardLostOrSkipped = true) },
                enabled = !uiState.hardwareBusyFreeze,
                modifier = Modifier.weight(1f).height(64.dp),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, EzinnColors.BorderBright)
            ) {
                Text("Card Lost / Skip Slot", fontSize = 14.sp)
            }
        }
    }
}

@Composable
fun CheckOutGoodbyeScreen(uiState: KioskUiState, orchestrator: KioskOrchestrator) {
    val stay = uiState.activeStay
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(26.dp),
            color = EzinnColors.SuccessBg,
            border = BorderStroke(1.5.dp, EzinnColors.EmeraldOk)
        ) {
            Column(modifier = Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = EzinnColors.EmeraldOk, modifier = Modifier.size(64.dp))
                Spacer(Modifier.height(14.dp))
                Text("Check-Out Complete, ${stay?.guest?.fullName?.substringBefore(' ')?.ifBlank { "Guest" } ?: "Guest"}!", style = MaterialTheme.typography.headlineLarge, color = EzinnColors.TextPrimary)
                Spacer(Modifier.height(8.dp))
                Text(
                    "Room ${stay?.roomNumber.orEmpty()} (${stay?.roomAccessKey.orEmpty()}) is now AVAILABLE again. ${uiState.keyOperationStatus}",
                    color = EzinnColors.TextPrimary,
                    fontSize = 16.sp
                )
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
            Text("Done — Close Session", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
    }
}
