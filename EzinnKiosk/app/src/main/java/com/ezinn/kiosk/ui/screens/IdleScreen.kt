package com.ezinn.kiosk.ui.screens

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ezinn.kiosk.ui.theme.EzinnColors
import com.ezinn.kiosk.R
import com.ezinn.kiosk.ui.components.HotelLottie
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Warm, calm attract screen for the always-on hotel kiosk. */
@Composable
fun IdleScreen(onWake: () -> Unit) {
    val inf = rememberInfiniteTransition(label = "idle")
    val ctaAlpha by inf.animateFloat(
        initialValue = 0.86f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1500), RepeatMode.Reverse),
        label = "cta"
    )

    var clockText by remember { mutableStateOf("") }
    var dateText by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        val timeFormat = SimpleDateFormat("HH:mm", Locale.US)
        val dateFormat = SimpleDateFormat("EEEE, MMM d", Locale.US)
        while (true) {
            val now = Date()
            clockText = timeFormat.format(now)
            dateText = dateFormat.format(now)
            delay(15_000)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFFF8FAF7), Color(0xFFF0F5F0), Color(0xFFFAFBF9))
                )
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onWake
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 28.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(RoundedCornerShape(17.dp))
                            .background(EzinnColors.CyanGlow),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("EZ", color = Color.White, fontWeight = FontWeight.Black, fontSize = 21.sp)
                    }
                    Spacer(Modifier.width(13.dp))
                    Column {
                        Text("EZinn", color = EzinnColors.TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        Text("HOTEL CONCIERGE", color = EzinnColors.TextMuted, fontSize = 11.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(clockText, color = EzinnColors.TextPrimary, fontSize = 23.sp, fontWeight = FontWeight.SemiBold)
                    Text(dateText, color = EzinnColors.TextSecondary, fontSize = 13.sp)
                }
            }

            Surface(
                modifier = Modifier.fillMaxWidth(0.9f),
                shape = RoundedCornerShape(34.dp),
                color = Color.White,
                border = BorderStroke(1.dp, EzinnColors.BorderSubtle),
                shadowElevation = 8.dp
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(118.dp)
                            .clip(CircleShape)
                            .background(EzinnColors.SurfaceHighlight),
                        contentAlignment = Alignment.Center
                    ) {
                        HotelLottie(animationRes = R.raw.hotel_isometric, modifier = Modifier.size(110.dp))
                    }
                    Text(
                        "WELCOME TO EZINN",
                        color = EzinnColors.CyanGlow,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.sp
                    )
                    Text(
                        "A smoother stay\nstarts here",
                        style = MaterialTheme.typography.displayLarge,
                        color = EzinnColors.TextPrimary,
                        textAlign = TextAlign.Center,
                        lineHeight = 44.sp
                    )
                    Text(
                        "Check in, extend your stay, or check out in a few simple steps.",
                        color = EzinnColors.TextSecondary,
                        fontSize = 14.sp,
                        lineHeight = 21.sp,
                        textAlign = TextAlign.Center
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        listOf("USD & EUR", "Instant room key", "24/7 help").forEach { label ->
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = EzinnColors.BgObsidian,
                                border = BorderStroke(1.dp, EzinnColors.BorderSubtle)
                            ) {
                                Text(
                                    label,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
                                    color = EzinnColors.TextSecondary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }

                    Button(
                        onClick = onWake,
                        modifier = Modifier.fillMaxWidth().height(58.dp),
                        shape = RoundedCornerShape(18.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = EzinnColors.CyanGlow.copy(alpha = ctaAlpha), contentColor = Color.White)
                    ) {
                        Icon(Icons.Default.TouchApp, contentDescription = null, modifier = Modifier.size(23.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("Tap to get started", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(18.dp),
                color = EzinnColors.SurfaceHighlight,
                border = BorderStroke(1.dp, EzinnColors.BorderSubtle)
            ) {
                Text(
                    "Need a hand? Our front desk team is ready to help.",
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 13.dp),
                    color = EzinnColors.TextSecondary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}
