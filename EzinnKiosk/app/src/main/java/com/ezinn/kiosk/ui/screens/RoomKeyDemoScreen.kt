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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.CreditCardOff
import androidx.compose.material.icons.filled.DoorFront
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Nfc
import androidx.compose.material.icons.filled.WarningAmber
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ezinn.kiosk.orchestrator.KioskOrchestrator
import com.ezinn.kiosk.orchestrator.KioskUiState
import com.ezinn.kiosk.ui.components.PulsingHardwareBeacon
import com.ezinn.kiosk.ui.theme.EzinnColors

private val DEMO_ROOM_NUMBERS = setOf("101", "102", "201", "202", "301")

@Composable
fun RoomKeyDemoScreen(
    uiState: KioskUiState,
    orchestrator: KioskOrchestrator
) {
    val allRooms by orchestrator.allRoomsFlow.collectAsState(initial = emptyList())
    val bookings by orchestrator.allBookingsFlow.collectAsState(initial = emptyList())
    val isSim by orchestrator.hardware.isSimulationMode.collectAsState()

    val demoRooms = allRooms.filter { it.roomNumber in DEMO_ROOM_NUMBERS }
    val activeByRoom = bookings.filter { it.status == "CHECKED_IN" }.associateBy { it.roomNumber }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Header Status Card
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = EzinnColors.SurfaceElevated,
            border = BorderStroke(1.5.dp, EzinnColors.CyanGlow.copy(alpha = 0.55f))
        ) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Key, contentDescription = null, tint = EzinnColors.CyanGlow, modifier = Modifier.size(28.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "5-Room Fixed Special Key • Encode, Tap & Return Demo",
                            style = MaterialTheme.typography.titleLarge,
                            color = EzinnColors.TextPrimary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (uiState.demoKeyBusy) {
                        CircularProgressIndicator(color = EzinnColors.CyanGlow, modifier = Modifier.size(24.dp), strokeWidth = 3.dp)
                    }
                }
                Text(uiState.demoKeyStatus, color = EzinnColors.EmeraldOk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                uiState.demoKeyError?.let { err ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = EzinnColors.ErrorBg,
                        border = BorderStroke(1.dp, EzinnColors.CoralError)
                    ) {
                        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.WarningAmber, contentDescription = null, tint = EzinnColors.CoralError)
                            Spacer(Modifier.width(8.dp))
                            Text(err, color = EzinnColors.CoralError, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        // 1. Live Tap Verification Pad (CRT-285 / T-603)
        PulsingHardwareBeacon(
            icon = Icons.Default.Nfc,
            title = "Tap Room Key Card on NFC Reader to Verify & Unlock",
            subtitle = "CRT-285 continuously reads Card UID + Sector 2 Key and retrieves matching Room & Fixed Special Key from local DB.",
            accentColor = EzinnColors.CyanGlow
        )

        uiState.demoTapReadout?.let { tap ->
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = if (tap.authorized) EzinnColors.SuccessBg else EzinnColors.ErrorBg,
                border = BorderStroke(2.dp, if (tap.authorized) EzinnColors.EmeraldOk else EzinnColors.CoralError)
            ) {
                Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (tap.authorized) Icons.Default.LockOpen else Icons.Default.WarningAmber,
                                contentDescription = null,
                                tint = if (tap.authorized) EzinnColors.EmeraldOk else EzinnColors.CoralError,
                                modifier = Modifier.size(32.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                if (tap.authorized) "DOOR UNLOCK VERIFIED — ROOM ${tap.roomNumber}" else "ACCESS DENIED — ${tap.roomNumber}",
                                style = MaterialTheme.typography.titleLarge,
                                color = if (tap.authorized) EzinnColors.EmeraldOk else EzinnColors.CoralError,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        if (tap.chipVerified) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = EzinnColors.CyanGlow.copy(alpha = 0.2f),
                                border = BorderStroke(1.dp, EzinnColors.CyanGlow)
                            ) {
                                Text(
                                    "CHIP HMAC VALID",
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    color = EzinnColors.CyanGlow,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = EzinnColors.BorderSubtle)
                    KeyValueRow("Fixed Room Special Key", tap.specialKey.ifBlank { "N/A" }, highlight = true)
                    KeyValueRow("Physical Card UID", tap.cardUid)
                    KeyValueRow("Retrieved Booking / Guest", "${tap.bookingCode} • ${tap.guestName}")
                    KeyValueRow("Verification Detail", tap.statusLabel)

                    if (tap.authorized && tap.roomNumber != "UNKNOWN") {
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                onClick = { orchestrator.demoReturnCardAndFreeRoom(tap.roomNumber, tap.cardUid, skipHardwareIntake = false) },
                                enabled = !uiState.demoKeyBusy,
                                modifier = Modifier.weight(1.4f).height(54.dp),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.EmeraldOk, contentColor = Color(0xFF041A16))
                            ) {
                                Icon(Icons.Default.CreditCardOff, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Put Card Back In K750 & Free Room", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            }
                            OutlinedButton(
                                onClick = { orchestrator.demoReturnCardAndFreeRoom(tap.roomNumber, tap.cardUid, skipHardwareIntake = true) },
                                enabled = !uiState.demoKeyBusy,
                                modifier = Modifier.weight(0.9f).height(54.dp),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Text("Mark Returned (Skip Slot)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }

        // 2. 5-Room Local Database Inventory + Fixed Keys
        Text(
            "Local Database: 5 Rooms & Fixed Special Keys",
            style = MaterialTheme.typography.titleLarge,
            color = EzinnColors.CyanGlow,
            fontWeight = FontWeight.Bold
        )

        demoRooms.forEach { room ->
            val isAvailable = room.status == "AVAILABLE"
            val activeBooking = activeByRoom[room.roomNumber]
            val accent = if (isAvailable) EzinnColors.EmeraldOk else EzinnColors.AmberGold
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = EzinnColors.SurfaceElevated,
                border = BorderStroke(1.5.dp, accent.copy(alpha = 0.55f))
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.DoorFront, contentDescription = null, tint = accent, modifier = Modifier.size(28.dp))
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(
                                    "Room ${room.roomNumber}  •  Floor ${room.floor}",
                                    style = MaterialTheme.typography.titleLarge,
                                    color = EzinnColors.TextPrimary,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(room.wingLabel, color = EzinnColors.TextSecondary, fontSize = 13.sp)
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = accent.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, accent)
                        ) {
                            Text(
                                room.status,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                color = accent,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("FIXED SPECIAL KEY (DB)", color = EzinnColors.TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            Text(
                                room.roomAccessKey,
                                color = EzinnColors.CyanGlow,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 17.sp
                            )
                        }
                        if (activeBooking != null) {
                            Column(horizontalAlignment = Alignment.End) {
                                Text("ACTIVE BOOKING", color = EzinnColors.TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                Text(
                                    activeBooking.confirmationCode,
                                    color = EzinnColors.TextPrimary,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        if (isAvailable) {
                            Button(
                                onClick = { orchestrator.demoEncodeAndDispenseRoom(room.roomNumber) },
                                enabled = !uiState.demoKeyBusy,
                                modifier = Modifier.weight(1f).height(54.dp),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.CyanGlow, contentColor = Color(0xFF041C18))
                            ) {
                                Icon(Icons.Default.CreditCard, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Encode Special Key & Dispense Card", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            }
                        } else {
                            Button(
                                onClick = { orchestrator.demoReturnCardAndFreeRoom(room.roomNumber, null, skipHardwareIntake = false) },
                                enabled = !uiState.demoKeyBusy,
                                modifier = Modifier.weight(1.3f).height(54.dp),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.EmeraldOk, contentColor = Color(0xFF041A16))
                            ) {
                                Icon(Icons.Default.CreditCardOff, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Insert Card Back In -> Free Room", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            }
                            OutlinedButton(
                                onClick = { orchestrator.demoReturnCardAndFreeRoom(room.roomNumber, null, skipHardwareIntake = true) },
                                enabled = !uiState.demoKeyBusy,
                                modifier = Modifier.weight(0.8f).height(54.dp),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Text("Free Room Now", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    if (isSim && !isAvailable && uiState.demoLastRoomNumber == room.roomNumber && !uiState.demoLastCardUid.isNullOrBlank()) {
                        OutlinedButton(
                            onClick = { orchestrator.simulateDemoTap(uiState.demoLastCardUid!!) },
                            modifier = Modifier.fillMaxWidth().height(46.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = EzinnColors.CyanGlow, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Sim Tap Card (${uiState.demoLastCardUid})", color = EzinnColors.CyanGlow, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun KeyValueRow(label: String, value: String, highlight: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = EzinnColors.TextSecondary, fontSize = 14.sp)
        Text(
            value,
            color = if (highlight) EzinnColors.CyanGlow else EzinnColors.TextPrimary,
            fontFamily = if (highlight) FontFamily.Monospace else FontFamily.Default,
            fontWeight = FontWeight.Bold,
            fontSize = if (highlight) 17.sp else 14.sp
        )
    }
}
