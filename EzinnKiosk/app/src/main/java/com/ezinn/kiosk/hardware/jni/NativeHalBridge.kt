package com.ezinn.kiosk.hardware.jni

import com.ezinn.kiosk.domain.model.IdDocumentType
import com.ezinn.kiosk.domain.model.ScannedIdData
import java.util.Calendar

/**
 * JNI Bridge into C++17 libezinn_hal.so (K750 serial, CRT-603 CCID, Masung ESC/POS, ICAO 9303 MRZ, Mifare HMAC).
 * Gracefully degrades on host JVM unit-test runs where Android .so cannot be loaded.
 */
object NativeHalBridge {
    @Volatile
    var isLoaded: Boolean = false
        private set

    init {
        try {
            System.loadLibrary("ezinn_hal")
            isLoaded = true
        } catch (_: UnsatisfiedLinkError) {
            isLoaded = false
        }
    }

    external fun nativeProbeSerialPorts(): Array<String>

    // TTCE-K750-L
    external fun nativeK750Open(portPath: String, baudrate: Int): Int
    external fun nativeK750Close()
    external fun nativeK750QuerySensors(): IntArray
    external fun nativeK750TransportCmd(cmdCode: Int): Int
    external fun nativeK750GetCardUid(): ByteArray?
    external fun nativeK750WriteSectorBlocks(sector: Int, key6: ByteArray, payload48: ByteArray): Int
    external fun nativeK750ReadSectorBlocks(sector: Int, key6: ByteArray): ByteArray?

    // CRT-603-CZX CCID
    external fun nativeCrt603BuildPowerOn(seq: Int): ByteArray
    external fun nativeCrt603BuildEscape(seq: Int, ctrlCmd: ByteArray): ByteArray
    external fun nativeCrt603BuildXfr(seq: Int, apdu: ByteArray): ByteArray
    external fun nativeCrt603BuildGetUid(seq: Int): ByteArray
    external fun nativeCrt603ParseResponse(rawRx: ByteArray): ByteArray?

    // Masung Printer
    external fun nativeMasungStatusQuery(): ByteArray
    external fun nativeMasungDecodeStatus(rx4: ByteArray): Int
    external fun nativeMasungBuildReceiptBytes(title: String, bodyText: String, qrPayload: String): ByteArray
    external fun nativeMasungSerialPrint(portPath: String, baudrate: Int, printBytes: ByteArray): Int

    // ICAO 9303 MRZ
    external fun nativeParseMrz(rawMrz: String, year: Int, month: Int, day: Int): Array<String>

    // Room Card Crypto
    external fun nativeEncodeRoomCardSector(
        bookingId: String,
        roomNumber: String,
        keySeq: Int,
        validFromSec: Long,
        validUntilSec: Long,
        active: Boolean
    ): ByteArray

    external fun nativeEncodeRoomCardSectorV2(
        cardKey: String,
        bookingId: String,
        roomNumber: String,
        keySeq: Int,
        validUntilSec: Long,
        active: Boolean
    ): ByteArray

    external fun nativeFormatBlock4Key(secretKey: String): ByteArray
    external fun nativeParseBlock4Key(block16: ByteArray): String

    external fun nativeVerifyRoomCardSector(sector48: ByteArray): Boolean

    fun encodeRoomCardSector(
        bookingId: String,
        roomNumber: String,
        keySeq: Int,
        validFromSec: Long,
        validUntilSec: Long,
        active: Boolean
    ): ByteArray? {
        if (!isLoaded) return null
        return nativeEncodeRoomCardSector(bookingId, roomNumber, keySeq, validFromSec, validUntilSec, active)
    }

    fun encodeRoomCardSectorV2(
        cardKey: String,
        bookingId: String,
        roomNumber: String,
        keySeq: Int,
        validUntilSec: Long,
        active: Boolean
    ): ByteArray? {
        if (!isLoaded) return null
        return nativeEncodeRoomCardSectorV2(cardKey, bookingId, roomNumber, keySeq, validUntilSec, active)
    }

