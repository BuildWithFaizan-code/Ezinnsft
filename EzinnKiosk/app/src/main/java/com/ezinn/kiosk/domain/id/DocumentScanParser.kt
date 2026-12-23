package com.ezinn.kiosk.domain.id

import com.ezinn.kiosk.domain.model.IdDocumentType
import com.ezinn.kiosk.domain.model.ScannedIdData
import com.ezinn.kiosk.hardware.jni.NativeHalBridge
import org.json.JSONObject
import java.util.Calendar

/**
 * Universal ID / Passport / Driving License parser handling:
 *  1. Wintone KR160 structured JSON (`KR160_WINTONE`) + barcode + ML Kit OCR fallback
 *  2. Raw ICAO 9303 MRZ (TD3 / TD1) and US/CA AAMVA PDF417 barcodes
 */
object DocumentScanParser {

    fun parseCapture(rawPayload: String, imagePath: String? = null): ScannedIdData {
        val trimmed = rawPayload.trim()
        if (!trimmed.startsWith("{")) {
            return NativeHalBridge.parseMrz(rawPayload).copy(scannedImagePath = imagePath)
        }

        val json = runCatching { JSONObject(trimmed) }.getOrNull()
            ?: return NativeHalBridge.parseMrz(rawPayload).copy(scannedImagePath = imagePath)

        val src = json.optString("source")
        if (src == "KR160_EMPTY") {
            return ScannedIdData(
                documentType = IdDocumentType.NATIONAL_ID,
                fullName = "",
                firstName = "",
                lastName = "",
                documentNumber = "",
                nationality = "",
                dateOfBirth = "",
                expiryDate = "",
                sex = "X",
                mrzCheckPassed = false,
                isExpired = false,
                rawMrzOrPayload = rawPayload,
                validationNote = "No document detected on scanner glass"
            )
        }
        if (src != "KR160_WINTONE") {
            return NativeHalBridge.parseMrz(rawPayload).copy(scannedImagePath = imagePath)
        }

        val mainId = json.optInt("mainId", -1)
        val docTitle = json.optString("docTitle").trim()
        val imgFromJson = json.optString("imagePath").trim().ifEmpty { null }
        val resolvedImage = imagePath?.takeIf { it.isNotBlank() } ?: imgFromJson
        val ocrText = json.optString("ocrText").trim()

        val fieldsObj = json.optJSONObject("fields")
        val fieldsMap = linkedMapOf<String, String>()
        if (fieldsObj != null) {
            val keys = fieldsObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = fieldsObj.optString(k).trim()
                if (v.isNotEmpty()) fieldsMap[k] = v
            }
        }

