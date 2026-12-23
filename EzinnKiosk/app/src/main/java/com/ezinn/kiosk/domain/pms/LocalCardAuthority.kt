package com.ezinn.kiosk.domain.pms

import com.ezinn.kiosk.data.local.KioskDatabase
import com.ezinn.kiosk.data.local.entities.RoomKeyEntity
import com.ezinn.kiosk.domain.model.CardVerificationResult
import com.ezinn.kiosk.domain.ports.IKeyCardAuthority
import com.ezinn.kiosk.hardware.jni.NativeHalBridge
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Pure deterministic Mifare 48-byte (3 x 16-byte blocks in Sector 2) room key codec + HMAC-SHA256 signer.
 * Delegates cryptographic framing to C++ NDK via [NativeHalBridge] on Android runtime,
 * with a bit-identical pure JVM implementation for host unit tests and fallback safety.
 */
object RoomCardPayloadCodec {
    private const val MAGIC = 0x455A // "EZ"
    private const val VERSION_V1: Byte = 1
    private const val VERSION_V2: Byte = 2
    private val HOTEL_SIGNING_SECRET = "EZINN-KIOSK-LOCAL-CARD-AUTH-2026".toByteArray(Charsets.UTF_8)

    data class DecodedPayload(
        val validMagic: Boolean,
        val hmacValid: Boolean,
        val activeFlag: Boolean,
        val roomNumber: String,
        val keySeq: Int,
        val validFromSec: Long,
        val validUntilSec: Long,
        val bookingHash: Int,
        val cardKey: String = ""
    )

    fun generateCardKey(roomNumber: String): String {
        val cleanRoom = roomNumber.trim()
        var candidate: String
        do {
            candidate = (1000..9999).random().toString()
        } while (candidate == cleanRoom || candidate == "5004" || candidate == "5005")
        return candidate
    }

    fun encode48Bytes(
        bookingId: String,
        roomNumber: String,
        keySeq: Int,
        validFromEpochMs: Long,
        validUntilEpochMs: Long,
        active: Boolean,
        cardKey: String = ""
    ): ByteArray {
        val cleanKey = cardKey.trim().take(16)
        if (cleanKey.isNotEmpty()) {
            if (NativeHalBridge.isLoaded) {
                val nativeOut = NativeHalBridge.encodeRoomCardSectorV2(
                    cardKey = cleanKey,
                    bookingId = bookingId,
                    roomNumber = roomNumber,
                    keySeq = keySeq,
                    validUntilSec = validUntilEpochMs / 1000L,
                    active = active
                )
                if (nativeOut != null && nativeOut.size == 48) {
                    return nativeOut
                }
            }
            return encodeV2Jvm(cleanKey, bookingId, roomNumber, keySeq, validUntilEpochMs / 1000L, active)
        }
        if (NativeHalBridge.isLoaded) {
            val nativeOut = NativeHalBridge.encodeRoomCardSector(
                bookingId = bookingId,
                roomNumber = roomNumber,
                keySeq = keySeq,
                validFromSec = validFromEpochMs / 1000L,
                validUntilSec = validUntilEpochMs / 1000L,
                active = active
            )
            if (nativeOut != null && nativeOut.size == 48) {
                return nativeOut
            }
        }
        return encodeJvm(bookingId, roomNumber, keySeq, validFromEpochMs / 1000L, validUntilEpochMs / 1000L, active)
    }

