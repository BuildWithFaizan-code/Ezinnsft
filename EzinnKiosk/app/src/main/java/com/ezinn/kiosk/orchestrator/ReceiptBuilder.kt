package com.ezinn.kiosk.orchestrator

import com.ezinn.kiosk.data.local.entities.ReceiptJobEntity
import com.ezinn.kiosk.domain.model.KioskCurrency
import com.ezinn.kiosk.domain.model.ReceiptPayload
import com.ezinn.kiosk.domain.model.StaySummary
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

object ReceiptBuilder {
    private val dtFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)

    fun buildStayReceipt(
        receiptType: String,
        kioskId: String,
        txId: String,
        stay: StaySummary,
        paidNowCents: Long,
        changeOrRefundCents: Long,
        escrowVoucherCode: String? = null
    ): ReceiptPayload {
        val cur = stay.currency
        val keyCode = stay.roomAccessKey.ifBlank { stay.confirmationCode }
        val lines = mutableListOf<Pair<String, String>>(
            "KEY CODE" to keyCode,
            "Room" to "${stay.roomNumber} (${stay.roomTypeName})",
            "Guest" to stay.guest.fullName,
            "Document #" to "${stay.guest.documentType.name.take(4)} ${stay.guest.documentNumber}"
        )
        lines.addAll(
            listOf(
                "Room Rate/Night" to cur.formatCents(stay.nightlyRateCents),
                "Nights" to "${stay.nights}",
                "Check-out" to dtFmt.format(Date(stay.checkOutEpochMs)),
                "Total Charges" to cur.formatCents(stay.totalChargesCents),
                "Total Paid" to cur.formatCents(stay.totalPaidCents)
            )
        )
        if (stay.depositCollected) {
            val depLabel = if (stay.depositRefunded) "Refunded" else "Held"
            lines.add("Cash Deposit" to "${cur.formatCents(stay.depositRequiredCents)} ($depLabel)")
        }
        if (paidNowCents > 0L) {
            lines.add("Cash Tendered" to cur.formatCents(paidNowCents))
        }
        if (changeOrRefundCents > 0L) {
            val lbl = if (receiptType == "CHECK_OUT") "Cash Refunded" else "Change Returned"
            lines.add(lbl to cur.formatCents(changeOrRefundCents))
        }
        if (!escrowVoucherCode.isNullOrBlank()) {
            lines.add("ESCROW VOUCHER" to escrowVoucherCode)
        }

        // Reserved extensible safety keyword tokens for receipt-linked verification & security functions
        val safetyKeywords = listOf(
            "KW:EZINN-$receiptType",
            "KW:TX-${txId.takeLast(6)}",
            "KW:RM-${stay.roomNumber}"
        ) + if (!escrowVoucherCode.isNullOrBlank()) listOf("KW:ESCROW-$escrowVoucherCode") else emptyList()

        val qrPayload = "EZINN|$keyCode|$txId|${stay.roomNumber}|${cur.code}"
        return ReceiptPayload(
            jobId = "RCP-${UUID.randomUUID().toString().take(8).uppercase()}",
            txId = txId,
            receiptType = receiptType,
            hotelName = "EZINN GRAND CONCIERGE",
            kioskId = kioskId,
            bookingCode = keyCode,
            guestName = stay.guest.fullName,
            roomNumber = stay.roomNumber,
            currency = cur,
            lines = lines,
            totalPaidCents = paidNowCents,
            changeOrRefundCents = changeOrRefundCents,
            escrowVoucherCode = escrowVoucherCode,
            safetyKeywords = safetyKeywords,
            qrPayload = qrPayload
        )
    }

    fun format80mmHeader(p: ReceiptPayload, subtitle: String): String {
        val keyCode = p.bookingCode.trim()
        return buildString {
            appendLine(p.hotelName)
            appendLine(subtitle)
            if (keyCode.isNotBlank()) {
                appendLine("================")
                appendLine("KEY CODE: $keyCode")
                append("================")
            }
        }.trimEnd()
    }

    fun format80mmBody(p: ReceiptPayload): String {
        val sb = StringBuilder()
        sb.appendLine("================================")
        sb.appendLine("Type: ${p.receiptType}   Kiosk: ${p.kioskId}")
        sb.appendLine("Date: ${dtFmt.format(Date(p.timestampMs))}")
        sb.appendLine("TX  : ${p.txId}")
        sb.appendLine("--------------------------------")
        for ((k, v) in p.lines) {
            val left = k.take(16).padEnd(16)
            val right = v.take(15).padStart(15)
            sb.appendLine("$left $right")
        }
        sb.appendLine("--------------------------------")
        if (!p.escrowVoucherCode.isNullOrBlank()) {
            sb.appendLine("!! PRESENT AT FRONT DESK FOR !!")
            sb.appendLine("!! IMMEDIATE CASH SETTLEMENT !!")
            sb.appendLine("CODE: ${p.escrowVoucherCode}")
            sb.appendLine("--------------------------------")
        }
        sb.appendLine("VERIFY: ${p.safetyKeywords.joinToString(" ")}")
        sb.appendLine("Thank you for staying with EZinn")
        return sb.toString()
    }

    fun toEntity(p: ReceiptPayload, status: String, digitalContact: String? = null): ReceiptJobEntity {
        val payloadJson = JSONObject().apply {
            put("title", p.hotelName)
            put("bookingCode", p.bookingCode)
            put("guest", p.guestName)
            put("room", p.roomNumber)
            put("currency", p.currency.code)
        }.toString()
        val kwJson = JSONArray(p.safetyKeywords).toString()
        return ReceiptJobEntity(
            jobId = p.jobId,
            txId = p.txId,
            receiptType = p.receiptType,
            bookingCode = p.bookingCode,
            payloadJson = payloadJson,
            safetyKeywordsJson = kwJson,
            qrPayload = p.qrPayload,
            status = status,
            digitalContact = digitalContact,
            attempts = 1,
            createdAtEpochMs = p.timestampMs
        )
    }
}