        val barcodes = mutableListOf<String>()
        json.optJSONArray("barcodes")?.let { arr ->
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim()
                if (s.isNotEmpty()) barcodes.add(s)
            }
        }

        // 1. If any barcode is AAMVA PDF417 (US/CA Driving License), parse it with exact check
        for (bc in barcodes) {
            if (bc.contains("DAQ") && (bc.contains("DCS") || bc.contains("DAA") || bc.contains("ANSI "))) {
                val aamva = NativeHalBridge.parseMrz(bc)
                if (aamva.fullName.isNotBlank() && aamva.documentNumber.isNotBlank()) {
                    return aamva.copy(
                        scannedImagePath = resolvedImage,
                        documentTitle = docTitle.ifBlank { "Driving License (PDF417)" },
                        extractedFields = fieldsMap
                    )
                }
            }
        }

        // 2. Try MRZ from Wintone fields or OCR text
        val mrzCandidate = findMrzCandidate(fieldsMap, ocrText)
        if (mrzCandidate != null) {
            val mrzParsed = NativeHalBridge.parseMrz(mrzCandidate)
            if (mrzParsed.mrzCheckPassed && mrzParsed.fullName.isNotBlank()) {
                return mrzParsed.copy(
                    scannedImagePath = resolvedImage,
                    documentTitle = docTitle.ifBlank { mrzParsed.documentType.name },
                    extractedFields = fieldsMap
                )
            }
        }

        // 3. Universal Wintone field + ML Kit OCR key-value extraction (works for ANY card/DL/ID)
        val docType = inferDocumentType(mainId, docTitle, ocrText, fieldsMap)
        val fullName = pickField(
            fieldsMap,
            "English Name", "Full Name", "Name", "Surname and Given Names",
            "英文姓名", "姓名", "持证人姓名"
        ).ifBlank { extractOcrName(ocrText) }

        val docNumber = pickField(
            fieldsMap,
            "Document Number", "Passport No", "Passport Number", "License Number", "Driver License Number",
            "ID Number", "Identity Card Number", "Card Number", "No.",
            "证件号码", "护照号码", "公民身份号码", "证号", "驾驶证号"
        ).ifBlank { extractOcrDocNumber(ocrText) }

        val nationality = pickField(
            fieldsMap,
            "Nationality", "Country Code", "Issuing Country", "Issuing State", "Nation",
            "国籍", "签发国", "签发机关代码", "民族"
        ).ifBlank { inferCountryFromOcr(ocrText) }

        val preferDayFirst = !nationality.equals("USA", ignoreCase = true) && !nationality.equals("CAN", ignoreCase = true)

        val dob = normalizeDate(
            pickField(fieldsMap, "Date of Birth", "Birth Date", "DOB", "出生日期", "出生")
                .ifBlank { extractOcrDateByLabel(ocrText, listOf("DOB", "BIRTH", "D.O.B")) },
            preferDayFirst
        )

        val expiry = normalizeDate(
            pickField(fieldsMap, "Date of Expiry", "Expiry Date", "Expiration Date", "Valid Until", "Valid Till", "有效期至", "有效期限")
                .ifBlank { extractOcrDateByLabel(ocrText, listOf("EXP", "VALID", "TILL", "UNTIL", "THRU")) },
            preferDayFirst
        )

        val sex = normalizeSex(
            pickField(fieldsMap, "Sex", "Gender", "性别").ifBlank { extractOcrSex(ocrText) }
        )

        val isExpired = isDateInPast(expiry)
        val parts = fullName.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val hasImage = !resolvedImage.isNullOrBlank()
        val hasAnyData = fullName.isNotBlank() || docNumber.isNotBlank() || ocrText.trim().length >= 12 || fieldsMap.isNotEmpty()

        val note = when {
            isExpired -> "Document expired ($expiry)"
            mainId > 0 && fieldsMap.isNotEmpty() -> "${docTitle.ifBlank { "KR160 Document" }} scanned & recognized"
            hasAnyData -> "KR160 image + OCR captured"
            else -> "No readable ID text detected"
        }

        if (fieldsMap.isEmpty() && ocrText.isNotBlank()) {
            ocrText.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(8).forEachIndexed { idx, line ->
                fieldsMap["OCR Line ${idx + 1}"] = line
            }
        }
        if (barcodes.isNotEmpty()) {
            fieldsMap["Barcode"] = barcodes.first().take(80)
        }

        return ScannedIdData(
            documentType = docType,
            fullName = fullName.uppercase(),
            firstName = parts.firstOrNull().orEmpty().uppercase(),
            lastName = parts.drop(1).joinToString(" ").uppercase(),
            documentNumber = docNumber.uppercase(),
            nationality = nationality.ifBlank { "INT" }.uppercase(),
            dateOfBirth = dob,
            expiryDate = expiry,
            sex = sex,
            mrzCheckPassed = hasAnyData,
            isExpired = isExpired,
            rawMrzOrPayload = ocrText.ifBlank { rawPayload },
            validationNote = note,
            scannedImagePath = resolvedImage,
            documentTitle = docTitle.ifBlank { docType.name.replace('_', ' ') },
            extractedFields = fieldsMap
        )
    }

    private fun pickField(map: Map<String, String>, vararg keys: String): String {
        for (k in keys) {
            map[k]?.takeIf { it.isNotBlank() }?.let { return it }
            val match = map.entries.firstOrNull { it.key.equals(k, ignoreCase = true) || it.key.contains(k, ignoreCase = true) }
            if (match != null && match.value.isNotBlank()) return match.value
        }
        return ""
    }

    private fun inferDocumentType(mainId: Int, title: String, ocrText: String, fields: Map<String, String>): IdDocumentType {
        val t = (title + " " + ocrText + " " + fields.keys.joinToString(" ")).uppercase()
        return when {
            mainId == 13 || "PASSPORT" in t || "护照" in t || "P<" in t -> IdDocumentType.PASSPORT
            mainId in setOf(5, 6, 2002, 2003, 2012, 2020, 2021, 2031, 2051, 1040) ||
                "DRIV" in t || "LICEN" in t || "DL" in t || "驾驶" in t -> IdDocumentType.DRIVING_LICENSE
            else -> IdDocumentType.NATIONAL_ID
        }
    }

    private fun findMrzCandidate(fields: Map<String, String>, ocrText: String): String? {
        val mrzField = pickField(fields, "MRZ", "MRZ1", "机读码")
        val combined = listOf(mrzField, fields["MRZ2"].orEmpty(), ocrText)
            .joinToString("\n")
            .lines()
            .map { it.trim().replace(" ", "").uppercase() }
            .filter { it.length >= 28 && it.all { ch -> ch in 'A'..'Z' || ch in '0'..'9' || ch == '<' } }

        for (i in 0 until combined.size - 1) {
            if (combined[i].length >= 42 && combined[i + 1].length >= 42) {
                return "${combined[i].take(44).padEnd(44, '<')}\n${combined[i + 1].take(44).padEnd(44, '<')}"
            }
        }
        for (i in 0 until combined.size - 2) {
            if (combined[i].length in 28..32 && combined[i + 1].length in 28..32 && combined[i + 2].length in 28..32) {
                return "${combined[i].take(30).padEnd(30, '<')}\n${combined[i + 1].take(30).padEnd(30, '<')}\n${combined[i + 2].take(30).padEnd(30, '<')}"
            }
        }
        return null
    }

    private fun extractOcrName(ocrText: String): String {
        val lines = ocrText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val nameRegex = Regex("^(?:NAME|FULL\\s*NAME|HOLDER)\\s*[:\\-]?\\s*(.+)$", RegexOption.IGNORE_CASE)
        for (i in lines.indices) {
            val m = nameRegex.find(lines[i])
            if (m != null) {
                val cand = m.groupValues[1].trim()
                if (cand.length >= 3 && cand.any { it.isLetter() }) return cand
                if (i + 1 < lines.size && lines[i + 1].any { it.isLetter() }) return lines[i + 1]
            }
        }
        val stopWords = setOf(
            "DRIVING", "LICENSE", "LICENCE", "IDENTITY", "CARD", "PASSPORT",
            "REPUBLIC", "GOVERNMENT", "UNION", "INDIA", "INDIAN", "GUJARAT",
            "STATES", "AMERICA", "DEPARTMENT", "NATIONAL", "ISSUED", "ISSUE",
            "DATE", "VALIDITY", "BLOOD", "GROUP", "ORGAN", "DONOR", "SIGNATURE",
            "HOLDER", "FIRST", "BIRTH", "DAUGHTER", "WIFE", "CITY", "ADDRESS"
        )
        return lines.firstOrNull { line ->
            val clean = line.replace(Regex("[^A-Za-z ]"), " ").trim()
            val words = clean.split(Regex("\\s+")).filter { it.length >= 2 }
            words.size in 2..4 && words.none { it.uppercase() in stopWords } && line.none { it.isDigit() }
        }.orEmpty()
    }

    private fun extractOcrDocNumber(ocrText: String): String {
        val labelRx = Regex("(?:DL\\s*NO|LICEN[CS]E\\s*NO|DOC(?:UMENT)?\\s*NO|ID\\s*NO|PASSPORT\\s*NO|NO\\.)\\s*[:\\-#]?\\s*([A-Z0-9\\- ]{5,22})", RegexOption.IGNORE_CASE)
        labelRx.find(ocrText)?.let { return it.groupValues[1].trim().replace(Regex("\\s+"), "") }
        // Indian / international DL pattern with optional space (e.g. GJ05 20120009336)
        val spacedDlRx = Regex("\\b([A-Z]{2}\\s?\\d{2}\\s?\\d{4,12})\\b")
        spacedDlRx.find(ocrText.uppercase())?.let { return it.groupValues[1].replace(" ", "") }
        val tokenRx = Regex("\\b[A-Z]{1,4}[0-9]{2,}[A-Z0-9\\-]{3,14}\\b")
        return tokenRx.find(ocrText.uppercase())?.value.orEmpty()
    }

    private fun extractOcrDateByLabel(ocrText: String, labels: List<String>): String {
        val lines = ocrText.lines().map { it.trim() }
        val dateRx = Regex("(\\d{4}[-/.]\\d{1,2}[-/.]\\d{1,2}|\\d{1,2}[-/.]\\d{1,2}[-/.]\\d{4})")
        for (i in lines.indices) {
            val up = lines[i].uppercase()
            if (labels.any { it in up }) {
                dateRx.find(lines[i])?.let { return it.groupValues[1] }
                if (i + 1 < lines.size) {
                    dateRx.find(lines[i + 1])?.let { return it.groupValues[1] }
                }
            }
        }
        return ""
    }

    private fun extractOcrSex(ocrText: String): String {
        val m = Regex("\\b(?:SEX|GENDER)\\s*[:\\-]?\\s*([MFX])\\b", RegexOption.IGNORE_CASE).find(ocrText)
        return m?.groupValues?.get(1)?.uppercase() ?: "X"
    }

    private fun inferCountryFromOcr(ocrText: String): String {
        val up = ocrText.uppercase()
        return when {
            "INDIA" in up -> "IND"
            "UNITED STATES" in up || "USA" in up -> "USA"
            "UNITED KINGDOM" in up || "GBR" in up -> "GBR"
            "CANADA" in up -> "CAN"
            "GERMANY" in up || "DEUTSCHLAND" in up -> "DEU"
            else -> ""
        }
    }

    private fun normalizeDate(raw: String, preferDayFirst: Boolean = true): String {
        val clean = raw.trim()
        if (clean.isEmpty()) return ""
        Regex("(\\d{4})[-/.](\\d{1,2})[-/.](\\d{1,2})").find(clean)?.let {
            return "${it.groupValues[1]}-${it.groupValues[2].padStart(2, '0')}-${it.groupValues[3].padStart(2, '0')}"
        }
        Regex("(\\d{1,2})[-/.](\\d{1,2})[-/.](\\d{4})").find(clean)?.let {
            val a = it.groupValues[1].toInt()
            val b = it.groupValues[2].toInt()
            val yyyy = it.groupValues[3]
            val dayFirst = when {
                a > 12 -> true
                b > 12 -> false
                else -> preferDayFirst
            }
            return if (dayFirst) "$yyyy-${b.toString().padStart(2, '0')}-${a.toString().padStart(2, '0')}"
            else "$yyyy-${a.toString().padStart(2, '0')}-${b.toString().padStart(2, '0')}"
        }
        val digits = clean.filter { it.isDigit() }
        if (digits.length == 8) {
            return "${digits.substring(0, 4)}-${digits.substring(4, 6)}-${digits.substring(6, 8)}"
        }
        return clean
    }

    private fun normalizeSex(raw: String): String {
        val u = raw.trim().uppercase()
        return when {
            u.startsWith("M") || u == "男" || u == "1" -> "M"
            u.startsWith("F") || u == "女" || u == "2" -> "F"
            else -> "X"
        }
    }

    private fun isDateInPast(isoDate: String): Boolean {
        if (!Regex("\\d{4}-\\d{2}-\\d{2}").matches(isoDate)) return false
        val y = isoDate.substring(0, 4).toIntOrNull() ?: return false
        val m = isoDate.substring(5, 7).toIntOrNull() ?: return false
        val d = isoDate.substring(8, 10).toIntOrNull() ?: return false
        val cal = Calendar.getInstance()
        val cy = cal.get(Calendar.YEAR)
        val cm = cal.get(Calendar.MONTH) + 1
        val cd = cal.get(Calendar.DAY_OF_MONTH)
        if (y != cy) return y < cy
        if (m != cm) return m < cm
        return d < cd
    }
}
