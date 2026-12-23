package com.ezinn.kiosk.data.local.entities

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * TEMPORARY LOCAL HOTEL PMS SCHEMA — Hosted locally for real-time kiosk testing until the external Hotel PMS API arrives.
 * Strictly isolated from Permanent Core Tables via IPmsGateway & IKeyCardAuthority.
 */

@Entity(tableName = "temp_pms_room_types")
data class RoomTypeEntity(
    @PrimaryKey val typeId: String,
    val code: String,
    val name: String,
    val subtitle: String,
    val maxGuests: Int,
    val bedSummary: String,
    val amenitiesCsv: String,
    val rateUsdCents: Long,
    val rateEurCents: Long,
    val depositUsdCents: Long,
    val depositEurCents: Long
)

@Entity(
    tableName = "temp_pms_rooms",
    indices = [Index(value = ["typeId"])]
)
data class RoomEntity(
    @PrimaryKey val roomNumber: String,
    val typeId: String,
    val floor: Int,
    val wingLabel: String,
    val rateUsdCents: Long,
    val rateEurCents: Long,
    val status: String, // AVAILABLE | OCCUPIED | DIRTY | MAINTENANCE
    val lockOwnerKioskId: String?,
    val lockExpiresAtEpochMs: Long?,
    val roomAccessKey: String = ""
)

@Entity(tableName = "temp_pms_guests")
data class GuestEntity(
    @PrimaryKey val guestId: String,
    val fullName: String,
    val documentType: String,
    val documentNumber: String,
    val nationality: String,
    val dateOfBirth: String,
    val expiryDate: String,
    val phone: String,
    val email: String,
    val mrzVerified: Boolean,
    val createdAtEpochMs: Long
)

@Entity(
    tableName = "temp_pms_bookings",
    indices = [
        Index(value = ["confirmationCode"], unique = true),
        Index(value = ["roomNumber"])
    ]
)
data class BookingEntity(
    @PrimaryKey val bookingId: String,
    val confirmationCode: String,
    val guestId: String,
    val roomNumber: String,
    val roomTypeId: String,
    val status: String, // CONFIRMED | CHECKED_IN | CHECKED_OUT | CANCELLED
    val currency: String,
    val nightlyRateCents: Long,
    val nights: Int,
    val checkInEpochMs: Long,
    val checkOutEpochMs: Long,
    val depositRequiredCents: Long,
    val depositCollected: Boolean,
    val depositRefunded: Boolean,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "temp_pms_folio_items",
    indices = [Index(value = ["bookingId"])]
)
data class FolioItemEntity(
    @PrimaryKey val itemId: String,
    val bookingId: String,
    val category: String, // ROOM_CHARGE | EXTEND_CHARGE | SECURITY_DEPOSIT | PAYMENT_CASH | CHANGE_PAYOUT | DEPOSIT_REFUND | TAX
    val description: String,
    val currency: String,
    val amountCents: Long, // Positive = charge, Negative = credit/payment
    val txId: String?,
    val createdAtEpochMs: Long
)

@Entity(
    tableName = "temp_pms_room_keys",
    indices = [
        Index(value = ["cardUid"]),
        Index(value = ["bookingId"])
    ]
)
data class RoomKeyEntity(
    @PrimaryKey val keyId: String,
    val bookingId: String,
    val roomNumber: String,
    val cardUid: String,
    val keySeq: Int,
    val payloadHex: String,
    val status: String, // ACTIVE | RETRACTED_REVOKED | REVOKED
    val validFromEpochMs: Long,
    val validUntilEpochMs: Long,
    val issuedAtEpochMs: Long,
    val revokedAtEpochMs: Long?,
    val roomAccessKey: String = ""
)
