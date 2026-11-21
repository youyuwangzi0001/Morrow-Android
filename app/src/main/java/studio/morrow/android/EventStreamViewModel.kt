package studio.morrow.android
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
class EventStreamViewModel(
  private val scope: CoroutineScope,
  private val applyMs: Long = DELTA_APPLY_MS,
  private val now: () -> Long = { System.currentTimeMillis() },
) {
  companion object {
    const val DELTA_APPLY_MS = 24L
  }
  var state: MorrowUiState by mutableStateOf(MorrowUiState())
    private set
  var lastInvokeError: String? by mutableStateOf(null)
    private set
  var onBatchApplied: ((before: MorrowUiState, after: MorrowUiState, events: List<Map<String, Any?>>) -> Unit)? = null
  fun onInvokeResult(ok: Boolean, error: String?) {
    lastInvokeError = if (ok) null else (error ?: "桌面未接受这次操作")
  }
  fun clearInvokeError() {
    lastInvokeError = null
  }
  fun onWorksLoaded(works: List<WorkView>?) {
    if (works == null) return
    state = state.copy(works = works)
  }
  private val pending = mutableListOf<PendingDelta>()
  private var flushJob: Job? = null
  var lastFlushAtMillis: Long = 0L
    private set
  var flushCount: Int = 0
    private set
  val pendingCount: Int get() = pending.size
  private data class PendingDelta(
    val sessionId: String,
    val messageId: String,
    val kind: DeltaKind,
    val text: String,
  )
  fun onEvent(parsed: EventParser.Parsed) {
    val action = parsed.action
    val before = state
    if (parsed.seq > 0L && action !is EventAction.Snapshot && parsed.seq <= state.lastSeq) {
      return
    }
    if (action is EventAction.MessageDelta) {
      pending += PendingDelta(parsed.sessionId, action.messageId, action.kind, action.text)
      if (parsed.seq > 0L) {
        state = state.copy(lastSeq = maxOf(state.lastSeq, parsed.seq))
      }
      scheduleFlush()
      return
    }
    // 顺序保证：先落地已缓冲的正文，再应用这条事件
    flushNow()
    applyToState(parsed)
    emitBatch(before, listOf(parsed.raw as Map<String, Any?>))
  }
  private fun scheduleFlush() {
    if (flushJob != null) return
    flushJob = scope.launch {
      delay(applyMs)
      flushJob = null
      flushNow()
    }
  }
  fun flushNow() {
    flushJob?.cancel()
    flushJob = null
    if (pending.isEmpty()) return
    val merged = EventReducer.coalesce(
      pending.map { EventAction.MessageDelta(it.sessionId, it.messageId, it.kind, it.text) },
    )
    pending.clear()
    var next = state
    for (action in merged) {
      next = EventReducer.apply(next, action)
    }
    state = next
    flushCount += 1
    lastFlushAtMillis = now()
  }
  fun onRawEvent(raw: Map<String, Any?>) {
    val parsed = EventParser.parse(raw) ?: return
    onEvent(parsed)
  }
  fun onRawEvents(list: List<Map<String, Any?>>) {
    val before = state
    list.forEach { onRawEvent(it) }
    flushNow()
    emitBatch(before, list)
  }
  private fun emitBatch(before: MorrowUiState, events: List<Map<String, Any?>>) {
    val after = state
    if (after !== before) onBatchApplied?.invoke(before, after, events)
  }
  private fun applyToState(parsed: EventParser.Parsed) {
    state = EventReducer.apply(state, parsed.action, parsed.seq, now())
  }
  fun selectSession(sessionId: String?) {
    flushNow()
    state = EventReducer.selectSession(state, sessionId)
  }
  fun onCleared() {
    flushNow()
  }
}
