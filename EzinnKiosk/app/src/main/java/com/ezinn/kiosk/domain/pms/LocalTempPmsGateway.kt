package com.ezinn.kiosk.domain.pms

import androidx.room.withTransaction
import com.ezinn.kiosk.data.local.KioskDatabase
import com.ezinn.kiosk.data.local.entities.BookingEntity
import com.ezinn.kiosk.data.local.entities.FolioItemEntity
import com.ezinn.kiosk.data.local.entities.GuestEntity
import com.ezinn.kiosk.data.local.entities.RoomKeyEntity
import com.ezinn.kiosk.domain.model.BookingStatus
import com.ezinn.kiosk.domain.model.CardVerificationResult
import com.ezinn.kiosk.domain.model.ExtendStayResult
import com.ezinn.kiosk.domain.model.FolioLine
import com.ezinn.kiosk.domain.model.GuestProfile
import com.ezinn.kiosk.domain.model.IdDocumentType
import com.ezinn.kiosk.domain.model.KioskCurrency
import com.ezinn.kiosk.domain.model.RoomInfo
import com.ezinn.kiosk.domain.model.RoomStatus
import com.ezinn.kiosk.domain.model.RoomTypeInfo
import com.ezinn.kiosk.domain.model.ScannedIdData
import com.ezinn.kiosk.domain.model.StaySummary
import com.ezinn.kiosk.domain.ports.IKeyCardAuthority
import com.ezinn.kiosk.domain.ports.IPmsGateway
import java.util.UUID
import java.util.concurrent.TimeUnit

