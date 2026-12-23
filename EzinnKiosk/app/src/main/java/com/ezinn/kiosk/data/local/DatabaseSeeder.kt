package com.ezinn.kiosk.data.local

import com.ezinn.kiosk.data.local.entities.BookingEntity
import com.ezinn.kiosk.data.local.entities.CashInventoryEntity
import com.ezinn.kiosk.data.local.entities.FolioItemEntity
import com.ezinn.kiosk.data.local.entities.GuestEntity
import com.ezinn.kiosk.data.local.entities.RoomEntity
import com.ezinn.kiosk.data.local.entities.RoomKeyEntity
import com.ezinn.kiosk.data.local.entities.RoomTypeEntity
import com.ezinn.kiosk.domain.ports.IKeyCardAuthority
import java.util.concurrent.TimeUnit

/**
 * Seeds realistic initial Hotel Inventory, active stays (for immediate Extend Stay & Check-out testing),
 * and stocked ITL cash recycler float (USD & EUR) on first boot.
 */
object DatabaseSeeder {

    suspend fun seedIfEmpty(db: KioskDatabase, cardAuthority: IKeyCardAuthority) {
        val pms = db.tempPmsDao()
        val cashDao = db.cashInventoryDao()
        val now = System.currentTimeMillis()

        if (cashDao.getByCurrency("USD").isEmpty()) {
            // Total circulation/recycler float = 64 / 80 mixed notes max (36 USD + 28 EUR),
            // leaving 16 slots in the 80-note circulation box before overflow routes to 1000-sheet cashbox.
            cashDao.upsertAll(
                listOf(
                    CashInventoryEntity("USD_100", "USD", 100L, recyclerCount = 8, cashboxCount = 10, routeToRecycler = true, allowedByConfig = true, updatedAtEpochMs = now),
                    CashInventoryEntity("USD_200", "USD", 200L, recyclerCount = 4, cashboxCount = 4, routeToRecycler = true, allowedByConfig = true, updatedAtEpochMs = now),
                    CashInventoryEntity("USD_500", "USD", 500L, recyclerCount = 8, cashboxCount = 8, routeToRecycler = true, allowedByConfig = true, updatedAtEpochMs = now),
                    CashInventoryEntity("USD_1000", "USD", 1000L, recyclerCount = 8, cashboxCount = 6, routeToRecycler = true, allowedByConfig = true, updatedAtEpochMs = now),
                    CashInventoryEntity("USD_2000", "USD", 2000L, recyclerCount = 6, cashboxCount = 12, routeToRecycler = true, allowedByConfig = true, updatedAtEpochMs = now),
                    CashInventoryEntity("USD_5000", "USD", 5000L, recyclerCount = 2, cashboxCount = 5, routeToRecycler = false, allowedByConfig = true, updatedAtEpochMs = now),
                    CashInventoryEntity("USD_10000", "USD", 10000L, recyclerCount = 0, cashboxCount = 2, routeToRecycler = false, allowedByConfig = true, updatedAtEpochMs = now),

                    CashInventoryEntity("EUR_500", "EUR", 500L, recyclerCount = 8, cashboxCount = 6, routeToRecycler = true, allowedByConfig = true, updatedAtEpochMs = now),
                    CashInventoryEntity("EUR_1000", "EUR", 1000L, recyclerCount = 8, cashboxCount = 8, routeToRecycler = true, allowedByConfig = true, updatedAtEpochMs = now),
                    CashInventoryEntity("EUR_2000", "EUR", 2000L, recyclerCount = 6, cashboxCount = 10, routeToRecycler = true, allowedByConfig = true, updatedAtEpochMs = now),
                    CashInventoryEntity("EUR_5000", "EUR", 5000L, recyclerCount = 4, cashboxCount = 4, routeToRecycler = true, allowedByConfig = true, updatedAtEpochMs = now),
                    CashInventoryEntity("EUR_10000", "EUR", 10000L, recyclerCount = 2, cashboxCount = 2, routeToRecycler = false, allowedByConfig = true, updatedAtEpochMs = now),
                    CashInventoryEntity("EUR_20000", "EUR", 20000L, recyclerCount = 0, cashboxCount = 1, routeToRecycler = false, allowedByConfig = true, updatedAtEpochMs = now),
                    CashInventoryEntity("EUR_50000", "EUR", 50000L, recyclerCount = 0, cashboxCount = 0, routeToRecycler = false, allowedByConfig = true, updatedAtEpochMs = now)
                )
            )
        }

        if (pms.getRoomTypes().isNotEmpty()) {
            val demoRooms = listOf(
                RoomEntity("5004", "STD_QUEEN", 5, "Wing A • $100 Cash Demo", 10000L, 10000L, "AVAILABLE", null, null, "EZN-R5004-H6T3"),
                RoomEntity("5005", "STD_QUEEN", 5, "Wing A • $200 Cash Demo", 20000L, 20000L, "AVAILABLE", null, null, "EZN-R5005-J9M2")
            ).filter { pms.getRoom(it.roomNumber) == null }
            if (demoRooms.isNotEmpty()) {
                pms.upsertRooms(demoRooms)
            }
            return
        }

        pms.upsertRoomTypes(
            listOf(
                RoomTypeEntity(
                    typeId = "STD_QUEEN",
                    code = "SQ",
                    name = "Standard Queen",
                    subtitle = "Smart lobby check-in, high-speed Wi-Fi & rainfall shower",
                    maxGuests = 2,
                    bedSummary = "1 Queen Bed • 28 m²",
                    amenitiesCsv = "Wi-Fi 6,Smart TV,Work Desk,Coffee Bar",
                    rateUsdCents = 11000L,
                    rateEurCents = 10000L,
                    depositUsdCents = 5000L,
                    depositEurCents = 5000L
                ),
                RoomTypeEntity(
                    typeId = "DLX_KING",
                    code = "DK",
                    name = "Deluxe King",
                    subtitle = "Corner skyline view, ergonomic lounge & espresso suite",
                    maxGuests = 2,
                    bedSummary = "1 King Bed • 36 m²",
                    amenitiesCsv = "Skyline View,Espresso,Wi-Fi 6,Soaking Tub",
                    rateUsdCents = 15000L,
                    rateEurCents = 14000L,
                    depositUsdCents = 5000L,
                    depositEurCents = 5000L
                ),
                RoomTypeEntity(
                    typeId = "FAM_DBL",
                    code = "FD",
                    name = "Family Twin Double",
                    subtitle = "Two spacious queen beds tailored for families & groups",
                    maxGuests = 4,
                    bedSummary = "2 Queen Beds • 42 m²",
                    amenitiesCsv = "2 Queen Beds,Mini Fridge,Wi-Fi 6,Smart TV",
                    rateUsdCents = 18000L,
                    rateEurCents = 16500L,
                    depositUsdCents = 5000L,
                    depositEurCents = 5000L
                ),
                RoomTypeEntity(
                    typeId = "EXEC_SUITE",
                    code = "ES",
                    name = "Executive Suite",
                    subtitle = "Separate living salon, VIP floor access & panoramic glass",
                    maxGuests = 3,
                    bedSummary = "1 King + Lounge • 58 m²",
                    amenitiesCsv = "Living Salon,VIP Access,Panoramic View,Late Checkout",
                    rateUsdCents = 24000L,
                    rateEurCents = 22000L,
                    depositUsdCents = 10000L,
                    depositEurCents = 10000L
                )
            )
        )

        pms.upsertRooms(
            listOf(
                // 5 Demo Rooms with Fixed Permanent Room Special Keys
                RoomEntity("101", "STD_QUEEN", 1, "Wing A • Demo Room 1", 11000L, 10000L, "AVAILABLE", null, null, "EZN-R101-A9X4"),
                RoomEntity("102", "STD_QUEEN", 1, "Wing A • Demo Room 2", 11800L, 10800L, "AVAILABLE", null, null, "EZN-R102-B7M2"),
                RoomEntity("201", "DLX_KING", 2, "Wing B • Demo Room 3", 15000L, 14000L, "AVAILABLE", null, null, "EZN-R201-C5P8"),
                RoomEntity("202", "DLX_KING", 2, "Wing B • Demo Room 4", 16500L, 15500L, "AVAILABLE", null, null, "EZN-R202-D3K6"),
                RoomEntity("301", "FAM_DBL", 3, "Wing C • Demo Room 5", 18000L, 16500L, "AVAILABLE", null, null, "EZN-R301-E8W1"),
                RoomEntity("5004", "STD_QUEEN", 5, "Wing A • $100 Cash Demo", 10000L, 10000L, "AVAILABLE", null, null, "EZN-R5004-H6T3"),
                RoomEntity("5005", "STD_QUEEN", 5, "Wing A • $200 Cash Demo", 20000L, 20000L, "AVAILABLE", null, null, "EZN-R5005-J9M2"),

                // Legacy pre-seeded occupied stays for quick Extend / Checkout lookup (EZ103 / EZ203)
                RoomEntity("103", "STD_QUEEN", 1, "Courtyard Wing", 11000L, 10000L, "OCCUPIED", null, null, "EZN-R103-F2Q7"),
                RoomEntity("203", "DLX_KING", 2, "City Boulevard View", 15000L, 14000L, "OCCUPIED", null, null, "EZN-R203-G4N9")
            )
        )

        val dayMs = TimeUnit.DAYS.toMillis(1)
        val checkInTime = now - dayMs
        val checkOutTime = now + dayMs

        // Active Stay #1 (Paid in full, for Extend Stay / Check-out tests — Tap UID: A47B2C19)
        val guest1 = GuestEntity(
            guestId = "G-DEMO-103",
            fullName = "ELENA ROSTOVA",
            documentType = "PASSPORT",
            documentNumber = "P98421730",
            nationality = "DEU",
            dateOfBirth = "1991-04-12",
            expiryDate = "2030-08-19",
            phone = "+49 170 5550192",
            email = "elena.rostova@example.com",
            mrzVerified = true,
            createdAtEpochMs = checkInTime
        )
        pms.upsertGuest(guest1)
        pms.upsertBooking(
            BookingEntity(
                bookingId = "BK-103",
                confirmationCode = "EZ103",
                guestId = guest1.guestId,
                roomNumber = "103",
                roomTypeId = "STD_QUEEN",
                status = "CHECKED_IN",
                currency = "EUR",
                nightlyRateCents = 10000L,
                nights = 2,
                checkInEpochMs = checkInTime,
                checkOutEpochMs = checkOutTime,
                depositRequiredCents = 5000L,
                depositCollected = true,
                depositRefunded = false,
                createdAtEpochMs = checkInTime,
                updatedAtEpochMs = checkInTime
            )
        )
        pms.insertFolioItem(FolioItemEntity("FI-103-1", "BK-103", "ROOM_CHARGE", "Standard Queen (2 Nights)", "EUR", 20000L, "TX-SEED-103", checkInTime))
        pms.insertFolioItem(FolioItemEntity("FI-103-2", "BK-103", "SECURITY_DEPOSIT", "Refundable Security Deposit", "EUR", 5000L, "TX-SEED-103", checkInTime))
        pms.insertFolioItem(FolioItemEntity("FI-103-3", "BK-103", "PAYMENT_CASH", "Cash Paid at Check-in", "EUR", -25000L, "TX-SEED-103", checkInTime))

        val payload1 = cardAuthority.buildSectorPayload("BK-103", "103", 1, checkInTime, checkOutTime, true)
        pms.upsertRoomKey(
            RoomKeyEntity(
                keyId = "KEY-103-1",
                bookingId = "BK-103",
                roomNumber = "103",
                cardUid = "A47B2C19",
                keySeq = 1,
                payloadHex = payload1.joinToString("") { "%02X".format(it) },
                status = "ACTIVE",
                validFromEpochMs = checkInTime,
                validUntilEpochMs = checkOutTime,
                issuedAtEpochMs = checkInTime,
                revokedAtEpochMs = null
            )
        )

        // Active Stay #2 (Room 203 with $25 minibar balance due on check-out — Tap UID: D90E3F81)
        val guest2 = GuestEntity(
            guestId = "G-DEMO-203",
            fullName = "MARCUS VANCE",
            documentType = "PASSPORT",
            documentNumber = "US55281904",
            nationality = "USA",
            dateOfBirth = "1986-11-03",
            expiryDate = "2031-02-10",
            phone = "+1 415 555 0144",
            email = "marcus.vance@example.com",
            mrzVerified = true,
            createdAtEpochMs = checkInTime
        )
        pms.upsertGuest(guest2)
        pms.upsertBooking(
            BookingEntity(
                bookingId = "BK-203",
                confirmationCode = "EZ203",
                guestId = guest2.guestId,
                roomNumber = "203",
                roomTypeId = "DLX_KING",
                status = "CHECKED_IN",
                currency = "USD",
                nightlyRateCents = 15000L,
                nights = 2,
                checkInEpochMs = checkInTime,
                checkOutEpochMs = checkOutTime,
                depositRequiredCents = 0L,
                depositCollected = false,
                depositRefunded = false,
                createdAtEpochMs = checkInTime,
                updatedAtEpochMs = checkInTime
            )
        )
        pms.insertFolioItem(FolioItemEntity("FI-203-1", "BK-203", "ROOM_CHARGE", "Deluxe King (2 Nights)", "USD", 30000L, "TX-SEED-203", checkInTime))
        pms.insertFolioItem(FolioItemEntity("FI-203-2", "BK-203", "PAYMENT_CASH", "Cash Paid at Check-in", "USD", -30000L, "TX-SEED-203", checkInTime))
        pms.insertFolioItem(FolioItemEntity("FI-203-3", "BK-203", "TAX", "Late Lounge Service Fee", "USD", 2500L, null, now - 3600_000L))

        val payload2 = cardAuthority.buildSectorPayload("BK-203", "203", 1, checkInTime, checkOutTime, true)
        pms.upsertRoomKey(
            RoomKeyEntity(
                keyId = "KEY-203-1",
                bookingId = "BK-203",
                roomNumber = "203",
                cardUid = "D90E3F81",
                keySeq = 1,
                payloadHex = payload2.joinToString("") { "%02X".format(it) },
                status = "ACTIVE",
                validFromEpochMs = checkInTime,
                validUntilEpochMs = checkOutTime,
                issuedAtEpochMs = checkInTime,
                revokedAtEpochMs = null
            )
        )
    }
}
