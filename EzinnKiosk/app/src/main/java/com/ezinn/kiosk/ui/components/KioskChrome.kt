package com.ezinn.kiosk.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.HeadsetMic
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ezinn.kiosk.domain.model.DeviceHealthState
import com.ezinn.kiosk.domain.model.DeviceStatusSnapshot
import com.ezinn.kiosk.domain.model.DeviceType
import com.ezinn.kiosk.orchestrator.KioskScreen
import com.ezinn.kiosk.orchestrator.KioskUiState
import com.ezinn.kiosk.R
import com.ezinn.kiosk.ui.theme.EzinnColors

@Composable
fun KioskTopChrome(
    uiState: KioskUiState,
    snapshots: List<DeviceStatusSnapshot>,
    isSimulationMode: Boolean,
    onOpenDiagnostics: () -> Unit,
    onRemoteHelp: () -> Unit,
    onCancelFlow: () -> Unit,
    onBack: (() -> Unit)? = null
) {
    var logoTapCount by remember { mutableIntStateOf(0) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(EzinnColors.SurfaceDark)
            .border(width = 1.dp, color = EzinnColors.BorderSubtle)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // Brand Mark + Secret 5-tap Admin/Test Bench Trigger
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    logoTapCount++
                    if (logoTapCount >= 5) {
                        logoTapCount = 0
                        onOpenDiagnostics()
                    }
                }
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(EzinnColors.SurfaceHighlight)
                        .border(1.dp, EzinnColors.BorderSubtle, RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    HotelLottie(animationRes = R.raw.hotel_service, modifier = Modifier.size(42.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        "EZinn CONCIERGE",
                        style = MaterialTheme.typography.titleLarge,
                        color = EzinnColors.TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "${uiState.kioskId} • ${if (isSimulationMode) "SIMULATOR BENCH" else "LIVE HARDWARE"}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isSimulationMode) EzinnColors.AmberGold else EzinnColors.CyanGlow,
                        fontSize = 12.sp
                    )
                }
            }

            // Hardware Status Dots Strip (Compact)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val coreDevices = listOf(
                    DeviceType.KR160_ID_SCANNER to "ID",
                    DeviceType.K750_CARD_DISPENSER to "KEY",
                    DeviceType.T603_NFC_READER to "NFC",
                    DeviceType.ITL_CASH_MODULE to "CASH",
                    DeviceType.MASUNG_PRINTER to "PRT"
                )
                coreDevices.forEach { (type, shortLabel) ->
                    val snap = snapshots.firstOrNull { it.device == type }
                    val dotColor = when (snap?.state) {
                        DeviceHealthState.READY -> EzinnColors.EmeraldOk
                        DeviceHealthState.SIMULATED -> EzinnColors.CyanGlow
                        DeviceHealthState.BUSY -> EzinnColors.SkyAccent
                        DeviceHealthState.WARNING -> EzinnColors.AmberGold
                        else -> EzinnColors.CoralError
                    }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(EzinnColors.SurfaceElevated)
                            .border(1.dp, dotColor.copy(alpha = 0.5f), RoundedCornerShape(50))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(shortLabel, color = EzinnColors.TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            // Quick Actions: HAL Bench + Need Help
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(
                    onClick = onOpenDiagnostics,
                    border = BorderStroke(1.dp, EzinnColors.BorderBright),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = EzinnColors.SkyAccent),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("HAL", fontWeight = FontWeight.Bold)
                }

                Button(
                    onClick = onRemoteHelp,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EzinnColors.SurfaceHighlight,
                        contentColor = EzinnColors.TextPrimary
                    ),
                    border = BorderStroke(1.dp, EzinnColors.CyanGlow.copy(alpha = 0.45f)),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.HeadsetMic, contentDescription = null, tint = EzinnColors.CyanGlow, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Need Help", fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // Step Progress & Navigation Bar (Visible inside guest flows)
        val stepMeta = resolveStepMetadata(uiState.screen)
        if (stepMeta != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(EzinnColors.BgObsidian.copy(alpha = 0.7f))
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (onBack != null) {
                            OutlinedButton(
                                onClick = onBack,
                                border = BorderStroke(1.dp, EzinnColors.BorderBright),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Back")
                            }
                            Spacer(Modifier.width(14.dp))
                        }
                        Text(
                            "${stepMeta.flowTitle}  •  Step ${stepMeta.stepIndex} of ${stepMeta.totalSteps}: ${stepMeta.stepName}",
                            color = EzinnColors.CyanGlow,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp
                        )
                    }

                    OutlinedButton(
                        onClick = onCancelFlow,
                        border = BorderStroke(1.dp, EzinnColors.CoralError.copy(alpha = 0.6f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = EzinnColors.CoralError),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (uiState.cashState.insertedCents > 0L) "Cancel & Refund" else "Cancel",
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { stepMeta.stepIndex.toFloat() / stepMeta.totalSteps.toFloat() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(4.dp)),
                    color = EzinnColors.CyanGlow,
                    trackColor = EzinnColors.SurfaceElevated
                )
            }
        }

        // System Hardware / Operational Alert Strip
        val bannerText = uiState.globalAlertBanner
            ?: uiState.bootRecoveryNotice
            ?: uiState.preflight.warnings.firstOrNull()
        AnimatedVisibility(visible = !bannerText.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (uiState.globalAlertBanner != null) EzinnColors.ErrorBg else EzinnColors.WarnBg)
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.WarningAmber,
                    contentDescription = null,
                    tint = if (uiState.globalAlertBanner != null) EzinnColors.CoralError else EzinnColors.AmberGold,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    bannerText.orEmpty(),
                    color = EzinnColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

