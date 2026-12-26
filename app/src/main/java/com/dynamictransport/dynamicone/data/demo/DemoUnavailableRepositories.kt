package com.dynamictransport.dynamicone.data.demo

import com.dynamictransport.dynamicone.domain.model.ActionReceipt
import com.dynamictransport.dynamicone.domain.model.ActionRejection
import com.dynamictransport.dynamicone.domain.model.ActionResult
import com.dynamictransport.dynamicone.domain.model.AttendanceDirection
import com.dynamictransport.dynamicone.domain.model.AttendanceMonth
import com.dynamictransport.dynamicone.domain.model.AttendanceStatus
import com.dynamictransport.dynamicone.domain.model.CashPaymentList
import com.dynamictransport.dynamicone.domain.model.CashPaymentLookup
import com.dynamictransport.dynamicone.domain.model.CashPaymentScope
import com.dynamictransport.dynamicone.domain.model.CashPaymentState
import com.dynamictransport.dynamicone.domain.model.LeavePlanDraft
import com.dynamictransport.dynamicone.domain.model.LeavePlanOverview
import com.dynamictransport.dynamicone.domain.model.LeavePlanSendResult
import com.dynamictransport.dynamicone.domain.model.LocalLeavePlanCommand
import com.dynamictransport.dynamicone.domain.model.CashSignResult
import com.dynamictransport.dynamicone.domain.model.LocalCashSignature
import com.dynamictransport.dynamicone.domain.model.CheckTemplate
import com.dynamictransport.dynamicone.domain.model.Conversation
import com.dynamictransport.dynamicone.domain.model.ConversationList
import com.dynamictransport.dynamicone.domain.model.DocumentContentResult
import com.dynamictransport.dynamicone.domain.model.DocumentRequirements
import com.dynamictransport.dynamicone.domain.model.DrawnSignature
import com.dynamictransport.dynamicone.domain.model.DriverTimes
import com.dynamictransport.dynamicone.domain.model.ExecutionAction
import com.dynamictransport.dynamicone.domain.model.HrContentProblem
import com.dynamictransport.dynamicone.domain.model.HrContentResult
import com.dynamictransport.dynamicone.domain.model.HrDocumentLists
import com.dynamictransport.dynamicone.domain.model.HrDocumentLookup
import com.dynamictransport.dynamicone.domain.model.HrSignResult
import com.dynamictransport.dynamicone.domain.model.LocalPunch
import com.dynamictransport.dynamicone.domain.model.LocalShiftCommand
import com.dynamictransport.dynamicone.domain.model.MonthlyPayroll
import com.dynamictransport.dynamicone.domain.model.PendingTripAction
import com.dynamictransport.dynamicone.domain.model.PersonnelDocumentHistory
import com.dynamictransport.dynamicone.domain.model.PunchResult
import com.dynamictransport.dynamicone.domain.model.RefreshResult
import com.dynamictransport.dynamicone.domain.model.ShiftCommandResult
import com.dynamictransport.dynamicone.domain.model.ShiftStartDraft
import com.dynamictransport.dynamicone.domain.model.SignedDocument
import com.dynamictransport.dynamicone.domain.model.SnapshotCamera
import com.dynamictransport.dynamicone.domain.model.SnapshotDecision
import com.dynamictransport.dynamicone.domain.model.SnapshotFailure
import com.dynamictransport.dynamicone.domain.model.SnapshotOutcome
import com.dynamictransport.dynamicone.domain.model.SnapshotRequest
import com.dynamictransport.dynamicone.domain.model.TripExecution
import com.dynamictransport.dynamicone.domain.model.TripTrailerState
import com.dynamictransport.dynamicone.domain.model.VehicleDocumentsSnapshot
import com.dynamictransport.dynamicone.domain.model.VehicleInfo
import com.dynamictransport.dynamicone.domain.model.VehicleLookup
import com.dynamictransport.dynamicone.domain.model.VehiclePositionState
import com.dynamictransport.dynamicone.domain.model.WakeUpCall
import com.dynamictransport.dynamicone.domain.model.WakeUpDecision
import com.dynamictransport.dynamicone.domain.model.WakeUpOutcome
import com.dynamictransport.dynamicone.domain.repository.AttendanceRepository
import com.dynamictransport.dynamicone.domain.repository.CashPaymentRepository
import com.dynamictransport.dynamicone.domain.repository.HelpVideoRepository
import com.dynamictransport.dynamicone.domain.model.HelpVideoEntry
import com.dynamictransport.dynamicone.domain.repository.LeavePlanRepository
import com.dynamictransport.dynamicone.domain.repository.DailyShiftRepository
import com.dynamictransport.dynamicone.domain.repository.DriverTimesRepository
import com.dynamictransport.dynamicone.domain.repository.HrDocumentRepository
import com.dynamictransport.dynamicone.domain.repository.MessageRepository
import com.dynamictransport.dynamicone.domain.repository.MyDocumentRepository
import com.dynamictransport.dynamicone.domain.repository.PayrollRepository
import com.dynamictransport.dynamicone.domain.repository.RoadSnapshotRepository
import com.dynamictransport.dynamicone.domain.repository.SignedDocumentRepository
import com.dynamictransport.dynamicone.domain.repository.TripExecutionRepository
import com.dynamictransport.dynamicone.domain.repository.VehicleCheckRepository
import com.dynamictransport.dynamicone.domain.repository.VehicleDocumentRepository
import com.dynamictransport.dynamicone.domain.repository.VehiclePositionRepository
import com.dynamictransport.dynamicone.domain.repository.WakeUpCallRepository
import java.io.File
import java.time.Instant
import java.time.YearMonth
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import com.dynamictransport.dynamicone.domain.model.NewStockPart
import com.dynamictransport.dynamicone.domain.model.StockDestination
import com.dynamictransport.dynamicone.domain.model.StockFailure
import com.dynamictransport.dynamicone.domain.model.StockMovement
import com.dynamictransport.dynamicone.domain.model.StockPart
import com.dynamictransport.dynamicone.domain.model.StockPartList
import com.dynamictransport.dynamicone.domain.model.StockResult
import com.dynamictransport.dynamicone.domain.model.StockSaved
import com.dynamictransport.dynamicone.domain.model.StockTarget
import com.dynamictransport.dynamicone.domain.repository.WorkshopStockRepository
import java.math.BigDecimal

