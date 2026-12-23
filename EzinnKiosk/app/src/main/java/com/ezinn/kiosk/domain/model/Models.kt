package com.ezinn.kiosk.domain.model

enum class KioskCurrency(val code: String, val symbol: String, val displayName: String) {
    USD("USD", "$", "US Dollar (USD)"),
    EUR("EUR", "€", "Euro (EUR)");

    fun formatCents(cents: Long): String {
        val negative = cents < 0
        val abs = kotlin.math.abs(cents)
        val major = abs / 100
        val minor = abs % 100
        val sign = if (negative) "-" else ""
        return if (minor == 0L) "$sign$symbol$major.00" else "$sign$symbol$major.${minor.toString().padStart(2, '0')}"
    }
}

enum class DeviceType(val label: String) {
    KR160_ID_SCANNER("ID & Passport Scanner (KR160)"),
    K750_CARD_DISPENSER("Room Key Dispenser (TTCE-K750-L)"),
    T603_NFC_READER("Contactless NFC Reader (T-603)"),
    ITL_CASH_MODULE("Cash Acceptor & Recycler (ITL Spectral)"),
    MASUNG_PRINTER("80mm Receipt Printer (Masung)"),
    QR_SCANNER("QR Code Reader (Reserved Slot)"),
    CAMERA_HELP("Dual-Lens Camera & Audio (Reserved)")
}

enum class DeviceHealthState {
    DISCONNECTED,
    INITIALIZING,
    READY,
    BUSY,
    WARNING,
    FAULTED,
    SIMULATED
}

data class DeviceStatusSnapshot(
    val device: DeviceType,
    val state: DeviceHealthState,
    val detail: String,
    val secondaryFlag: String = "",
    val lastUpdatedMs: Long = System.currentTimeMillis()
)

data class PreflightReport(
    val checkInAllowed: Boolean,
    val extendStayAllowed: Boolean,
    val checkOutAllowed: Boolean,
    val cashAllowed: Boolean,
    val digitalReceiptOnly: Boolean,
    val warnings: List<String>,
    val blockers: List<String>
)

data class DenominationStock(
    val currency: KioskCurrency,
    val valueCents: Long,
    val recyclerCount: Int,
    val cashboxCount: Int,
    val routeToRecycler: Boolean = true,
    val allowedByConfig: Boolean = true
) {
    val label: String get() = currency.formatCents(valueCents)
}

data class RoomTypeInfo(
    val typeId: String,
    val code: String,
    val name: String,
    val subtitle: String,
    val maxGuests: Int,
    val bedSummary: String,
    val amenities: List<String>,
    val rateUsdCents: Long,
    val rateEurCents: Long,
    val depositUsdCents: Long,
    val depositEurCents: Long,
    val availableCount: Int
) {
    fun rateFor(currency: KioskCurrency): Long =
        if (currency == KioskCurrency.USD) rateUsdCents else rateEurCents

    fun depositFor(currency: KioskCurrency): Long =
        if (currency == KioskCurrency.USD) depositUsdCents else depositEurCents
}

enum class RoomStatus { AVAILABLE, OCCUPIED, DIRTY, MAINTENANCE }

data class RoomInfo(
    val roomNumber: String,
    val typeId: String,
    val floor: Int,
    val wingLabel: String = "Main Wing",
    val rateUsdCents: Long = 0L,
    val rateEurCents: Long = 0L,
    val status: RoomStatus,
    val isLockedByAnother: Boolean = false,
    val roomAccessKey: String = ""
) {
    fun rateFor(currency: KioskCurrency): Long =
        if (currency == KioskCurrency.USD) rateUsdCents else rateEurCents
}

enum class IdDocumentType { PASSPORT, DRIVING_LICENSE, NATIONAL_ID }

data class ScannedIdData(
    val documentType: IdDocumentType,
    val fullName: String,
    val firstName: String,
    val lastName: String,
    val documentNumber: String,
    val nationality: String,
    val dateOfBirth: String,
    val expiryDate: String,
    val sex: String,
    val mrzCheckPassed: Boolean,
    val isExpired: Boolean,
    val rawMrzOrPayload: String,
    val validationNote: String,
    val scannedImagePath: String? = null,
    val documentTitle: String = "",
    val extractedFields: Map<String, String> = emptyMap()
)

data class GuestProfile(
    val guestId: String,
    val fullName: String,
    val documentType: IdDocumentType,
    val documentNumber: String,
    val nationality: String,
    val dateOfBirth: String,
    val expiryDate: String,
    val phone: String,
    val email: String,
    val mrzVerified: Boolean
)

enum class BookingStatus { CONFIRMED, CHECKED_IN, CHECKED_OUT, CANCELLED }

data class FolioLine(
    val itemId: String,
    val category: String,
    val description: String,
    val currency: KioskCurrency,
    val amountCents: Long,
    val createdAtMs: Long
)

data class StaySummary(
    val bookingId: String,
    val confirmationCode: String,
    val guest: GuestProfile,
    val roomNumber: String,
    val roomTypeName: String,
    val status: BookingStatus,
    val currency: KioskCurrency,
    val nightlyRateCents: Long,
    val nights: Int,
    val checkInEpochMs: Long,
    val checkOutEpochMs: Long,
    val depositRequiredCents: Long,
    val depositCollected: Boolean,
    val depositRefunded: Boolean,
    val totalChargesCents: Long,
    val totalPaidCents: Long,
    val balanceDueCents: Long,
    val activeCardUid: String?,
    val keySeq: Int,
    val folioLines: List<FolioLine>,
    val roomAccessKey: String = ""
) {
    /**
     * At check-out, if deposit was collected and not yet refunded, net settlement deducts the refundable deposit.
     * Positive = guest owes money. Negative = guest gets a cash deposit refund.
     */
    val checkoutNetSettlementCents: Long
        get() {
            val refundableDeposit = if (depositCollected && !depositRefunded) depositRequiredCents else 0L
            return balanceDueCents - refundableDeposit
        }
}

data class CardVerificationResult(
    val valid: Boolean,
    val cardUid: String,
    val bookingId: String?,
    val roomNumber: String?,
    val keySeq: Int,
    val validUntilEpochMs: Long,
    val status: String,
    val reason: String,
    val roomAccessKey: String = ""
)

data class ExtendStayResult(
    val updatedStay: StaySummary,
    val requiresPhysicalCardReencode: Boolean,
    val newKeySeq: Int
)

data class CashPaymentResult(
    val success: Boolean,
    val txId: String,
    val currency: KioskCurrency,
    val amountDueCents: Long,
    val insertedCents: Long,
    val changeTargetCents: Long,
    val changeDispensedCents: Long,
    val refundTargetCents: Long,
    val refundDispensedCents: Long,
    val escrowVoucherCode: String? = null,
    val failureReason: String? = null
)

data class ReceiptPayload(
    val jobId: String,
    val txId: String,
    val receiptType: String,
    val hotelName: String,
    val kioskId: String,
    val bookingCode: String,
    val guestName: String,
    val roomNumber: String,
    val currency: KioskCurrency,
    val lines: List<Pair<String, String>>,
    val totalPaidCents: Long,
    val changeOrRefundCents: Long,
    val escrowVoucherCode: String? = null,
    val safetyKeywords: List<String> = listOf("EZINN-VERIFIED", "SECURE-TX"),
    val qrPayload: String,
    val timestampMs: Long = System.currentTimeMillis()
)