private data class StepMeta(val flowTitle: String, val stepIndex: Int, val totalSteps: Int, val stepName: String)

private fun resolveStepMetadata(screen: KioskScreen): StepMeta? = when (screen) {
    KioskScreen.CHECKIN_ROOM_TYPE -> StepMeta("Check-In", 1, 6, "Room Type & Nights")
    KioskScreen.CHECKIN_SCAN_ID -> StepMeta("Check-In", 2, 6, "Scan Passport / ID")
    KioskScreen.CHECKIN_ENTER_DETAILS -> StepMeta("Check-In", 3, 6, "Confirm Guest Details")
    KioskScreen.CHECKIN_SELECT_ROOM -> StepMeta("Check-In", 4, 6, "Select Room")
    KioskScreen.CHECKIN_PAYMENT -> StepMeta("Check-In", 5, 6, "Cash Settlement")
    KioskScreen.CHECKIN_ISSUING_KEY -> StepMeta("Check-In", 6, 6, "Issuing Room Key")
    KioskScreen.CHECKIN_COMPLETE -> StepMeta("Check-In", 6, 6, "Complete")

    KioskScreen.EXTEND_TAP_OR_LOOKUP -> StepMeta("Extend Stay", 1, 5, "Tap Room Card / Lookup")
    KioskScreen.EXTEND_SUMMARY -> StepMeta("Extend Stay", 2, 5, "Verify Current Stay")
    KioskScreen.EXTEND_DURATION -> StepMeta("Extend Stay", 3, 5, "Extra Nights")
    KioskScreen.EXTEND_REVIEW -> StepMeta("Extend Stay", 4, 5, "Review Charges")
    KioskScreen.EXTEND_PAYMENT -> StepMeta("Extend Stay", 5, 5, "Cash Settlement")
    KioskScreen.EXTEND_REENCODE_KEY -> StepMeta("Extend Stay", 5, 5, "Update Key Card")
    KioskScreen.EXTEND_COMPLETE -> StepMeta("Extend Stay", 5, 5, "Confirmed")

    KioskScreen.CHECKOUT_TAP_OR_LOOKUP -> StepMeta("Check-Out", 1, 4, "Tap Card / Lookup")
    KioskScreen.CHECKOUT_REVIEW -> StepMeta("Check-Out", 2, 4, "Review Final Folio")
    KioskScreen.CHECKOUT_PAYMENT_OR_REFUND -> StepMeta("Check-Out", 3, 4, "Balance / Deposit Settlement")
    KioskScreen.CHECKOUT_RETURN_AND_WIPE_KEY -> StepMeta("Check-Out", 4, 4, "Return & Invalidate Key")
    KioskScreen.CHECKOUT_GOODBYE -> StepMeta("Check-Out", 4, 4, "Goodbye")

    KioskScreen.RESERVE_RETRIEVE -> StepMeta("Retrieve Booking", 1, 1, "Booking Lookup")
    KioskScreen.ROOM_KEY_DEMO -> StepMeta("5-Room Key Demo", 1, 1, "Encode • Dispense • Tap • Return")
    else -> null
}

@Composable
fun InactivityCountdownModal(
    remainingSec: Int,
    onContinue: () -> Unit,
    onCancelNow: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.78f)),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.75f)
                .border(2.dp, EzinnColors.AmberGold, RoundedCornerShape(24.dp)),
            shape = RoundedCornerShape(24.dp),
            color = EzinnColors.SurfaceElevated
        ) {
            Column(
                modifier = Modifier.padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(Icons.Default.WarningAmber, contentDescription = null, tint = EzinnColors.AmberGold, modifier = Modifier.size(52.dp))
                Spacer(Modifier.height(14.dp))
                Text("Are You Still There?", style = MaterialTheme.typography.headlineMedium, color = EzinnColors.TextPrimary)
                Spacer(Modifier.height(8.dp))
                Text(
                    "For your security and privacy, this session will reset in $remainingSec seconds.",
                    color = EzinnColors.TextSecondary,
                    fontSize = 16.sp
                )
                Spacer(Modifier.height(24.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    OutlinedButton(
                        onClick = onCancelNow,
                        modifier = Modifier.height(58.dp),
                        border = BorderStroke(1.dp, EzinnColors.CoralError),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = EzinnColors.CoralError)
                    ) {
                        Text("End Session", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }
                    Button(
                        onClick = onContinue,
                        modifier = Modifier.height(58.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.CyanGlow, contentColor = Color(0xFF031A16))
                    ) {
                        Text("Continue ($remainingSec s)", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