// Driver API features the in-app demo backend does not simulate. The demo shows them as unavailable
// instead of inventing trip plans, pay, personnel documents or conversations.

object UnavailableTripExecutionRepository : TripExecutionRepository {
    override fun observeExecution(tripId: String): Flow<TripExecution?> = flowOf(null)
    override fun observePendingAction(tripId: String): Flow<PendingTripAction?> = flowOf(null)
    override fun observeReceipts(tripId: String): Flow<List<ActionReceipt>> = flowOf(emptyList())
    override suspend fun refreshReceipts(tripId: String): RefreshResult = RefreshResult.NOT_SUPPORTED
    override suspend fun submit(tripId: String, action: ExecutionAction, note: String?): ActionResult =
        ActionResult.Rejected(ActionRejection.NOT_SUPPORTED)
    override suspend fun recordSealNumber(tripId: String, action: ExecutionAction, sealNumber: String): ActionResult =
        ActionResult.Rejected(ActionRejection.NOT_SUPPORTED)
    override suspend fun resendPending(tripId: String): ActionResult = ActionResult.Rejected(ActionRejection.NOT_SUPPORTED)
    override suspend fun discardPending(tripId: String): RefreshResult = RefreshResult.NOT_SUPPORTED
    override fun observeTrailers(tripId: String): Flow<TripTrailerState?> = flowOf(null)
    override suspend fun refreshTrailers(tripId: String): RefreshResult = RefreshResult.NOT_SUPPORTED
    override suspend fun confirmTrailer(tripId: String, trailerId: String): ActionResult =
        ActionResult.Rejected(ActionRejection.NOT_SUPPORTED)
}

object UnavailablePayrollRepository : PayrollRepository {
    override fun observePayroll(month: YearMonth): Flow<MonthlyPayroll?> = flowOf(null)
    override suspend fun refresh(month: YearMonth): RefreshResult = RefreshResult.NOT_SUPPORTED
}