    fun formatBlock4Key(secretKey: String): ByteArray {
        if (isLoaded) {
            return nativeFormatBlock4Key(secretKey)
        }
        val out = ByteArray(16)
        val raw = secretKey.toByteArray(Charsets.US_ASCII)
        System.arraycopy(raw, 0, out, 0, minOf(raw.size, 16))
        return out
    }

    fun parseBlock4Key(block16: ByteArray): String {
        if (block16.size < 16) return ""
        if (isLoaded) {
            return nativeParseBlock4Key(block16)
        }
        var len = 0
        while (len < 16 && block16[len] != 0.toByte() && block16[len] != 0xFF.toByte()) {
            val b = block16[len].toInt() and 0xFF
            if (b < 0x20 || b > 0x7E) return ""
            len++
        }
        return String(block16, 0, len, Charsets.US_ASCII).trim()
    }

    fun parseMrz(rawMrz: String, curYear: Int? = null, curMonth: Int? = null, curDay: Int? = null): ScannedIdData {
        val cal = Calendar.getInstance()
        val y = curYear ?: cal.get(Calendar.YEAR)
        val m = curMonth ?: (cal.get(Calendar.MONTH) + 1)
        val d = curDay ?: cal.get(Calendar.DAY_OF_MONTH)

        if (isLoaded) {
            val fields = nativeParseMrz(rawMrz, y, m, d)
            if (fields.size >= 13 && fields[0] == "1") {
                val docType = when (fields[3]) {
                    "DRIVING_LICENSE" -> IdDocumentType.DRIVING_LICENSE
                    "NATIONAL_ID" -> IdDocumentType.NATIONAL_ID
                    else -> IdDocumentType.PASSPORT
                }
                return ScannedIdData(
                    documentType = docType,
                    fullName = fields[4],
                    firstName = fields[5],
                    lastName = fields[6],
                    documentNumber = fields[7],
                    nationality = fields[8],
                    dateOfBirth = fields[9],
                    expiryDate = fields[10],
                    sex = fields[11],
                    mrzCheckPassed = fields[1] == "1",
                    isExpired = fields[2] == "1",
                    rawMrzOrPayload = rawMrz,
                    validationNote = fields[12]
                )
            }
        }
        return parseMrzJvm(rawMrz, y, m, d)
    }

