package studio.morrow.android
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import studio.morrow.android.EventAction
import studio.morrow.android.EventParser
import studio.morrow.android.EventStreamViewModel
class RelayEventSink(
  private val vm: EventStreamViewModel,
  private val dispatch: Dispatcher = MainThreadDispatcher(),
  private val sendAck: (Long) -> Unit = {},
) {
  interface Dispatcher {
    fun run(block: () -> Unit)
  }
  class MainThreadDispatcher(
    private val mainExecutor: (Runnable) -> Unit = { r -> MainThreadHolder.post(r) },
  ) : Dispatcher {
    override fun run(block: () -> Unit) = mainExecutor(Runnable(block))
  }
  class SnapshotDispatcher : Dispatcher {
    override fun run(block: () -> Unit) {
      Snapshot.withMutableSnapshot { block() }
    }
  }
  var accepted: Int = 0
    private set
  var skippedNonEvent: Int = 0
    private set
  data class ResultFrame(
    val id: String,
    val ok: Boolean,
    val error: String?,
    val result: Map<String, Any?>? = null,
  )
  @Volatile
  var lastResult: ResultFrame? = null
    private set
  @Volatile
  var onResult: ((ResultFrame) -> Unit)? = null
  var invalid: Int = 0
    private set
  var unparsed: Int = 0
    private set
  var lastProblem: String? = null
    private set
  val failures: Int get() = invalid + unparsed
  fun onText(text: String) {
    when (val r = RelayEnvelope.parseJson(text)) {
      is RelayEnvelope.Result.Ok -> applyEnvelope(r.envelope)
      is RelayEnvelope.Result.NotAnEvent -> {
        skippedNonEvent += 1
        if (r.kind == "result") acceptResult(r.envelope)
      }
      is RelayEnvelope.Result.Invalid -> {
        invalid += 1
        lastProblem = r.reason
      }
    }
  }
  fun onEnvelopeMap(raw: Map<String, Any?>) {
    when (val r = RelayEnvelope.parse(raw)) {
      is RelayEnvelope.Result.Ok -> applyEnvelope(r.envelope)
      is RelayEnvelope.Result.NotAnEvent -> {
        skippedNonEvent += 1
        if (r.kind == "result") acceptResult(r.envelope)
      }
      is RelayEnvelope.Result.Invalid -> {
        invalid += 1
        lastProblem = r.reason
      }
    }
  }
  private fun acceptResult(env: RelayEnvelope.Parsed?) {
    if (env == null) return
    val body = env.body
    val id = body["id"] as? String ?: ""
    val ok = body["ok"] == true
    val error = ((body["error"] as? Map<*, *>)?.get("message")) as? String
    val result = (body["result"] as? Map<*, *>)?.entries
      ?.associate { it.key.toString() to it.value }
    val frame = ResultFrame(id = id, ok = ok, error = error, result = result)
    lastResult = frame
    dispatch.run { onResult?.invoke(frame) }
  }
  private fun applyEnvelope(env: RelayEnvelope.Parsed) {
    val eventMap = RelayEnvelope.toEventMap(env)
    dispatch.run {
      val parsed = EventParser.parse(eventMap)
      if (parsed == null || parsed.action is EventAction.Unparsed) {
        unparsed += 1
        lastProblem = "UNPARSED: ${eventMap["type"] ?: "(无 type)"}"
        vm.onEvent(
          EventParser.Parsed(
            seq = env.seq,
            sessionId = env.sessionId,
            action = if (parsed != null) parsed.action else EventAction.Unparsed(
              (eventMap["type"] as? String) ?: "?",
              "事件体无法解析",
            ),
          )
        )
      } else {
        accepted += 1
        vm.onEvent(parsed)
      }
    }
    if (env.seq > 0L) sendAck(env.seq)
  }
}
internal object MainThreadHolder {
  private val handler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
  fun post(r: Runnable) {
    if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) r.run() else handler.post(r)
  }
}