object UnavailableSignedDocumentRepository : SignedDocumentRepository {
    override fun observeDocuments(): Flow<List<SignedDocument>?> = flowOf(null)
    override fun observeCanLoadMore(): Flow<Boolean> = flowOf(false)
    override suspend fun refresh(): RefreshResult = RefreshResult.NOT_SUPPORTED
    override suspend fun loadMore(): RefreshResult = RefreshResult.NOT_SUPPORTED
    override suspend fun open(documentId: String): DocumentContentResult = DocumentContentResult.Unavailable(ActionRejection.NOT_SUPPORTED)
}

object UnavailableMessageRepository : MessageRepository {
    override fun observeConversations(): Flow<ConversationList> = flowOf(ConversationList.EMPTY)
    override suspend fun refreshConversations(): RefreshResult = RefreshResult.NOT_SUPPORTED
    override fun observeConversation(tripId: String?): Flow<Conversation> = flowOf(Conversation.empty(tripId))
    override suspend fun refresh(tripId: String?): RefreshResult = RefreshResult.NOT_SUPPORTED
    override suspend fun loadOlder(tripId: String?): RefreshResult = RefreshResult.NOT_SUPPORTED
    override suspend fun send(tripId: String?, body: String): ActionResult = ActionResult.Rejected(ActionRejection.NOT_SUPPORTED)
    override suspend fun resend(commandId: String): ActionResult = ActionResult.Rejected(ActionRejection.NOT_SUPPORTED)
    override suspend fun discard(commandId: String) = Unit
    override suspend fun markRead(tripId: String?, messageId: String): Boolean = false
}

/**
 * Without the Driver API daily shift (`app.driverShift=false` or the demo backend) there is no tachograph summary,
 * vehicle check or shift command: nothing is invented (docs/16 §12).
 */
object UnavailableDailyShiftRepository : DailyShiftRepository {
    override fun observePlannedVehicle(): Flow<VehicleInfo?> = flowOf(null)
    override fun observeCommands(): Flow<List<LocalShiftCommand>> = flowOf(emptyList())
    override suspend fun refresh(): RefreshResult = RefreshResult.NOT_SUPPORTED
    override suspend fun startShift(draft: ShiftStartDraft): ShiftCommandResult = ShiftCommandResult.NotAllowed(ActionRejection.NOT_SUPPORTED)
    override suspend fun sendPending(): Boolean = true
    override suspend fun resend(commandId: String): ShiftCommandResult = ShiftCommandResult.NotAllowed(ActionRejection.NOT_SUPPORTED)
    override suspend fun discard(commandId: String) = Unit
}

object UnavailableVehicleCheckRepository : VehicleCheckRepository {
    override fun observeTemplate(): Flow<CheckTemplate> = flowOf(CheckTemplate.Default)
    override suspend fun refreshTemplate(): RefreshResult = RefreshResult.NOT_SUPPORTED
    override suspend fun lookupVehicle(tagUid: String): VehicleLookup = VehicleLookup.Unverified
}

object UnavailableDriverTimesRepository : DriverTimesRepository {
    override fun observeDriverTimes(): Flow<DriverTimes?> = flowOf(null)
    override suspend fun current(): DriverTimes? = null
    override suspend fun refresh(): RefreshResult = RefreshResult.NOT_SUPPORTED
}

/** The demo backend only knows a driver account; office attendance needs the Mobile API. */
object UnavailableAttendanceRepository : AttendanceRepository {
    override fun observeStatus(): Flow<AttendanceStatus?> = flowOf(null)
    override fun observeLocalPunches(): Flow<List<LocalPunch>> = flowOf(emptyList())
    override suspend fun refreshStatus(): RefreshResult = RefreshResult.NOT_SUPPORTED
    override suspend fun recordPunch(direction: AttendanceDirection, tagUid: String): PunchResult = PunchResult.NotLoggedIn
    override suspend fun sendPending(): Boolean = true
    override suspend fun resend(commandId: String): PunchResult = PunchResult.NotLoggedIn
    override suspend fun dismiss(commandId: String) = Unit
    override fun observeMonth(month: YearMonth): Flow<AttendanceMonth?> = flowOf(null)
    override suspend fun refreshMonth(month: YearMonth): RefreshResult = RefreshResult.NOT_SUPPORTED
}

