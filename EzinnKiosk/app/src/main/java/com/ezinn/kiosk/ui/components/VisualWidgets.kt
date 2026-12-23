package com.ezinn.kiosk.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.ezinn.kiosk.domain.payment.QrCodeGenerator
import com.ezinn.kiosk.orchestrator.PaymentMethod
import com.ezinn.kiosk.orchestrator.StripeQrUiState
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ezinn.kiosk.domain.model.KioskCurrency
import com.ezinn.kiosk.domain.model.ReceiptPayload
import com.ezinn.kiosk.orchestrator.CashSessionUiState
import com.ezinn.kiosk.ui.theme.EzinnColors

@Composable
fun PulsingHardwareBeacon(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accentColor: Color = EzinnColors.CyanGlow
) {
    val inf = rememberInfiniteTransition(label = "beacon")
    val pulse by inf.animateFloat(
        initialValue = 0.35f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(1100), RepeatMode.Reverse),
        label = "alpha"
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = EzinnColors.SurfaceElevated,
        border = BorderStroke(1.5.dp, accentColor.copy(alpha = 0.55f))
    ) {
        Column(
            modifier = Modifier.padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(92.dp)
                    .clip(CircleShape)
                    .background(accentColor.copy(alpha = 0.14f * pulse))
                    .border(2.dp, accentColor.copy(alpha = pulse), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = accentColor, modifier = Modifier.size(44.dp))
            }
            Spacer(Modifier.height(16.dp))
            Text(title, style = MaterialTheme.typography.headlineMedium, color = EzinnColors.TextPrimary)
            Spacer(Modifier.height(6.dp))
            Text(subtitle, color = EzinnColors.TextSecondary, fontSize = 15.sp)
        }
    }
}

