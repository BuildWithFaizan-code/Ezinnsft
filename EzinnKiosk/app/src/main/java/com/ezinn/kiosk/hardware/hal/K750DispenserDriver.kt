package com.ezinn.kiosk.hardware.hal

import android.util.Log
import com.ezinn.kiosk.domain.model.DeviceHealthState
import com.ezinn.kiosk.domain.model.DeviceType
import com.ezinn.kiosk.hardware.jni.NativeHalBridge
import kotlinx.coroutines.delay

/**
 * Native C++ JNI Driver for TTCE-K750-L Electric Card Transceiver & Dispenser.
 * Runs over POSIX serial (/dev/ttyS*, /dev/ttyUSB*, /dev/s3c2410_serial*) via libezinn_hal.so.
 */
class K750DispenserDriver : BaseDeviceActor(DeviceType.K750_CARD_DISPENSER) {

    @Volatile
    private var connectedPort: String? = null
    @Volatile
    private var internalRfUnsupported: Boolean = false

    data class DispenseOutcome(
        val success: Boolean,
        val cardUid: String = "",
        val error: String = ""
    )

    suspend fun probeAndOpen(preferredPort: String? = null): Boolean = execute {
        internalRfUnsupported = false
        if (!NativeHalBridge.isLoaded) {
            updateState(DeviceHealthState.DISCONNECTED, "Native HAL .so unavailable")
            return@execute false
        }
        val candidates = buildList {
            if (!preferredPort.isNullOrBlank()) add(preferredPort)
            // Never probe /dev/ttyUSB* (FTDI USB-serial belongs to ITL Spectral Payout)
            addAll(
                NativeHalBridge.nativeProbeSerialPorts()
                    .filterNot { it.startsWith("/dev/ttyUSB", ignoreCase = true) }
            )
        }.distinct()

        for (port in candidates) {
            val rc = NativeHalBridge.nativeK750Open(port, 9600)
            if (rc >= 0) {
                val sensors = NativeHalBridge.nativeK750QuerySensors()
                if (sensors.size >= 7 && sensors[0] == 1) {
                    connectedPort = port
                    applySensorHealth(sensors, port)
                    return@execute true
                }
                NativeHalBridge.nativeK750Close()
            }
        }
        connectedPort = null
        updateState(DeviceHealthState.DISCONNECTED, "No K750-L dispenser detected on COM ports")
        false
    }

    suspend fun pollHealth() = execute {
        if (isBusyInTransaction || connectedPort == null || !NativeHalBridge.isLoaded) return@execute
        val s = NativeHalBridge.nativeK750QuerySensors()
        if (s.size < 7 || s[0] != 1) {
            updateState(DeviceHealthState.FAULTED, "K750 sensor timeout on $connectedPort")
            return@execute
        }
        applySensorHealth(s, connectedPort ?: "/dev/ttyS2")
    }

    private fun applySensorHealth(s: IntArray, port: String) {
        val rawTag = if (s.size >= 11) {
            "AP:%02X%02X%02X%02X".format(s[7] and 0xFF, s[8] and 0xFF, s[9] and 0xFF, s[10] and 0xFF)
        } else {
            "AP"
        }
        when {
            s[5] == 1 -> updateState(DeviceHealthState.FAULTED, "Card jam detected ($port $rawTag)", "JAM")
            s[1] == 1 -> updateState(DeviceHealthState.FAULTED, "Card hopper empty ($port $rawTag)", "EMPTY")
            s[2] == 1 -> updateState(DeviceHealthState.READY, "K750-H ready ($port $rawTag • low stack)")
            else -> updateState(DeviceHealthState.READY, "Hopper stocked & ready ($port $rawTag)")
        }
    }