/** Personnel documents come only from the Mobile API (docs/17); the demo invents none. */
object UnavailableHrDocumentRepository : HrDocumentRepository {
    override fun observeLists(): Flow<HrDocumentLists> = flowOf(HrDocumentLists.EMPTY)
    override fun observeDocument(documentId: String): Flow<HrDocumentLookup> = flowOf(HrDocumentLookup.Missing)
    override suspend fun refresh(): RefreshResult = RefreshResult.NOT_SUPPORTED
    override suspend fun loadMoreSigned(): RefreshResult = RefreshResult.NOT_SUPPORTED
    override suspend fun refreshDocument(documentId: String): RefreshResult = RefreshResult.NOT_SUPPORTED
    override suspend fun content(documentId: String, languageCode: String): HrContentResult =
        HrContentResult.Unavailable(HrContentProblem.NOT_FOUND)
    override suspend fun sign(documentId: String, languageCode: String, contentSha256: String, signature: DrawnSignature): HrSignResult =
        HrSignResult.NotLoggedIn
    override suspend fun sendPending(): Boolean = true
    override suspend fun openReceipt(documentId: String): DocumentContentResult = DocumentContentResult.Unavailable(ActionRejection.NOT_SUPPORTED)
}

/** Cash payments come only from the Mobile API (docs/28); the demo invents none. */
object UnavailableCashPaymentRepository : CashPaymentRepository {
    override fun observeList(scope: CashPaymentScope, state: CashPaymentState): Flow<CashPaymentList?> = flowOf(null)
    override fun observePayment(scope: CashPaymentScope, paymentId: String): Flow<CashPaymentLookup> = flowOf(CashPaymentLookup.Missing)
    override fun observeLocalSignatures(scope: CashPaymentScope): Flow<List<LocalCashSignature>> = flowOf(emptyList())
    override suspend fun refresh(scope: CashPaymentScope, state: CashPaymentState): RefreshResult = RefreshResult.NOT_SUPPORTED
    override suspend fun loadMore(scope: CashPaymentScope, state: CashPaymentState): RefreshResult = RefreshResult.NOT_SUPPORTED
    override suspend fun refreshPayment(scope: CashPaymentScope, paymentId: String): RefreshResult = RefreshResult.NOT_SUPPORTED
    override suspend fun sign(scope: CashPaymentScope, paymentId: String, formHash: String, signature: DrawnSignature): CashSignResult =
        CashSignResult.NotLoggedIn
    override suspend fun sendPending(): Boolean = true
    override suspend fun openReceipt(scope: CashPaymentScope, paymentId: String): DocumentContentResult =
        DocumentContentResult.Unavailable(ActionRejection.NOT_SUPPORTED)
}

/** The demo fleet has no tracking: no vehicle position is invented (docs/19). */
object UnavailableVehiclePositionRepository : VehiclePositionRepository {
    override fun observePosition(): Flow<VehiclePositionState> = flowOf(VehiclePositionState.NotSupported)
    override suspend fun refresh(): RefreshResult = RefreshResult.NOT_SUPPORTED
}

/** Personnel and vehicle files come only from the Mobile API; the demo invents none. */
object UnavailableMyDocumentRepository : MyDocumentRepository {
    override fun observeHistory(): Flow<PersonnelDocumentHistory?> = flowOf(null)
    override fun observeRequirements(): Flow<DocumentRequirements?> = flowOf(null)
    override suspend fun refreshHistory(): RefreshResult = RefreshResult.NOT_SUPPORTED
    override suspend fun loadMoreHistory(): RefreshResult = RefreshResult.NOT_SUPPORTED
    override suspend fun refreshRequirements(): RefreshResult = RefreshResult.NOT_SUPPORTED
    override suspend fun open(documentId: String, contentTypeHint: String?): DocumentContentResult =
        DocumentContentResult.Unavailable(ActionRejection.NOT_SUPPORTED)
}

object UnavailableVehicleDocumentRepository : VehicleDocumentRepository {
    override fun observe(): Flow<VehicleDocumentsSnapshot?> = flowOf(null)
    override suspend fun refresh(): RefreshResult = RefreshResult.NOT_SUPPORTED
    override suspend fun open(documentId: String, contentTypeHint: String?): DocumentContentResult =
        DocumentContentResult.Unavailable(ActionRejection.NOT_SUPPORTED)
}