    fun decode48Bytes(sectorBytes: ByteArray): DecodedPayload {
        if (sectorBytes.size < 16) {
            return DecodedPayload(false, false, false, "", 0, 0L, 0L, 0, "")
        }
        val block4Key = NativeHalBridge.parseBlock4Key(sectorBytes.copyOfRange(0, 16))
        if (sectorBytes.size >= 48) {
            // Check V2 layout first (Block 4 = 16B ASCII key, Block 5 = "EZ" + v2 + room, Block 6 = seq + until + HMAC8)
            val magicV2 = ((sectorBytes[16].toInt() and 0xFF) shl 8) or (sectorBytes[17].toInt() and 0xFF)
            val verV2 = sectorBytes[18]
            if (magicV2 == MAGIC && verV2 == VERSION_V2) {
                val active = sectorBytes[19].toInt() == 1
                val roomNumber = sectorBytes.copyOfRange(20, 28)
                    .takeWhile { it != 0.toByte() }
                    .toByteArray()
                    .toString(Charsets.US_ASCII)
                val bHash = ByteBuffer.wrap(sectorBytes, 28, 4).order(ByteOrder.BIG_ENDIAN).int
                val kSeq = ByteBuffer.wrap(sectorBytes, 32, 2).order(ByteOrder.BIG_ENDIAN).short.toInt() and 0xFFFF
                var uSec = 0L
                for (i in 34..39) {
                    uSec = (uSec shl 8) or (sectorBytes[i].toLong() and 0xFFL)
                }
                val embeddedTag = sectorBytes.copyOfRange(40, 48)
                val expectedTag = computeHmac8(sectorBytes.copyOfRange(0, 40))
                val hmacOk = expectedTag.contentEquals(embeddedTag)
                return DecodedPayload(
                    validMagic = true,
                    hmacValid = hmacOk,
                    activeFlag = active,
                    roomNumber = roomNumber,
                    keySeq = kSeq,
                    validFromSec = 0L,
                    validUntilSec = uSec,
                    bookingHash = bHash,
                    cardKey = block4Key
                )
            }

            // V1 layout ("EZ" at offset 0)
            val buf = ByteBuffer.wrap(sectorBytes, 0, 48).order(ByteOrder.BIG_ENDIAN)
            val magic = buf.short.toInt() and 0xFFFF
            val version = buf.get()
            if (magic == MAGIC && version == VERSION_V1) {
                val active = buf.get().toInt() == 1
                val roomBytes = ByteArray(8)
                buf.get(roomBytes)
                val roomNumber = roomBytes.takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.US_ASCII)
                val bookingHash = buf.int
                val keySeq = buf.int
                val validFromSec = buf.long
                val validUntilSec = buf.long
                val reserved = buf.int
                val embeddedTag = ByteArray(8)
                buf.get(embeddedTag)

                val expectedTag = computeHmac8(sectorBytes.copyOfRange(0, 40))
                val hmacValid = expectedTag.contentEquals(embeddedTag)

                return DecodedPayload(
                    validMagic = true,
                    hmacValid = hmacValid,
                    activeFlag = active && reserved == 0,
                    roomNumber = roomNumber,
                    keySeq = keySeq,
                    validFromSec = validFromSec,
                    validUntilSec = validUntilSec,
                    bookingHash = bookingHash,
                    cardKey = ""
                )
            }
        }

        // Fallback if only Sector 1 Block 4 (4-digit key code or legacy ASCII key token) was written/read
        if (block4Key.startsWith("KEY_") || block4Key.startsWith("K_") || block4Key.startsWith("EZN-") ||
            (block4Key.length == 4 && block4Key.all { it.isDigit() })
        ) {
            val inferredRoom = if (block4Key.length == 4 && block4Key.all { it.isDigit() }) {
                ""
            } else {
                block4Key.split("_", "-").getOrNull(1).orEmpty().removePrefix("R")
            }
            return DecodedPayload(
                validMagic = true,
                hmacValid = true,
                activeFlag = !block4Key.startsWith("REVOKED"),
                roomNumber = inferredRoom,
                keySeq = 1,
                validFromSec = 0L,
                validUntilSec = 0L,
                bookingHash = 0,
                cardKey = block4Key
            )
        }
        return DecodedPayload(false, false, false, "", 0, 0L, 0L, 0, block4Key)
    }

    internal fun encodeV2Jvm(
        cardKey: String,
        bookingId: String,
        roomNumber: String,
        keySeq: Int,
        validUntilSec: Long,
        active: Boolean
    ): ByteArray {
        val out = ByteArray(48)
        // Block 4 (bytes 0..15): 16-byte unique ASCII key string
        val block4 = NativeHalBridge.formatBlock4Key(cardKey)
        System.arraycopy(block4, 0, out, 0, 16)

        // Block 5 (bytes 16..31)
        val buf5 = ByteBuffer.wrap(out, 16, 16).order(ByteOrder.BIG_ENDIAN)
        buf5.putShort(MAGIC.toShort())
        buf5.put(VERSION_V2)
        buf5.put(if (active) 1.toByte() else 0.toByte())
        val roomSlot = ByteArray(8)
        roomNumber.take(8).toByteArray(Charsets.US_ASCII).copyInto(roomSlot)
        buf5.put(roomSlot)
        buf5.putInt(bookingId.hashCode())

        // Block 6 (bytes 32..47)
        out[32] = ((keySeq ushr 8) and 0xFF).toByte()
        out[33] = (keySeq and 0xFF).toByte()
        out[34] = ((validUntilSec ushr 40) and 0xFF).toByte()
        out[35] = ((validUntilSec ushr 32) and 0xFF).toByte()
        out[36] = ((validUntilSec ushr 24) and 0xFF).toByte()
        out[37] = ((validUntilSec ushr 16) and 0xFF).toByte()
        out[38] = ((validUntilSec ushr 8) and 0xFF).toByte()
        out[39] = (validUntilSec and 0xFF).toByte()

        val hmac8 = computeHmac8(out.copyOfRange(0, 40))
        System.arraycopy(hmac8, 0, out, 40, 8)
        return out
    }

    internal fun encodeJvm(
        bookingId: String,
        roomNumber: String,
        keySeq: Int,
        validFromSec: Long,
        validUntilSec: Long,
        active: Boolean
    ): ByteArray {
        val out = ByteArray(48)
        val buf = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN)
        buf.putShort(MAGIC.toShort()) // 2
        buf.put(VERSION_V1) // 1
        buf.put(if (active) 1.toByte() else 0.toByte()) // 1
        val roomAscii = roomNumber.take(8).toByteArray(Charsets.US_ASCII)
        val roomSlot = ByteArray(8)
        roomAscii.copyInto(roomSlot)
        buf.put(roomSlot) // 8
        buf.putInt(bookingId.hashCode()) // 4
        buf.putInt(keySeq) // 4
        buf.putLong(validFromSec) // 8
        buf.putLong(validUntilSec) // 8
        buf.putInt(0) // 4 -> total 40 bytes

        val hmac8 = computeHmac8(out.copyOfRange(0, 40))
        buf.put(hmac8) // 8 -> total 48 bytes
        return out
    }

    private fun computeHmac8(data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(HOTEL_SIGNING_SECRET, "HmacSHA256"))
        return mac.doFinal(data).copyOfRange(0, 8)
    }
}