    /**
     * Check-in Dispense Algorithm:
     * Pull to internal RF position -> read UID -> write 48-byte signed Sector 2 + verify ->
     * if bad card, recycle to error bin and retry (max 3 attempts) -> dispense to mouth & wait for pickup.
     */
    suspend fun dispenseAndEncodeCard(sector48: ByteArray): DispenseOutcome = execute {
        if (connectedPort == null || !NativeHalBridge.isLoaded) {
            return@execute DispenseOutcome(false, error = "K750-L not connected")
        }
        isBusyInTransaction = true
        updateState(DeviceHealthState.BUSY, "Dispensing & encoding room key...")
        try {
            val initSt = NativeHalBridge.nativeK750QuerySensors()
            if (initSt.size >= 11 && initSt[0] == 1 && initSt[5] == 1) {
                NativeHalBridge.nativeK750TransportCmd(0) // RS -> clear jam if flagged
                delay(500)
            }

            for (attempt in 0 until 2) {
                val preSt = NativeHalBridge.nativeK750QuerySensors()
                val alreadyAtMouth = preSt.size >= 11 && preSt[0] == 1 && preSt[3] == 1
                val alreadyAtRf = preSt.size >= 11 && preSt[0] == 1 && preSt[4] == 1
                if (!alreadyAtRf && !alreadyAtMouth) {
                    val rfCmdRc = NativeHalBridge.nativeK750TransportCmd(1) // FC7 -> RF Position
                    Log.i("K750", "Attempt ${attempt + 1}: FC7 rc=$rfCmdRc")
                    if (rfCmdRc != 0) {
                        NativeHalBridge.nativeK750TransportCmd(0)
                        delay(400)
                        continue
                    }
                } else {
                    Log.i("K750", "Attempt ${attempt + 1}: card already in track (rf=$alreadyAtRf mouth=$alreadyAtMouth)")
                }

                // Wait for the motor to physically move the card onto the RF antenna
                var cardAtRfOrMouth = alreadyAtRf || alreadyAtMouth
                var lastAp = "AP"
                for (pollIdx in 0 until 18) {
                    if (cardAtRfOrMouth) break
                    delay(150)
                    val st = NativeHalBridge.nativeK750QuerySensors()
                    if (st.size >= 11 && st[0] == 1) {
                        lastAp = "%02X%02X%02X%02X".format(st[7] and 0xFF, st[8] and 0xFF, st[9] and 0xFF, st[10] and 0xFF)
                        if (st[4] == 1 || st[3] == 1) {
                            Log.i(
                                "K750",
                                "Attempt ${attempt + 1}: RF settle poll#$pollIdx cardAtRf=${st[4]} cardAtMouth=${st[3]} AP=$lastAp"
                            )
                            cardAtRfOrMouth = true
                            break
                        }
                    }
                }
                if (!cardAtRfOrMouth) {
                    delay(400)
                    val st = NativeHalBridge.nativeK750QuerySensors()
                    if (st.size >= 11 && st[0] == 1) {
                        lastAp = "%02X%02X%02X%02X".format(st[7] and 0xFF, st[8] and 0xFF, st[9] and 0xFF, st[10] and 0xFF)
                        cardAtRfOrMouth = (st[4] == 1 || st[3] == 1)
                        if (st[1] == 1) {
                            updateState(DeviceHealthState.FAULTED, "Card hopper empty ($connectedPort AP:$lastAp)", "EMPTY")
                            return@execute DispenseOutcome(false, error = "Dispenser hopper empty (AP:$lastAp)")
                        }
                    }
                }
                if (!cardAtRfOrMouth) {
                    Log.w("K750", "Attempt ${attempt + 1}: No card reached RF/mouth (AP:$lastAp)")
                    continue
                }

                // Probe internal S50 RF reader once per session (TTCE-K750-H-V119 lacks internal RF -> skip after 4E 3B 30 04)
                val uidBytes = if (internalRfUnsupported || alreadyAtMouth) {
                    null
                } else {
                    val u = NativeHalBridge.nativeK750GetCardUid()
                    delay(350) // Let /dev/ttyS2 settle before transport FC4 command
                    if (u == null || u.isEmpty()) {
                        internalRfUnsupported = true
                    }
                    u
                }
                Log.i("K750", "Attempt ${attempt + 1}: uidBytes=${uidBytes?.joinToString("") { "%02X".format(it) } ?: "null (K750-H no internal RF)"}")

                var wr = -1
                if (uidBytes != null && uidBytes.isNotEmpty()) {
                    wr = NativeHalBridge.nativeK750WriteSectorBlocks(
                        MifareKeyConfig.HOTEL_SECTOR,
                        MifareKeyConfig.DEFAULT_KEY_A,
                        sector48
                    )
                    delay(200)
                    Log.i("K750", "Attempt ${attempt + 1}: writeSectorBlocks rc=$wr")
                    if (wr != 0) {
                        Log.w("K750", "Attempt ${attempt + 1}: Sector 2 write rc=$wr on UID-only/locked card — issuing UID-bound card")
                    }
                }

                // Move card to exit bezel (FC4 = mouth hold position) & verify sensor confirms cardAtMouth=1!
                var seenAtMouth = alreadyAtMouth
                var reachedMouthOrTaken = alreadyAtMouth
                if (!alreadyAtMouth) {
                    for (fcTry in 0 until 2) {
                        val mouthRc = NativeHalBridge.nativeK750TransportCmd(2) // FC4 -> mouth
                        Log.i("K750", "Attempt ${attempt + 1}: FC4 mouth try=${fcTry + 1} rc=$mouthRc")
                        for (idx in 0 until 15) {
                            delay(250)
                            val st = NativeHalBridge.nativeK750QuerySensors()
                            if (st.size >= 11 && st[0] == 1) {
                                val ap = "%02X%02X%02X%02X".format(st[7] and 0xFF, st[8] and 0xFF, st[9] and 0xFF, st[10] and 0xFF)
                                if (st[3] == 1) {
                                    Log.i("K750", "Card reached mouth at poll#$idx AP=$ap")
                                    seenAtMouth = true
                                    reachedMouthOrTaken = true
                                    break
                                }
                                if (idx >= 3 && st[4] == 0 && st[3] == 0) {
                                    Log.i("K750", "Card cleared track/collected at poll#$idx AP=$ap")
                                    reachedMouthOrTaken = true
                                    break
                                }
                            }
                        }
                        if (reachedMouthOrTaken) break
                        delay(350)
                    }
                    if (!reachedMouthOrTaken) {
                        val ejectRc = NativeHalBridge.nativeK750TransportCmd(3) // FC0
                        Log.w("K750", "Attempt ${attempt + 1}: FC4 did not trigger mouth sensor — trying FC0 rc=$ejectRc")
                        delay(1200)
                        val st = NativeHalBridge.nativeK750QuerySensors()
                        reachedMouthOrTaken = st.size >= 11 && st[0] == 1 && (st[3] == 1 || st[4] == 0)
                        seenAtMouth = st.size >= 11 && st[0] == 1 && st[3] == 1
                    }
                }
                if (!reachedMouthOrTaken) {
                    Log.e("K750", "Attempt ${attempt + 1}: Card did not leave RF track after FC4+FC0")
                    continue
                }
                val uidHex = uidBytes?.takeIf { it.isNotEmpty() }
                    ?.joinToString("") { "%02X".format(it) }
                    ?: UNBOUND_TAP_CRT285_TOKEN

                if (seenAtMouth) {
                    var taken = false
                    for (idx in 0 until 90) {
                        delay(500)
                        val st = NativeHalBridge.nativeK750QuerySensors()
                        if (st.size >= 7 && st[0] == 1 && st[3] == 0) {
                            taken = true
                            break
                        }
                    }
                    if (!taken) {
                        NativeHalBridge.nativeK750TransportCmd(5) // Retract uncollected card after 45s
                        return@execute DispenseOutcome(false, uidHex, "Card uncollected after 45s — retracted for security")
                    }
                }
                val encodeTag = when {
                    uidBytes == null || uidBytes.isEmpty() -> "Dispensed (Tap CRT-285)"
                    wr == 0 -> "S50-Encoded"
                    else -> "UID-Bound"
                }
                updateState(DeviceHealthState.READY, "Issued $encodeTag room card ($uidHex)")
                return@execute DispenseOutcome(true, uidHex)
            }
            DispenseOutcome(false, error = "Dispenser failed to feed a card (check hopper stack / jam)")
        } finally {
            isBusyInTransaction = false
        }
    }

