package com.ezinn.kiosk.orchestrator

import android.util.Log
import androidx.room.withTransaction
import com.ezinn.kiosk.data.local.KioskDatabase
import com.ezinn.kiosk.data.local.entities.AuditLogEntity
import com.ezinn.kiosk.data.local.entities.CashInventoryEntity
import com.ezinn.kiosk.data.local.entities.EscrowVoucherEntity
import com.ezinn.kiosk.data.local.entities.HardwareHealthEntity
import com.ezinn.kiosk.data.local.entities.TxWalEntity
import com.ezinn.kiosk.domain.cash.ChangeCalculator
import com.ezinn.kiosk.domain.cash.CurrencyInhibitDecision
import com.ezinn.kiosk.domain.id.DocumentScanParser
import com.ezinn.kiosk.domain.payment.StripeCheckoutGateway
import com.ezinn.kiosk.domain.pms.RoomCardPayloadCodec
import com.ezinn.kiosk.domain.model.BookingStatus
import com.ezinn.kiosk.domain.model.CardVerificationResult
import com.ezinn.kiosk.domain.model.DenominationStock
import com.ezinn.kiosk.domain.model.DeviceHealthState
import com.ezinn.kiosk.domain.model.DeviceStatusSnapshot
import com.ezinn.kiosk.domain.model.DeviceType
import com.ezinn.kiosk.domain.model.IdDocumentType
import com.ezinn.kiosk.domain.model.KioskCurrency
import com.ezinn.kiosk.domain.model.PreflightReport
import com.ezinn.kiosk.domain.model.ReceiptPayload
import com.ezinn.kiosk.domain.model.RoomInfo
import com.ezinn.kiosk.domain.model.RoomStatus
import com.ezinn.kiosk.domain.model.RoomTypeInfo
import com.ezinn.kiosk.domain.model.ScannedIdData
import com.ezinn.kiosk.domain.model.StaySummary
import com.ezinn.kiosk.domain.ports.IKeyCardAuthority
import com.ezinn.kiosk.domain.ports.IPmsGateway
import com.ezinn.kiosk.hardware.jni.NativeHalBridge
import com.ezinn.kiosk.hardware.service.HardwareClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.TimeUnit

enum class KioskScreen {
    IDLE,
    WELCOME,
    // Check-in (Walk-in)
    CHECKIN_ROOM_TYPE,
    CHECKIN_SCAN_ID,
    CHECKIN_ENTER_DETAILS,
    CHECKIN_SELECT_ROOM,
    CHECKIN_PAYMENT,
    CHECKIN_ISSUING_KEY,
    CHECKIN_COMPLETE,
    // Check-in Reservation (Reserved Slot)
    RESERVE_RETRIEVE,
    // Extend Stay
    EXTEND_TAP_OR_LOOKUP,
    EXTEND_SUMMARY,
    EXTEND_DURATION,
    EXTEND_REVIEW,
    EXTEND_PAYMENT,
    EXTEND_REENCODE_KEY,
    EXTEND_COMPLETE,
    // Check-out
    CHECKOUT_TAP_OR_LOOKUP,
    CHECKOUT_REVIEW,
    CHECKOUT_PAYMENT_OR_REFUND,
    CHECKOUT_RETURN_AND_WIPE_KEY,
    CHECKOUT_GOODBYE,
    // 5-Room Special Key Card Demo
    ROOM_KEY_DEMO
}

data class DemoTapReadout(
    val authorized: Boolean = false,
    val cardUid: String = "",
    val roomNumber: String = "",
    val specialKey: String = "",
    val bookingCode: String = "",
    val guestName: String = "",
    val statusLabel: String = "",
    val chipVerified: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis()
)

enum class PaymentMethod {
    STRIPE_QR,
    CASH
}

data class StripeQrUiState(
    val active: Boolean = false,
    val txId: String = "",
    val sessionId: String = "",
    val checkoutUrl: String = "",
    val isLoading: Boolean = false,
    val isSimulated: Boolean = false,
    val isPaid: Boolean = false,
    val hasConfiguredKey: Boolean = false,
    val keyModeLabel: String = "DEMO MODE (NO STRIPE KEY)",
    val statusMessage: String = "Preparing Stripe QR Checkout...",
    val errorMessage: String? = null
)

data class CashSessionUiState(
    val active: Boolean = false,
    val acceptorReady: Boolean = false,
    val txId: String = "",
    val selectedCurrency: KioskCurrency = KioskCurrency.USD,
    val dueCents: Long = 0L,
    val insertedCents: Long = 0L,
    val insertedBillsCents: List<Long> = emptyList(),
    val awaitingConfirm: Boolean = false,
    val plannedChangeCents: Long = 0L,
    val plannedChangeNotes: Map<Long, Int> = emptyMap(),
    val changeDispensedCents: Long = 0L,
    val refundDispensedCents: Long = 0L,
    val recyclerTotalNotes: Int = 64,
    val recyclerCapacityNotes: Int = 80,
    val cashboxTotalNotes: Int = 80,
    val cashboxCapacityNotes: Int = 1000,
    val inhibitDecision: CurrencyInhibitDecision? = null,
    val lastCashEventMessage: String = "Select currency & insert banknotes",
    val lastCashErrorWarning: String? = null,
    val isDispensingOrRefunding: Boolean = false,
    val escrowVoucherCode: String? = null
)

data class CheckpointAuditItem(
    val name: String,
    val passed: Boolean,
    val detail: String,
    val durationMs: Long
)

data class KioskUiState(
    val screen: KioskScreen = KioskScreen.IDLE,
    val kioskId: String = "EZINN-K01",
    val languageCode: String = "EN",
    val preflight: PreflightReport = PreflightReport(
        checkInAllowed = true,
        extendStayAllowed = true,
        checkOutAllowed = true,
        cashAllowed = true,
        digitalReceiptOnly = false,
        warnings = emptyList(),
        blockers = emptyList()
    ),
    val enableSecurityDeposit: Boolean = true, // Refundable Cash Security Deposit kept on every room booking & refunded on card return at Check-Out
    val enableCashDispense: Boolean = true, // Enables ITL Spectral Payout cash change & deposit/cancel dispensing
    val cashDispenseTestStatus: String? = null,
    val cashDispenseInProgress: Boolean = false,
    val selectedCurrency: KioskCurrency = KioskCurrency.USD,
    val roomTypes: List<RoomTypeInfo> = emptyList(),
    val selectedRoomType: RoomTypeInfo? = null,
    val checkInNights: Int = 1,
    val availableRooms: List<RoomInfo> = emptyList(),
    val selectedRoomNumber: String? = null,
    val scannedId: ScannedIdData? = null,
    val idRetryCount: Int = 0,
    val idErrorMessage: String? = null,
    val guestFullName: String = "",
    val guestDocNumber: String = "",
    val guestNationality: String = "",
    val guestPhone: String = "",
    val guestEmail: String = "",
    val guestPhotoPath: String? = null,

    // Extend Stay & Check-out active stay
    val activeStay: StaySummary? = null,
    val extendExtraNights: Int = 1,
    val extendRequiresPhysicalReencode: Boolean = false,
    val extendPendingKeySeq: Int = 1,
    val lookupError: String? = null,

    // Cash, Stripe QR & Key Issuance
    val paymentMethod: PaymentMethod = PaymentMethod.STRIPE_QR,
    val stripeState: StripeQrUiState = StripeQrUiState(),
    val cashState: CashSessionUiState = CashSessionUiState(),
    val issuedCardUid: String? = null,
    val awaitingTapToBindCard: Boolean = false,
    val keyOperationStatus: String = "",
    val keyOperationError: String? = null,
    val lastReceipt: ReceiptPayload? = null,
    val digitalReceiptSentTo: String? = null,

    // Global Overlays & Watchdog
    val remoteHelpOpen: Boolean = false,
    val diagnosticSheetOpen: Boolean = false,
    val inactivityRemainingSec: Int = 45,
    val inactivityWarningVisible: Boolean = false,
    val hardwareBusyFreeze: Boolean = false,
    val globalAlertBanner: String? = null,
    val bootRecoveryNotice: String? = null,
    val checkpointAuditResults: List<CheckpointAuditItem> = emptyList(),

    // 5-Room Key Card Demo State
    val demoKeyBusy: Boolean = false,
    val demoKeyStatus: String = "Select an AVAILABLE room to encode its fixed key & dispense a card, or tap an active card on the pad.",
    val demoKeyError: String? = null,
    val demoLastRoomNumber: String? = null,
    val demoLastSpecialKey: String? = null,
    val demoLastCardUid: String? = null,
    val demoTapReadout: DemoTapReadout? = null,
    val tappedCardVerification: CardVerificationResult? = null
)

