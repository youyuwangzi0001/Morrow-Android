package studio.morrow.android
import androidx.compose.runtime.mutableStateOf
data class RunState(
  val runId: String,
  val startedAtMillis: Long,
  val currentTool: String? = null,
  val stepCount: Int = 0,
)
sealed interface UiBlock {
  data class Text(val text: String) : UiBlock
  data class Thinking(val text: String) : UiBlock
  data class Tool(val call: UiToolCall, val diff: String? = null) : UiBlock
  data class Error(val message: String, val code: String? = null) : UiBlock
}
data class UiMessage(
  val id: String,
  val role: MessageRole,
  val text: String,
  val thinking: String? = null,
  val streaming: Boolean = false,
  val createdAtMillis: Long = 0L,
  val tools: List<UiToolCall> = emptyList(),
  val blocks: List<UiBlock> = emptyList(),
  val interrupted: Boolean = false,
  val tokensUsed: Long? = null,
)
enum class MessageRole { User, Assistant, System }
data class UiToolCall(
  val id: String,
  val name: String,
  val title: String,
  val category: String,
  val status: ToolCallStatus,
  val diffAdded: Int? = null,
  val diffRemoved: Int? = null,
  val created: Boolean = false,
  val deleted: Boolean = false,
  val exitCode: Int? = null,
  val timedOut: Boolean = false,
  val durationMillis: Long? = null,
  val startedAtMillis: Long = 0L,
  val diff: String? = null,
) {
  val mutating: Boolean get() = category == "write" || category == "exec"
}
enum class ToolCallStatus { Running, Ok, Failed, Denied, Interrupted }
const val MAX_NOTICES = 5
const val MAX_STUDIO_JOBS = 60
data class StudioJobView(
  val jobId: String,
  val projectId: String,
  val kind: String,
  val state: String,
  val progress: Int?,
  val label: String,
  val message: String?,
  val atMillis: Long,
) {
  val isRunning: Boolean get() = state == "running" || state == "queued"
  val isFailed: Boolean get() = state == "failed" || state == "cancelled"
}
data class UiNotice(
  val id: String,
  val level: String,
  val message: String,
  val atMillis: Long,
)
data class UiTodo(val id: String, val text: String, val status: String)
data class UiPlanStep(val id: String, val text: String)
data class UiPlan(
  val title: String,
  val stepCount: Int,
  val planMode: Boolean,
  val steps: List<UiPlanStep> = emptyList(),
  val summary: String? = null,
  val risks: String? = null,
  val status: String? = null,
)
data class UiGoal(
  val status: String,
  val round: Int,
  val maxRounds: Int,
  val stopReason: String? = null,
)
data class WorkView(
  val id: String,
  val title: String,
  val kind: String,
  val logline: String,
  val updatedAtMillis: Long,
  val stage: String,
  val progress: Int,
  val chapters: Int,
  val shots: Int,
  val assets: Int,
  val words: Long,
  val products: List<WorkProductView> = emptyList(),
  val blockingChecks: Int = 0,
  val stageStatuses: Map<String, StageStatusView> = emptyMap(),
)
data class StageStatusView(
  val status: String,
  val progress: Int?,
  val message: String?,
)
data class WorkProductView(
  val id: String,
  val label: String,
  val kind: String,
  val bytes: Long,
  val createdAtMillis: Long,
)
data class UiApproval(
  val requestId: String,
  val toolName: String,
  val sessionId: String,
  val requestedAtMillis: Long = 0L,
  val title: String = "",
  val summary: String = "",
  val category: String = "",
  val risk: String = "",
  val allowAlways: Boolean? = null,
)
data class SnapshotSession(
  val id: String,
  val title: String,
  val liveMessageId: String?,
  val messages: List<UiMessage>,
)
data class SnapshotRun(
  val sessionId: String,
  val runId: String,
  val startedAtMillis: Long,
  val stepCount: Int,
)
data class SnapshotData(
  val sessions: List<SnapshotSession>,
  val activeSessionId: String?,
  val runs: List<SnapshotRun>,
  val approvals: List<UiApproval>,
  val artifacts: List<IgnoreBridges.ArtifactView>?,
  val artifactsSessionId: String?,
  val members: List<IgnoreBridges.MemberView>?,
  val superGoal: String?,
  val superProjectId: String? = null,
  val superSessionId: String? = null,
  val workspaceFiles: List<String>? = null,
)
data class MorrowUiState(
  val sessions: Map<String, SessionUi> = emptyMap(),
  val runs: Map<String, RunState> = emptyMap(),
  val pendingApprovals: Map<String, UiApproval> = emptyMap(),
  val activeSessionId: String? = null,
  val lastSeq: Long = 0L,
  val unparsedTypes: Map<String, Int> = emptyMap(),
  val workspaceFiles: List<WorkspaceFile>? = null,
  val snapshotLoaded: Boolean = false,
  val today: IgnoreBridges.TodayAccumulator? = null,
  val artifacts: List<IgnoreBridges.ArtifactView>? = null,
  val members: List<IgnoreBridges.MemberView>? = null,
  val superGoal: String? = null,
  val superProjectId: String? = null,
  val superSessionId: String? = null,
  val works: List<WorkView>? = null,
  val studioJobs: Map<Pair<String, String>, StudioJobView> = emptyMap(),
  val artifactsSessionId: String? = null,
  val notices: List<UiNotice> = emptyList(),
) {
  val active: SessionUi? get() = activeSessionId?.let { sessions[it] }
  val activeRun: RunState? get() = activeSessionId?.let { runs[it] }
  val activePlan: UiPlan? get() = active?.plan
  val activeTodos: List<UiTodo>? get() = active?.todos
  val activeGoal: UiGoal? get() = active?.goal
  fun isRunOf(sessionId: String, runId: String): Boolean =
    runs[sessionId]?.runId == runId
  fun approvalsOf(sessionId: String): List<UiApproval> =
    pendingApprovals.values
      .filter { it.sessionId == sessionId }
      .sortedBy { it.requestId }
  val anyRunning: Boolean get() = runs.isNotEmpty()
}
data class SessionUi(
  val id: String,
  val title: String,
  val messages: List<UiMessage> = emptyList(),
  val liveMessageId: String? = null,
  val plan: UiPlan? = null,
  val todos: List<UiTodo>? = null,
  val goal: UiGoal? = null,
) {
  val liveMessage: UiMessage? get() = liveMessageId?.let { id -> messages.find { it.id == id } }
}