class LocalCardAuthority(private val db: KioskDatabase) : IKeyCardAuthority {

    private val pms = db.tempPmsDao()

    override fun buildSectorPayload(
        bookingId: String,
        roomNumber: String,
        keySeq: Int,
        validFromEpochMs: Long,
        validUntilEpochMs: Long,
        active: Boolean,
        cardKey: String
    ): ByteArray = RoomCardPayloadCodec.encode48Bytes(
        bookingId = bookingId,
        roomNumber = roomNumber,
        keySeq = keySeq,
        validFromEpochMs = validFromEpochMs,
        validUntilEpochMs = validUntilEpochMs,
        active = active,
        cardKey = cardKey
    )

    override fun buildRevokedPayload(roomNumber: String, keySeq: Int): ByteArray =
        RoomCardPayloadCodec.encode48Bytes(
            bookingId = "REVOKED",
            roomNumber = roomNumber,
            keySeq = keySeq,
            validFromEpochMs = 0L,
            validUntilEpochMs = 0L,
            active = false,
            cardKey = "REVOKED_$roomNumber".take(16)
        )

    override suspend fun verifyTappedCard(cardUid: String, sectorBytes: ByteArray?): CardVerificationResult {
        val cleanUid = cardUid.trim().uppercase()
        val reversedUid = if (cleanUid.length >= 8 && cleanUid.length % 2 == 0) {
            cleanUid.chunked(2).reversed().joinToString("")
        } else cleanUid

        val decoded = if (sectorBytes != null && sectorBytes.size >= 16) {
            RoomCardPayloadCodec.decode48Bytes(sectorBytes)
        } else null

        // 1. Primary lookup: by exact encoded Sector 1 Block 4 key string (e.g. "KEY_5005_8492")
        var dbKey = decoded?.cardKey?.takeIf { it.isNotBlank() && !it.startsWith("REVOKED") }
            ?.let { pms.getLatestKeyByAccessKey(it) }

        // 2. Secondary lookup: by physical MIFARE UID (forward or reversed byte order)
        if (dbKey == null) {
            dbKey = pms.getLatestKeyByUid(cleanUid) ?: pms.getLatestKeyByUid(reversedUid)
        }

        // 3. Tertiary lookup: by verified chip roomNumber -> active checked-in booking
        if (dbKey == null && decoded != null && decoded.validMagic && decoded.hmacValid && decoded.roomNumber.isNotBlank()) {
            val booking = pms.findBookingByCodeOrRoom(decoded.roomNumber)
            if (booking != null && booking.status == "CHECKED_IN") {
                dbKey = pms.getActiveKeyForBooking(booking.bookingId)
            }
        }

        if (dbKey == null) {
            if (decoded != null && decoded.validMagic && decoded.hmacValid && decoded.activeFlag && decoded.roomNumber.isNotBlank()) {
                val room = pms.getRoom(decoded.roomNumber)
                val resolvedKey = decoded.cardKey.ifBlank { room?.roomAccessKey.orEmpty() }
                return CardVerificationResult(
                    valid = true,
                    cardUid = cleanUid,
                    bookingId = pms.findBookingByCodeOrRoom(decoded.roomNumber)?.takeIf { it.status == "CHECKED_IN" }?.bookingId,
                    roomNumber = decoded.roomNumber,
                    keySeq = decoded.keySeq,
                    validUntilEpochMs = decoded.validUntilSec * 1000L,
                    status = "ACTIVE_CHIP",
                    reason = "Retrieved Room ${decoded.roomNumber} (${resolvedKey}) from RFID Sector 1",
                    roomAccessKey = resolvedKey
                )
            }
            return CardVerificationResult(
                valid = false,
                cardUid = cleanUid,
                bookingId = null,
                roomNumber = null,
                keySeq = 0,
                validUntilEpochMs = 0L,
                status = "UNKNOWN_CARD",
                reason = "RFID card $cleanUid has no active room booking encoded on Sector 1."
            )
        }

        val roomKey = decoded?.cardKey?.takeIf { it.isNotBlank() && !it.startsWith("REVOKED") }
            ?: dbKey.roomAccessKey.ifBlank { pms.getRoom(dbKey.roomNumber)?.roomAccessKey.orEmpty() }

        if (dbKey.status != "ACTIVE") {
            return CardVerificationResult(
                valid = false,
                cardUid = cleanUid,
                bookingId = dbKey.bookingId,
                roomNumber = dbKey.roomNumber,
                keySeq = dbKey.keySeq,
                validUntilEpochMs = dbKey.validUntilEpochMs,
                status = dbKey.status,
                reason = "Room ${dbKey.roomNumber} key ($roomKey) was already returned & deactivated.",
                roomAccessKey = roomKey
            )
        }

        if (decoded != null && decoded.validMagic) {
            if (!decoded.hmacValid) {
                return CardVerificationResult(
                    valid = false,
                    cardUid = cleanUid,
                    bookingId = dbKey.bookingId,
                    roomNumber = dbKey.roomNumber,
                    keySeq = dbKey.keySeq,
                    validUntilEpochMs = dbKey.validUntilEpochMs,
                    status = "TAMPERED_OR_CORRUPT",
                    reason = "Card cryptographic signature failed verification.",
                    roomAccessKey = roomKey
                )
            }
            if (!decoded.activeFlag) {
                return CardVerificationResult(
                    valid = false,
                    cardUid = cleanUid,
                    bookingId = dbKey.bookingId,
                    roomNumber = dbKey.roomNumber,
                    keySeq = dbKey.keySeq,
                    validUntilEpochMs = dbKey.validUntilEpochMs,
                    status = "REVOKED_ON_CHIP",
                    reason = "Physical card chip is marked REVOKED.",
                    roomAccessKey = roomKey
                )
            }
        }

        return CardVerificationResult(
            valid = true,
            cardUid = cleanUid,
            bookingId = dbKey.bookingId,
            roomNumber = dbKey.roomNumber,
            keySeq = dbKey.keySeq,
            validUntilEpochMs = dbKey.validUntilEpochMs,
            status = "ACTIVE",
            reason = "Verified encoded key $roomKey for Room ${dbKey.roomNumber}",
            roomAccessKey = roomKey
        )
    }

