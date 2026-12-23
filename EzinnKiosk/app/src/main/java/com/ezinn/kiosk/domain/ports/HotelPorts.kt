package com.ezinn.kiosk.domain.ports

import com.ezinn.kiosk.domain.model.GuestProfile
import com.ezinn.kiosk.domain.model.KioskCurrency
import com.ezinn.kiosk.domain.model.RoomInfo
import com.ezinn.kiosk.domain.model.RoomTypeInfo
import com.ezinn.kiosk.domain.model.ScannedIdData
import com.ezinn.kiosk.domain.model.StaySummary
import com.ezinn.kiosk.domain.model.ExtendStayResult
import com.ezinn.kiosk.domain.model.CardVerificationResult

/**
 * Anti-corruption boundary between Kiosk Orchestrator and Hotel PMS.
 * Currently backed by [com.ezinn.kiosk.domain.pms.LocalTempPmsGateway].
 * Swappable 1:1 with the real cloud/hotel PMS API without touching UI or hardware flows.
 */
interface IPmsGateway {
    suspend fun getRoomTypes(currency: KioskCurrency): List<RoomTypeInfo>
    suspend fun getAvailableRooms(typeId: String, kioskId: String): List<RoomInfo>
    suspend fun acquireRoomLock(roomNumber: String, kioskId: String, ttlMs: Long = 300_000L): Boolean
    suspend fun releaseRoomLock(roomNumber: String, kioskId: String)

    suspend fun createWalkInCheckIn(
        kioskId: String,
        txId: String,
        roomNumber: String,
        roomTypeId: String,
        nights: Int,
        currency: KioskCurrency,
        scannedId: ScannedIdData,
        phone: String,
        email: String,
        collectDeposit: Boolean,
        depositCents: Long,
        amountPaidCents: Long,
        changeDispensedCents: Long
    ): StaySummary

    suspend fun attachIssuedKey(bookingId: String, roomNumber: String, cardUid: String, keySeq: Int)

    suspend fun findStayByBookingOrRoom(query: String): StaySummary?
    suspend fun findStayByCardUid(cardUid: String): StaySummary?

    /** Reserved slot for Check-in Reservation (Retrieve Booking). */
    suspend fun findReservation(confirmationOrPhone: String, lastName: String? = null): StaySummary?

    suspend fun extendStay(
        txId: String,
        bookingId: String,
        extraNights: Int,
        amountPaidCents: Long,
        changeDispensedCents: Long
    ): ExtendStayResult

    suspend fun completeCheckOut(
        txId: String,
        bookingId: String,
        collectedDueCents: Long,
        changeDispensedCents: Long,
        depositRefundedCents: Long
    ): StaySummary

    suspend fun getAllActiveStays(): List<StaySummary>
    suspend fun getGuestProfile(guestId: String): GuestProfile?
}

/**
 * Abstraction over room key card encoding, verification, and revocation.
 * Currently backed by [com.ezinn.kiosk.domain.pms.LocalCardAuthority] using C++ JNI Mifare sector signing.
 */
interface IKeyCardAuthority {
    fun buildSectorPayload(
        bookingId: String,
        roomNumber: String,
        keySeq: Int,
        validFromEpochMs: Long,
        validUntilEpochMs: Long,
        active: Boolean,
        cardKey: String = ""
    ): ByteArray

    fun buildRevokedPayload(roomNumber: String, keySeq: Int): ByteArray

    suspend fun verifyTappedCard(
        cardUid: String,
        sectorBytes: ByteArray?
    ): CardVerificationResult

    suspend fun recordIssuedKey(
        bookingId: String,
        roomNumber: String,
        cardUid: String,
        keySeq: Int,
        payloadHex: String,
        validFromEpochMs: Long,
        validUntilEpochMs: Long,
        roomAccessKey: String = ""
    )

    suspend fun updateKeyValidity(
        cardUid: String,
        newKeySeq: Int,
        newPayloadHex: String,
        newValidUntilEpochMs: Long
    )

    suspend fun markKeyRevoked(cardUid: String, retractedIntoDispenser: Boolean)
}