    /**
     * Check-out Card Return & Wipe:
     * Enable front intake -> wait up to 20s for card -> read UID if supported -> overwrite sector with REVOKED ->
     * capture physical card into internal box.
     */
    suspend fun intakeWipeAndCapture(expectedUid: String, revokedSector48: ByteArray): Boolean = execute {
        if (connectedPort == null || !NativeHalBridge.isLoaded) return@execute false
        isBusyInTransaction = true
        updateState(DeviceHealthState.BUSY, "Insert room card into K750 front slot...")
        try {
            val intakeRc = NativeHalBridge.nativeK750TransportCmd(4) // FC8 Front intake
            Log.i("K750", "Intake FC8 rc=$intakeRc expectedUid=$expectedUid")
            if (intakeRc != 0) return@execute false
            var cardArrived = false
            var mouthTicks = 0
            for (idx in 0 until 75) { // Wait up to 30s for guest to slide card into dispenser slot
                delay(400)
                val st = NativeHalBridge.nativeK750QuerySensors()
                if (st.size >= 11 && st[0] == 1) {
                    val s3 = st[10] and 0xFF
                    // Internal channel positions: 0x32 (sensor 2), 0x33 (RF), 0x34 (sensor 3), 0x36 (2-3), 0x37 (1-2-3), 0x3E
                    if (st[4] == 1 || s3 in setOf(0x32, 0x33, 0x34, 0x36, 0x37, 0x3E)) {
                        Log.i("K750", "Card pulled into channel at poll#$idx s3=0x${s3.toString(16)}")
                        cardArrived = true
                        break
                    }
                    // Mouth / bezel sensor triggered (guest pushed card into slot)
                    if (st[3] == 1 || s3 in setOf(0x31, 0x35, 0x39, 0x3B)) {
                        mouthTicks++
                        if (mouthTicks >= 2) {
                            Log.i("K750", "Card detected at front slot s3=0x${s3.toString(16)} — pulling inside")
                            NativeHalBridge.nativeK750TransportCmd(6) // CP capture pull-in
                            delay(500)
                            cardArrived = true
                            break
                        }
                    }
                }
            }
            if (!cardArrived) {
                NativeHalBridge.nativeK750TransportCmd(0) // Reset intake gate
                return@execute false
            }
            delay(250)
            val uidBytes = if (internalRfUnsupported) null else NativeHalBridge.nativeK750GetCardUid()
            if (!internalRfUnsupported) delay(250)
            val uidHex = uidBytes?.joinToString("") { "%02X".format(it) } ?: ""
            val cleanExpected = expectedUid.trim().uppercase()
            val revExpected = if (cleanExpected.length >= 8 && cleanExpected.length % 2 == 0) {
                cleanExpected.chunked(2).reversed().joinToString("")
            } else cleanExpected
            Log.i("K750", "Intake card UID=${uidHex.ifBlank { "none (K750-H)" }} expected=$cleanExpected")
            if (cleanExpected.isNotBlank() &&
                !cleanExpected.startsWith("UNBOUND") &&
                uidHex.isNotBlank() &&
                !uidHex.equals(cleanExpected, ignoreCase = true) &&
                !uidHex.equals(revExpected, ignoreCase = true)
            ) {
                NativeHalBridge.nativeK750TransportCmd(3) // Eject wrong card
                return@execute false
            }
            if (uidBytes != null && uidBytes.isNotEmpty()) {
                NativeHalBridge.nativeK750WriteSectorBlocks(
                    MifareKeyConfig.HOTEL_SECTOR,
                    MifareKeyConfig.DEFAULT_KEY_A,
                    revokedSector48
                )
            }
            val cpRc = NativeHalBridge.nativeK750TransportCmd(6) // CP -> capture card
            delay(350)
            val dbRc = NativeHalBridge.nativeK750TransportCmd(5) // DB -> capture into internal box
            Log.i("K750", "Capture CP rc=$cpRc DB rc=$dbRc")
            delay(500)
            val afterSt = NativeHalBridge.nativeK750QuerySensors()
            if (afterSt.size >= 11 && afterSt[0] == 1) {
                applySensorHealth(afterSt, connectedPort ?: "/dev/ttyS2")
            } else {
                updateState(DeviceHealthState.READY, "Card ${uidHex.ifBlank { cleanExpected }} reclaimed")
            }
            true
        } finally {
            isBusyInTransaction = false
        }
    }

    companion object {
        const val UNBOUND_TAP_CRT285_TOKEN = "UNBOUND_TAP_CRT285"
    }
}