    override suspend fun recordIssuedKey(
        bookingId: String,
        roomNumber: String,
        cardUid: String,
        keySeq: Int,
        payloadHex: String,
        validFromEpochMs: Long,
        validUntilEpochMs: Long,
        roomAccessKey: String
    ) {
        val resolvedAccessKey = roomAccessKey.ifBlank {
            pms.getRoom(roomNumber)?.roomAccessKey.orEmpty()
        }
        pms.upsertRoomKey(
            RoomKeyEntity(
                keyId = "KEY-${UUID.randomUUID().toString().take(8).uppercase()}",
                bookingId = bookingId,
                roomNumber = roomNumber,
                cardUid = cardUid.trim().uppercase(),
                keySeq = keySeq,
                payloadHex = payloadHex,
                status = "ACTIVE",
                validFromEpochMs = validFromEpochMs,
                validUntilEpochMs = validUntilEpochMs,
                issuedAtEpochMs = System.currentTimeMillis(),
                revokedAtEpochMs = null,
                roomAccessKey = resolvedAccessKey
            )
        )
    }

    override suspend fun updateKeyValidity(
        cardUid: String,
        newKeySeq: Int,
        newPayloadHex: String,
        newValidUntilEpochMs: Long
    ) {
        val clean = cardUid.trim().uppercase()
        val reversed = if (clean.length >= 8 && clean.length % 2 == 0) clean.chunked(2).reversed().joinToString("") else clean
        pms.updateKeyValidity(clean, newKeySeq, newPayloadHex, newValidUntilEpochMs)
        if (reversed != clean) pms.updateKeyValidity(reversed, newKeySeq, newPayloadHex, newValidUntilEpochMs)
    }

    override suspend fun markKeyRevoked(cardUid: String, retractedIntoDispenser: Boolean) {
        val clean = cardUid.trim().uppercase()
        val reversed = if (clean.length >= 8 && clean.length % 2 == 0) clean.chunked(2).reversed().joinToString("") else clean
        val status = if (retractedIntoDispenser) "RETRACTED_REVOKED" else "REVOKED"
        val now = System.currentTimeMillis()
        pms.revokeKeyByUid(clean, status, now)
        if (reversed != clean) pms.revokeKeyByUid(reversed, status, now)
    }
}