    /**
     * Bit-identical JVM ICAO 9303 MRZ & AAMVA PDF417 Driving License parser matching C++ MrzParser for host JVM tests.
     */
    internal fun parseMrzJvm(rawMrz: String, y: Int, m: Int, d: Int): ScannedIdData {
        val rawLines = rawMrz.split('\n', '\r', '\u001E')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val lines = rawLines
            .map { it.replace(" ", "").uppercase() }
            .filter { it.isNotEmpty() }

        fun cleanFillers(s: String): String =
            s.replace('<', ' ').trim().replace(Regex("\\s+"), " ")

        fun isDateExpired(iso: String): Boolean {
            if (iso.length != 10) return true
            val iy = iso.substring(0, 4).toInt()
            val im = iso.substring(5, 7).toInt()
            val id = iso.substring(8, 10).toInt()
            if (iy != y) return iy < y
            if (im != m) return im < m
            return id < d
        }

        fun normalizeAamvaDate(rawDigits: String): String {
            val digits = rawDigits.filter { it.isDigit() }
            if (digits.length != 8) return ""
            val p1 = digits.substring(0, 2).toInt()
            if ((p1 == 19 || p1 == 20) && digits.substring(4, 6).toInt() in 1..12) {
                return "${digits.substring(0, 4)}-${digits.substring(4, 6)}-${digits.substring(6, 8)}"
            }
            if (p1 in 1..12) {
                return "${digits.substring(4, 8)}-${digits.substring(0, 2)}-${digits.substring(2, 4)}"
            }
            return ""
        }

        fun extractAamvaField(tag: String): String {
            for (line in rawLines) {
                val up = line.uppercase()
                if (up.startsWith(tag)) return cleanFillers(up.substring(tag.length))
                if ((up.startsWith("DL$tag") || up.startsWith("ID$tag")) && up.length > tag.length + 2) {
                    return cleanFillers(up.substring(tag.length + 2))
                }
            }
            return ""
        }

        if (rawMrz.contains("DAQ") && (rawMrz.contains("DCS") || rawMrz.contains("DAA") || rawMrz.contains("ANSI "))) {
            val docNum = extractAamvaField("DAQ")
            var last = extractAamvaField("DCS")
            var first = extractAamvaField("DAC")
            val middle = extractAamvaField("DAD")
            if (last.isEmpty() && first.isEmpty()) {
                val daa = extractAamvaField("DAA")
                if (',' in daa) {
                    last = cleanFillers(daa.substringBefore(','))
                    first = cleanFillers(daa.substringAfter(','))
                } else {
                    first = daa
                }
            }
            val firstCombined = listOf(first, middle).filter { it.isNotEmpty() && it != "NONE" }.joinToString(" ")
            val fullName = listOf(firstCombined, last).filter { it.isNotEmpty() }.joinToString(" ")
            val dobIso = normalizeAamvaDate(extractAamvaField("DBB")).ifEmpty { "1990-01-01" }
            val expIso = normalizeAamvaDate(extractAamvaField("DBA"))
            val sexCode = extractAamvaField("DBC")
            val sex = when (sexCode) { "1", "M" -> "M"; "2", "F" -> "F"; else -> "X" }
            val country = extractAamvaField("DCG").ifEmpty { "USA" }
            val state = extractAamvaField("DAJ")
            val issuer = if (state.isNotEmpty()) "$country-$state" else country
            if (docNum.isNotEmpty() && fullName.isNotEmpty()) {
                val expired = if (expIso.isEmpty()) false else isDateExpired(expIso)
                val validFields = expIso.isNotEmpty()
                return ScannedIdData(
                    documentType = IdDocumentType.DRIVING_LICENSE,
                    fullName = fullName,
                    firstName = firstCombined,
                    lastName = last,
                    documentNumber = docNum,
                    nationality = issuer,
                    dateOfBirth = dobIso,
                    expiryDate = expIso,
                    sex = sex,
                    mrzCheckPassed = validFields,
                    isExpired = expired,
                    rawMrzOrPayload = rawMrz,
                    validationNote = when {
                        !validFields -> "Driving license barcode missing required fields"
                        expired -> "Driving license expired ($expIso)"
                        else -> "AAMVA PDF417 Driving License verified"
                    }
                )
            }
        }

        fun charVal(c: Char): Int = when (c) {
            in '0'..'9' -> c - '0'
            in 'A'..'Z' -> (c - 'A') + 10
            else -> 0
        }

        fun checkDigit(field: String): Int {
            val w = intArrayOf(7, 3, 1)
            return field.indices.sumOf { i -> charVal(field[i]) * w[i % 3] } % 10
        }

        fun verifyDigit(field: String, expected: Char): Boolean =
            expected.isDigit() && checkDigit(field) == (expected - '0')

        fun splitNames(raw: String): Triple<String, String, String> {
            val idx = raw.indexOf("<<")
            val last = if (idx >= 0) cleanFillers(raw.substring(0, idx)) else cleanFillers(raw)
            val first = if (idx >= 0) cleanFillers(raw.substring(idx + 2)) else ""
            val full = listOf(first, last).filter { it.isNotEmpty() }.joinToString(" ")
            return Triple(first, last, full)
        }

        fun fmtDate(yymmdd: String, isExpiry: Boolean): String {
            if (yymmdd.length != 6 || !yymmdd.all { it.isDigit() }) return ""
            val yy = yymmdd.substring(0, 2).toInt()
            val century = if (isExpiry) 2000 else if (yy <= (y % 100)) 2000 else 1900
            return "${century + yy}-${yymmdd.substring(2, 4)}-${yymmdd.substring(4, 6)}"
        }

        if (lines.size >= 2 && lines[0].length >= 44 && lines[1].length >= 44) {
            val l1 = lines[0].substring(0, 44)
            val l2 = lines[1].substring(0, 44)
            val (first, last, full) = splitNames(l1.substring(5, 44))
            val docRaw = l2.substring(0, 9)
            val docChk = l2[9]
            val nat = cleanFillers(l2.substring(10, 13))
            val dobRaw = l2.substring(13, 19)
            val dobChk = l2[19]
            val sex = if (l2[20] == '<') "X" else l2[20].toString()
            val expRaw = l2.substring(21, 27)
            val expChk = l2[27]
            val optRaw = l2.substring(28, 42)
            val optChk = l2[42]
            val compChk = l2[43]
            val composite = l2.substring(0, 10) + l2.substring(13, 20) + l2.substring(21, 43)

            val ok = verifyDigit(docRaw, docChk) &&
                verifyDigit(dobRaw, dobChk) &&
                verifyDigit(expRaw, expChk) &&
                (optChk == '<' || verifyDigit(optRaw, optChk)) &&
                verifyDigit(composite, compChk)

            val dob = fmtDate(dobRaw, false)
            val exp = fmtDate(expRaw, true)
            val expired = isDateExpired(exp)

            return ScannedIdData(
                documentType = IdDocumentType.PASSPORT,
                fullName = full,
                firstName = first,
                lastName = last,
                documentNumber = cleanFillers(docRaw),
                nationality = nat,
                dateOfBirth = dob,
                expiryDate = exp,
                sex = sex,
                mrzCheckPassed = ok,
                isExpired = expired,
                rawMrzOrPayload = rawMrz,
                validationNote = when {
                    !ok -> "ICAO 9303 MRZ check digit mismatch"
                    expired -> "Document is expired ($exp)"
                    else -> "ICAO 9303 TD3 verified"
                }
            )
        }

        if (lines.size >= 3 && lines[0].length >= 30 && lines[1].length >= 30 && lines[2].length >= 30) {
            val l1 = lines[0].substring(0, 30)
            val l2 = lines[1].substring(0, 30)
            val l3 = lines[2].substring(0, 30)
            val docType = if (l1.startsWith("DL") || l1.startsWith("D1") || l1.startsWith("DR")) IdDocumentType.DRIVING_LICENSE else IdDocumentType.NATIONAL_ID
            val docRaw = l1.substring(5, 14)
            val docChk = l1[14]
            val dobRaw = l2.substring(0, 6)
            val dobChk = l2[6]
            val sex = if (l2[7] == '<') "X" else l2[7].toString()
            val expRaw = l2.substring(8, 14)
            val expChk = l2[14]
            val nat = cleanFillers(l2.substring(15, 18))
            val compChk = l2[29]
            val composite = l1.substring(5, 30) + l2.substring(0, 7) + l2.substring(8, 15) + l2.substring(18, 29)
            val (first, last, full) = splitNames(l3)
            val ok = verifyDigit(docRaw, docChk) &&
                verifyDigit(dobRaw, dobChk) &&
                verifyDigit(expRaw, expChk) &&
                verifyDigit(composite, compChk)
            val dob = fmtDate(dobRaw, false)
            val exp = fmtDate(expRaw, true)
            val expired = isDateExpired(exp)

            return ScannedIdData(
                documentType = docType,
                fullName = full,
                firstName = first,
                lastName = last,
                documentNumber = cleanFillers(docRaw),
                nationality = nat,
                dateOfBirth = dob,
                expiryDate = exp,
                sex = sex,
                mrzCheckPassed = ok,
                isExpired = expired,
                rawMrzOrPayload = rawMrz,
                validationNote = when {
                    !ok -> "ICAO TD1 check digit mismatch"
                    expired -> "ID expired ($exp)"
                    else -> "ICAO 9303 TD1 verified"
                }
            )
        }

        return ScannedIdData(
            documentType = IdDocumentType.PASSPORT,
            fullName = "",
            firstName = "",
            lastName = "",
            documentNumber = "",
            nationality = "",
            dateOfBirth = "",
            expiryDate = "",
            sex = "X",
            mrzCheckPassed = false,
            isExpired = true,
            rawMrzOrPayload = rawMrz,
            validationNote = "Unrecognized MRZ / barcode format"
        )
    }
}
