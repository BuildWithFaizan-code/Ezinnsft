package com.ezinn.kiosk.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Hotel
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ezinn.kiosk.orchestrator.KioskUiState
import com.ezinn.kiosk.R
import com.ezinn.kiosk.ui.components.HotelLottie
import com.ezinn.kiosk.ui.theme.EzinnColors

@Composable
fun WelcomeScreen(
    uiState: KioskUiState,
    onCheckInWalkIn: () -> Unit,
    onRetrieveBooking: () -> Unit,
    onExtendStay: () -> Unit,
    onCheckOut: () -> Unit,
    onOpenRoomKeyDemo: () -> Unit = {}
) {
    val preflight = uiState.preflight

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(EzinnColors.BgObsidian)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text("Welcome to EZinn", style = MaterialTheme.typography.headlineLarge, color = EzinnColors.TextPrimary)
                Text("Your stay, at your pace.", color = EzinnColors.TextSecondary, fontSize = 15.sp)
            }
            Surface(
                shape = RoundedCornerShape(50),
                color = Color.White,
                border = BorderStroke(1.dp, EzinnColors.BorderSubtle)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = EzinnColors.CyanGlow, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("USD  ·  EUR", color = EzinnColors.TextSecondary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
            }
        }

        if (preflight.blockers.isNotEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = EzinnColors.ErrorBg,
                border = BorderStroke(1.dp, EzinnColors.CoralError.copy(alpha = 0.4f))
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("A QUICK NOTE", color = EzinnColors.CoralError, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(preflight.blockers.joinToString("  ·  "), color = EzinnColors.TextPrimary, fontSize = 14.sp)
                }
            }
        }

        Text("How can we help?", color = EzinnColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)

        Column(
            modifier = Modifier.fillMaxWidth().widthIn(max = 920.dp).align(Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            CheckInFeatureCard(
                modifier = Modifier.fillMaxWidth().height(250.dp),
                enabled = preflight.checkInAllowed,
                onClick = onCheckInWalkIn
            )
            WelcomeActionRow(Icons.Default.QrCodeScanner, "Retrieve a booking", "Use your booking code or QR", EzinnColors.SkyAccent, onRetrieveBooking, 96.dp)
            WelcomeActionRow(Icons.Default.AddCircleOutline, "Extend your stay", "Add nights to your room", EzinnColors.AmberGold, onExtendStay, 96.dp)
            WelcomeActionRow(Icons.AutoMirrored.Filled.Logout, "Check out", "Return your room key", EzinnColors.EmeraldOk, onCheckOut, 96.dp)
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = Color.White,
            border = BorderStroke(1.dp, EzinnColors.BorderSubtle)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.CalendarMonth, contentDescription = null, tint = EzinnColors.CyanGlow, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text("Ready when you are", color = EzinnColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text("Touch a service above to begin", color = EzinnColors.TextSecondary, fontSize = 12.sp)
                    }
                }
                Text(
                    if (uiState.enableSecurityDeposit) "DEPOSIT ACTIVE" else "NO DEPOSIT",
                    color = if (uiState.enableSecurityDeposit) EzinnColors.EmeraldOk else EzinnColors.TextMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun CheckInFeatureCard(modifier: Modifier, enabled: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(24.dp))
            .clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(24.dp),
        color = EzinnColors.CyanDeep
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(22.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                Box(
                    modifier = Modifier.size(52.dp).clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    HotelLottie(animationRes = R.raw.hotel_service, modifier = Modifier.size(46.dp))
                }
                Surface(shape = RoundedCornerShape(50), color = Color.White.copy(alpha = 0.14f)) {
                    Text("WALK-IN", modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp), color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.7.sp)
                }
            }
            Column {
                Text("Check in", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text("Find a room, complete your details, and get your key card.", color = Color.White.copy(alpha = 0.82f), fontSize = 14.sp, lineHeight = 20.sp)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Start check-in", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(Modifier.width(8.dp))
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun WelcomeActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accent: Color,
    onClick: () -> Unit,
    rowHeight: androidx.compose.ui.unit.Dp = 82.dp
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(rowHeight)
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        color = Color.White,
        border = BorderStroke(1.dp, EzinnColors.BorderSubtle)
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(accent.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(23.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = EzinnColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text(subtitle, color = EzinnColors.TextSecondary, fontSize = 12.sp)
            }
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, tint = EzinnColors.TextMuted, modifier = Modifier.size(18.dp))
        }
    }
}