@Composable
fun KioskPaymentPanel(
    paymentMethod: PaymentMethod,
    onSelectPaymentMethod: (PaymentMethod) -> Unit,
    stripeState: StripeQrUiState,
    cashState: CashSessionUiState,
    allowCurrencySwitch: Boolean,
    onSwitchCurrency: (KioskCurrency) -> Unit,
    breakdownLines: List<Pair<String, String>>,
    onRefreshStripeQr: () -> Unit,
    onCheckStripePaid: () -> Unit = {},
    onSimulateStripePaid: () -> Unit,
    onConfirmCashSettlement: () -> Unit,
    onCancelAndRefund: () -> Unit,
    simInsertNote: (KioskCurrency, Long) -> Unit,
    simInsertForbiddenCurrency: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.fillMaxWidth()) {
        // Payment Method Switcher: Stripe QR (Default) vs Cash
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            val qrSelected = paymentMethod == PaymentMethod.STRIPE_QR
            Button(
                onClick = { onSelectPaymentMethod(PaymentMethod.STRIPE_QR) },
                enabled = cashState.insertedCents == 0L,
                modifier = Modifier.weight(1f).height(58.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (qrSelected) EzinnColors.CyanGlow else EzinnColors.SurfaceElevated,
                    contentColor = if (qrSelected) Color(0xFF041C18) else EzinnColors.TextPrimary
                )
            ) {
                Icon(Icons.Default.QrCode2, contentDescription = null, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text("Scan & Pay (Stripe QR)", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
            val cashSelected = paymentMethod == PaymentMethod.CASH
            Button(
                onClick = { onSelectPaymentMethod(PaymentMethod.CASH) },
                enabled = cashState.acceptorReady && cashState.insertedCents == 0L,
                modifier = Modifier.weight(1f).height(58.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (cashSelected) EzinnColors.CyanGlow else EzinnColors.SurfaceElevated,
                    contentColor = if (cashSelected) Color(0xFF041C18) else EzinnColors.TextPrimary
                )
            ) {
                Icon(Icons.Default.Payments, contentDescription = null, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (cashState.acceptorReady) "Pay with Cash" else "Cash Unavailable", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
        }

        if (paymentMethod == PaymentMethod.STRIPE_QR) {
            StripeQrPaymentPanel(
                stripeState = stripeState,
                cashState = cashState,
                allowCurrencySwitch = allowCurrencySwitch,
                onSwitchCurrency = onSwitchCurrency,
                breakdownLines = breakdownLines,
                onRefreshQr = onRefreshStripeQr,
                onCheckPaid = onCheckStripePaid,
                onSimulatePaid = onSimulateStripePaid,
                onCancel = onCancelAndRefund
            )
        } else {
            CashPaymentPanel(
                cashState = cashState,
                allowCurrencySwitch = allowCurrencySwitch,
                onSwitchCurrency = onSwitchCurrency,
                breakdownLines = breakdownLines,
                onConfirmSettlement = onConfirmCashSettlement,
                onCancelAndRefund = onCancelAndRefund,
                simInsertNote = simInsertNote,
                simInsertForbiddenCurrency = simInsertForbiddenCurrency
            )
        }
    }
}

@Composable
fun StripeQrPaymentPanel(
    stripeState: StripeQrUiState,
    cashState: CashSessionUiState,
    allowCurrencySwitch: Boolean,
    onSwitchCurrency: (KioskCurrency) -> Unit,
    breakdownLines: List<Pair<String, String>>,
    onRefreshQr: () -> Unit,
    onCheckPaid: () -> Unit = {},
    onSimulatePaid: () -> Unit,
    onCancel: () -> Unit
) {
    val cur = cashState.selectedCurrency
    val qrBitmap = remember(stripeState.checkoutUrl) {
        QrCodeGenerator.generateBitmap(stripeState.checkoutUrl, 560)
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.fillMaxWidth()) {
        if (cashState.active && cashState.acceptorReady) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = EzinnColors.SuccessBg,
                border = BorderStroke(1.dp, EzinnColors.EmeraldOk.copy(alpha = 0.6f))
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.Payments, contentDescription = null, tint = EzinnColors.EmeraldOk, modifier = Modifier.size(20.dp))
                    Text(
                        "Dual Mode Live: Cash Acceptor Ready (insert ${cur.code} notes anytime) or scan Stripe QR below",
                        color = EzinnColors.EmeraldOk,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                }
            }
        }
        if (cashState.active && !cashState.acceptorReady) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = EzinnColors.WarnBg,
                border = BorderStroke(1.dp, EzinnColors.AmberGold.copy(alpha = 0.6f))
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.WarningAmber, contentDescription = null, tint = EzinnColors.AmberGold, modifier = Modifier.size(20.dp))
                    Text(
                        "Cash is temporarily unavailable. Continue with Stripe; the cash option will enable if the dispenser reconnects.",
                        color = EzinnColors.AmberGold,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                }
            }
        }
        if (allowCurrencySwitch) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                KioskCurrency.entries.forEach { c ->
                    val selected = c == cur
                    Button(
                        onClick = { onSwitchCurrency(c) },
                        modifier = Modifier.weight(1f).height(50.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (selected) EzinnColors.CyanGlow else EzinnColors.SurfaceHighlight,
                            contentColor = if (selected) Color(0xFF041C18) else EzinnColors.TextPrimary
                        )
                    ) {
                        Text("${c.symbol}  ${c.displayName}", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    }
                }
            }
        }

        // Breakdown & Total Due
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = EzinnColors.SurfaceElevated,
            border = BorderStroke(1.dp, EzinnColors.CyanGlow.copy(alpha = 0.45f))
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                breakdownLines.forEach { (k, v) ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(k, color = EzinnColors.TextSecondary, fontSize = 15.sp)
                        Text(v, color = EzinnColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), color = EzinnColors.BorderSubtle)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("TOTAL DUE", color = EzinnColors.TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Text(cur.formatCents(cashState.dueCents), fontSize = 30.sp, fontWeight = FontWeight.Bold, color = EzinnColors.CyanGlow)
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (stripeState.hasConfiguredKey) EzinnColors.EmeraldOk.copy(alpha = 0.16f) else EzinnColors.AmberGold.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, if (stripeState.hasConfiguredKey) EzinnColors.EmeraldOk else EzinnColors.AmberGold)
                    ) {
                        Text(
                            stripeState.keyModeLabel,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            color = if (stripeState.hasConfiguredKey) EzinnColors.EmeraldOk else EzinnColors.AmberGold,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // QR Code Card
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = EzinnColors.SurfaceElevated,
            border = BorderStroke(1.5.dp, if (stripeState.isPaid) EzinnColors.EmeraldOk else EzinnColors.CyanGlow.copy(alpha = 0.55f))
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    "Scan QR Code with Your Phone to Pay",
                    style = MaterialTheme.typography.titleLarge,
                    color = EzinnColors.TextPrimary,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "Apple Pay  •  Google Pay  •  Credit / Debit Card  •  Stripe Checkout",
                    color = EzinnColors.SkyAccent,
                    fontSize = 14.sp
                )

                if (stripeState.isLoading) {
                    Box(modifier = Modifier.size(260.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = EzinnColors.CyanGlow, modifier = Modifier.size(56.dp))
                    }
                } else if (qrBitmap != null) {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = Color.White,
                        border = BorderStroke(3.dp, EzinnColors.CyanGlow)
                    ) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = "Stripe Checkout QR Code",
                            modifier = Modifier.padding(14.dp).size(240.dp)
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    if (!stripeState.isPaid && stripeState.errorMessage == null) {
                        CircularProgressIndicator(
                            color = EzinnColors.CyanGlow,
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(10.dp))
                    }
                    Text(
                        stripeState.errorMessage ?: stripeState.statusMessage,
                        color = if (stripeState.errorMessage != null) EzinnColors.CoralError else EzinnColors.EmeraldOk,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedButton(
                        onClick = onRefreshQr,
                        modifier = Modifier.weight(1f).height(52.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Refresh QR", fontWeight = FontWeight.Bold)
                    }
                    if (stripeState.isSimulated || !stripeState.hasConfiguredKey) {
                        Button(
                            onClick = onSimulatePaid,
                            modifier = Modifier.weight(1.4f).height(52.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = EzinnColors.EmeraldOk,
                                contentColor = Color(0xFF041C18)
                            )
                        ) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Simulate Phone Payment Paid", fontWeight = FontWeight.Bold)
                        }
                    } else {
                        Button(
                            onClick = onCheckPaid,
                            modifier = Modifier.weight(1.4f).height(52.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = EzinnColors.EmeraldOk,
                                contentColor = Color(0xFF041C18)
                            )
                        ) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("I've Paid — Check Now", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        OutlinedButton(
            onClick = onCancel,
            modifier = Modifier.fillMaxWidth().height(54.dp),
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, EzinnColors.CoralError.copy(alpha = 0.6f))
        ) {
            Text("Cancel Payment", color = EzinnColors.CoralError, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
    }
}

@Composable
fun CashPaymentPanel(
    cashState: CashSessionUiState,
    allowCurrencySwitch: Boolean,
    onSwitchCurrency: (KioskCurrency) -> Unit,
    breakdownLines: List<Pair<String, String>>,
    onConfirmSettlement: () -> Unit,
    onCancelAndRefund: () -> Unit,
    simInsertNote: (KioskCurrency, Long) -> Unit,
    simInsertForbiddenCurrency: () -> Unit
) {
    val cur = cashState.selectedCurrency
    val remaining = maxOf(0L, cashState.dueCents - cashState.insertedCents)
    val changeDue = if (cashState.awaitingConfirm) cashState.plannedChangeCents else maxOf(0L, cashState.insertedCents - cashState.dueCents)
    val progress = if (cashState.dueCents > 0L) (cashState.insertedCents.toFloat() / cashState.dueCents.toFloat()).coerceIn(0f, 1f) else 1f

    Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.fillMaxWidth()) {
        // Strict Single-Currency Toggle & Spectral Payout Hardware Specs Banner
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = EzinnColors.SurfaceElevated,
            border = BorderStroke(1.dp, EzinnColors.BorderSubtle)
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "ACCEPTED CURRENCY (SINGLE CURRENCY LOCKED)",
                        color = EzinnColors.TextSecondary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                    Text(
                        if (cashState.insertedCents > 0L || cashState.awaitingConfirm) "LOCKED TO ${cur.code}" else "SELECT USD OR EUR",
                        color = if (cashState.insertedCents > 0L || cashState.awaitingConfirm) EzinnColors.AmberGold else EzinnColors.CyanGlow,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "Spectral_Payout (USB / Open Collector RS232)  •  Circulation Box: ${cashState.recyclerTotalNotes}/${cashState.recyclerCapacityNotes} mixed notes  •  Cashbox: ${cashState.cashboxTotalNotes}/${cashState.cashboxCapacityNotes} sheets",
                    color = EzinnColors.TextMuted,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    "Accepted: USD (\$1, \$2, \$5, \$10, \$20, \$50, \$100)  |  EUR (€5, €10, €20, €50, €100, €200, €500)",
                    color = EzinnColors.SkyAccent,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    KioskCurrency.entries.forEach { c ->
                        val selected = c == cur
                        val enabled = allowCurrencySwitch && cashState.insertedCents == 0L && !cashState.awaitingConfirm
                        Button(
                            onClick = { onSwitchCurrency(c) },
                            enabled = enabled || selected,
                            modifier = Modifier
                                .weight(1f)
                                .height(56.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (selected) EzinnColors.CyanGlow else EzinnColors.SurfaceHighlight,
                                contentColor = if (selected) Color(0xFF041C18) else EzinnColors.TextPrimary
                            )
                        ) {
                            Text("${c.symbol}  ${c.displayName}", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        }
                    }
                }
            }
        }

        // Amount & Progress Card
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = EzinnColors.SurfaceElevated,
            border = BorderStroke(
                1.5.dp,
                if (cashState.awaitingConfirm) EzinnColors.EmeraldOk else EzinnColors.CyanGlow.copy(alpha = 0.45f)
            )
        ) {
            Column(modifier = Modifier.padding(24.dp)) {
                breakdownLines.forEach { (k, v) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(k, color = EzinnColors.TextSecondary, fontSize = 15.sp)
                        Text(v, color = EzinnColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = EzinnColors.BorderSubtle)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column {
                        Text("EXACT TOTAL DUE", color = EzinnColors.TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Text(cur.formatCents(cashState.dueCents), fontSize = 28.sp, fontWeight = FontWeight.Bold, color = EzinnColors.TextPrimary)
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("CASH RECEIVED", color = EzinnColors.TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Text(cur.formatCents(cashState.insertedCents), fontSize = 28.sp, fontWeight = FontWeight.Bold, color = EzinnColors.EmeraldOk)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        if (cashState.insertedCents >= cashState.dueCents && cashState.dueCents > 0L) {
                            Text("CHANGE BACK", color = EzinnColors.TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Text(cur.formatCents(changeDue), fontSize = 28.sp, fontWeight = FontWeight.Bold, color = EzinnColors.AmberGold)
                        } else {
                            Text("REMAINING", color = EzinnColors.TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Text(cur.formatCents(remaining), fontSize = 28.sp, fontWeight = FontWeight.Bold, color = EzinnColors.CyanGlow)
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(10.dp)
                        .clip(RoundedCornerShape(6.dp)),
                    color = EzinnColors.EmeraldOk,
                    trackColor = EzinnColors.BgObsidian
                )
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Payments, contentDescription = null, tint = if (cashState.awaitingConfirm) EzinnColors.EmeraldOk else EzinnColors.CyanGlow)
                    Spacer(Modifier.width(10.dp))
                    Text(cashState.lastCashEventMessage, color = EzinnColors.TextPrimary, fontWeight = FontWeight.Medium)
                }

                if (cashState.insertedBillsCents.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    val billsLabel = cashState.insertedBillsCents.groupingBy { it }.eachCount()
                        .entries.joinToString(" • ") { (v, c) -> "${cur.formatCents(v)}×$c" }
                    Text("Received Notes: $billsLabel", color = EzinnColors.TextSecondary, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                }

                if (!cashState.lastCashErrorWarning.isNullOrBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(EzinnColors.WarnBg)
                            .border(1.dp, EzinnColors.AmberGold.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.WarningAmber, contentDescription = null, tint = EzinnColors.AmberGold, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(cashState.lastCashErrorWarning, color = EzinnColors.AmberGold, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // Settlement Confirmation Gate: Verify received amount == total due & return remaining change!
        if (cashState.awaitingConfirm) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = EzinnColors.SuccessBg,
                border = BorderStroke(2.dp, EzinnColors.EmeraldOk)
            ) {
                Column(modifier = Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = EzinnColors.EmeraldOk, modifier = Modifier.size(28.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(
                            if (changeDue == 0L) "Exact Total Confirmed (${cur.formatCents(cashState.dueCents)})"
                            else "Amount Confirmed — Remaining Change to Return: ${cur.formatCents(changeDue)}",
                            style = MaterialTheme.typography.titleLarge,
                            color = EzinnColors.TextPrimary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (changeDue > 0L && cashState.plannedChangeNotes.isNotEmpty()) {
                        val noteBreakdown = cashState.plannedChangeNotes.entries.joinToString("  +  ") { (v, c) -> "${cur.formatCents(v)} × $c" }
                        Text(
                            "Payout Notes from Recycler: $noteBreakdown",
                            color = EzinnColors.AmberGold,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = onCancelAndRefund,
                            modifier = Modifier.weight(0.9f).height(60.dp),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.5.dp, EzinnColors.CoralError),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = EzinnColors.CoralError)
                        ) {
                            Text("Cancel & Refund ${cur.formatCents(cashState.insertedCents)}", fontWeight = FontWeight.Bold)
                        }
                        Button(
                            onClick = onConfirmSettlement,
                            modifier = Modifier.weight(1.4f).height(60.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.EmeraldOk, contentColor = Color(0xFF041A16))
                        ) {
                            Text(
                                if (changeDue > 0L) "Confirm, Return ${cur.formatCents(changeDue)} Change & Print Receipt"
                                else "Confirm Payment & Print Receipt",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        // Full 7-Denomination Banknote Injector (USD $1..$100 / EUR €5..€500)
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = EzinnColors.SurfaceDark,
            border = BorderStroke(1.dp, EzinnColors.BorderSubtle)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "SIMULATOR / HARDWARE BILL ACCEPTOR CHANNELS (${cur.code})",
                    color = EzinnColors.TextMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
                val allBills = if (cur == KioskCurrency.USD) {
                    listOf(100L, 200L, 500L, 1000L, 2000L, 5000L, 10000L)
                } else {
                    listOf(500L, 1000L, 2000L, 5000L, 10000L, 20000L, 50000L)
                }
                allBills.chunked(4).forEach { rowBills ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        rowBills.forEach { v ->
                            val inhibited = cashState.inhibitDecision?.inhibitedDenominationsCents?.contains(v) == true
                            val canTap = cashState.active && !cashState.awaitingConfirm
                            OutlinedButton(
                                onClick = { simInsertNote(cur, v) },
                                enabled = canTap,
                                modifier = Modifier.weight(1f),
                                border = BorderStroke(
                                    1.dp,
                                    if (inhibited) EzinnColors.CoralError.copy(alpha = 0.6f) else EzinnColors.CyanGlow.copy(alpha = 0.5f)
                                ),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text(
                                    if (inhibited) "${cur.formatCents(v)} ⊘" else cur.formatCents(v),
                                    color = if (!canTap) EzinnColors.TextMuted else if (inhibited) EzinnColors.CoralError else EzinnColors.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        repeat(4 - rowBills.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val otherCur = if (cur == KioskCurrency.USD) KioskCurrency.EUR else KioskCurrency.USD
                    OutlinedButton(
                        onClick = { simInsertNote(otherCur, 2000L) },
                        enabled = cashState.active && !cashState.awaitingConfirm,
                        border = BorderStroke(1.dp, EzinnColors.AmberGold.copy(alpha = 0.5f))
                    ) {
                        Text("Test Wrong Currency (${otherCur.symbol}20)", color = EzinnColors.AmberGold, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = simInsertForbiddenCurrency,
                        enabled = cashState.active && !cashState.awaitingConfirm,
                        border = BorderStroke(1.dp, EzinnColors.CoralError.copy(alpha = 0.5f))
                    ) {
                        Text("Test Prohibited Bill (GBP £20)", color = EzinnColors.CoralError, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
fun ReceiptCardWidget(
    receipt: ReceiptPayload,
    digitalOnlyWarning: Boolean,
    digitalSentTo: String?,
    onSendDigital: (String) -> Unit
) {
    var contactInput by remember { mutableStateOf("") }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = EzinnColors.SurfaceElevated,
        border = BorderStroke(1.dp, EzinnColors.BorderBright)
    ) {
        Column(modifier = Modifier.padding(22.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.ReceiptLong, contentDescription = null, tint = EzinnColors.CyanGlow)
                    Spacer(Modifier.width(8.dp))
                    Text("Transaction Receipt (${receipt.txId})", fontWeight = FontWeight.Bold, color = EzinnColors.TextPrimary)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.QrCode2, contentDescription = null, tint = EzinnColors.SkyAccent, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(receipt.safetyKeywords.firstOrNull().orEmpty(), fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = EzinnColors.SkyAccent)
                }
            }

            if (digitalOnlyWarning) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "Thermal printer offline/out of paper — Digital Receipt mode active.",
                    color = EzinnColors.AmberGold,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            if (receipt.bookingCode.isNotBlank()) {
                Spacer(Modifier.height(12.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = EzinnColors.WarnBg,
                    border = BorderStroke(2.dp, EzinnColors.AmberGold)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                "KEY / BOOKING CODE",
                                color = EzinnColors.AmberGold,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 13.sp
                            )
                            Text(
                                "Enter this 4-digit code to retrieve, extend, or check out",
                                color = EzinnColors.TextSecondary,
                                fontSize = 12.sp
                            )
                        }
                        Text(
                            receipt.bookingCode,
                            color = EzinnColors.TextPrimary,
                            fontWeight = FontWeight.ExtraBold,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 30.sp
                        )
                    }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = EzinnColors.BorderSubtle)
            receipt.lines.forEach { (k, v) ->
                Row(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(k, color = EzinnColors.TextSecondary, fontSize = 14.sp)
                    Text(v, color = EzinnColors.TextPrimary, fontWeight = FontWeight.Medium, fontFamily = FontFamily.Monospace, fontSize = 14.sp)
                }
            }

            if (!receipt.escrowVoucherCode.isNullOrBlank()) {
                Spacer(Modifier.height(12.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = EzinnColors.WarnBg,
                    border = BorderStroke(1.dp, EzinnColors.AmberGold)
                ) {
                    Text(
                        "ESCROW CASH VOUCHER: ${receipt.escrowVoucherCode} — Present to Front Desk for immediate balance payout.",
                        modifier = Modifier.padding(12.dp),
                        color = EzinnColors.AmberGold,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = EzinnColors.BorderSubtle)
            if (digitalSentTo != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.CheckCircle, contentDescription = null, tint = EzinnColors.EmeraldOk, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Digital receipt dispatched to $digitalSentTo", color = EzinnColors.EmeraldOk, fontWeight = FontWeight.SemiBold)
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = contactInput,
                        onValueChange = { contactInput = it },
                        label = { Text("Email or Phone for Digital Receipt") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = EzinnColors.CyanGlow,
                            unfocusedBorderColor = EzinnColors.BorderBright,
                            focusedTextColor = EzinnColors.TextPrimary,
                            unfocusedTextColor = EzinnColors.TextPrimary
                        )
                    )
                    Button(
                        onClick = { if (contactInput.isNotBlank()) onSendDigital(contactInput) },
                        modifier = Modifier.height(54.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.SkyAccent, contentColor = Color(0xFF041827))
                    ) {
                        Text("Send Copy", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
