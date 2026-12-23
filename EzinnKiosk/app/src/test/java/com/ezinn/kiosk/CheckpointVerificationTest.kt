package com.ezinn.kiosk

import com.ezinn.kiosk.domain.cash.ChangeCalculator
import com.ezinn.kiosk.domain.model.DenominationStock
import com.ezinn.kiosk.domain.model.DeviceType
import com.ezinn.kiosk.domain.model.IdDocumentType
import com.ezinn.kiosk.domain.model.KioskCurrency
import com.ezinn.kiosk.domain.model.RoomInfo
import com.ezinn.kiosk.domain.model.RoomStatus
import com.ezinn.kiosk.domain.pms.RoomCardPayloadCodec
import com.ezinn.kiosk.hardware.hal.SimulatorEngine
import com.ezinn.kiosk.hardware.jni.NativeHalBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckpointVerificationTest {

    @Test
    fun checkpoint1_changeSolverNonGreedyAndDynamicInhibit() {
        // Recycler has $10 x 1 and $20 x 3 (NO $5 bills!)
        val stock = listOf(
            DenominationStock(KioskCurrency.USD, 1000L, recyclerCount = 1, cashboxCount = 0),
            DenominationStock(KioskCurrency.USD, 2000L, recyclerCount = 3, cashboxCount = 0)
        )
        // Due = $40. If guest inserts $100 -> change $60 = 20x3 (must succeed via backtracking even without $50!)
        val plan60 = ChangeCalculator.solveChangePlan(6000L, stock)
        assertTrue(plan60.possible)
        assertEquals(3, plan60.notesToDispense[2000L])

        val allow100 = ChangeCalculator.computeDynamicInhibits(KioskCurrency.USD, 4000L, stock)
        assertTrue(10000L in allow100.allowedDenominationsCents)

        // Due = $45. If guest inserts $100 -> change $55 is IMPOSSIBLE without $5 bill -> $100 MUST be inhibited!
        val block100 = ChangeCalculator.computeDynamicInhibits(KioskCurrency.USD, 4500L, stock)
        assertTrue(10000L in block100.inhibitedDenominationsCents)
        assertTrue(block100.exactChangeWarning)
    }

    @Test
    fun checkpoint2_icao9303MrzValidExpiredAndTamperRejection() {
        val validPassport = "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<\n" +
            "L898902C36UTO7408122F3204153ZE184226B<<<<<16"
        val res = NativeHalBridge.parseMrzJvm(validPassport, 2026, 12, 14)
        assertTrue(res.mrzCheckPassed)
        assertFalse(res.isExpired)
        assertEquals("ANNA MARIA ERIKSSON", res.fullName)
        assertEquals("L898902C3", res.documentNumber)
        assertEquals("UTO", res.nationality)
        assertEquals("1974-08-12", res.dateOfBirth)
        assertEquals("2032-04-15", res.expiryDate)

        // Expired passport check (expiry 2021-01-01)
        val expiredMrz = "P<USASMITH<<JOHN<<<<<<<<<<<<<<<<<<<<<<<<<<<<\n" +
            "5429812344USA8807146M2101015<<<<<<<<<<<<<<00"
        val exp = NativeHalBridge.parseMrzJvm(expiredMrz, 2026, 12, 14)
        assertTrue(exp.mrzCheckPassed)
        assertTrue(exp.isExpired)

        // Tampered document check digit
        val forged = validPassport.replace("L898902C36", "L898902C39")
        val bad = NativeHalBridge.parseMrzJvm(forged, 2026, 12, 14)
        assertFalse(bad.mrzCheckPassed)

        // TD1 ID Card
        val td1 = "IDUTOD231458907<<<<<<<<<<<<<<<\n" +
            "7408122F3204153UTO<<<<<<<<<<<2\n" +
            "ERIKSSON<<ANNA<MARIA<<<<<<<<<<"
        val td1Res = NativeHalBridge.parseMrzJvm(td1, 2026, 12, 14)
        assertTrue(td1Res.mrzCheckPassed)
        assertEquals(IdDocumentType.NATIONAL_ID, td1Res.documentType)
        assertEquals("ANNA MARIA ERIKSSON", td1Res.fullName)
    }

    @Test
    fun checkpoint3_roomCardSector48HmacEncodeAndTamperDetection() {
        val sector = RoomCardPayloadCodec.encodeJvm(
            bookingId = "BK-103",
            roomNumber = "103",
            keySeq = 2,
            validFromSec = 1700000000L,
            validUntilSec = 1700172800L,
            active = true
        )
        assertEquals(48, sector.size)
        val decoded = RoomCardPayloadCodec.decode48Bytes(sector)
        assertTrue(decoded.validMagic)
        assertTrue(decoded.hmacValid)
        assertTrue(decoded.activeFlag)
        assertEquals("103", decoded.roomNumber)
        assertEquals(2, decoded.keySeq)

        // Tamper 1 byte in room number -> HMAC must fail!
        val tampered = sector.copyOf().also { it[5] = '9'.code.toByte() }
        val decodedBad = RoomCardPayloadCodec.decode48Bytes(tampered)
        assertFalse(decodedBad.hmacValid)

        // Revoked payload
        val revoked = RoomCardPayloadCodec.encodeJvm("REVOKED", "103", 3, 0L, 0L, false)
        val decRev = RoomCardPayloadCodec.decode48Bytes(revoked)
        assertTrue(decRev.hmacValid)
        assertFalse(decRev.activeFlag)
    }

    @Test
    fun checkpoint4_simulatorSingleCurrencyLockAndHardwareFaultIsolation() {
        val sim = SimulatorEngine()
        assertTrue(sim.startCashSession("USD", longArrayOf(10000L)))

        // Valid USD $20 accepted
        assertTrue(sim.validateInsertedBill("USD", 2000L).first)
        // Inhibited USD $100 rejected
        assertFalse(sim.validateInsertedBill("USD", 10000L).first)
        // EUR rejected when locked to USD
        assertFalse(sim.validateInsertedBill("EUR", 2000L).first)
        // Prohibited currency GBP strictly rejected
        val gbp = sim.validateInsertedBill("GBP", 2000L)
        assertFalse(gbp.first)
        assertTrue(gbp.second.contains("PROHIBITED_CURRENCY"))

        // Card dispense -> re-encode -> revoke cycle
        val s1 = RoomCardPayloadCodec.encodeJvm("BK-9", "401", 1, 100L, 200L, true)
        val uid = sim.dispenseAndEncodeNewCard(s1)
        assertNotNull(uid)
        assertTrue(sim.readVirtualCardSectorHex(uid!!).isNotEmpty())

        val s2 = RoomCardPayloadCodec.encodeJvm("BK-9", "401", 2, 100L, 300L, true)
        assertTrue(sim.reencodeCard(uid, s2))

        val revoked = RoomCardPayloadCodec.encodeJvm("REVOKED", "401", 3, 0L, 0L, false)
        assertTrue(sim.captureAndRevokeCard(uid, revoked))

        // Fault injection blocks only affected device
        sim.setDeviceFault(DeviceType.MASUNG_PRINTER, true, "PAPER_OUT")
        assertFalse(sim.printReceipt())
        sim.setDeviceFault(DeviceType.MASUNG_PRINTER, false, "")
        assertTrue(sim.printReceipt())
    }

    @Test
    fun checkpoint5_drivingLicenseAndPerRoomPricingAndSpectralDenominations() {
        // 1. Exact USD ($1, $2, $5, $10, $20, $50, $100) & EUR (5, 10, 20, 50, 100, 200, 500) support
        assertEquals(
            listOf(100L, 200L, 500L, 1000L, 2000L, 5000L, 10000L),
            ChangeCalculator.allowedDenominationsFor(KioskCurrency.USD)
        )
        assertEquals(
            listOf(500L, 1000L, 2000L, 5000L, 10000L, 20000L, 50000L),
            ChangeCalculator.allowedDenominationsFor(KioskCurrency.EUR)
        )

        val sim = SimulatorEngine()
        assertTrue(sim.startCashSession("USD", longArrayOf()))
        assertTrue(sim.validateInsertedBill("USD", 200L).first) // $2 bill accepted
        assertFalse(sim.validateInsertedBill("USD", 300L).first) // Invalid $3 rejected
        sim.stopCashSession()

        assertTrue(sim.startCashSession("EUR", longArrayOf()))
        assertTrue(sim.validateInsertedBill("EUR", 50000L).first) // €500 accepted in EUR mode
        sim.stopCashSession()

        // 2. US AAMVA PDF417 Driving License exact extraction + review readiness
        val usDl = "@\n\u001E\rANSI 636014090002DL00410268\n" +
            "DLDAQD82940173\nDCSSAMPLE\nDACALEX\nDADROBERT\nDBB07141988\nDBA07142031\nDBC1\nDAJCA\nDCGUSA"
        val usDlRes = NativeHalBridge.parseMrzJvm(usDl, 2026, 12, 14)
        assertTrue(usDlRes.mrzCheckPassed)
        assertFalse(usDlRes.isExpired)
        assertEquals(IdDocumentType.DRIVING_LICENSE, usDlRes.documentType)
        assertEquals("D82940173", usDlRes.documentNumber)
        assertEquals("ALEX ROBERT SAMPLE", usDlRes.fullName)
        assertEquals("1988-07-14", usDlRes.dateOfBirth)
        assertEquals("2031-07-14", usDlRes.expiryDate)

        // EU TD1 Driving License + Expired DL rejection
        val euDl = "DLDEUD918402159<<<<<<<<<<<<<<<\n8905215M3308154DEU<<<<<<<<<<<2\nWEBER<<LUKAS<<<<<<<<<<<<<<<<<<"
        val euDlRes = NativeHalBridge.parseMrzJvm(euDl, 2026, 12, 14)
        assertTrue(euDlRes.mrzCheckPassed && !euDlRes.isExpired)
        assertEquals(IdDocumentType.DRIVING_LICENSE, euDlRes.documentType)
        assertEquals("LUKAS WEBER", euDlRes.fullName)

        val expiredDl = usDl.replace("DBA07142031", "DBA07142024")
        val expDlRes = NativeHalBridge.parseMrzJvm(expiredDl, 2026, 12, 14)
        assertTrue(expDlRes.isExpired)

        // 3. Per-room pricing + exact overpayment change plan
        val room202 = RoomInfo("202", "DLX_KING", 2, "Corner Skyline Suite", 16500L, 15500L, RoomStatus.AVAILABLE)
        assertEquals(16500L, room202.rateFor(KioskCurrency.USD))
        assertEquals(15500L, room202.rateFor(KioskCurrency.EUR))

        // Guest pays $200 cash for 1 night in Room 202 ($165) -> change due back = $35 ($20x1 + $10x1 + $5x1)
        val stock = listOf(
            DenominationStock(KioskCurrency.USD, 100L, recyclerCount = 8, cashboxCount = 0),
            DenominationStock(KioskCurrency.USD, 200L, recyclerCount = 4, cashboxCount = 0),
            DenominationStock(KioskCurrency.USD, 500L, recyclerCount = 8, cashboxCount = 0),
            DenominationStock(KioskCurrency.USD, 1000L, recyclerCount = 8, cashboxCount = 0),
            DenominationStock(KioskCurrency.USD, 2000L, recyclerCount = 6, cashboxCount = 0)
        )
        val changePlan = ChangeCalculator.solveChangePlan(20000L - room202.rateFor(KioskCurrency.USD), stock)
        assertTrue(changePlan.possible)
        assertEquals(3500L, changePlan.totalCents)
    }

    @Test
    fun checkpoint6_universalDocumentScanParserAndImagePath() {
        val wintoneJson = """
            {
              "source": "KR160_WINTONE",
              "mainId": 5,
              "docTitle": "Driver License",
              "imagePath": "/data/user/0/com.ezinn.kiosk.debug/cache/kr160_scan_1.jpg",
              "fields": {
                "Name": "RAJESH KUMAR",
                "License Number": "MH1220190045123",
                "Date of Birth": "1992-05-18",
                "Valid Until": "2034-05-17",
                "Nationality": "IND"
              },
              "barcodes": [],
              "ocrText": ""
            }
        """.trimIndent()
        val parsed = com.ezinn.kiosk.domain.id.DocumentScanParser.parseCapture(wintoneJson)
        assertTrue(parsed.mrzCheckPassed)
        assertFalse(parsed.isExpired)
        assertEquals(IdDocumentType.DRIVING_LICENSE, parsed.documentType)
        assertEquals("RAJESH KUMAR", parsed.fullName)
        assertEquals("MH1220190045123", parsed.documentNumber)
        assertEquals("1992-05-18", parsed.dateOfBirth)
        assertEquals("2034-05-17", parsed.expiryDate)
        assertEquals("/data/user/0/com.ezinn.kiosk.debug/cache/kr160_scan_1.jpg", parsed.scannedImagePath)

        // OCR-only fallback when Wintone template is unknown (mainId = -1)
        val ocrOnlyJson = """
            {
              "source": "KR160_WINTONE",
              "mainId": -1,
              "docTitle": "",
              "imagePath": "/tmp/scan_any_id.jpg",
              "fields": {},
              "barcodes": [],
              "ocrText": "REPUBLIC OF INDIA\nDRIVING LICENCE\nDL No: DL0420180012345\nName: PRIYA SHARMA\nDOB: 12/08/1995\nValid Till: 11/08/2035"
            }
        """.trimIndent()
        val ocrParsed = com.ezinn.kiosk.domain.id.DocumentScanParser.parseCapture(ocrOnlyJson)
        assertTrue(ocrParsed.mrzCheckPassed)
        assertFalse(ocrParsed.isExpired)
        assertEquals(IdDocumentType.DRIVING_LICENSE, ocrParsed.documentType)
        assertEquals("PRIYA SHARMA", ocrParsed.fullName)
        assertEquals("DL0420180012345", ocrParsed.documentNumber)
        assertEquals("1995-08-12", ocrParsed.dateOfBirth)
        assertEquals("2035-08-11", ocrParsed.expiryDate)
        assertEquals("/tmp/scan_any_id.jpg", ocrParsed.scannedImagePath)

        // Real Gujarat Driving Licence OCR layout with space in DL # and next-line expiry
        val gjDlJson = """
            {
              "source": "KR160_WINTONE",
              "mainId": -1,
              "docTitle": "",
              "imagePath": "/tmp/gj_dl.jpg",
              "fields": {},
              "barcodes": [],
              "ocrText": "Indian Union Driving Licence\nIssued by Government of Gujarat\nGJ05 20120009336\nIssue Date\n29-02-2012\nValidity ( NT ) Validity ( TR )\n28-02-2032\nVINAY PANCHAL\nBirth : 01-11-1993"
            }
        """.trimIndent()
        val gjParsed = com.ezinn.kiosk.domain.id.DocumentScanParser.parseCapture(gjDlJson)
        assertTrue(gjParsed.mrzCheckPassed)
        assertEquals(IdDocumentType.DRIVING_LICENSE, gjParsed.documentType)
        assertEquals("VINAY PANCHAL", gjParsed.fullName)
        assertEquals("GJ0520120009336", gjParsed.documentNumber)
        assertEquals("1993-11-01", gjParsed.dateOfBirth)
        assertEquals("2032-02-28", gjParsed.expiryDate)
    }

    @Test
    fun checkpoint7_fiveDemoRoomsFixedSpecialKeyCycle() {
        val demoRooms = listOf(
            RoomInfo("101", "STD_QUEEN", 1, "Wing A", 11000L, 10000L, RoomStatus.AVAILABLE, false, "EZN-R101-A9X4"),
            RoomInfo("102", "STD_QUEEN", 1, "Wing A", 11800L, 10800L, RoomStatus.AVAILABLE, false, "EZN-R102-B7M2"),
            RoomInfo("201", "DLX_KING", 2, "Wing B", 15000L, 14000L, RoomStatus.AVAILABLE, false, "EZN-R201-C5P8"),
            RoomInfo("202", "DLX_KING", 2, "Wing B", 16500L, 15500L, RoomStatus.AVAILABLE, false, "EZN-R202-D3K6"),
            RoomInfo("301", "FAM_DBL", 3, "Wing C", 18000L, 16500L, RoomStatus.AVAILABLE, false, "EZN-R301-E8W1")
        )
        assertEquals(5, demoRooms.size)
        assertEquals(5, demoRooms.map { it.roomAccessKey }.toSet().size)

        val sim = SimulatorEngine()
        val chosen = demoRooms[0]
        val sector48 = RoomCardPayloadCodec.encodeJvm("BK-101", chosen.roomNumber, 1, 1797400000L, 1797486400L, true)
        val uid = sim.dispenseAndEncodeNewCard(sector48)
        assertNotNull(uid)

        val hexToBytes = { h: String -> h.chunked(2).map { it.toInt(16).toByte() }.toByteArray() }
        val tappedHex = sim.readVirtualCardSectorHex(uid!!)
        assertEquals(96, tappedHex.length)
        val decoded = RoomCardPayloadCodec.decode48Bytes(hexToBytes(tappedHex))
        assertTrue(decoded.validMagic)
        assertTrue(decoded.hmacValid)
        assertTrue(decoded.activeFlag)
        assertEquals("101", decoded.roomNumber)

        val revoked = RoomCardPayloadCodec.encodeJvm("REVOKED", chosen.roomNumber, 2, 0L, 0L, false)
        assertTrue(sim.captureAndRevokeCard(uid, revoked))
        val afterRevoke = RoomCardPayloadCodec.decode48Bytes(hexToBytes(sim.readVirtualCardSectorHex(uid)))
        assertFalse(afterRevoke.activeFlag)
    }

    @Test
    fun checkpoint8_maxPayableFallbackWhenOnlyTwentyUsdInPayout() {
        val onlyTwentyUsd = listOf(
            DenominationStock(KioskCurrency.USD, 100L, recyclerCount = 0, cashboxCount = 3),
            DenominationStock(KioskCurrency.USD, 500L, recyclerCount = 0, cashboxCount = 3),
            DenominationStock(KioskCurrency.USD, 1000L, recyclerCount = 0, cashboxCount = 2),
            DenominationStock(KioskCurrency.USD, 2000L, recyclerCount = 1, cashboxCount = 3),
            DenominationStock(KioskCurrency.USD, 5000L, recyclerCount = 0, cashboxCount = 0)
        )

        // Exact $20 request -> dispenses $20 directly
        val exact20 = ChangeCalculator.solveMaxPayablePlan(2000L, onlyTwentyUsd)
        assertTrue(exact20.possible)
        assertEquals(2000L, exact20.totalCents)
        assertEquals(1, exact20.notesToDispense[2000L])

        // $50 deposit refund when only $20 is in payout -> dispenses $20 max + $30 voucher
        val partial50 = ChangeCalculator.solveMaxPayablePlan(5000L, onlyTwentyUsd)
        assertFalse(partial50.possible)
        assertEquals(2000L, partial50.totalCents)
        assertEquals(1, partial50.notesToDispense[2000L])

        // $15 change/refund when only $20 is in payout -> 0 payable (skips DispenseValue error)
        val unpayable15 = ChangeCalculator.solveMaxPayablePlan(1500L, onlyTwentyUsd)
        assertFalse(unpayable15.possible)
        assertEquals(0L, unpayable15.totalCents)
        assertTrue(unpayable15.notesToDispense.isEmpty())
    }

    @Test
    fun checkpoint9_sector1Block4RfidKeyAndTenPercentRefundableDeposit() {
        // 1. MIFARE Classic 1K Sector 1 (Blocks 4, 5, 6) safety guard — NEVER write Block 0 or Trailer Blocks 3, 7, 11, 15
        assertEquals(1, com.ezinn.kiosk.hardware.hal.MifareKeyConfig.HOTEL_SECTOR)
        assertEquals(4, com.ezinn.kiosk.hardware.hal.MifareKeyConfig.TARGET_BLOCK_4)
        assertTrue(com.ezinn.kiosk.hardware.hal.MifareKeyConfig.isSafeDataBlock(4))
        assertTrue(com.ezinn.kiosk.hardware.hal.MifareKeyConfig.isSafeDataBlock(5))
        assertTrue(com.ezinn.kiosk.hardware.hal.MifareKeyConfig.isSafeDataBlock(6))
        assertFalse(com.ezinn.kiosk.hardware.hal.MifareKeyConfig.isSafeDataBlock(0))
        assertFalse(com.ezinn.kiosk.hardware.hal.MifareKeyConfig.isSafeDataBlock(3))
        assertFalse(com.ezinn.kiosk.hardware.hal.MifareKeyConfig.isSafeDataBlock(7))
        assertFalse(com.ezinn.kiosk.hardware.hal.MifareKeyConfig.isSafeDataBlock(11))
        assertFalse(com.ezinn.kiosk.hardware.hal.MifareKeyConfig.isSafeDataBlock(15))

        // 2. V2 Sector 1 encoding: Block 4 = 16B unique key string, Block 5 = room + booking, Block 6 = HMAC-SHA256
        val generatedKey = RoomCardPayloadCodec.generateCardKey("5005")
        assertTrue(generatedKey.startsWith("KEY_5005_") && generatedKey.length <= 16)

        val sector48 = RoomCardPayloadCodec.encode48Bytes(
            bookingId = "BK-5005TEST",
            roomNumber = "5005",
            keySeq = 1,
            validFromEpochMs = 1797500000000L,
            validUntilEpochMs = 1797586400000L,
            active = true,
            cardKey = generatedKey
        )
        assertEquals(48, sector48.size)
        // Verify Block 4 (first 16 bytes) holds exact null-padded ASCII key string
        assertEquals(generatedKey, NativeHalBridge.parseBlock4Key(sector48.copyOfRange(0, 16)))

        val decoded = RoomCardPayloadCodec.decode48Bytes(sector48)
        assertTrue(decoded.validMagic && decoded.hmacValid && decoded.activeFlag)
        assertEquals(generatedKey, decoded.cardKey)
        assertEquals("5005", decoded.roomNumber)

        // Tamper 1 byte in Block 4 key -> HMAC in Block 6 must reject
        val tampered = sector48.copyOf().also { it[4] = '9'.code.toByte() }
        assertFalse(RoomCardPayloadCodec.decode48Bytes(tampered).hmacValid)

        // Block-4-only (16-byte) fallback read still extracts exact key & room
        val block4Only = RoomCardPayloadCodec.decode48Bytes(sector48.copyOfRange(0, 16))
        assertTrue(block4Only.validMagic && block4Only.activeFlag)
        assertEquals(generatedKey, block4Only.cardKey)
        assertEquals("5005", block4Only.roomNumber)

        // 3. 10% Refundable Cash Deposit math ($100 Room 5004 -> $10 deposit; $200 Room 5005 -> $20 deposit)
        val dep100 = com.ezinn.kiosk.orchestrator.KioskOrchestrator.computeTenPercentDepositCents(10000L)
        val dep200 = com.ezinn.kiosk.orchestrator.KioskOrchestrator.computeTenPercentDepositCents(20000L)
        assertEquals(1000L, dep100)
        assertEquals(2000L, dep200)

        val stay200 = com.ezinn.kiosk.domain.model.StaySummary(
            bookingId = "BK-5005TEST",
            confirmationCode = "EZ500599",
            guest = com.ezinn.kiosk.domain.model.GuestProfile(
                guestId = "G1",
                fullName = "VINAY PANCHAL",
                documentType = IdDocumentType.DRIVING_LICENSE,
                documentNumber = "GJ0520120009336",
                nationality = "IND",
                dateOfBirth = "1993-11-01",
                expiryDate = "2032-02-28",
                phone = "",
                email = "",
                mrzVerified = true
            ),
            roomNumber = "5005",
            roomTypeName = "Standard Queen",
            status = com.ezinn.kiosk.domain.model.BookingStatus.CHECKED_IN,
            currency = KioskCurrency.USD,
            nightlyRateCents = 20000L,
            nights = 1,
            checkInEpochMs = 1797500000000L,
            checkOutEpochMs = 1797586400000L,
            depositRequiredCents = dep200,
            depositCollected = true,
            depositRefunded = false,
            totalChargesCents = 20000L, // $180 (90% room) + $20 (10% refundable cash deposit)
            totalPaidCents = 20000L,
            balanceDueCents = 0L,
            activeCardUid = "A1B2C3D4",
            keySeq = 1,
            folioLines = emptyList(),
            roomAccessKey = generatedKey
        )
        // Negative checkoutNetSettlementCents (-2000L) = $20.00 cash deposit refunded after card return!
        assertEquals(-2000L, stay200.checkoutNetSettlementCents)
    }
}
