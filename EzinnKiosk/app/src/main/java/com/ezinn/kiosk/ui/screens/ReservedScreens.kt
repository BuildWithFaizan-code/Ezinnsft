package com.ezinn.kiosk.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.HeadsetMic
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ezinn.kiosk.orchestrator.KioskOrchestrator
import com.ezinn.kiosk.orchestrator.KioskUiState
import com.ezinn.kiosk.ui.components.PulsingHardwareBeacon
import com.ezinn.kiosk.ui.theme.EzinnColors

/**
 * Reserved expansion slot for Check-in Reservation (Retrieve Booking) & QR Code Reader.
 */
@Composable
fun RetrieveBookingReservedSlotScreen(
    uiState: KioskUiState,
    orchestrator: KioskOrchestrator,
    onBackToWelcome: () -> Unit
) {
    var query by remember { mutableStateOf("") }

    Column(
        modifier = Modifier.fillMaxSize().padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        PulsingHardwareBeacon(
            icon = Icons.Default.QrCodeScanner,
            title = "Retrieve Booking by 4-Digit Key Code",
            subtitle = "Enter the 4-digit Key Code printed at the top of your receipt to retrieve your booking.",
            accentColor = EzinnColors.SkyAccent
        )

        if (!uiState.lookupError.isNullOrBlank()) {
            Surface(shape = RoundedCornerShape(14.dp), color = EzinnColors.ErrorBg, border = BorderStroke(1.dp, EzinnColors.CoralError)) {
                Text(uiState.lookupError, modifier = Modifier.padding(16.dp), color = EzinnColors.CoralError, fontWeight = FontWeight.Medium)
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = EzinnColors.SurfaceElevated,
            border = BorderStroke(1.dp, EzinnColors.BorderSubtle)
        ) {
            Column(modifier = Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Enter 4-Digit Receipt Key Code", style = MaterialTheme.typography.titleLarge, color = EzinnColors.TextPrimary)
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
                        Text("Retrieve Stay", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        Button(
            onClick = onBackToWelcome,
            modifier = Modifier.fillMaxWidth().height(60.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.SurfaceElevated, contentColor = EzinnColors.TextPrimary)
        ) {
            Text("Return to Welcome Screen", fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/**
 * Reserved expansion overlay for Remote Agent Video/Voice Help (auto-freezes session inactivity timeout).
 */
@Composable
fun RemoteHelpOverlay(
    kioskId: String,
    onResumeStep: () -> Unit,
    onCancelAndExit: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.82f)),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.84f)
                .border(1.5.dp, EzinnColors.CyanGlow, RoundedCornerShape(24.dp)),
            shape = RoundedCornerShape(24.dp),
            color = EzinnColors.SurfaceElevated
        ) {
            Column(
                modifier = Modifier.padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Icon(Icons.Default.HeadsetMic, contentDescription = null, tint = EzinnColors.CyanGlow, modifier = Modifier.size(58.dp))
                Text("Remote Concierge Support", style = MaterialTheme.typography.headlineMedium, color = EzinnColors.TextPrimary)
                Text(
                    "Session timeout is paused. Dual-Lens Camera & Stereo Audio slot ($kioskId) is reserved for live video agent integration.",
                    color = EzinnColors.TextSecondary,
                    fontSize = 15.sp
                )
                Text(
                    "Front Desk Direct Extension: 100 • Support Desk Ready",
                    color = EzinnColors.CyanGlow,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = onCancelAndExit,
                        modifier = Modifier.weight(1f).height(58.dp),
                        border = BorderStroke(1.dp, EzinnColors.CoralError),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = EzinnColors.CoralError)
                    ) {
                        Text("Cancel Session", fontWeight = FontWeight.Bold)
                    }
                    Button(
                        onClick = onResumeStep,
                        modifier = Modifier.weight(1.3f).height(58.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.CyanGlow, contentColor = Color(0xFF041A16))
                    ) {
                        Text("Return to Previous Step", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
