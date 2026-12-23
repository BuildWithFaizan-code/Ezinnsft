package com.ezinn.kiosk.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import com.ezinn.kiosk.orchestrator.KioskOrchestrator
import com.ezinn.kiosk.orchestrator.KioskScreen
import com.ezinn.kiosk.ui.components.HardwareDiagnosticSheet
import com.ezinn.kiosk.ui.components.InactivityCountdownModal
import com.ezinn.kiosk.ui.components.KioskTopChrome
import com.ezinn.kiosk.ui.theme.EzinnColors

@Composable
fun KioskRootApp(orchestrator: KioskOrchestrator) {
    val uiState by orchestrator.state.collectAsState()
    val snapshots by orchestrator.hardware.deviceSnapshots.collectAsState()
    val isSim by orchestrator.hardware.isSimulationMode.collectAsState()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(EzinnColors.BgObsidian)
    ) {
        if (uiState.screen == KioskScreen.IDLE) {
            IdleScreen(onWake = { orchestrator.wakeFromIdle() })
        } else {
            Column(modifier = Modifier.fillMaxSize()) {
                val backAction: (() -> Unit)? = when (uiState.screen) {
                    KioskScreen.CHECKIN_ROOM_TYPE,
                    KioskScreen.RESERVE_RETRIEVE,
                    KioskScreen.ROOM_KEY_DEMO,
                    KioskScreen.EXTEND_TAP_OR_LOOKUP,
                    KioskScreen.CHECKOUT_TAP_OR_LOOKUP -> ({ orchestrator.cancelCurrentFlow("Returned to Welcome") })
                    KioskScreen.CHECKIN_SCAN_ID -> ({ orchestrator.startWalkInCheckIn() })
                    KioskScreen.CHECKIN_ENTER_DETAILS -> ({ orchestrator.proceedToScanId() })
                    KioskScreen.CHECKIN_SELECT_ROOM -> ({ orchestrator.goBackFromSelectRoom() })
                    KioskScreen.CHECKIN_PAYMENT -> if (uiState.cashState.insertedCents == 0L && !uiState.cashState.awaitingConfirm && !uiState.hardwareBusyFreeze) {
                        { orchestrator.goBackFromCheckInPayment() }
                    } else null
                    KioskScreen.EXTEND_SUMMARY -> ({ orchestrator.startExtendStay() })
                    KioskScreen.EXTEND_DURATION -> ({ orchestrator.startExtendStay() })
                    KioskScreen.EXTEND_REVIEW -> ({ orchestrator.confirmStayForExtension() })
                    KioskScreen.CHECKOUT_REVIEW -> ({ orchestrator.startCheckOut() })
                    else -> null
                }

                KioskTopChrome(
                    uiState = uiState,
                    snapshots = snapshots,
                    isSimulationMode = isSim,
                    onOpenDiagnostics = { orchestrator.openDiagnosticBench(true) },
                    onRemoteHelp = { orchestrator.toggleRemoteHelp(true) },
                    onCancelFlow = { orchestrator.cancelCurrentFlow("Guest tapped cancel") },
                    onBack = backAction
                )

                Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                    when (uiState.screen) {
                        KioskScreen.IDLE -> Unit
                        KioskScreen.WELCOME -> WelcomeScreen(
                            uiState = uiState,
                            onCheckInWalkIn = { orchestrator.startWalkInCheckIn() },
                            onRetrieveBooking = { orchestrator.openRetrieveReservationSlot() },
                            onExtendStay = { orchestrator.startExtendStay() },
                            onCheckOut = { orchestrator.startCheckOut() },
                            onOpenRoomKeyDemo = { orchestrator.openRoomKeyDemo() }
                        )

                        KioskScreen.ROOM_KEY_DEMO -> RoomKeyDemoScreen(uiState, orchestrator)

                        KioskScreen.CHECKIN_ROOM_TYPE -> CheckInRoomTypeScreen(uiState, orchestrator)
                        KioskScreen.CHECKIN_SCAN_ID -> CheckInScanIdScreen(uiState, orchestrator)
                        KioskScreen.CHECKIN_ENTER_DETAILS -> CheckInEnterDetailsScreen(uiState, orchestrator)
                        KioskScreen.CHECKIN_SELECT_ROOM -> CheckInSelectRoomScreen(uiState, orchestrator)
                        KioskScreen.CHECKIN_PAYMENT -> CheckInPaymentScreen(uiState, orchestrator)
                        KioskScreen.CHECKIN_ISSUING_KEY -> CheckInIssuingKeyScreen(uiState)
                        KioskScreen.CHECKIN_COMPLETE -> CheckInCompleteScreen(uiState, orchestrator)

                        KioskScreen.RESERVE_RETRIEVE -> RetrieveBookingReservedSlotScreen(
                            uiState = uiState,
                            orchestrator = orchestrator,
                            onBackToWelcome = { orchestrator.cancelCurrentFlow("Closed reserved slot") }
                        )

                        KioskScreen.EXTEND_TAP_OR_LOOKUP -> TapOrLookupStayScreen(
                            title = "Tap Room Key Card on NFC Pad",
                            subtitle = "Place your room card flat on the top-right T-603 NFC reader to fetch your stay.",
                            uiState = uiState,
                            orchestrator = orchestrator
                        )
                        KioskScreen.EXTEND_SUMMARY -> ExtendStaySummaryScreen(uiState, orchestrator)
                        KioskScreen.EXTEND_DURATION -> ExtendDurationScreen(uiState, orchestrator)
                        KioskScreen.EXTEND_REVIEW -> ExtendReviewScreen(uiState, orchestrator)
                        KioskScreen.EXTEND_PAYMENT -> ExtendPaymentScreen(uiState, orchestrator)
                        KioskScreen.EXTEND_REENCODE_KEY -> ExtendReencodeKeyScreen(uiState, orchestrator)
                        KioskScreen.EXTEND_COMPLETE -> ExtendCompleteScreen(uiState, orchestrator)

                        KioskScreen.CHECKOUT_TAP_OR_LOOKUP -> TapOrLookupStayScreen(
                            title = "Tap Room Key Card or Enter Booking Code",
                            subtitle = "Tap your room key on T-603 (or insert into K750-L) to review your final folio.",
                            uiState = uiState,
                            orchestrator = orchestrator
                        )
                        KioskScreen.CHECKOUT_REVIEW -> CheckOutReviewScreen(uiState, orchestrator)
                        KioskScreen.CHECKOUT_PAYMENT_OR_REFUND -> CheckOutPaymentOrRefundScreen(uiState, orchestrator)
                        KioskScreen.CHECKOUT_RETURN_AND_WIPE_KEY -> CheckOutReturnAndWipeKeyScreen(uiState, orchestrator)
                        KioskScreen.CHECKOUT_GOODBYE -> CheckOutGoodbyeScreen(uiState, orchestrator)
                    }
                }
            }
        }

        if (uiState.inactivityWarningVisible) {
            InactivityCountdownModal(
                remainingSec = uiState.inactivityRemainingSec,
                onContinue = { orchestrator.touchActivity() },
                onCancelNow = { orchestrator.cancelCurrentFlow("Guest ended session on timeout prompt") }
            )
        }

        if (uiState.remoteHelpOpen) {
            RemoteHelpOverlay(
                kioskId = uiState.kioskId,
                onResumeStep = { orchestrator.toggleRemoteHelp(false) },
                onCancelAndExit = {
                    orchestrator.toggleRemoteHelp(false)
                    orchestrator.cancelCurrentFlow("Guest cancelled from Remote Help")
                }
            )
        }

        if (uiState.diagnosticSheetOpen) {
            HardwareDiagnosticSheet(
                orchestrator = orchestrator,
                onClose = { orchestrator.openDiagnosticBench(false) }
            )
        }
    }
}