/** The demo backend serves no help videos (docs/35): the profile shows no entry. */
object UnavailableHelpVideoRepository : HelpVideoRepository {
    override fun observe(): Flow<List<HelpVideoEntry>> = flowOf(emptyList())
    override suspend fun refresh(): RefreshResult = RefreshResult.NOT_SUPPORTED
    override suspend fun download(videoId: String) = Unit
}

/** The demo backend has no planner and no push: no road snapshot request ever reaches it (docs/24). */
object UnavailableRoadSnapshotRepository : RoadSnapshotRepository {
    override fun observeLatest(): Flow<SnapshotOutcome?> = flowOf(null)
    override suspend fun onRequestSignal(tripId: String, requestId: String): SnapshotDecision = SnapshotDecision.Ignore
    override suspend fun pendingRequest(requestId: String): SnapshotRequest? = null
    override suspend fun storePhoto(requestId: String, source: File, capturedAt: Instant, camera: SnapshotCamera): Boolean = false
    override suspend fun reportFailure(requestId: String, failure: SnapshotFailure) = Unit
    override suspend fun sendPending(): Boolean = true
}

/** The demo backend has no planner and no push: no wake-up call ever reaches it (docs/25). */
object UnavailableWakeUpCallRepository : WakeUpCallRepository {
    override fun observeLatest(): Flow<WakeUpOutcome?> = flowOf(null)
    override suspend fun onRingSignal(callId: String, reason: String?, expiresAt: Instant?): WakeUpDecision = WakeUpDecision.Ignore
    override suspend fun onStopSignal(callId: String) = Unit
    override suspend fun ringingCalls(): List<WakeUpCall> = emptyList()
    override suspend fun reportRinging(callId: String) = Unit
    override suspend fun acknowledge(callId: String) = Unit
    override suspend fun expire(callId: String) = Unit
    override suspend fun sendPending(): Boolean = true
}

/** Leave plans come only from the Mobile API (docs/31); the demo invents none. */
object UnavailableLeavePlanRepository : LeavePlanRepository {
    override fun observeOverview(): Flow<LeavePlanOverview?> = flowOf(null)
    override fun observeLocalCommands(): Flow<List<LocalLeavePlanCommand>> = flowOf(emptyList())
    override suspend fun refresh(): RefreshResult = RefreshResult.NOT_SUPPORTED
    override suspend fun submit(draft: LeavePlanDraft): LeavePlanSendResult = LeavePlanSendResult.NotLoggedIn
    override suspend fun resubmit(requestId: String, draft: LeavePlanDraft): LeavePlanSendResult = LeavePlanSendResult.NotLoggedIn
    override suspend fun withdraw(requestId: String): LeavePlanSendResult = LeavePlanSendResult.NotLoggedIn
    override suspend fun dismissFailed(commandId: String) = Unit
    override suspend fun sendPending(): Boolean = true
}

/** Workshop stock comes only from the Mobile API (docs/34); the demo invents no parts and no stock. */
object UnavailableWorkshopStockRepository : WorkshopStockRepository {
    private val notSupported = StockResult.Failure(StockFailure.NotSupported)

    override suspend fun searchParts(query: String, lowOnly: Boolean): StockResult<StockPartList> = notSupported
    override suspend fun part(partId: String): StockResult<StockPart> = notSupported
    override suspend fun targets(query: String): StockResult<List<StockTarget>> = notSupported
    override suspend fun movements(partId: String?): StockResult<List<StockMovement>> = notSupported
    override suspend fun createPart(part: NewStockPart): StockResult<StockSaved> = notSupported
    override suspend fun receive(partId: String, quantity: BigDecimal, note: String?, clientRequestId: String): StockResult<StockSaved> = notSupported
    override suspend fun issue(
        partId: String,
        quantity: BigDecimal,
        destination: StockDestination,
        note: String?,
        clientRequestId: String,
    ): StockResult<StockSaved> = notSupported
    override suspend fun undo(movementId: String): StockResult<StockSaved> = notSupported
}