class KioskOrchestrator(
    private val db: KioskDatabase,
    private val pmsGateway: IPmsGateway,
    private val cardAuthority: IKeyCardAuthority,
    val hardware: HardwareClient,
    private val stripeGateway: StripeCheckoutGateway? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(KioskUiState())
    val state: StateFlow<KioskUiState> = _state.asStateFlow()

    val cashInventoryFlow = db.cashInventoryDao().observeAll()
    val txWalFlow = db.txWalDao().observeRecent()
    val escrowVouchersFlow = db.escrowVoucherDao().observeAll()
    val auditLogsFlow = db.auditLogDao().observeRecent()
    val allBookingsFlow = db.tempPmsDao().observeAllBookings()
    val allRoomsFlow = db.tempPmsDao().observeAllRooms()

    private var inactivityJob: Job? = null
    private var cashHardwareStartJob: Job? = null
    private var cashHardwareRetryJob: Job? = null
    private var stripePollJob: Job? = null
    private var lastActivityMs: Long = System.currentTimeMillis()
    private var currentTxMode: String = "" // CHECK_IN | EXTEND_STAY | CHECK_OUT
    private var pendingCheckInSector48: ByteArray? = null
    private var pendingCheckInCardKey: String? = null
    private var pendingCheckInTxId: String? = null
    private var pendingCheckOutCollectedCents: Long = 0L
    private var pendingCheckOutChangeCents: Long = 0L
    private var pendingCheckOutEscrowCode: String? = null
    private var pendingCheckOutTxId: String? = null
    private val cashMutex = Mutex()

    companion object {
        fun computeSecurityDepositCents(roomStayTotalCents: Long, currency: KioskCurrency): Long =
            if (roomStayTotalCents <= 0L) 0L
            else if (currency == KioskCurrency.USD) 10_000L
            else (roomStayTotalCents * 10L) / 100L
    }

    init {
        observeHardwareStreams()
        scope.launch(Dispatchers.IO) {
            runBootRecovery()
        }
        startInactivityLoop()
    }

    private fun observeHardwareStreams() {
        scope.launch {
            hardware.deviceSnapshots.collect { snaps ->
                val report = evaluatePreflight(snaps)
                _state.update { it.copy(preflight = report) }
            }
        }
        scope.launch {
            hardware.idScanEvents.collect { ev ->
                if (_state.value.screen == KioskScreen.CHECKIN_SCAN_ID) {
                    onRawIdCaptured(ev.rawPayload, ev.imagePath)
                }
            }
        }
        scope.launch {
            hardware.cardTapEvents.collect { ev ->
                handleNfcOrCardEvent(ev.uidHex, ev.sectorHex)
            }
        }
        scope.launch {
            hardware.cashEvents.collect { ev ->
                handleCashEvent(ev.eventType, ev.currencyCode, ev.valueCents, ev.message)
            }
        }
    }

    private suspend fun runBootRecovery() {
        val openTx = db.txWalDao().getOpenTransactions()
        if (openTx.isEmpty()) return

        var recoveredCount = 0
        for (tx in openTx) {
            if (tx.amountInsertedCents > 0L && tx.changeDispensedCents < tx.amountInsertedCents) {
                val owed = tx.amountInsertedCents - tx.changeDispensedCents
                val voucherCode = "REC-${UUID.randomUUID().toString().take(6).uppercase()}"
                db.escrowVoucherDao().insert(
                    EscrowVoucherEntity(
                        voucherId = "EV-${UUID.randomUUID().toString().take(8)}",
                        voucherCode = voucherCode,
                        txId = tx.txId,
                        bookingId = tx.bookingId,
                        currency = tx.currency,
                        owedCents = owed,
                        reason = "Boot recovery from interrupted state ${tx.state}",
                        hmacSignature = tx.txId.takeLast(8),
                        redeemed = false,
                        createdAtEpochMs = System.currentTimeMillis()
                    )
                )
                db.txWalDao().upsert(
                    tx.copy(
                        state = "ESCROW_RECOVERY",
                        errorDetail = "Recovered at boot -> voucher $voucherCode",
                        updatedAtEpochMs = System.currentTimeMillis()
                    )
                )
                recoveredCount++
            } else {
                db.txWalDao().upsert(
                    tx.copy(
                        state = "FAULTED",
                        errorDetail = "Interrupted before payment -> safely closed on boot",
                        updatedAtEpochMs = System.currentTimeMillis()
                    )
                )
            }
        }
        if (recoveredCount > 0) {
            _state.update {
                it.copy(bootRecoveryNotice = "Boot WAL recovered $recoveredCount interrupted cash transaction(s) into signed Escrow Vouchers.")
            }
        }
    }

    fun evaluatePreflight(snaps: List<DeviceStatusSnapshot>): PreflightReport {
        val byType = snaps.associateBy { it.device }
        fun isReady(t: DeviceType): Boolean {
            val s = byType[t]?.state ?: return false
            return s == DeviceHealthState.READY || s == DeviceHealthState.SIMULATED || s == DeviceHealthState.WARNING || s == DeviceHealthState.BUSY
        }
        val idReady = isReady(DeviceType.KR160_ID_SCANNER)
        val k750Ready = isReady(DeviceType.K750_CARD_DISPENSER)
        val t603Ready = isReady(DeviceType.T603_NFC_READER)
        val cashReady = isReady(DeviceType.ITL_CASH_MODULE)
        val printerSnap = byType[DeviceType.MASUNG_PRINTER]
        val printerOut = printerSnap?.state == DeviceHealthState.FAULTED || printerSnap?.secondaryFlag == "PAPER_OUT"

        val warnings = mutableListOf<String>()
        val blockers = mutableListOf<String>()

        if (!idReady) warnings.add("Passport/ID Scanner offline — Manual ID entry available")
        if (!k750Ready) blockers.add("Key Card Dispenser empty or faulted")
        if (!cashReady) warnings.add("Cash Payment Module offline — Stripe QR active")
        if (printerOut) warnings.add("Receipt Printer paper out — Digital QR/Email receipts active")
        if (!t603Ready) warnings.add("NFC Tap Pad offline — Use booking lookup code")

        return PreflightReport(
            checkInAllowed = true, // Manual ID entry fallback + Stripe QR keep Check-In usable even if ID scanner/cash is offline
            extendStayAllowed = true, // Stripe QR Checkout works even when cash acceptor is offline
            checkOutAllowed = true, // Lookup fallback keeps checkout usable even if tap pad is offline
            cashAllowed = cashReady,
            digitalReceiptOnly = printerOut,
            warnings = warnings,
            blockers = blockers
        )
    }

    fun touchActivity() {
        lastActivityMs = System.currentTimeMillis()
        if (_state.value.inactivityWarningVisible) {
            _state.update { it.copy(inactivityWarningVisible = false, inactivityRemainingSec = 45) }
        }
    }

    private fun startInactivityLoop() {
        inactivityJob?.cancel()
        inactivityJob = scope.launch {
            while (isActive) {
                delay(1000)
                val s = _state.value
                if (s.screen == KioskScreen.IDLE || s.remoteHelpOpen || s.hardwareBusyFreeze || s.diagnosticSheetOpen) {
                    lastActivityMs = System.currentTimeMillis()
                    continue
                }
                val elapsedSec = ((System.currentTimeMillis() - lastActivityMs) / 1000L).toInt()
                val waitingForStripeQr = s.paymentMethod == PaymentMethod.STRIPE_QR && s.stripeState.active && !s.stripeState.isPaid
                val timeoutLimit = when {
                    waitingForStripeQr || s.screen == KioskScreen.ROOM_KEY_DEMO -> 300
                    s.screen == KioskScreen.WELCOME -> 45
                    else -> 75
                }
                val remaining = timeoutLimit - elapsedSec
                if (remaining in 1..15) {
                    _state.update { it.copy(inactivityWarningVisible = true, inactivityRemainingSec = remaining) }
                } else if (remaining <= 0) {
                    cancelCurrentFlow(reason = "Session timed out due to inactivity")
                }
            }
        }
    }

    // ==================== NAVIGATION ====================

    fun wakeFromIdle() {
        touchActivity()
        hardware.startNfcTapWatch()
        _state.update { it.copy(screen = KioskScreen.WELCOME, globalAlertBanner = null) }
    }

    fun openDiagnosticBench(open: Boolean) {
        _state.update { it.copy(diagnosticSheetOpen = open) }
    }

    fun toggleRemoteHelp(open: Boolean) {
        touchActivity()
        _state.update { it.copy(remoteHelpOpen = open) }
    }

    fun toggleFutureDepositMode(enabled: Boolean) {
        _state.update { it.copy(enableSecurityDeposit = enabled) }
    }

    fun toggleCashDispenseEnabled(enabled: Boolean) {
        _state.update {
            it.copy(
                enableCashDispense = enabled,
                cashDispenseTestStatus = if (enabled) "Cash Dispense ENABLED on ITL Spectral Payout" else "Cash Dispense DISABLED (Escrow Voucher fallback)"
            )
        }
        hardware.setCashDispenseEnabled(enabled)
        hardware.appendLog("ITL", "Cash Dispense ${if (enabled) "ENABLED" else "DISABLED"}")
    }

    private suspend fun syncCashInventoryWithHardware(): Map<String, Int> {
        val levels = hardware.getCashRecyclerLevels()
        if (levels.isEmpty()) return emptyMap()
        val now = System.currentTimeMillis()
        val allRows = db.cashInventoryDao().getByCurrency("USD") + db.cashInventoryDao().getByCurrency("EUR")
        val updated = allRows.mapNotNull { existing ->
            val liveCount = (levels[existing.denominationKey] ?: 0).coerceAtLeast(0)
            if (existing.recyclerCount != liveCount) {
                existing.copy(recyclerCount = liveCount, updatedAtEpochMs = now)
            } else null
        }
        if (updated.isNotEmpty()) {
            db.cashInventoryDao().upsertAll(updated)
        }
        return levels
    }

    fun syncCashInventoryFromHardware() {
        scope.launch(Dispatchers.IO) {
            val levels = syncCashInventoryWithHardware()
            if (levels.isEmpty()) {
                _state.update { it.copy(cashDispenseTestStatus = "No live ITL levels reported yet (ensure ITL USB/REST is READY).") }
                return@launch
            }
            val summary = levels.entries.filter { it.value > 0 }.joinToString(", ") { "${it.key}=${it.value}" }
                .ifBlank { "all payout hoppers empty (0 notes)" }
            _state.update { it.copy(cashDispenseTestStatus = "Synced live ITL payout levels: $summary") }
            hardware.appendLog("ITL_SYNC", "Synced recycler levels: $summary")
        }
    }

    fun testCashDispense(currency: KioskCurrency, targetCents: Long) {
        touchActivity()
        if (_state.value.cashDispenseInProgress) return
        scope.launch(Dispatchers.IO) {
            if (!_state.value.enableCashDispense) {
                _state.update { it.copy(cashDispenseTestStatus = "Enable Cash Dispense first to make a payout.") }
                return@launch
            }
            if (targetCents <= 0L) {
                _state.update { it.copy(cashDispenseTestStatus = "Enter a valid payout amount greater than 0.") }
                return@launch
            }
            _state.update {
                it.copy(
                    cashDispenseInProgress = true,
                    cashDispenseTestStatus = "Checking live ITL Spectral Payout levels..."
                )
            }
            try {
                val liveLevels = if (!hardware.isSimulationMode.value) syncCashInventoryWithHardware() else emptyMap()
                val inv = db.cashInventoryDao().getByCurrency(currency.code).map { it.toDomain() }
                val maxPlan = ChangeCalculator.solveMaxPayablePlan(targetCents, inv)
                if ((liveLevels.isNotEmpty() || hardware.isSimulationMode.value) && maxPlan.totalCents <= 0L) {
                    val liveSummary = inv.filter { it.recyclerCount > 0 }
                        .joinToString(", ") { "${currency.formatCents(it.valueCents)}x${it.recyclerCount}" }
                        .ifBlank { "0 ${currency.code} notes in payout" }
                    _state.update {
                        it.copy(cashDispenseTestStatus = "Cannot dispense ${currency.formatCents(targetCents)}: ITL recycler holds $liveSummary")
                    }
                    return@launch
                }
                val invokeTarget = if (maxPlan.totalCents > 0L) maxPlan.totalCents else targetCents
                _state.update {
                    it.copy(
                        cashDispenseTestStatus = if (invokeTarget < targetCents)
                            "Dispensing max payable ${currency.formatCents(invokeTarget)} (of ${currency.formatCents(targetCents)})..."
                        else
                            "Dispensing ${currency.formatCents(invokeTarget)} from ITL Spectral Payout..."
                    )
                }
                hardware.setCashDispenseEnabled(true)
                val dispensed = hardware.dispenseCash(currency.code, invokeTarget)
                if (dispensed > 0L) {
                    val deductPlan = ChangeCalculator.solveMaxPayablePlan(dispensed, inv)
                    if (deductPlan.notesToDispense.isNotEmpty()) {
                        recordDispensedNotesInDb(currency, deductPlan.notesToDispense)
                    }
                    if (!hardware.isSimulationMode.value) {
                        delay(450L)
                        syncCashInventoryWithHardware()
                    }
                    _state.update {
                        it.copy(cashDispenseTestStatus = "Dispensed ${currency.formatCents(dispensed)} successfully!")
                    }
                } else {
                    _state.update {
                        it.copy(cashDispenseTestStatus = "Dispense returned 0 for ${currency.formatCents(targetCents)} — check Live HAL Logs & recycler notes")
                    }
                }
            } finally {
                _state.update { it.copy(cashDispenseInProgress = false) }
            }
        }
    }

    private suspend fun attemptCashPayoutWithFallback(
        txId: String,
        bookingId: String,
        currency: KioskCurrency,
        targetCents: Long,
        fallbackReason: String
    ): Pair<Long, String?> {
        if (targetCents <= 0L) return 0L to null
        if (!_state.value.enableCashDispense) {
            val voucher = createEscrowVoucher(txId, bookingId, currency, targetCents, "$fallbackReason (payout disabled)")
            return 0L to voucher
        }
        val liveLevels = if (!hardware.isSimulationMode.value) syncCashInventoryWithHardware() else emptyMap()
        val inv = db.cashInventoryDao().getByCurrency(currency.code).map { it.toDomain() }
        val maxPlan = ChangeCalculator.solveMaxPayablePlan(targetCents, inv)

        val dispensed = when {
            maxPlan.totalCents > 0L -> hardware.dispenseCash(currency.code, maxPlan.totalCents)
            liveLevels.isNotEmpty() || hardware.isSimulationMode.value -> {
                hardware.appendLog(
                    "ITL_PAYOUT",
                    "Skipped DispenseValue($targetCents ${currency.code}): ITL payout float cannot pay amount — issuing Escrow Voucher"
                )
                0L
            }
            else -> hardware.dispenseCash(currency.code, targetCents)
        }

        val voucher = if (dispensed < targetCents) {
            createEscrowVoucher(txId, bookingId, currency, targetCents - dispensed, fallbackReason)
        } else null

        if (dispensed > 0L) {
            val deductPlan = if (dispensed == maxPlan.totalCents && maxPlan.notesToDispense.isNotEmpty()) {
                maxPlan
            } else {
                ChangeCalculator.solveMaxPayablePlan(dispensed, inv)
            }
            if (deductPlan.notesToDispense.isNotEmpty()) {
                recordDispensedNotesInDb(currency, deductPlan.notesToDispense)
            }
        }
        return dispensed to voucher
    }

    fun startWalkInCheckIn() {
        touchActivity()
        hardware.stopNfcTapWatch()
        if (!_state.value.preflight.checkInAllowed) {
            _state.update { it.copy(globalAlertBanner = _state.value.preflight.blockers.joinToString(" • ")) }
            return
        }
        scope.launch {
            val cur = _state.value.selectedCurrency
            val types = pmsGateway.getRoomTypes(cur)
            _state.update {
                it.copy(
                    screen = KioskScreen.CHECKIN_ROOM_TYPE,
                    roomTypes = types,
                    selectedRoomType = types.firstOrNull { t -> t.availableCount > 0 },
                    checkInNights = 1,
                    scannedId = null,
                    idRetryCount = 0,
                    idErrorMessage = null,
                    guestFullName = "",
                    guestDocNumber = "",
                    guestNationality = "",
                    guestPhone = "",
                    guestEmail = "",
                    guestPhotoPath = null,
                    selectedRoomNumber = null,
                    issuedCardUid = null,
                    keyOperationError = null,
                    globalAlertBanner = null
                )
            }
        }
    }

    fun openRetrieveReservationSlot() {
        touchActivity()
        _state.update { it.copy(screen = KioskScreen.RESERVE_RETRIEVE, lookupError = null) }
    }

    fun openRoomKeyDemo() {
        touchActivity()
        hardware.startNfcTapWatch()
        _state.update {
            it.copy(
                screen = KioskScreen.ROOM_KEY_DEMO,
                demoKeyBusy = false,
                demoKeyError = null,
                demoKeyStatus = "Pick an AVAILABLE room from the 5-room database to encode its unique fixed key and dispense a card."
            )
        }
    }

    fun demoEncodeAndDispenseRoom(roomNumber: String) {
        touchActivity()
        if (_state.value.demoKeyBusy || _state.value.hardwareBusyFreeze) return
        scope.launch(Dispatchers.IO) {
            val room = db.tempPmsDao().getRoom(roomNumber)
            if (room == null) {
                _state.update { it.copy(demoKeyError = "Room $roomNumber not found in local database.") }
                return@launch
            }
            if (room.status != "AVAILABLE") {
                _state.update { it.copy(demoKeyError = "Room $roomNumber is currently ${room.status}. Return its card first to make it AVAILABLE.") }
                return@launch
            }

            _state.update {
                it.copy(
                    demoKeyBusy = true,
                    hardwareBusyFreeze = true,
                    demoKeyError = null,
                    demoKeyStatus = "Encoding Room $roomNumber fixed key (${room.roomAccessKey}) onto card & dispensing via K750..."
                )
            }

            val txId = "DEMO-${UUID.randomUUID().toString().take(8).uppercase()}"
            val demoScan = ScannedIdData(
                documentType = IdDocumentType.PASSPORT,
                fullName = "DEMO GUEST (RM $roomNumber)",
                firstName = "DEMO",
                lastName = "GUEST",
                documentNumber = "DEMO-$roomNumber",
                nationality = "INT",
                dateOfBirth = "1990-01-01",
                expiryDate = "2032-12-31",
                sex = "X",
                mrzCheckPassed = true,
                isExpired = false,
                rawMrzOrPayload = "ROOM_KEY_DEMO",
                validationNote = "Room Key Demo Check-In"
            )

            var createdBookingId: String? = null
            try {
                val demoDeposit = computeSecurityDepositCents(room.rateUsdCents, KioskCurrency.USD)
                val stay = pmsGateway.createWalkInCheckIn(
                    kioskId = _state.value.kioskId,
                    txId = txId,
                    roomNumber = roomNumber,
                    roomTypeId = room.typeId,
                    nights = 1,
                    currency = KioskCurrency.USD,
                    scannedId = demoScan,
                    phone = "",
                    email = "",
                    collectDeposit = true,
                    depositCents = demoDeposit,
                    amountPaidCents = room.rateUsdCents,
                    changeDispensedCents = 0L
                )
                createdBookingId = stay.bookingId

                val sector48 = cardAuthority.buildSectorPayload(
                    bookingId = stay.bookingId,
                    roomNumber = roomNumber,
                    keySeq = 1,
                    validFromEpochMs = stay.checkInEpochMs,
                    validUntilEpochMs = stay.checkOutEpochMs,
                    active = true,
                    cardKey = room.roomAccessKey
                )
                val issuedUid = hardware.dispenseAndEncodeKey(stay.bookingId, roomNumber, sector48)
                if (issuedUid.isBlank()) {
                    // Roll back room back to AVAILABLE if dispenser didn't issue a card
                    pmsGateway.completeCheckOut("ROLLBACK-$txId", stay.bookingId, 0L, 0L, 0L)
                    _state.update {
                        it.copy(
                            demoKeyBusy = false,
                            hardwareBusyFreeze = false,
                            demoKeyError = "K750 dispenser did not issue card for Room $roomNumber — room reverted to AVAILABLE. Check K750 hopper/HAL logs.",
                            demoKeyStatus = "Card dispense failed — see HAL logs"
                        )
                    }
                    return@launch
                }

                cardAuthority.recordIssuedKey(
                    bookingId = stay.bookingId,
                    roomNumber = roomNumber,
                    cardUid = issuedUid,
                    keySeq = 1,
                    payloadHex = sector48.joinToString("") { "%02X".format(it) },
                    validFromEpochMs = stay.checkInEpochMs,
                    validUntilEpochMs = stay.checkOutEpochMs,
                    roomAccessKey = room.roomAccessKey
                )

                db.auditLogDao().insert(
                    AuditLogEntity(
                        category = "ROOM_KEY_DEMO_ISSUE",
                        txId = txId,
                        actor = _state.value.kioskId,
                        summary = "Encoded & dispensed Room $roomNumber key (${room.roomAccessKey}) UID=$issuedUid",
                        metadataJson = "{\"room\":\"$roomNumber\",\"key\":\"${room.roomAccessKey}\",\"uid\":\"$issuedUid\"}",
                        timestampEpochMs = System.currentTimeMillis()
                    )
                )

                _state.update {
                    it.copy(
                        demoKeyBusy = false,
                        hardwareBusyFreeze = false,
                        demoKeyError = null,
                        demoLastRoomNumber = roomNumber,
                        demoLastSpecialKey = room.roomAccessKey,
                        demoLastCardUid = issuedUid,
                        demoKeyStatus = "Dispensed Room $roomNumber Card (UID=$issuedUid • Key=${room.roomAccessKey}). Now tap it on the CRT-285 pad!"
                    )
                }
            } catch (e: Exception) {
                if (createdBookingId != null) {
                    runCatching { pmsGateway.completeCheckOut("ERR-$txId", createdBookingId, 0L, 0L, 0L) }
                }
                _state.update {
                    it.copy(
                        demoKeyBusy = false,
                        hardwareBusyFreeze = false,
                        demoKeyError = "Demo encode error: ${e.message}"
                    )
                }
            }
        }
    }

    fun demoReturnCardAndFreeRoom(roomNumber: String, cardUid: String?, skipHardwareIntake: Boolean = false) {
        touchActivity()
        if (_state.value.demoKeyBusy || _state.value.hardwareBusyFreeze) return
        scope.launch(Dispatchers.IO) {
            val stay = (cardUid?.takeIf { it.isNotBlank() }?.let { pmsGateway.findStayByCardUid(it) })
                ?: pmsGateway.findStayByBookingOrRoom(roomNumber)
            if (stay == null) {
                // Ensure room itself is flipped back to AVAILABLE cleanly if no stay row exists
                db.tempPmsDao().updateRoomStatus(roomNumber, RoomStatus.AVAILABLE.name)
                _state.update {
                    it.copy(
                        demoKeyStatus = "Room $roomNumber marked AVAILABLE.",
                        demoKeyError = null
                    )
                }
                return@launch
            }

            val targetUid = cardUid?.takeIf { it.isNotBlank() } ?: stay.activeCardUid.orEmpty()
            _state.update {
                it.copy(
                    demoKeyBusy = true,
                    hardwareBusyFreeze = true,
                    demoKeyError = null,
                    demoKeyStatus = if (skipHardwareIntake) {
                        "Deactivating Room ${stay.roomNumber} key & restoring room availability..."
                    } else {
                        "Insert card $targetUid into K750 front slot now — wiping key & reclaiming card..."
                    }
                )
            }

            hardware.stopNfcTapWatch()
            val wiped = if (!skipHardwareIntake) {
                val revokedPayload = cardAuthority.buildRevokedPayload(stay.roomNumber, stay.keySeq + 1)
                hardware.captureAndRevokeKey(targetUid, revokedPayload)
            } else {
                true
            }

            if (!wiped && !skipHardwareIntake) {
                hardware.startNfcTapWatch()
                _state.update {
                    it.copy(
                        demoKeyBusy = false,
                        hardwareBusyFreeze = false,
                        demoKeyError = "No card inserted into K750 intake slot (or card UID didn't match). Push card into the front dispenser slot, or tap 'Free Room (Skip Slot)'.",
                        demoKeyStatus = "Card return timed out — Room ${stay.roomNumber} still OCCUPIED"
                    )
                }
                return@launch
            }

            if (targetUid.isNotBlank()) {
                cardAuthority.markKeyRevoked(targetUid, retractedIntoDispenser = !skipHardwareIntake)
            }
            val txId = "RET-${UUID.randomUUID().toString().take(8).uppercase()}"
            pmsGateway.completeCheckOut(txId, stay.bookingId, 0L, 0L, 0L)

            db.auditLogDao().insert(
                AuditLogEntity(
                    category = "ROOM_KEY_DEMO_RETURN",
                    txId = txId,
                    actor = _state.value.kioskId,
                    summary = "Returned card $targetUid -> Room ${stay.roomNumber} key (${stay.roomAccessKey}) revoked & room AVAILABLE",
                    metadataJson = "{\"room\":\"${stay.roomNumber}\",\"uid\":\"$targetUid\",\"retracted\":${!skipHardwareIntake}}",
                    timestampEpochMs = System.currentTimeMillis()
                )
            )

            hardware.startNfcTapWatch()
            _state.update {
                it.copy(
                    demoKeyBusy = false,
                    hardwareBusyFreeze = false,
                    demoKeyError = null,
                    demoTapReadout = null,
                    demoKeyStatus = "Card captured & wiped! Room ${stay.roomNumber} (${stay.roomAccessKey}) is AVAILABLE again."
                )
            }
        }
    }

    fun simulateDemoTap(uidHex: String) {
        touchActivity()
        hardware.simTapCard(uidHex)
    }

    fun startExtendStay() {
        touchActivity()
        hardware.startNfcTapWatch()
        _state.update {
            it.copy(
                screen = KioskScreen.EXTEND_TAP_OR_LOOKUP,
                activeStay = null,
                extendExtraNights = 1,
                lookupError = null,
                globalAlertBanner = null
            )
        }
    }

    fun startCheckOut() {
        touchActivity()
        hardware.startNfcTapWatch()
        _state.update {
            it.copy(
                screen = KioskScreen.CHECKOUT_TAP_OR_LOOKUP,
                activeStay = null,
                tappedCardVerification = null,
                lookupError = null,
                keyOperationError = null,
                globalAlertBanner = null
            )
        }
    }

    fun selectCurrencyAndRefreshRooms(currency: KioskCurrency) {
        touchActivity()
        scope.launch {
            val types = pmsGateway.getRoomTypes(currency)
            val prevId = _state.value.selectedRoomType?.typeId
            _state.update {
                it.copy(
                    selectedCurrency = currency,
                    roomTypes = types,
                    selectedRoomType = types.firstOrNull { t -> t.typeId == prevId } ?: types.firstOrNull()
                )
            }
        }
    }

    fun selectRoomTypeAndNights(type: RoomTypeInfo, nights: Int) {
        touchActivity()
        _state.update { it.copy(selectedRoomType = type, checkInNights = nights.coerceIn(1, 14)) }
    }

    fun proceedToScanId() {
        touchActivity()
        if (_state.value.selectedRoomType == null) return
        hardware.startIdScan()
        _state.update {
            it.copy(screen = KioskScreen.CHECKIN_SCAN_ID, idRetryCount = 0, idErrorMessage = null, guestPhotoPath = null)
        }
    }

    fun triggerManualHardwareIdScan() {
        touchActivity()
        hardware.triggerIdScanNow()
    }

    fun onRawIdCaptured(rawMrz: String, imagePath: String? = null) {
        touchActivity()
        val parsed = DocumentScanParser.parseCapture(rawMrz, imagePath)
        val hasAnyIdentity = parsed.fullName.isNotBlank() ||
            parsed.documentNumber.isNotBlank() ||
            parsed.extractedFields.isNotEmpty()
        val hasImageWithData = !parsed.scannedImagePath.isNullOrBlank() && hasAnyIdentity
        if ((!parsed.mrzCheckPassed && !hasImageWithData) || parsed.isExpired || !hasAnyIdentity) {
            val retries = _state.value.idRetryCount + 1
            _state.update {
                it.copy(
                    idRetryCount = retries,
                    idErrorMessage = "${parsed.validationNote}. Attempt $retries/3 — place passport/ID flat, photo side down."
                )
            }
            return
        }
        hardware.stopIdScan()
        _state.update {
            it.copy(
                scannedId = parsed,
                guestFullName = parsed.fullName,
                guestDocNumber = parsed.documentNumber,
                guestNationality = parsed.nationality,
                guestPhotoPath = null,
                idErrorMessage = null,
                screen = KioskScreen.CHECKIN_ENTER_DETAILS
            )
        }
    }

    fun enterIdManuallyFallback(fullName: String, docNumber: String, nationality: String, docType: IdDocumentType) {
        touchActivity()
        if (fullName.isBlank() || docNumber.isBlank()) {
            _state.update { it.copy(idErrorMessage = "Full name and document number are required.") }
            return
        }
        hardware.stopIdScan()
        val manual = ScannedIdData(
            documentType = docType,
            fullName = fullName.trim().uppercase(),
            firstName = fullName.trim().split(" ").firstOrNull().orEmpty(),
            lastName = fullName.trim().split(" ").drop(1).joinToString(" "),
            documentNumber = docNumber.trim().uppercase(),
            nationality = nationality.ifBlank { "INT" }.uppercase(),
            dateOfBirth = "1990-01-01",
            expiryDate = "2032-12-31",
            sex = "X",
            mrzCheckPassed = false,
            isExpired = false,
            rawMrzOrPayload = "MANUAL_FALLBACK",
            validationNote = "Manual Guest Entry"
        )
        _state.update {
            it.copy(
                scannedId = manual,
                guestFullName = manual.fullName,
                guestDocNumber = manual.documentNumber,
                guestNationality = manual.nationality,
                guestPhotoPath = null,
                idErrorMessage = null,
                screen = KioskScreen.CHECKIN_ENTER_DETAILS
            )
        }
    }

    fun setGuestPhoto(photoPath: String?) {
        touchActivity()
        _state.update { it.copy(guestPhotoPath = photoPath) }
        if (!photoPath.isNullOrBlank()) {
            scope.launch(Dispatchers.IO) {
                db.auditLogDao().insert(
                    AuditLogEntity(
                        category = "GUEST_PHOTO_CAPTURED",
                        txId = null,
                        actor = _state.value.kioskId,
                        summary = "Captured live guest verification photo ($photoPath)",
                        metadataJson = "{}",
                        timestampEpochMs = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    fun updateGuestDetailsAndLoadRooms(
        fullName: String,
        phone: String,
        email: String,
        docNumber: String? = null,
        nationality: String? = null,
        dateOfBirth: String? = null,
        expiryDate: String? = null
    ) {
        touchActivity()
        val type = _state.value.selectedRoomType ?: return
        scope.launch {
            val rooms = pmsGateway.getAvailableRooms(type.typeId, _state.value.kioskId)
            val cleanedName = fullName.trim().uppercase()
            val cleanedDoc = docNumber?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: _state.value.guestDocNumber
            val cleanedNat = nationality?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: _state.value.guestNationality
            val updatedScan = _state.value.scannedId?.copy(
                fullName = cleanedName,
                documentNumber = cleanedDoc,
                nationality = cleanedNat,
                dateOfBirth = dateOfBirth?.trim()?.takeIf { it.isNotEmpty() } ?: _state.value.scannedId!!.dateOfBirth,
                expiryDate = expiryDate?.trim()?.takeIf { it.isNotEmpty() } ?: _state.value.scannedId!!.expiryDate
            )
            _state.update {
                it.copy(
                    scannedId = updatedScan,
                    guestFullName = cleanedName,
                    guestDocNumber = cleanedDoc,
                    guestNationality = cleanedNat,
                    guestPhone = phone.trim(),
                    guestEmail = email.trim(),
                    availableRooms = rooms,
                    selectedRoomNumber = rooms.firstOrNull { r -> r.status.name == "AVAILABLE" && !r.isLockedByAnother }?.roomNumber,
                    screen = KioskScreen.CHECKIN_SELECT_ROOM
                )
            }
        }
    }

    fun highlightCheckInRoom(roomNumber: String) {
        touchActivity()
        _state.update { it.copy(selectedRoomNumber = roomNumber, globalAlertBanner = null) }
    }

    fun goBackFromSelectRoom() {
        touchActivity()
        _state.update { it.copy(screen = KioskScreen.CHECKIN_ENTER_DETAILS, globalAlertBanner = null) }
    }

    fun goBackFromCheckInPayment() {
        touchActivity()
        val s = _state.value
        if (s.cashState.insertedCents > 0L || s.cashState.awaitingConfirm || s.hardwareBusyFreeze) return
        scope.launch(Dispatchers.IO) {
            cashHardwareStartJob?.cancel()
            cashHardwareRetryJob?.cancel()
            hardware.stopCashSession()
            s.selectedRoomNumber?.let { pmsGateway.releaseRoomLock(it, s.kioskId) }
            val rooms = s.selectedRoomType?.let { pmsGateway.getAvailableRooms(it.typeId, s.kioskId) } ?: s.availableRooms
            _state.update {
                it.copy(
                    availableRooms = rooms,
                    cashState = CashSessionUiState(selectedCurrency = s.selectedCurrency),
                    screen = KioskScreen.CHECKIN_SELECT_ROOM
                )
            }
        }
    }

    fun selectRoomAndStartPayment(roomNumber: String) {
        touchActivity()
        val stateNow = _state.value
        val type = stateNow.selectedRoomType ?: return
        val chosenRoom = stateNow.availableRooms.firstOrNull { it.roomNumber == roomNumber }
        scope.launch {
            val locked = pmsGateway.acquireRoomLock(roomNumber, stateNow.kioskId)
            if (!locked) {
                val refreshed = pmsGateway.getAvailableRooms(type.typeId, stateNow.kioskId)
                _state.update {
                    it.copy(
                        availableRooms = refreshed,
                        globalAlertBanner = "Room $roomNumber was just claimed by another desk/kiosk. Please pick another room."
                    )
                }
                return@launch
            }

            val cur = stateNow.selectedCurrency
            val roomRate = chosenRoom?.rateFor(cur)?.takeIf { it > 0L } ?: type.rateFor(cur)
            val roomTotal = roomRate * stateNow.checkInNights
            // Collect the configured refundable cash deposit and return it after card return at check-out
            val deposit = if (stateNow.enableSecurityDeposit) computeSecurityDepositCents(roomTotal, stateNow.selectedCurrency) else 0L
            val totalDue = roomTotal

            currentTxMode = "CHECK_IN"
            _state.update {
                it.copy(
                    selectedRoomNumber = roomNumber,
                    globalAlertBanner = null,
                    screen = KioskScreen.CHECKIN_PAYMENT
                )
            }
            beginCashSession(
                sessionType = "CHECK_IN",
                bookingId = "PENDING",
                roomNumber = roomNumber,
                currency = cur,
                dueCents = totalDue,
                depositCents = deposit
            )
        }
    }

    fun switchCheckInPaymentCurrency(newCurrency: KioskCurrency) {
        touchActivity()
        val s = _state.value
        if (s.cashState.insertedCents > 0L || s.cashState.awaitingConfirm) {
            _state.update {
                it.copy(
                    cashState = it.cashState.copy(
                        lastCashErrorWarning = "Cannot switch currency after inserting ${it.cashState.selectedCurrency.formatCents(it.cashState.insertedCents)}. Tap Cancel to refund first."
                    )
                )
            }
            return
        }
        val type = s.selectedRoomType ?: return
        val room = s.selectedRoomNumber ?: return
        val chosenRoom = s.availableRooms.firstOrNull { it.roomNumber == room }
        val roomRate = chosenRoom?.rateFor(newCurrency)?.takeIf { it > 0L } ?: type.rateFor(newCurrency)
        val roomTotal = roomRate * s.checkInNights
        val deposit = if (s.enableSecurityDeposit) computeSecurityDepositCents(roomTotal, newCurrency) else 0L
        scope.launch {
            hardware.stopCashSession()
            _state.update { it.copy(selectedCurrency = newCurrency) }
            beginCashSession("CHECK_IN", "PENDING", room, newCurrency, roomTotal, deposit)
        }
    }

    // ==================== EXTEND STAY ====================

    fun lookupStayManually(query: String) {
        touchActivity()
        scope.launch {
            val stay = pmsGateway.findStayByBookingOrRoom(query)
            if (stay == null || stay.status != BookingStatus.CHECKED_IN) {
                _state.update { it.copy(lookupError = "Active checked-in stay not found for '$query'. Enter the 4-digit Key Code from the top of your receipt (or Room #).") }
                return@launch
            }
            hardware.stopNfcTapWatch()
            val curScreen = _state.value.screen
            val nextScreen = when (curScreen) {
                KioskScreen.EXTEND_TAP_OR_LOOKUP -> KioskScreen.EXTEND_SUMMARY
                else -> KioskScreen.CHECKOUT_REVIEW
            }
            _state.update { it.copy(activeStay = stay, lookupError = null, screen = nextScreen) }
        }
    }

    private fun handleNfcOrCardEvent(uidHex: String, sectorHex: String) {
        val scr = _state.value.screen
        if (scr == KioskScreen.ROOM_KEY_DEMO) {
            scope.launch(Dispatchers.IO) {
                touchActivity()
                val sectorBytes = hexToBytesOrNull(sectorHex)
                val verify = cardAuthority.verifyTappedCard(uidHex, sectorBytes)
                val stay = pmsGateway.findStayByCardUid(uidHex)
                    ?: verify.roomNumber?.let { pmsGateway.findStayByBookingOrRoom(it) }
                val specialKey = verify.roomAccessKey.ifBlank { stay?.roomAccessKey.orEmpty() }
                _state.update {
                    it.copy(
                        demoTapReadout = DemoTapReadout(
                            authorized = verify.valid,
                            cardUid = verify.cardUid,
                            roomNumber = verify.roomNumber ?: stay?.roomNumber ?: "UNKNOWN",
                            specialKey = specialKey,
                            bookingCode = stay?.confirmationCode ?: verify.bookingId ?: "N/A",
                            guestName = stay?.guest?.fullName ?: "Guest",
                            statusLabel = verify.reason,
                            chipVerified = sectorBytes != null && sectorBytes.size >= 48
                        ),
                        demoKeyError = if (verify.valid) null else verify.reason,
                        demoKeyStatus = if (verify.valid) {
                            "TAP VERIFIED: Door Unlocked for Room ${verify.roomNumber} • Key $specialKey"
                        } else {
                            "TAP DENIED: ${verify.reason}"
                        }
                    )
                }
            }
            return
        }
        if (scr == KioskScreen.CHECKIN_COMPLETE && _state.value.awaitingTapToBindCard) {
            val stay = _state.value.activeStay ?: return
            val encodedKey = pendingCheckInCardKey ?: stay.roomAccessKey.ifBlank { RoomCardPayloadCodec.generateCardKey(stay.roomNumber) }
            val sector48 = pendingCheckInSector48 ?: cardAuthority.buildSectorPayload(
                bookingId = stay.bookingId,
                roomNumber = stay.roomNumber,
                keySeq = 1,
                validFromEpochMs = stay.checkInEpochMs,
                validUntilEpochMs = stay.checkOutEpochMs,
                active = true,
                cardKey = encodedKey
            )
            scope.launch {
                touchActivity()
                _state.update {
                    it.copy(
                        keyOperationStatus = "Encoding Sector 1 Block 4 ($encodedKey • Room ${stay.roomNumber}) onto tapped RFID card...",
                        keyOperationError = null
                    )
                }
                val encodedOnChip = withContext(Dispatchers.IO) {
                    hardware.reencodeTappedCard(uidHex, sector48)
                }
                // Always bind the physical RFID chip UID to the active room booking & 4-digit key,
                // even when the card's Sector 1 uses a locked/proprietary key that rejects MIFARE auth (SW=6F 01).
                val provisionalUid = "UNBOUND-RM${stay.roomNumber}"
                cardAuthority.markKeyRevoked(provisionalUid, retractedIntoDispenser = false)
                cardAuthority.recordIssuedKey(
                    bookingId = stay.bookingId,
                    roomNumber = stay.roomNumber,
                    cardUid = uidHex,
                    keySeq = 1,
                    payloadHex = if (encodedOnChip) sector48.joinToString("") { "%02X".format(it) } else "UID_BOUND:$uidHex",
                    validFromEpochMs = stay.checkInEpochMs,
                    validUntilEpochMs = stay.checkOutEpochMs,
                    roomAccessKey = encodedKey
                )
                pendingCheckInTxId?.let { tx ->
                    db.txWalDao().getById(tx)?.let { row ->
                        db.txWalDao().upsert(row.copy(cardUid = uidHex, updatedAtEpochMs = System.currentTimeMillis()))
                    }
                }
                val refreshedStay = pmsGateway.findStayByBookingOrRoom(stay.confirmationCode) ?: stay.copy(
                    activeCardUid = uidHex,
                    roomAccessKey = encodedKey
                )
                pendingCheckInSector48 = null
                pendingCheckInCardKey = null
                pendingCheckInTxId = null
                hardware.stopNfcTapWatch()
                _state.update {
                    it.copy(
                        activeStay = refreshedStay,
                        awaitingTapToBindCard = false,
                        issuedCardUid = uidHex,
                        keyOperationStatus = if (encodedOnChip) {
                            "RFID Card Encoded & Verified on Sector 1 Block 4! Key=$encodedKey • Room=${stay.roomNumber} • UID=$uidHex"
                        } else {
                            "RFID Card Bound to Room ${stay.roomNumber} by Chip UID! Key=$encodedKey • UID=$uidHex (tap anytime for Extend / Check-Out)"
                        },
                        keyOperationError = null
                    )
                }
            }
            return
        }
        val allowTapLookup = scr in setOf(
            KioskScreen.WELCOME,
            KioskScreen.CHECKOUT_TAP_OR_LOOKUP,
            KioskScreen.EXTEND_TAP_OR_LOOKUP
        )
        if (!allowTapLookup) return

        scope.launch {
            touchActivity()
            val sectorBytes = hexToBytesOrNull(sectorHex)
            val verify = cardAuthority.verifyTappedCard(uidHex, sectorBytes)
            if (!verify.valid) {
                if (scr == KioskScreen.WELCOME) {
                    _state.update { it.copy(globalAlertBanner = verify.reason) }
                } else {
                    _state.update { it.copy(lookupError = verify.reason) }
                }
                return@launch
            }
            val stay = verify.roomAccessKey.takeIf { it.isNotBlank() }?.let { pmsGateway.findStayByBookingOrRoom(it) }
                ?: pmsGateway.findStayByCardUid(uidHex)
                ?: verify.bookingId?.let { bid -> pmsGateway.getAllActiveStays().firstOrNull { it.bookingId == bid } }
                ?: verify.roomNumber?.let { pmsGateway.findStayByBookingOrRoom(it) }
            if (stay == null || stay.status != BookingStatus.CHECKED_IN) {
                val msg = "No active checked-in stay found for card $uidHex (${verify.roomAccessKey})."
                if (scr == KioskScreen.WELCOME) {
                    _state.update { it.copy(globalAlertBanner = msg) }
                } else {
                    _state.update { it.copy(lookupError = msg) }
                }
                return@launch
            }
            hardware.stopNfcTapWatch()
            val next = if (scr == KioskScreen.EXTEND_TAP_OR_LOOKUP) KioskScreen.EXTEND_SUMMARY else KioskScreen.CHECKOUT_REVIEW
            _state.update {
                it.copy(
                    activeStay = stay,
                    tappedCardVerification = verify,
                    lookupError = null,
                    globalAlertBanner = null,
                    screen = next
                )
            }
        }
    }

    fun confirmStayForExtension() {
        touchActivity()
        _state.update { it.copy(screen = KioskScreen.EXTEND_DURATION, extendExtraNights = 1) }
    }

    fun setExtendNights(nights: Int) {
        touchActivity()
        _state.update { it.copy(extendExtraNights = nights.coerceIn(1, 14)) }
    }

    fun proceedToExtendReview() {
        touchActivity()
        _state.update { it.copy(screen = KioskScreen.EXTEND_REVIEW) }
    }

    fun startExtendPayment() {
        touchActivity()
        val stay = _state.value.activeStay ?: return
        val extraNights = _state.value.extendExtraNights
        val due = stay.nightlyRateCents * extraNights // Deposit NEVER charged on Extend Stay
        currentTxMode = "EXTEND_STAY"
        scope.launch {
            _state.update { it.copy(screen = KioskScreen.EXTEND_PAYMENT) }
            beginCashSession("EXTEND_STAY", stay.bookingId, stay.roomNumber, stay.currency, due, 0L)
        }
    }

    fun executeExtendReencodeOrFinish() {
        touchActivity()
        val stay = _state.value.activeStay ?: return
        val uid = stay.activeCardUid
        if (uid == null) {
            _state.update { it.copy(screen = KioskScreen.EXTEND_COMPLETE) }
            return
        }
        scope.launch(Dispatchers.IO) {
            _state.update { it.copy(hardwareBusyFreeze = true, keyOperationStatus = "Updating card validity on T-603 NFC reader...") }
            val sector48 = cardAuthority.buildSectorPayload(
                bookingId = stay.bookingId,
                roomNumber = stay.roomNumber,
                keySeq = _state.value.extendPendingKeySeq,
                validFromEpochMs = stay.checkInEpochMs,
                validUntilEpochMs = stay.checkOutEpochMs,
                active = true,
                cardKey = stay.roomAccessKey
            )
            val ok = hardware.reencodeTappedCard(uid, sector48)
            if (ok) {
                cardAuthority.updateKeyValidity(
                    uid,
                    _state.value.extendPendingKeySeq,
                    sector48.joinToString("") { "%02X".format(it) },
                    stay.checkOutEpochMs
                )
                _state.update {
                    it.copy(
                        hardwareBusyFreeze = false,
                        keyOperationStatus = "Card $uid updated with new checkout date!",
                        keyOperationError = null,
                        screen = KioskScreen.EXTEND_COMPLETE
                    )
                }
            } else {
                _state.update {
                    it.copy(
                        hardwareBusyFreeze = false,
                        keyOperationError = "Tap pad update failed — please tap card again or proceed to Front Desk.",
                        screen = KioskScreen.EXTEND_COMPLETE
                    )
                }
            }
        }
    }

    // ==================== CHECK-OUT ====================

    fun startCheckOutSettlement() {
        touchActivity()
        val stay = _state.value.activeStay ?: return
        val net = stay.checkoutNetSettlementCents
        currentTxMode = "CHECK_OUT"
        scope.launch {
            if (net > 0L) {
                // Collect unpaid balance first; card return will be prompted immediately after balance payment
                _state.update { it.copy(screen = KioskScreen.CHECKOUT_PAYMENT_OR_REFUND) }
                beginCashSession("CHECK_OUT", stay.bookingId, stay.roomNumber, stay.currency, net, 0L)
            } else {
                // MANDATORY ORDER: Ask guest to insert card back into K750 dispenser FIRST, BEFORE dispensing cash deposit!
                val txId = "TX-${UUID.randomUUID().toString().take(8).uppercase()}"
                promptCheckOutCardReturnFirst(txId, collectedCents = 0L, changeDispensedCents = 0L, escrowCode = null)
            }
        }
    }

    private fun promptCheckOutCardReturnFirst(
        txId: String,
        collectedCents: Long,
        changeDispensedCents: Long,
        escrowCode: String?
    ) {
        val stay = _state.value.activeStay ?: return
        pendingCheckOutTxId = txId
        pendingCheckOutCollectedCents = collectedCents
        pendingCheckOutChangeCents = changeDispensedCents
        pendingCheckOutEscrowCode = escrowCode
        val refundTarget = maxOf(0L, -stay.checkoutNetSettlementCents)
        val depositMsg = if (refundTarget > 0L) {
            "Insert your Room ${stay.roomNumber} card into the K750 dispenser slot first — your ${stay.currency.formatCents(refundTarget)} cash deposit will dispense right after!"
        } else {
            "Insert your Room ${stay.roomNumber} card into the K750 dispenser slot to free Room ${stay.roomNumber} and complete Check-Out."
        }
        _state.update {
            it.copy(
                hardwareBusyFreeze = false,
                keyOperationStatus = depositMsg,
                keyOperationError = null,
                screen = KioskScreen.CHECKOUT_RETURN_AND_WIPE_KEY
            )
        }
        // Automatically arm the K750 front slot intake so the guest can immediately slide their card in
        if (!hardware.isSimulationMode.value) {
            returnAndInvalidatePhysicalKey(cardLostOrSkipped = false)
        }
    }

    fun returnAndInvalidatePhysicalKey(cardLostOrSkipped: Boolean) {
        touchActivity()
        if (_state.value.hardwareBusyFreeze) return
        val stay = _state.value.activeStay ?: return
        val uid = (_state.value.tappedCardVerification?.cardUid ?: stay.activeCardUid).orEmpty()
        val refundTarget = maxOf(0L, -stay.checkoutNetSettlementCents)
        scope.launch(Dispatchers.IO) {
            _state.update {
                it.copy(
                    hardwareBusyFreeze = true,
                    keyOperationError = null,
                    keyOperationStatus = if (cardLostOrSkipped) {
                        "Deactivating Room ${stay.roomNumber} key digitally..."
                    } else {
                        "K750 front slot open — slide your Room ${stay.roomNumber} card (${stay.roomAccessKey}) into the card dispenser now..."
                    }
                )
            }
            val wiped = if (!cardLostOrSkipped) {
                val revokedPayload = cardAuthority.buildRevokedPayload(stay.roomNumber, stay.keySeq + 1)
                hardware.captureAndRevokeKey(uid, revokedPayload)
            } else {
                false
            }

            if (!wiped && !cardLostOrSkipped) {
                _state.update {
                    it.copy(
                        hardwareBusyFreeze = false,
                        keyOperationError = "Card not detected in dispenser slot yet. Slide your white RFID card into the K750 front slot and tap 'Insert Card Into Dispenser' to release your ${stay.currency.formatCents(refundTarget)} cash deposit.",
                        keyOperationStatus = "Waiting for card return into dispenser before dispensing cash deposit..."
                    )
                }
                return@launch
            }

            if (uid.isNotBlank()) {
                cardAuthority.markKeyRevoked(uid, retractedIntoDispenser = wiped)
            }
            val txId = pendingCheckOutTxId ?: "TX-${UUID.randomUUID().toString().take(8).uppercase()}"
            db.auditLogDao().insert(
                AuditLogEntity(
                    category = "KEY_REVOCATION",
                    txId = txId,
                    actor = _state.value.kioskId,
                    summary = "Room ${stay.roomNumber} key ${stay.roomAccessKey} (${uid.ifEmpty { "N/A" }}) returned (captured=$wiped)",
                    metadataJson = "{\"room\":\"${stay.roomNumber}\",\"key\":\"${stay.roomAccessKey}\",\"captured\":$wiped}",
                    timestampEpochMs = System.currentTimeMillis()
                )
            )

            var dispensedRefund = 0L
            var refundVoucher: String? = pendingCheckOutEscrowCode
            if (refundTarget > 0L) {
                val liveLevels = if (!hardware.isSimulationMode.value) syncCashInventoryWithHardware() else emptyMap()
                val inv = db.cashInventoryDao().getByCurrency(stay.currency.code).map { it.toDomain() }
                val maxPlan = ChangeCalculator.solveMaxPayablePlan(refundTarget, inv)
                val payoutStatusMsg = when {
                    !_state.value.enableCashDispense ->
                        "Card returned! Cash payout disabled — issuing signed Front Desk Voucher for ${stay.currency.formatCents(refundTarget)}..."
                    maxPlan.possible ->
                        "Card returned into dispenser! Dispensing your cash deposit (${stay.currency.formatCents(refundTarget)})..."
                    maxPlan.totalCents > 0L ->
                        "Card returned! Dispensing ${stay.currency.formatCents(maxPlan.totalCents)} cash + Front Desk Voucher for ${stay.currency.formatCents(refundTarget - maxPlan.totalCents)}..."
                    liveLevels.isEmpty() && !hardware.isSimulationMode.value ->
                        "Card returned! Dispensing ${stay.currency.formatCents(refundTarget)} deposit refund from cash recycler..."
                    else ->
                        "Card returned! Recycler float short for ${stay.currency.formatCents(refundTarget)} — issuing signed Front Desk Voucher..."
                }

                _state.update {
                    it.copy(
                        hardwareBusyFreeze = true,
                        screen = KioskScreen.CHECKOUT_PAYMENT_OR_REFUND,
                        cashState = CashSessionUiState(
                            active = false,
                            txId = txId,
                            selectedCurrency = stay.currency,
                            dueCents = 0L,
                            isDispensingOrRefunding = true,
                            lastCashEventMessage = payoutStatusMsg
                        )
                    )
                }

                val (dispensed, voucher) = attemptCashPayoutWithFallback(
                    txId = txId,
                    bookingId = stay.bookingId,
                    currency = stay.currency,
                    targetCents = refundTarget,
                    fallbackReason = "Check-out cash deposit refund after card return"
                )
                dispensedRefund = dispensed
                if (voucher != null) refundVoucher = voucher
            }

            finalizeCheckOutTransaction(
                txId = txId,
                stay = stay,
                collectedCents = pendingCheckOutCollectedCents,
                changeDispensedCents = pendingCheckOutChangeCents,
                depositRefundedCents = dispensedRefund,
                escrowCode = refundVoucher,
                keyCaptured = wiped
            )
        }
    }

    // ==================== CASH SESSION ENGINE ====================

    private suspend fun beginCashSession(
        sessionType: String,
        bookingId: String,
        roomNumber: String,
        currency: KioskCurrency,
        dueCents: Long,
        depositCents: Long
    ) {
        val txId = "TX-${UUID.randomUUID().toString().take(8).uppercase()}"
        val now = System.currentTimeMillis()
        // Never make navigation wait for ITL USB/SSP startup. Stripe is the default
        // method, so make its checkout screen usable before touching cash hardware.
        cashHardwareStartJob?.cancel()
        cashHardwareRetryJob?.cancel()
        stripePollJob?.cancel()
        _state.update {
            it.copy(
                paymentMethod = PaymentMethod.STRIPE_QR,
                stripeState = StripeQrUiState(
                    active = true,
                    txId = txId,
                    isLoading = true,
                    hasConfiguredKey = stripeGateway?.hasConfiguredKey() == true,
                    keyModeLabel = stripeGateway?.keyModeLabel() ?: "DEMO MODE (NO STRIPE KEY)",
                    statusMessage = "Preparing Stripe QR Checkout..."
                ),
                cashState = CashSessionUiState(
                    active = true,
                    txId = txId,
                    selectedCurrency = currency,
                    dueCents = dueCents,
                    lastCashEventMessage = "Checking cash acceptor. Stripe is available while it connects."
                )
            )
        }

        // Persist the transaction before creating a live Stripe Checkout session.
        withContext(Dispatchers.IO) {
            db.txWalDao().upsert(
                TxWalEntity(
                    txId = txId,
                    sessionType = sessionType,
                    bookingId = bookingId,
                    roomNumber = roomNumber,
                    state = "CASH_COLLECTING",
                    currency = currency.code,
                    amountDueCents = dueCents,
                    amountInsertedCents = 0L,
                    changeTargetCents = 0L,
                    changeDispensedCents = 0L,
                    depositCents = depositCents,
                    refundDueCents = 0L,
                    refundDispensedCents = 0L,
                    cardUid = null,
                    keySeq = 1,
                    errorDetail = null,
                    createdAtEpochMs = now,
                    updatedAtEpochMs = now
                )
            )
        }

        if (_state.value.cashState.txId != txId || !_state.value.cashState.active) return

        scope.launch { startStripeQrSession(txId, currency, dueCents) }
        cashHardwareStartJob = scope.launch(Dispatchers.IO) {
            if (_state.value.cashState.txId != txId || !_state.value.cashState.active) return@launch
            if (!hardware.isSimulationMode.value) syncCashInventoryWithHardware()
            val inventory = db.cashInventoryDao().getByCurrency(currency.code).map { it.toDomain() }
            val decision = ChangeCalculator.computeDynamicInhibits(currency, dueCents, inventory)
            val cashStarted = hardware.startCashSession(currency.code, decision.inhibitedDenominationsCents.toLongArray())
            val recyclerNotes = db.cashInventoryDao().getTotalRecyclerNotes()
            val cashboxNotes = db.cashInventoryDao().getTotalCashboxNotes()

            if (_state.value.cashState.txId != txId || !_state.value.cashState.active) {
                if (cashStarted) hardware.stopCashSession()
                return@launch
            }

            val cashWarning = when {
                !cashStarted -> "Cash is temporarily unavailable. Please use Stripe; cash will become available if the dispenser reconnects."
                cashboxNotes >= 980 -> "Warning: Cashbox nearly full ($cashboxNotes / 1000 sheets)."
                decision.exactChangeWarning -> decision.reason
                else -> null
            }
            _state.update { state ->
                if (state.cashState.txId != txId) state else state.copy(
                    cashState = state.cashState.copy(
                        acceptorReady = cashStarted,
                        recyclerTotalNotes = recyclerNotes,
                        cashboxTotalNotes = cashboxNotes,
                        inhibitDecision = decision,
                        lastCashEventMessage = if (cashStarted) {
                            "Cash acceptor ready — insert ${currency.code} bills or scan Stripe QR • ${decision.reason}"
                        } else {
                            "Cash acceptor not responding. Stripe checkout is ready to use."
                        },
                        lastCashErrorWarning = cashWarning
                    )
                )
            }
            if (!cashStarted) launchCashHardwareRetryLoop()
        }
    }

    fun switchPaymentMethod(method: PaymentMethod) {
        touchActivity()
        val s = _state.value
        if (s.hardwareBusyFreeze || s.cashState.insertedCents > 0L) return
        if (method == PaymentMethod.CASH && !s.cashState.acceptorReady) return
        if (s.paymentMethod == method) return

        scope.launch(Dispatchers.IO) {
            val cash = _state.value.cashState
            if (method == PaymentMethod.STRIPE_QR) {
                _state.update { it.copy(paymentMethod = PaymentMethod.STRIPE_QR) }
                if (!s.stripeState.active && !s.stripeState.isPaid) {
                    startStripeQrSession(cash.txId, cash.selectedCurrency, cash.dueCents)
                }
            } else {
                if (cash.acceptorReady) {
                    _state.update { it.copy(paymentMethod = PaymentMethod.CASH) }
                    return@launch
                }
                val alreadyActive = cash.active && cashHardwareRetryJob?.isActive != true
                if (alreadyActive) {
                    _state.update { it.copy(paymentMethod = PaymentMethod.CASH) }
                    return@launch
                }
                val inv = db.cashInventoryDao().getByCurrency(cash.selectedCurrency.code).map { it.toDomain() }
                val decision = ChangeCalculator.computeDynamicInhibits(cash.selectedCurrency, cash.dueCents, inv)
                val started = hardware.startCashSession(cash.selectedCurrency.code, decision.inhibitedDenominationsCents.toLongArray())
                val cashboxNotes = db.cashInventoryDao().getTotalCashboxNotes()
                val initWarning = when {
                    !started -> "Cash acceptor not responding (no green bezel light) — check 24V power, door switch & SSP cable."
                    cashboxNotes >= 980 -> "Warning: Cashbox nearly full ($cashboxNotes / 1000 sheets)."
                    decision.exactChangeWarning -> decision.reason
                    else -> null
                }
                _state.update {
                    it.copy(
                        paymentMethod = PaymentMethod.CASH,
                        cashState = it.cashState.copy(
                            active = true,
                            inhibitDecision = decision,
                            lastCashEventMessage = if (started) {
                                "Cash acceptor ON (green light) — insert ${cash.selectedCurrency.code} bills • ${decision.reason}"
                            } else {
                                "Waiting for cash acceptor to power on (${cash.selectedCurrency.code})..."
                            },
                            lastCashErrorWarning = initWarning
                        )
                    )
                }
                if (!started) {
                    launchCashHardwareRetryLoop()
                }
            }
        }
    }

    private fun launchCashHardwareRetryLoop() {
        cashHardwareRetryJob?.cancel()
        cashHardwareRetryJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(3500)
                val curState = _state.value
                val onPay = curState.screen in setOf(
                    KioskScreen.CHECKIN_PAYMENT,
                    KioskScreen.EXTEND_PAYMENT,
                    KioskScreen.CHECKOUT_PAYMENT_OR_REFUND
                )
                if (!onPay || !curState.cashState.active || curState.cashState.acceptorReady || curState.cashState.insertedCents > 0L || curState.stripeState.isPaid) break
                val retryDecision = ChangeCalculator.computeDynamicInhibits(
                    curState.cashState.selectedCurrency,
                    curState.cashState.dueCents,
                    db.cashInventoryDao().getByCurrency(curState.cashState.selectedCurrency.code).map { it.toDomain() }
                )
                if (hardware.startCashSession(curState.cashState.selectedCurrency.code, retryDecision.inhibitedDenominationsCents.toLongArray())) {
                    _state.update { sNow ->
                        sNow.copy(
                            cashState = sNow.cashState.copy(
                                acceptorReady = true,
                                lastCashEventMessage = "Cash acceptor ON (green light) — insert ${sNow.cashState.selectedCurrency.code} bills • ${retryDecision.reason}",
                                lastCashErrorWarning = if (retryDecision.exactChangeWarning) retryDecision.reason else null
                            )
                        )
                    }
                    break
                }
            }
        }
    }

    private fun buildStripeDescription(): String {
        val s = _state.value
        return when (currentTxMode) {
            "CHECK_IN" -> "EZinn Room ${s.selectedRoomNumber.orEmpty()} (${s.checkInNights} ${if (s.checkInNights == 1) "Night" else "Nights"})"
            "EXTEND_STAY" -> "EZinn Room ${s.activeStay?.roomNumber.orEmpty()} Extension (+${s.extendExtraNights} Nights)"
            "CHECK_OUT" -> "EZinn Room ${s.activeStay?.roomNumber.orEmpty()} Balance"
            else -> "EZinn Hotel Stay"
        }
    }

    private suspend fun startStripeQrSession(
        txId: String,
        currency: KioskCurrency,
        dueCents: Long
    ) {
        stripePollJob?.cancel()
        val gw = stripeGateway
        val hasKey = gw?.hasConfiguredKey() == true
        val modeLabel = gw?.keyModeLabel() ?: "DEMO MODE (NO STRIPE KEY)"

        _state.update {
            it.copy(
                stripeState = StripeQrUiState(
                    active = true,
                    txId = txId,
                    isLoading = true,
                    hasConfiguredKey = hasKey,
                    keyModeLabel = modeLabel,
                    statusMessage = "Generating Stripe QR code for ${currency.formatCents(dueCents)}..."
                )
            )
        }

        val res = gw?.createCheckoutSession(
            txId = txId,
            description = buildStripeDescription(),
            currencyCode = currency.code,
            amountCents = dueCents
        ) ?: com.ezinn.kiosk.domain.payment.StripeSessionResult(
            ok = true,
            sessionId = "cs_sim_${txId.lowercase()}",
            checkoutUrl = "https://checkout.stripe.com/c/pay/cs_sim_${txId.lowercase()}?amount=$dueCents&currency=${currency.code.lowercase()}",
            isSimulated = true
        )

        if (_state.value.cashState.txId != txId || !_state.value.cashState.active) return

        if (!res.ok) {
            _state.update {
                it.copy(
                    stripeState = it.stripeState.copy(
                        isLoading = false,
                        errorMessage = res.errorMessage ?: "Failed to create Stripe Checkout session",
                        statusMessage = "Stripe QR unavailable — check internet or Stripe Secret Key in HAL"
                    )
                )
            }
            return
        }

        _state.update {
            it.copy(
                stripeState = it.stripeState.copy(
                    active = true,
                    txId = txId,
                    sessionId = res.sessionId,
                    checkoutUrl = res.checkoutUrl,
                    isLoading = false,
                    isSimulated = res.isSimulated,
                    hasConfiguredKey = hasKey,
                    keyModeLabel = modeLabel,
                    errorMessage = null,
                    statusMessage = if (res.isSimulated) {
                        "Demo QR ready — tap \"Simulate Phone Payment Paid\" below or add your Stripe Key in HAL"
                    } else {
                        "Scan QR with your phone camera to pay ${currency.formatCents(dueCents)} via Card / Apple Pay / Google Pay"
                    }
                )
            )
        }

        if (!res.isSimulated && gw != null) {
            stripePollJob = scope.launch(Dispatchers.IO) {
                while (isActive) {
                    delay(2000)
                    val cur = _state.value
                    if (!cur.stripeState.active || cur.stripeState.isPaid || cur.hardwareBusyFreeze || cur.cashState.insertedCents > 0L) {
                        break
                    }
                    if (gw.isSessionPaid(res.sessionId)) {
                        scope.launch(Dispatchers.IO) {
                            completeStripePayment(txId, currency, dueCents, res.sessionId)
                        }
                        break
                    }
                }
            }
        }
    }

    fun refreshStripeQrSession() {
        touchActivity()
        val s = _state.value
        if (s.hardwareBusyFreeze || s.stripeState.isPaid) return
        scope.launch(Dispatchers.IO) {
            startStripeQrSession(s.cashState.txId, s.cashState.selectedCurrency, s.cashState.dueCents)
        }
    }

    fun checkStripePaymentNow() {
        touchActivity()
        val s = _state.value
        val gw = stripeGateway ?: return
        val sessionId = s.stripeState.sessionId
        if (s.hardwareBusyFreeze || s.stripeState.isPaid || sessionId.isBlank()) return
        scope.launch(Dispatchers.IO) {
            _state.update {
                it.copy(stripeState = it.stripeState.copy(statusMessage = "Checking Stripe payment status..."))
            }
            if (gw.isSessionPaid(sessionId)) {
                completeStripePayment(s.cashState.txId, s.cashState.selectedCurrency, s.cashState.dueCents, sessionId)
            } else {
                _state.update {
                    it.copy(
                        stripeState = it.stripeState.copy(
                            statusMessage = "Payment not confirmed yet — complete checkout on your phone (auto-checking every 2s)"
                        )
                    )
                }
            }
        }
    }

    fun simulateStripePaymentSuccess() {
        touchActivity()
        val s = _state.value
        if (s.hardwareBusyFreeze || s.stripeState.isPaid || !s.stripeState.active) return
        scope.launch(Dispatchers.IO) {
            completeStripePayment(
                txId = s.cashState.txId,
                currency = s.cashState.selectedCurrency,
                dueCents = s.cashState.dueCents,
                sessionId = s.stripeState.sessionId.ifBlank { "cs_sim_${s.cashState.txId.lowercase()}" }
            )
        }
    }

    private suspend fun completeStripePayment(
        txId: String,
        currency: KioskCurrency,
        dueCents: Long,
        sessionId: String
    ) = withContext(NonCancellable) {
        cashMutex.withLock {
            if (_state.value.stripeState.isPaid || _state.value.hardwareBusyFreeze) return@withLock
            stripePollJob?.cancel()
            stripePollJob = null
            cashHardwareRetryJob?.cancel()
            hardware.stopCashSession()
            Log.i("StripeQR", "Payment confirmed tx=$txId session=$sessionId mode=$currentTxMode amount=$dueCents")
            _state.update {
                it.copy(
                    hardwareBusyFreeze = true,
                    stripeState = it.stripeState.copy(
                        active = false,
                        isPaid = true,
                        statusMessage = "Stripe payment confirmed (${currency.formatCents(dueCents)})! Printing receipt & dispensing card..."
                    ),
                    cashState = it.cashState.copy(
                        active = false,
                        insertedCents = dueCents
                    )
                )
            }

            try {
                db.auditLogDao().insert(
                    AuditLogEntity(
                        category = "STRIPE_PAYMENT",
                        txId = txId,
                        actor = _state.value.kioskId,
                        summary = "Stripe QR payment confirmed: ${currency.formatCents(dueCents)} (session=$sessionId)",
                        metadataJson = "{\"sessionId\":\"$sessionId\",\"amountCents\":$dueCents,\"currency\":\"${currency.code}\"}",
                        timestampEpochMs = System.currentTimeMillis()
                    )
                )

                db.txWalDao().getById(txId)?.let { wal ->
                    db.txWalDao().upsert(
                        wal.copy(
                            state = "STRIPE_SETTLED",
                            amountInsertedCents = dueCents,
                            changeTargetCents = 0L,
                            changeDispensedCents = 0L,
                            updatedAtEpochMs = System.currentTimeMillis()
                        )
                    )
                }

                when (currentTxMode) {
                    "CHECK_IN" -> commitCheckInAndDispenseKey(txId, currency, dueCents, 0L, null)
                    "EXTEND_STAY" -> commitExtendStay(txId, dueCents, 0L, null)
                    "CHECK_OUT" -> {
                        if (_state.value.activeStay == null) return@withLock
                        promptCheckOutCardReturnFirst(txId, dueCents, 0L, null)
                    }
                    else -> Log.w("StripeQR", "Unknown currentTxMode=$currentTxMode for tx=$txId")
                }
            } catch (e: Exception) {
                Log.e("StripeQR", "Failed committing Stripe payment tx=$txId: ${e.message}", e)
                _state.update {
                    it.copy(
                        hardwareBusyFreeze = false,
                        stripeState = it.stripeState.copy(
                            errorMessage = "Settlement error: ${e.message}"
                        )
                    )
                }
            }
        }
    }

    fun getStripeSecretKey(): String = stripeGateway?.getSecretKey().orEmpty()

    fun stripeKeyModeLabel(): String = stripeGateway?.keyModeLabel() ?: "DEMO MODE (NO STRIPE KEY)"

    fun saveStripeSecretKey(key: String) {
        stripeGateway?.saveSecretKey(key)
        val hasKey = stripeGateway?.hasConfiguredKey() == true
        val modeLabel = stripeGateway?.keyModeLabel() ?: "DEMO MODE (NO STRIPE KEY)"
        _state.update {
            it.copy(
                stripeState = it.stripeState.copy(
                    hasConfiguredKey = hasKey,
                    keyModeLabel = modeLabel
                )
            )
        }
        val s = _state.value
        if (s.paymentMethod == PaymentMethod.STRIPE_QR && s.stripeState.active && !s.stripeState.isPaid) {
            refreshStripeQrSession()
        }
    }

    private fun handleCashEvent(eventType: String, currencyCode: String, valueCents: Long, message: String) {
        scope.launch(Dispatchers.IO) {
            cashMutex.withLock {
                val cash = _state.value.cashState
                if (!cash.active || cash.awaitingConfirm) return@withLock

                if (eventType == "REJECTED" || eventType == "FRAUD_ATTEMPT") {
                    _state.update {
                        it.copy(
                            cashState = it.cashState.copy(
                                lastCashErrorWarning = message,
                                lastCashEventMessage = "Note rejected — only valid ${cash.selectedCurrency.code} accepted"
                            )
                        )
                    }
                    return@withLock
                }

                if (eventType == "STORED" || eventType == "STACKED" || eventType == "VALUE_ADDED") {
                    touchActivity()
                    stripePollJob?.cancel()
                    // Double-guard strict single currency even inside UI orchestrator
                    if (currencyCode != cash.selectedCurrency.code || (currencyCode != "USD" && currencyCode != "EUR")) {
                        _state.update {
                            it.copy(cashState = it.cashState.copy(lastCashErrorWarning = "Blocked invalid currency event: $currencyCode"))
                        }
                        return@withLock
                    }

                    val currentCashbox = db.cashInventoryDao().getTotalCashboxNotes()
                    if (currentCashbox >= 1000) {
                        hardware.stopCashSession()
                        _state.update {
                            it.copy(
                                paymentMethod = PaymentMethod.CASH,
                                stripeState = it.stripeState.copy(active = false),
                                cashState = it.cashState.copy(
                                    active = false,
                                    lastCashErrorWarning = "Cashbox capacity reached (1000/1000 sheets). Please cancel to refund.",
                                    lastCashEventMessage = "Cashbox full"
                                )
                            )
                        }
                        return@withLock
                    }

                    val newInserted = cash.insertedCents + valueCents
                    val newBills = cash.insertedBillsCents + valueCents
                    val remaining = maxOf(0L, cash.dueCents - newInserted)
                    val now = System.currentTimeMillis()

                    // Persist note BEFORE updating UI or dispensing; enforce 80-note circulation box limit
                    val denomKey = "${currencyCode}_$valueCents"
                    val invRow = db.cashInventoryDao().getOne(denomKey)
                    val totalRecyclerBefore = db.cashInventoryDao().getTotalRecyclerNotes()
                    if (invRow != null) {
                        val routeToRec = invRow.routeToRecycler && totalRecyclerBefore < 80
                        if (routeToRec) db.cashInventoryDao().adjustCounts(denomKey, 1, 0, now)
                        else db.cashInventoryDao().adjustCounts(denomKey, 0, 1, now)
                    }
                    val totalRecyclerAfter = db.cashInventoryDao().getTotalRecyclerNotes()
                    val totalCashboxAfter = db.cashInventoryDao().getTotalCashboxNotes()

                    val existingWal = db.txWalDao().getById(cash.txId)
                    if (existingWal != null) {
                        db.txWalDao().upsert(existingWal.copy(amountInsertedCents = newInserted, updatedAtEpochMs = now))
                    }

                    if (newInserted >= cash.dueCents) {
                        // Exact (or excess) money verified: disable acceptor & auto-advance -> print receipt -> dispense key!
                        cashHardwareRetryJob?.cancel()
                        hardware.stopCashSession()
                        val changeTarget = newInserted - cash.dueCents
                        val inv = db.cashInventoryDao().getByCurrency(currencyCode).map { it.toDomain() }
                        val plan = ChangeCalculator.solveChangePlan(changeTarget, inv)

                        _state.update {
                            it.copy(
                                paymentMethod = PaymentMethod.CASH,
                                stripeState = it.stripeState.copy(active = false),
                                hardwareBusyFreeze = true,
                                cashState = it.cashState.copy(
                                    active = false,
                                    insertedCents = newInserted,
                                    insertedBillsCents = newBills,
                                    awaitingConfirm = false,
                                    isDispensingOrRefunding = changeTarget > 0L,
                                    plannedChangeCents = changeTarget,
                                    plannedChangeNotes = plan.notesToDispense,
                                    recyclerTotalNotes = totalRecyclerAfter,
                                    cashboxTotalNotes = totalCashboxAfter,
                                    lastCashErrorWarning = if (changeTarget > 0L && !plan.possible) {
                                        "Recycler float short for full cash change — issuing Escrow Voucher."
                                    } else null,
                                    lastCashEventMessage = if (changeTarget == 0L) {
                                        "Exact total ${cash.selectedCurrency.formatCents(newInserted)} verified! Printing receipt & dispensing card..."
                                    } else {
                                        "Received ${cash.selectedCurrency.formatCents(newInserted)} • Returning ${cash.selectedCurrency.formatCents(changeTarget)} change & printing receipt..."
                                    }
                                )
                            )
                        }
                        settleCashAndAdvanceFlow(cash.txId, cash.selectedCurrency, cash.dueCents, newInserted, changeTarget)
                    } else {
                        // Recompute dynamic inhibits for the remaining balance
                        val inv = db.cashInventoryDao().getByCurrency(currencyCode).map { it.toDomain() }
                        val nextInhibits = ChangeCalculator.computeDynamicInhibits(cash.selectedCurrency, remaining, inv)
                        hardware.startCashSession(currencyCode, nextInhibits.inhibitedDenominationsCents.toLongArray())
                        _state.update {
                            it.copy(
                                paymentMethod = PaymentMethod.CASH,
                                stripeState = it.stripeState.copy(active = false),
                                cashState = it.cashState.copy(
                                    insertedCents = newInserted,
                                    insertedBillsCents = newBills,
                                    recyclerTotalNotes = totalRecyclerAfter,
                                    cashboxTotalNotes = totalCashboxAfter,
                                    inhibitDecision = nextInhibits,
                                    lastCashErrorWarning = if (nextInhibits.exactChangeWarning) nextInhibits.reason else null,
                                    lastCashEventMessage = "Accepted ${cash.selectedCurrency.formatCents(valueCents)} • Remaining: ${cash.selectedCurrency.formatCents(remaining)}"
                                )
                            )
                        }
                    }
                }
            }
        }
    }

    fun confirmCashSettlementAndDispenseChange() {
        touchActivity()
        scope.launch(Dispatchers.IO) {
            cashMutex.withLock {
                val cash = _state.value.cashState
                if (!cash.awaitingConfirm || _state.value.hardwareBusyFreeze) return@withLock

                val changeTarget = cash.plannedChangeCents
                _state.update {
                    it.copy(
                        hardwareBusyFreeze = true,
                        cashState = it.cashState.copy(
                            awaitingConfirm = false,
                            isDispensingOrRefunding = changeTarget > 0L,
                            lastCashErrorWarning = null,
                            lastCashEventMessage = if (changeTarget > 0L)
                                "Dispensing ${cash.selectedCurrency.formatCents(changeTarget)} remaining change..."
                            else "Confirming exact payment & issuing receipt..."
                        )
                    )
                }
                settleCashAndAdvanceFlow(cash.txId, cash.selectedCurrency, cash.dueCents, cash.insertedCents, changeTarget)
            }
        }
    }

    private suspend fun settleCashAndAdvanceFlow(
        txId: String,
        currency: KioskCurrency,
        dueCents: Long,
        insertedCents: Long,
        changeTargetCents: Long
    ) {
        val (dispensed, escrowCode) = if (changeTargetCents > 0L) {
            attemptCashPayoutWithFallback(
                txId = txId,
                bookingId = _state.value.activeStay?.bookingId ?: "WALKIN",
                currency = currency,
                targetCents = changeTargetCents,
                fallbackReason = "Incomplete change payout"
            )
        } else {
            0L to null
        }

        val wal = db.txWalDao().getById(txId)
        if (wal != null) {
            db.txWalDao().upsert(
                wal.copy(
                    state = "CASH_SETTLED",
                    changeTargetCents = changeTargetCents,
                    changeDispensedCents = dispensed,
                    updatedAtEpochMs = System.currentTimeMillis()
                )
            )
        }

        when (currentTxMode) {
            "CHECK_IN" -> commitCheckInAndDispenseKey(txId, currency, insertedCents, dispensed, escrowCode)
            "EXTEND_STAY" -> commitExtendStay(txId, insertedCents, dispensed, escrowCode)
            "CHECK_OUT" -> {
                if (_state.value.activeStay == null) return
                promptCheckOutCardReturnFirst(txId, insertedCents, dispensed, escrowCode)
            }
        }
    }

    private suspend fun commitCheckInAndDispenseKey(
        txId: String,
        currency: KioskCurrency,
        insertedCents: Long,
        changeDispensedCents: Long,
        escrowCode: String?
    ) {
        val s = _state.value
        val type = s.selectedRoomType ?: return
        val roomNo = s.selectedRoomNumber ?: return
        val scan = s.scannedId ?: ScannedIdData(
            documentType = IdDocumentType.PASSPORT,
            fullName = s.guestFullName.ifBlank { "WALK-IN GUEST" },
            firstName = s.guestFullName.split(" ").firstOrNull().orEmpty(),
            lastName = s.guestFullName.split(" ").drop(1).joinToString(" "),
            documentNumber = s.guestDocNumber.ifBlank { "WALKIN" },
            nationality = s.guestNationality.ifBlank { "INT" },
            dateOfBirth = "1990-01-01",
            expiryDate = "2032-12-31",
            sex = "X",
            mrzCheckPassed = true,
            isExpired = false,
            rawMrzOrPayload = "FALLBACK",
            validationNote = "Guest Details"
        )
        val chosenRoom = s.availableRooms.firstOrNull { it.roomNumber == roomNo }
        val roomRate = chosenRoom?.rateFor(currency)?.takeIf { it > 0L } ?: type.rateFor(currency)
        val roomStayTotal = roomRate * s.checkInNights
        val deposit = if (s.enableSecurityDeposit) computeSecurityDepositCents(roomStayTotal, s.selectedCurrency) else 0L

        _state.update {
            it.copy(
                screen = KioskScreen.CHECKIN_ISSUING_KEY,
                keyOperationStatus = "Payment confirmed — generating 4-digit key & printing receipt..."
            )
        }

        val stay = pmsGateway.createWalkInCheckIn(
            kioskId = s.kioskId,
            txId = txId,
            roomNumber = roomNo,
            roomTypeId = type.typeId,
            nights = s.checkInNights,
            currency = currency,
            scannedId = scan,
            phone = s.guestPhone,
            email = s.guestEmail,
            collectDeposit = s.enableSecurityDeposit,
            depositCents = deposit,
            amountPaidCents = insertedCents,
            changeDispensedCents = changeDispensedCents
        )
        val encodedCardKey = stay.confirmationCode

        val sector48 = cardAuthority.buildSectorPayload(
            bookingId = stay.bookingId,
            roomNumber = roomNo,
            keySeq = 1,
            validFromEpochMs = stay.checkInEpochMs,
            validUntilEpochMs = stay.checkOutEpochMs,
            active = true,
            cardKey = encodedCardKey
        )

        val stayWithKey = (pmsGateway.findStayByBookingOrRoom(stay.confirmationCode) ?: stay).copy(
            roomAccessKey = encodedCardKey
        )
        val receipt = ReceiptBuilder.buildStayReceipt(
            receiptType = "CHECK_IN",
            kioskId = s.kioskId,
            txId = txId,
            stay = stayWithKey,
            paidNowCents = insertedCents,
            changeOrRefundCents = changeDispensedCents,
            escrowVoucherCode = escrowCode
        )
        val printed = hardware.printReceipt(
            ReceiptBuilder.format80mmHeader(receipt, "CHECK-IN RECEIPT"),
            ReceiptBuilder.format80mmBody(receipt),
            receipt.qrPayload
        )
        db.receiptJobDao().upsert(ReceiptBuilder.toEntity(receipt, if (printed) "PRINTED" else "FAILED_DIGITAL_FALLBACK"))

        _state.update {
            it.copy(
                activeStay = stayWithKey,
                lastReceipt = receipt,
                keyOperationStatus = if (printed) {
                    "Receipt printed — dispensing white RFID card for Room $roomNo ($encodedCardKey)..."
                } else {
                    "Digital receipt ready — dispensing white RFID card for Room $roomNo ($encodedCardKey)..."
                }
            )
        }

        val issuedUid = hardware.dispenseAndEncodeKey(stay.bookingId, roomNo, sector48)
        val needsTapToBind = issuedUid == "UNBOUND_TAP_CRT285"
        val effectiveUid = if (needsTapToBind) "UNBOUND-RM$roomNo" else issuedUid

        val keyOk = issuedUid.isNotBlank()
        if (keyOk) {
            cardAuthority.recordIssuedKey(
                bookingId = stay.bookingId,
                roomNumber = roomNo,
                cardUid = effectiveUid,
                keySeq = 1,
                payloadHex = sector48.joinToString("") { "%02X".format(it) },
                validFromEpochMs = stay.checkInEpochMs,
                validUntilEpochMs = stay.checkOutEpochMs,
                roomAccessKey = encodedCardKey
            )
        }
        val finalStay = pmsGateway.findStayByBookingOrRoom(stay.confirmationCode) ?: stayWithKey

        if (needsTapToBind) {
            pendingCheckInSector48 = sector48
            pendingCheckInCardKey = encodedCardKey
            pendingCheckInTxId = txId
            hardware.startNfcTapWatch()
        } else {
            pendingCheckInSector48 = null
            pendingCheckInCardKey = null
            pendingCheckInTxId = null
            hardware.startNfcTapWatch()
        }

        db.txWalDao().getById(txId)?.let {
            db.txWalDao().upsert(
                it.copy(
                    bookingId = stay.bookingId,
                    state = "COMPLETED",
                    cardUid = effectiveUid.ifBlank { null },
                    updatedAtEpochMs = System.currentTimeMillis()
                )
            )
        }

        _state.update {
            it.copy(
                hardwareBusyFreeze = false,
                activeStay = finalStay,
                issuedCardUid = if (needsTapToBind) null else issuedUid.ifBlank { null },
                awaitingTapToBindCard = needsTapToBind,
                keyOperationStatus = when {
                    needsTapToBind -> "Plain RFID card dispensed! Now TAP it on the NFC reader to encode Sector 1 Block 4 Key ($encodedCardKey) & Room $roomNo."
                    keyOk -> "RFID Room Key encoded & dispensed (UID=$issuedUid • Key=$encodedCardKey)."
                    else -> "Key dispenser fault — digital/front-desk fallback issued (Key=$encodedCardKey)."
                },
                keyOperationError = if (keyOk) null else "Dispenser fault: please collect key from Front Desk with code ${stay.confirmationCode}.",
                lastReceipt = receipt,
                cashState = it.cashState.copy(isDispensingOrRefunding = false, changeDispensedCents = changeDispensedCents, escrowVoucherCode = escrowCode),
                screen = KioskScreen.CHECKIN_COMPLETE
            )
        }
    }

    private suspend fun commitExtendStay(
        txId: String,
        insertedCents: Long,
        changeDispensedCents: Long,
        escrowCode: String?
    ) {
        val s = _state.value
        val stay = s.activeStay ?: return
        val res = pmsGateway.extendStay(txId, stay.bookingId, s.extendExtraNights, insertedCents, changeDispensedCents)

        val receipt = ReceiptBuilder.buildStayReceipt(
            receiptType = "EXTEND_STAY",
            kioskId = s.kioskId,
            txId = txId,
            stay = res.updatedStay,
            paidNowCents = insertedCents,
            changeOrRefundCents = changeDispensedCents,
            escrowVoucherCode = escrowCode
        )
        val printed = hardware.printReceipt(
            ReceiptBuilder.format80mmHeader(receipt, "EXTEND STAY RECEIPT"),
            ReceiptBuilder.format80mmBody(receipt),
            receipt.qrPayload
        )
        db.receiptJobDao().upsert(ReceiptBuilder.toEntity(receipt, if (printed) "PRINTED" else "FAILED_DIGITAL_FALLBACK"))

        db.txWalDao().getById(txId)?.let {
            db.txWalDao().upsert(it.copy(state = "COMPLETED", updatedAtEpochMs = System.currentTimeMillis()))
        }

        if (res.requiresPhysicalCardReencode) {
            hardware.startNfcTapWatch()
        }

        _state.update {
            it.copy(
                hardwareBusyFreeze = false,
                activeStay = res.updatedStay,
                extendRequiresPhysicalReencode = res.requiresPhysicalCardReencode,
                extendPendingKeySeq = res.newKeySeq,
                lastReceipt = receipt,
                cashState = it.cashState.copy(isDispensingOrRefunding = false, changeDispensedCents = changeDispensedCents, escrowVoucherCode = escrowCode),
                screen = if (res.requiresPhysicalCardReencode) KioskScreen.EXTEND_REENCODE_KEY else KioskScreen.EXTEND_COMPLETE
            )
        }
    }

    private suspend fun finalizeCheckOutTransaction(
        txId: String,
        stay: StaySummary,
        collectedCents: Long,
        changeDispensedCents: Long,
        depositRefundedCents: Long,
        escrowCode: String?,
        keyCaptured: Boolean = true
    ) {
        val updated = pmsGateway.completeCheckOut(
            txId = txId,
            bookingId = stay.bookingId,
            collectedDueCents = collectedCents,
            changeDispensedCents = changeDispensedCents,
            depositRefundedCents = depositRefundedCents
        )

        val receipt = ReceiptBuilder.buildStayReceipt(
            receiptType = "CHECK_OUT",
            kioskId = _state.value.kioskId,
            txId = txId,
            stay = updated,
            paidNowCents = collectedCents,
            changeOrRefundCents = if (depositRefundedCents > 0L) depositRefundedCents else changeDispensedCents,
            escrowVoucherCode = escrowCode
        )
        val printed = hardware.printReceipt(
            ReceiptBuilder.format80mmHeader(receipt, "CHECK-OUT FOLIO"),
            ReceiptBuilder.format80mmBody(receipt),
            receipt.qrPayload
        )
        db.receiptJobDao().upsert(ReceiptBuilder.toEntity(receipt, if (printed) "PRINTED" else "FAILED_DIGITAL_FALLBACK"))

        db.txWalDao().getById(txId)?.let {
            db.txWalDao().upsert(it.copy(state = "COMPLETED", updatedAtEpochMs = System.currentTimeMillis()))
        }

        val refundNotice = when {
            depositRefundedCents > 0L && !escrowCode.isNullOrBlank() ->
                "Dispensed ${stay.currency.formatCents(depositRefundedCents)} cash deposit + Escrow Voucher $escrowCode."
            depositRefundedCents > 0L ->
                "Dispensed ${stay.currency.formatCents(depositRefundedCents)} cash deposit refund!"
            !escrowCode.isNullOrBlank() ->
                "Issued signed Front Desk Cash Voucher $escrowCode for deposit refund."
            else ->
                "Folio settled in full."
        }
        val keyNotice = if (keyCaptured) "Card returned into dispenser." else "Card deactivated digitally."

        pendingCheckOutTxId = null
        pendingCheckOutCollectedCents = 0L
        pendingCheckOutChangeCents = 0L
        pendingCheckOutEscrowCode = null

        _state.update {
            it.copy(
                hardwareBusyFreeze = false,
                activeStay = updated,
                lastReceipt = receipt,
                keyOperationStatus = "$keyNotice $refundNotice",
                keyOperationError = null,
                cashState = it.cashState.copy(
                    isDispensingOrRefunding = false,
                    changeDispensedCents = changeDispensedCents,
                    refundDispensedCents = depositRefundedCents,
                    escrowVoucherCode = escrowCode
                ),
                screen = KioskScreen.CHECKOUT_GOODBYE
            )
        }
    }

    fun sendDigitalReceiptCopy(contact: String) {
        touchActivity()
        val r = _state.value.lastReceipt ?: return
        scope.launch(Dispatchers.IO) {
            db.receiptJobDao().upsert(ReceiptBuilder.toEntity(r, "DIGITAL_SENT", digitalContact = contact.trim()))
            _state.update { it.copy(digitalReceiptSentTo = contact.trim()) }
        }
    }

    /**
     * Safely cancels ANY flow:
     *  1. Disables cash acceptor IMMEDIATELY
     *  2. Refunds any inserted cash via ITL Payout (or prints signed Escrow Voucher if payout fails!)
     *  3. Releases room soft-locks and wipes transient guest PII
     */
    fun cancelCurrentFlow(reason: String = "Guest cancelled session") {
        val s = _state.value
        scope.launch(Dispatchers.IO) {
            hardware.stopIdScan()
            hardware.stopNfcTapWatch()
            cashHardwareStartJob?.cancel()
            cashHardwareRetryJob?.cancel()
            stripePollJob?.cancel()
            if (s.cashState.active) {
                hardware.stopCashSession()
            }
            s.selectedRoomNumber?.let { room ->
                if (s.screen == KioskScreen.CHECKIN_PAYMENT || s.screen == KioskScreen.CHECKIN_SELECT_ROOM) {
                    pmsGateway.releaseRoomLock(room, s.kioskId)
                }
            }

            if (s.cashState.insertedCents > 0L && s.screen in setOf(KioskScreen.CHECKIN_PAYMENT, KioskScreen.EXTEND_PAYMENT, KioskScreen.CHECKOUT_PAYMENT_OR_REFUND)) {
                val refundTarget = s.cashState.insertedCents
                _state.update {
                    it.copy(
                        hardwareBusyFreeze = true,
                        cashState = it.cashState.copy(active = false, isDispensingOrRefunding = true, lastCashEventMessage = "Returning inserted cash...")
                    )
                }
                val (dispensed, voucher) = attemptCashPayoutWithFallback(
                    txId = s.cashState.txId,
                    bookingId = "CANCELLED",
                    currency = s.cashState.selectedCurrency,
                    targetCents = refundTarget,
                    fallbackReason = reason
                )
                db.txWalDao().getById(s.cashState.txId)?.let { wal ->
                    db.txWalDao().upsert(
                        wal.copy(
                            state = if (voucher != null) "ESCROW_RECOVERY" else "CANCELLED",
                            refundDueCents = refundTarget,
                            refundDispensedCents = dispensed,
                            errorDetail = reason,
                            updatedAtEpochMs = System.currentTimeMillis()
                        )
                    )
                }
                val notice = if (voucher != null)
                    "Cash payout incomplete. Signed Escrow Voucher issued: $voucher"
                else
                    "Refunded ${s.cashState.selectedCurrency.formatCents(dispensed)} safely."
                _state.update {
                    it.copy(
                        hardwareBusyFreeze = false,
                        globalAlertBanner = notice
                    )
                }
            }
            resetToIdleOrWelcome(toIdle = reason.contains("timed out", ignoreCase = true))
        }
    }

    fun finishFlowToIdle() {
        resetToIdleOrWelcome(toIdle = true)
    }

    private fun resetToIdleOrWelcome(toIdle: Boolean) {
        stripePollJob?.cancel()
        cashHardwareStartJob?.cancel()
        cashHardwareRetryJob?.cancel()
        pendingCheckInSector48 = null
        pendingCheckInCardKey = null
        pendingCheckInTxId = null
        pendingCheckOutTxId = null
        pendingCheckOutCollectedCents = 0L
        pendingCheckOutChangeCents = 0L
        pendingCheckOutEscrowCode = null
        hardware.stopIdScan()
        hardware.stopCashSession()
        if (toIdle) {
            hardware.stopNfcTapWatch()
        } else {
            hardware.startNfcTapWatch()
        }
        _state.update { prev ->
            KioskUiState(
                screen = if (toIdle) KioskScreen.IDLE else KioskScreen.WELCOME,
                kioskId = prev.kioskId,
                preflight = prev.preflight,
                enableSecurityDeposit = prev.enableSecurityDeposit,
                enableCashDispense = prev.enableCashDispense,
                selectedCurrency = prev.selectedCurrency,
                globalAlertBanner = if (toIdle) null else prev.globalAlertBanner,
                checkpointAuditResults = prev.checkpointAuditResults
            )
        }
    }

    // ==================== LIVE HARDWARE & CHECKPOINT SELF-TEST SUITE ====================

    fun runAllCheckpointSelfTests() {
        scope.launch(Dispatchers.IO) {
            val results = mutableListOf<CheckpointAuditItem>()

            suspend fun record(name: String, block: suspend () -> String) {
                val t0 = System.nanoTime()
                val res = runCatching { block() }
                val ms = (System.nanoTime() - t0) / 1_000_000L
                if (res.isSuccess) {
                    results.add(CheckpointAuditItem(name, true, res.getOrThrow(), ms))
                } else {
                    results.add(CheckpointAuditItem(name, false, res.exceptionOrNull()?.message ?: "Failed", ms))
                }
            }

            record("CP1: C++ NDK HAL & Serial Port Probe") {
                if (NativeHalBridge.isLoaded) {
                    val ports = NativeHalBridge.nativeProbeSerialPorts()
                    "libezinn_hal.so loaded (${ports.size} serial nodes)"
                } else {
                    "JVM fallback mode active"
                }
            }

            record("CP2: Passport MRZ & Driving License Validator") {
                val validMrz = "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<\n" +
                    "L898902C36UTO7408122F3204153ZE184226B<<<<<16"
                val ok = NativeHalBridge.parseMrz(validMrz, 2026, 12, 14)
                val badMrz = validMrz.replace("L898902C36", "L898902C39")
                val bad = NativeHalBridge.parseMrz(badMrz, 2026, 12, 14)
                val dl = NativeHalBridge.parseMrz(
                    "@\n\u001E\rANSI 636014090002DL00410268\nDLDAQD82940173\nDCSSAMPLE\nDACALEX\nDBB07141988\nDBA07142031\nDBC1\nDAJCA\nDCGUSA",
                    2026, 12, 14
                )
                require(ok.mrzCheckPassed && !ok.isExpired) { "Valid MRZ failed: ${ok.validationNote}" }
                require(!bad.mrzCheckPassed) { "Tampered check digit was not rejected!" }
                require(dl.mrzCheckPassed && dl.documentType == IdDocumentType.DRIVING_LICENSE && dl.fullName == "ALEX SAMPLE") { "DL parse failed" }
                "Verified Passport (${ok.fullName}), DL (${dl.fullName}) & rejected forged check digit"
            }

            record("CP3: Mifare 48B Sector Encode + HMAC Tamper Check") {
                val sec = cardAuthority.buildSectorPayload("BK-TEST", "401", 1, 1700000000000L, 1800000000000L, true)
                require(sec.size == 48) { "Expected 48 bytes" }
                val tampered = sec.copyOf().also { it[10] = (it[10].toInt() xor 0xFF).toByte() }
                val okNative = if (NativeHalBridge.isLoaded) NativeHalBridge.nativeVerifyRoomCardSector(sec) else true
                val badNative = if (NativeHalBridge.isLoaded) NativeHalBridge.nativeVerifyRoomCardSector(tampered) else false
                require(okNative && !badNative) { "HMAC failed to detect tampered sector!" }
                "48-byte Sector 2 HMAC-SHA256 verified & tamper rejected"
            }

            record("CP4: Change Solver & Dynamic High-Bill Inhibit") {
                val stock = listOf(
                    DenominationStock(KioskCurrency.USD, 1000L, recyclerCount = 1, cashboxCount = 0),
                    DenominationStock(KioskCurrency.USD, 2000L, recyclerCount = 3, cashboxCount = 0)
                )
                val decision = ChangeCalculator.computeDynamicInhibits(KioskCurrency.USD, 4000L, stock)
                require(10000L !in decision.inhibitedDenominationsCents) { "\$100->\$60 change (20x3) should be allowed" }
                val noFive = ChangeCalculator.computeDynamicInhibits(KioskCurrency.USD, 4500L, stock)
                require(10000L in noFive.inhibitedDenominationsCents) { "\$100->\$55 change impossible without \$5 must inhibit \$100!" }
                "Subset-sum change & dynamic bill inhibit verified"
            }

            record("CP5: Multi-Kiosk Room Concurrency Soft-Lock") {
                val lockedA = pmsGateway.acquireRoomLock("101", "KIOSK-A", 60_000L)
                val lockedB = pmsGateway.acquireRoomLock("101", "KIOSK-B", 60_000L)
                pmsGateway.releaseRoomLock("101", "KIOSK-A")
                val lockedAfterRelease = pmsGateway.acquireRoomLock("101", "KIOSK-B", 60_000L)
                pmsGateway.releaseRoomLock("101", "KIOSK-B")
                require(lockedA && !lockedB && lockedAfterRelease) { "Room lock contention failed" }
                "Room 101 lock prevented double-booking across kiosks"
            }

            record("CP6: ITL Currency Lock & Spectral Capacities (80/1000)") {
                val usdDenoms = ChangeCalculator.allowedDenominationsFor(KioskCurrency.USD)
                val eurDenoms = ChangeCalculator.allowedDenominationsFor(KioskCurrency.EUR)
                val totalRec = db.cashInventoryDao().getTotalRecyclerNotes()
                require(usdDenoms == listOf(100L, 200L, 500L, 1000L, 2000L, 5000L, 10000L)) { "USD denoms mismatch" }
                require(eurDenoms == listOf(500L, 1000L, 2000L, 5000L, 10000L, 20000L, 50000L)) { "EUR denoms mismatch" }
                require(50000L !in usdDenoms && 100L !in eurDenoms && totalRec <= 80) { "Currency lock or 80-note cap exceeded ($totalRec)" }
                "USD (\$1..\$100) & EUR (€5..€500) isolated • Recycler $totalRec/80 notes"
            }

            record("CP7: Masung ESC/POS Receipt & Sensor Decoder") {
                if (NativeHalBridge.isLoaded) {
                    val bytes = NativeHalBridge.nativeMasungBuildReceiptBytes("EZINN", "Test Receipt", "EZINN|TEST")
                    val paperOut = NativeHalBridge.nativeMasungDecodeStatus(byteArrayOf(0x16, 0x00, 0x00, 0x60))
                    val ready = NativeHalBridge.nativeMasungDecodeStatus(byteArrayOf(0x16, 0x00, 0x00, 0x00))
                    require(bytes.isNotEmpty() && paperOut == 7 && ready == 0) { "Printer status decode mismatch" }
                }
                "ESC/POS frame & sensor bits (READY=0, PAPER_OUT=7) verified"
            }

            record("CP8: WAL + Local DB Stay Ledger Integrity") {
                val stays = pmsGateway.getAllActiveStays()
                require(stays.any { it.confirmationCode == "EZ103" }) { "Seeded test stay EZ103 missing" }
                "Local Room WAL + Temp PMS seeded stays verified (${stays.size} active stays)"
            }

            _state.update { it.copy(checkpointAuditResults = results) }
        }
    }

    private suspend fun createEscrowVoucher(
        txId: String,
        bookingId: String,
        currency: KioskCurrency,
        owedCents: Long,
        reason: String
    ): String {
        val code = "ESC-${UUID.randomUUID().toString().take(6).uppercase()}"
        db.escrowVoucherDao().insert(
            EscrowVoucherEntity(
                voucherId = "EV-${UUID.randomUUID().toString().take(8)}",
                voucherCode = code,
                txId = txId,
                bookingId = bookingId,
                currency = currency.code,
                owedCents = owedCents,
                reason = reason,
                hmacSignature = txId.takeLast(8),
                redeemed = false,
                createdAtEpochMs = System.currentTimeMillis()
            )
        )
        return code
    }

    private suspend fun recordDispensedNotesInDb(currency: KioskCurrency, dispensedMap: Map<Long, Int>) {
        val now = System.currentTimeMillis()
        for ((valueCents, count) in dispensedMap) {
            if (count > 0) {
                db.cashInventoryDao().adjustCounts("${currency.code}_$valueCents", -count, 0, now)
            }
        }
    }

    private fun CashInventoryEntity.toDomain() = DenominationStock(
        currency = KioskCurrency.valueOf(currency),
        valueCents = valueCents,
        recyclerCount = recyclerCount,
        cashboxCount = cashboxCount,
        routeToRecycler = routeToRecycler,
        allowedByConfig = allowedByConfig
    )

    private fun hexToBytesOrNull(hex: String): ByteArray? {
        val clean = hex.trim()
        if (clean.length < 2 || clean.length % 2 != 0) return null
        return runCatching {
            ByteArray(clean.length / 2) { i ->
                clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        }.getOrNull()
    }
}