class LocalTempPmsGateway(
    private val db: KioskDatabase,
    private val requirePhysicalReencodeOnExtend: Boolean = true
) : IPmsGateway {

    private val pms = db.tempPmsDao()

    override suspend fun getRoomTypes(currency: KioskCurrency): List<RoomTypeInfo> {
        val now = System.currentTimeMillis()
        val types = pms.getRoomTypes()
        return types.map { type ->
            val rooms = pms.getRoomsByType(type.typeId)
            val available = rooms.count {
                it.status == "AVAILABLE" && (it.lockExpiresAtEpochMs == null || it.lockExpiresAtEpochMs < now)
            }
            RoomTypeInfo(
                typeId = type.typeId,
                code = type.code,
                name = type.name,
                subtitle = type.subtitle,
                maxGuests = type.maxGuests,
                bedSummary = type.bedSummary,
                amenities = type.amenitiesCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() },
                rateUsdCents = type.rateUsdCents,
                rateEurCents = type.rateEurCents,
                depositUsdCents = type.depositUsdCents,
                depositEurCents = type.depositEurCents,
                availableCount = available
            )
        }
    }

    override suspend fun getAvailableRooms(typeId: String, kioskId: String): List<RoomInfo> {
        val now = System.currentTimeMillis()
        val roomType = pms.getRoomType(typeId)
        return pms.getRoomsByType(typeId).map { r ->
            val lockedByOther = r.lockOwnerKioskId != null &&
                r.lockOwnerKioskId != kioskId &&
                (r.lockExpiresAtEpochMs ?: 0L) > now
            RoomInfo(
                roomNumber = r.roomNumber,
                typeId = r.typeId,
                floor = r.floor,
                wingLabel = r.wingLabel,
                rateUsdCents = if (r.rateUsdCents > 0L) r.rateUsdCents else (roomType?.rateUsdCents ?: 0L),
                rateEurCents = if (r.rateEurCents > 0L) r.rateEurCents else (roomType?.rateEurCents ?: 0L),
                status = RoomStatus.valueOf(r.status),
                isLockedByAnother = lockedByOther,
                roomAccessKey = r.roomAccessKey
            )
        }
    }

    override suspend fun acquireRoomLock(roomNumber: String, kioskId: String, ttlMs: Long): Boolean {
        val now = System.currentTimeMillis()
        return db.withTransaction {
            val rows = pms.tryAcquireLock(roomNumber, kioskId, now, now + ttlMs)
            rows > 0
        }
    }

    override suspend fun releaseRoomLock(roomNumber: String, kioskId: String) {
        pms.releaseLock(roomNumber, kioskId)
    }

    override suspend fun createWalkInCheckIn(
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
    ): StaySummary {
        val now = System.currentTimeMillis()
        val checkOutMs = now + TimeUnit.DAYS.toMillis(nights.toLong())
        val bookingId = "BK-${UUID.randomUUID().toString().take(8).uppercase()}"
        val guestId = "GST-${UUID.randomUUID().toString().take(8).uppercase()}"
        var confirmationCode = RoomCardPayloadCodec.generateCardKey(roomNumber)
        repeat(25) {
            if (pms.findBookingByCodeOrRoom(confirmationCode) == null && pms.getRoom(confirmationCode) == null) {
                return@repeat
            }
            confirmationCode = RoomCardPayloadCodec.generateCardKey(roomNumber)
        }

        db.withTransaction {
            val roomType = pms.getRoomType(roomTypeId)
                ?: throw IllegalStateException("Unknown room type: $roomTypeId")
            val room = pms.getRoom(roomNumber)
                ?: throw IllegalStateException("Unknown room: $roomNumber")
            if (room.status != "AVAILABLE") {
                throw IllegalStateException("Room $roomNumber is no longer available (${room.status})")
            }

            val roomRate = if (currency == KioskCurrency.USD) room.rateUsdCents else room.rateEurCents
            val fallbackRate = if (currency == KioskCurrency.USD) roomType.rateUsdCents else roomType.rateEurCents
            val nightlyRate = if (roomRate > 0L) roomRate else fallbackRate
            val grossRoomTotal = nightlyRate * nights
            val effectiveDeposit = if (collectDeposit) {
                if (depositCents > 0L) depositCents else if (currency == KioskCurrency.USD) 10_000L else (grossRoomTotal * 10L) / 100L
            } else 0L
            // Allocate the configured refundable cash deposit within the check-in total
            val netRoomCharge = if (collectDeposit && effectiveDeposit in 1L..grossRoomTotal) {
                grossRoomTotal - effectiveDeposit
            } else {
                grossRoomTotal
            }

            pms.upsertGuest(
                GuestEntity(
                    guestId = guestId,
                    fullName = scannedId.fullName,
                    documentType = scannedId.documentType.name,
                    documentNumber = scannedId.documentNumber,
                    nationality = scannedId.nationality,
                    dateOfBirth = scannedId.dateOfBirth,
                    expiryDate = scannedId.expiryDate,
                    phone = phone,
                    email = email,
                    mrzVerified = scannedId.mrzCheckPassed,
                    createdAtEpochMs = now
                )
            )

            pms.upsertBooking(
                BookingEntity(
                    bookingId = bookingId,
                    confirmationCode = confirmationCode,
                    guestId = guestId,
                    roomNumber = roomNumber,
                    roomTypeId = roomTypeId,
                    status = BookingStatus.CHECKED_IN.name,
                    currency = currency.code,
                    nightlyRateCents = nightlyRate,
                    nights = nights,
                    checkInEpochMs = now,
                    checkOutEpochMs = checkOutMs,
                    depositRequiredCents = effectiveDeposit,
                    depositCollected = collectDeposit && effectiveDeposit > 0L,
                    depositRefunded = false,
                    createdAtEpochMs = now,
                    updatedAtEpochMs = now
                )
            )

            pms.insertFolioItem(
                FolioItemEntity(
                    itemId = "FI-${UUID.randomUUID().toString().take(8)}",
                    bookingId = bookingId,
                    category = "ROOM_CHARGE",
                    description = if (collectDeposit && effectiveDeposit > 0L && netRoomCharge < grossRoomTotal) {
                        "${roomType.name} ($nights ${if (nights == 1) "Night" else "Nights"} • Room Charge)"
                    } else {
                        "${roomType.name} ($nights ${if (nights == 1) "Night" else "Nights"})"
                    },
                    currency = currency.code,
                    amountCents = netRoomCharge,
                    txId = txId,
                    createdAtEpochMs = now
                )
            )

            if (collectDeposit && effectiveDeposit > 0L) {
                pms.insertFolioItem(
                    FolioItemEntity(
                        itemId = "FI-${UUID.randomUUID().toString().take(8)}",
                        bookingId = bookingId,
                        category = "SECURITY_DEPOSIT",
                        description = "Refundable Cash Security Deposit",
                        currency = currency.code,
                        amountCents = effectiveDeposit,
                        txId = txId,
                        createdAtEpochMs = now
                    )
                )
            }

            val netApplied = amountPaidCents - changeDispensedCents
            pms.insertFolioItem(
                FolioItemEntity(
                    itemId = "FI-${UUID.randomUUID().toString().take(8)}",
                    bookingId = bookingId,
                    category = "PAYMENT_CASH",
                    description = "Cash Payment (Inserted ${currency.formatCents(amountPaidCents)}, Change ${currency.formatCents(changeDispensedCents)})",
                    currency = currency.code,
                    amountCents = -netApplied,
                    txId = txId,
                    createdAtEpochMs = now
                )
            )

            pms.updateRoomStatus(roomNumber, RoomStatus.OCCUPIED.name)
        }

        return buildStaySummary(bookingId)
            ?: throw IllegalStateException("Failed to load created stay $bookingId")
    }

    override suspend fun attachIssuedKey(bookingId: String, roomNumber: String, cardUid: String, keySeq: Int) {
        // Key row itself is persisted by LocalCardAuthority.recordIssuedKey
    }

    override suspend fun findStayByBookingOrRoom(query: String): StaySummary? {
        val cleaned = query.trim()
        if (cleaned.isEmpty()) return null
        val keyMatch = pms.getLatestKeyByAccessKey(cleaned)
        if (keyMatch != null && keyMatch.status == "ACTIVE") {
            return buildStaySummary(keyMatch.bookingId)
        }
        val booking = pms.findBookingByCodeOrRoom(cleaned) ?: return null
        return buildStaySummary(booking.bookingId)
    }

    override suspend fun findStayByCardUid(cardUid: String): StaySummary? {
        val clean = cardUid.trim().uppercase()
        val reversed = if (clean.length >= 8 && clean.length % 2 == 0) clean.chunked(2).reversed().joinToString("") else clean
        val key = pms.getLatestKeyByUid(clean)
            ?: pms.getLatestKeyByUid(reversed)
            ?: pms.getLatestKeyByAccessKey(clean)
            ?: return null
        if (key.status != "ACTIVE") return null
        return buildStaySummary(key.bookingId)
    }

    override suspend fun findReservation(confirmationOrPhone: String, lastName: String?): StaySummary? {
        // Reserved slot implementation against temp local DB
        val booking = pms.findBookingByCodeOrRoom(confirmationOrPhone.trim()) ?: return null
        return buildStaySummary(booking.bookingId)
    }

    override suspend fun extendStay(
        txId: String,
        bookingId: String,
        extraNights: Int,
        amountPaidCents: Long,
        changeDispensedCents: Long
    ): ExtendStayResult {
        val now = System.currentTimeMillis()
        var nextKeySeq = 1

        db.withTransaction {
            val booking = pms.getBookingById(bookingId)
                ?: throw IllegalStateException("Booking not found: $bookingId")
            if (booking.status != BookingStatus.CHECKED_IN.name) {
                throw IllegalStateException("Only CHECKED_IN stays can be extended")
            }

            val addedCost = booking.nightlyRateCents * extraNights
            val newCheckout = booking.checkOutEpochMs + TimeUnit.DAYS.toMillis(extraNights.toLong())

            pms.upsertBooking(
                booking.copy(
                    nights = booking.nights + extraNights,
                    checkOutEpochMs = newCheckout,
                    updatedAtEpochMs = now
                )
            )

            // STRICT RULE: Never charge security deposit again on Extend Stay
            pms.insertFolioItem(
                FolioItemEntity(
                    itemId = "FI-${UUID.randomUUID().toString().take(8)}",
                    bookingId = bookingId,
                    category = "EXTEND_CHARGE",
                    description = "Stay Extension (+$extraNights ${if (extraNights == 1) "Night" else "Nights"})",
                    currency = booking.currency,
                    amountCents = addedCost,
                    txId = txId,
                    createdAtEpochMs = now
                )
            )

            val netApplied = amountPaidCents - changeDispensedCents
            pms.insertFolioItem(
                FolioItemEntity(
                    itemId = "FI-${UUID.randomUUID().toString().take(8)}",
                    bookingId = bookingId,
                    category = "PAYMENT_CASH",
                    description = "Extension Cash Payment",
                    currency = booking.currency,
                    amountCents = -netApplied,
                    txId = txId,
                    createdAtEpochMs = now
                )
            )

            val activeKey = pms.getActiveKeyForBooking(bookingId)
            nextKeySeq = (activeKey?.keySeq ?: 0) + 1
        }

        val updated = buildStaySummary(bookingId)
            ?: throw IllegalStateException("Stay missing after extend: $bookingId")
        return ExtendStayResult(
            updatedStay = updated,
            requiresPhysicalCardReencode = requirePhysicalReencodeOnExtend && updated.activeCardUid != null,
            newKeySeq = nextKeySeq
        )
    }

    override suspend fun completeCheckOut(
        txId: String,
        bookingId: String,
        collectedDueCents: Long,
        changeDispensedCents: Long,
        depositRefundedCents: Long
    ): StaySummary {
        val now = System.currentTimeMillis()
        db.withTransaction {
            val booking = pms.getBookingById(bookingId)
                ?: throw IllegalStateException("Booking not found: $bookingId")

            if (collectedDueCents > 0L) {
                val netPaid = collectedDueCents - changeDispensedCents
                pms.insertFolioItem(
                    FolioItemEntity(
                        itemId = "FI-${UUID.randomUUID().toString().take(8)}",
                        bookingId = bookingId,
                        category = "PAYMENT_CASH",
                        description = "Check-out Balance Settlement",
                        currency = booking.currency,
                        amountCents = -netPaid,
                        txId = txId,
                        createdAtEpochMs = now
                    )
                )
            }

            if (depositRefundedCents > 0L) {
                pms.insertFolioItem(
                    FolioItemEntity(
                        itemId = "FI-${UUID.randomUUID().toString().take(8)}",
                        bookingId = bookingId,
                        category = "DEPOSIT_REFUND",
                        description = "Security Deposit Cash Refund",
                        currency = booking.currency,
                        amountCents = -depositRefundedCents,
                        txId = txId,
                        createdAtEpochMs = now
                    )
                )
            }

            pms.upsertBooking(
                booking.copy(
                    status = BookingStatus.CHECKED_OUT.name,
                    depositRefunded = booking.depositCollected && depositRefundedCents > 0L || booking.depositRefunded,
                    checkOutEpochMs = now,
                    updatedAtEpochMs = now
                )
            )

            pms.revokeKeysForBooking(bookingId, "REVOKED", now)
            pms.updateRoomStatus(booking.roomNumber, RoomStatus.AVAILABLE.name)
        }

        return buildStaySummary(bookingId)
            ?: throw IllegalStateException("Stay missing after checkout: $bookingId")
    }

    override suspend fun getAllActiveStays(): List<StaySummary> {
        return pms.getActiveCheckedInBookings().mapNotNull { buildStaySummary(it.bookingId) }
    }

    override suspend fun getGuestProfile(guestId: String): GuestProfile? {
        return pms.getGuest(guestId)?.toDomain()
    }

    private suspend fun buildStaySummary(bookingId: String): StaySummary? {
        val booking = pms.getBookingById(bookingId) ?: return null
        val guest = pms.getGuest(booking.guestId)?.toDomain() ?: return null
        val roomType = pms.getRoomType(booking.roomTypeId)
        val room = pms.getRoom(booking.roomNumber)
        val folio = pms.getFolioItems(bookingId)
        val activeKey = pms.getActiveKeyForBooking(bookingId)
        val currency = KioskCurrency.valueOf(booking.currency)

        val charges = folio.filter { it.amountCents > 0L }.sumOf { it.amountCents }
        val credits = folio.filter { it.amountCents < 0L }.sumOf { -it.amountCents }
        val balanceDue = maxOf(0L, charges - credits)

        return StaySummary(
            bookingId = booking.bookingId,
            confirmationCode = booking.confirmationCode,
            guest = guest,
            roomNumber = booking.roomNumber,
            roomTypeName = roomType?.name ?: booking.roomTypeId,
            status = BookingStatus.valueOf(booking.status),
            currency = currency,
            nightlyRateCents = booking.nightlyRateCents,
            nights = booking.nights,
            checkInEpochMs = booking.checkInEpochMs,
            checkOutEpochMs = booking.checkOutEpochMs,
            depositRequiredCents = booking.depositRequiredCents,
            depositCollected = booking.depositCollected,
            depositRefunded = booking.depositRefunded,
            totalChargesCents = charges,
            totalPaidCents = credits,
            balanceDueCents = balanceDue,
            activeCardUid = activeKey?.cardUid,
            keySeq = activeKey?.keySeq ?: 0,
            folioLines = folio.map {
                FolioLine(
                    itemId = it.itemId,
                    category = it.category,
                    description = it.description,
                    currency = KioskCurrency.valueOf(it.currency),
                    amountCents = it.amountCents,
                    createdAtMs = it.createdAtEpochMs
                )
            },
            roomAccessKey = activeKey?.roomAccessKey?.takeIf { it.isNotBlank() } ?: booking.confirmationCode
        )
    }

    private fun GuestEntity.toDomain() = GuestProfile(
        guestId = guestId,
        fullName = fullName,
        documentType = IdDocumentType.valueOf(documentType),
        documentNumber = documentNumber,
        nationality = nationality,
        dateOfBirth = dateOfBirth,
        expiryDate = expiryDate,
        phone = phone,
        email = email,
        mrzVerified = mrzVerified
    )
}
