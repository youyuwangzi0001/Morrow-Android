package studio.morrow.android
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
enum class MemberState(val label: String) {
  Queued("排队"),
  Running("执行中"),
  Completed("已完成"),
  Failed("失败"),
  Cancelled("已取消"),
  Exhausted("已耗尽"),
}
enum class OpState { Running, Ok, Failed }
data class MemberOp(
  val id: String,
  val name: String,
  val title: String,
  val state: OpState,
  val input: String? = null,
  val output: String? = null,
  val error: String? = null,
  val effective: Boolean = false,
  val target: String? = null,
)
data class MemberUsage(
  val tokens: Long = 0,
  val elapsedMillis: Long = 0,
)
data class StuckBasis(
  val reason: String? = null,
  val stepsSinceProgress: Int = 0,
  val repeatedCount: Int = 0,
  val lastOperation: String? = null,
  val evidence: List<MemberOp> = emptyList(),
) {
  fun describe(): String {
    reason?.takeIf { it.isNotBlank() }?.let { return it }
    val facts = buildList {
      if (stepsSinceProgress > 0) add("连续 $stepsSinceProgress 步无新成果")
      if (repeatedCount > 1) add("同一操作重复 $repeatedCount 次")
      lastOperation?.takeIf { it.isNotBlank() }?.let { add("停在 $it") }
    }
    if (facts.isNotEmpty()) return facts.joinToString(" · ")
    return "原因未上报"
  }
  fun hasEvidence(): Boolean =
    !reason.isNullOrBlank() || stepsSinceProgress > 0 || repeatedCount > 1 || !lastOperation.isNullOrBlank()
}
data class MemberProgress(
  val index: Int,
  val title: String,
  val agent: String,
  val agentTitle: String? = null,
  val state: MemberState,
  val stepCount: Int? = null,
  val note: String? = null,
  val summary: String? = null,
  val error: String? = null,
  val operations: List<MemberOp> = emptyList(),
  val usage: MemberUsage = MemberUsage(),
  val stuck: StuckBasis? = null,
  val taskId: String? = null,
) {
  val label: String get() = "T$index · $agent"
  val lastOperation: MemberOp? get() = operations.lastOrNull()
}
const val COLLABORATION_METHOD_STOP = "swarm.stopMember"
const val COLLABORATION_METHOD_RETRY = "swarm.retryMember"
const val COLLABORATION_METHOD_INSTRUCTION = "swarm.instruction"
sealed interface CollaborationCommand {
  val projectId: String
  val sessionId: String
  val taskId: String
  val index: Int
  data class Stop(
    override val projectId: String,
    override val sessionId: String,
    override val taskId: String,
    override val index: Int,
  ) : CollaborationCommand
  data class Retry(
    override val projectId: String,
    override val sessionId: String,
    override val taskId: String,
    override val index: Int,
  ) : CollaborationCommand
  data class Instruction(
    override val projectId: String,
    override val sessionId: String,
    override val taskId: String,
    override val index: Int,
    val text: String,
  ) : CollaborationCommand
}
enum class MemberAction(val label: String) {
  Stop("停止"),
  Interject("插话"),
  ShowHandoff("查看交接"),
  Retry("重试"),
  NewInstruction("发新指令"),
  PauseAndWait("暂停等"),
}
fun actionsFor(member: MemberProgress): List<MemberAction> {
  if (member.stuck != null) {
    return listOf(MemberAction.Retry, MemberAction.NewInstruction, MemberAction.PauseAndWait)
  }
  return when (member.state) {
    MemberState.Running -> listOf(MemberAction.Stop, MemberAction.Interject, MemberAction.ShowHandoff)
    MemberState.Queued -> listOf(MemberAction.Stop, MemberAction.NewInstruction)
    MemberState.Completed -> listOf(MemberAction.ShowHandoff)
    MemberState.Failed -> listOf(MemberAction.Retry, MemberAction.NewInstruction)
    MemberState.Cancelled -> listOf(MemberAction.Retry)
    MemberState.Exhausted -> listOf(MemberAction.NewInstruction)
  }
}
data class CollaborationState(
  val goal: String,
  val planVersion: String,
  val members: List<MemberProgress> = emptyList(),
  val concurrencyLimit: Int = 4,
  val stuckAlertEnabled: Boolean = true,
    val projectId: String? = null,
    val sessionId: String? = null,
  val openedAtMillis: Long = 0,
) {
  val completedCount: Int get() = members.count { it.state == MemberState.Completed }
  val runningCount: Int get() = members.count { it.state == MemberState.Running }
  val totalTokens: Long get() = members.sumOf { it.usage.tokens }
  val stuckMembers: List<MemberProgress> get() = members.filter { it.stuck != null }
  fun headline(): String = "$completedCount / ${members.size} 完成 · 计划 $planVersion"
}
sealed interface CollaborationEvent {
  data class MemberUpdated(
    val index: Int,
    val state: MemberState? = null,
    val stepCount: Int? = null,
    val note: String? = null,
    val error: String? = null,
    val usage: MemberUsage? = null,
    val atMillis: Long,
  ) : CollaborationEvent
  data class OpAppended(val index: Int, val op: MemberOp, val atMillis: Long) : CollaborationEvent
  data class StuckRaised(val index: Int, val basis: StuckBasis, val atMillis: Long) : CollaborationEvent
  data class StuckResolved(val index: Int, val atMillis: Long) : CollaborationEvent
}
data class Intervention(
  val action: MemberAction,
  val index: Int,
  val atMillis: Long,
  val expectState: MemberState? = null,
  val note: String? = null,
)
object CollaborationReducer {
  fun reduce(state: CollaborationState, event: CollaborationEvent): CollaborationState = when (event) {
    is CollaborationEvent.MemberUpdated -> updateMember(state, event)
    is CollaborationEvent.OpAppended -> appendOp(state, event)
    is CollaborationEvent.StuckRaised -> raiseStuck(state, event)
    is CollaborationEvent.StuckResolved -> resolveStuck(state, event)
  }
  private fun updateMember(state: CollaborationState, e: CollaborationEvent.MemberUpdated): CollaborationState {
    val i = state.members.indexOfFirst { it.index == e.index }
    if (i < 0) return state
    val old = state.members[i]
    val updated = old.copy(
      state = e.state ?: old.state,
      stepCount = e.stepCount ?: old.stepCount,
      note = e.note ?: old.note,
      error = e.error ?: old.error,
      usage = e.usage ?: old.usage,
    )
    val cleared = if (e.state != null && e.state != MemberState.Running) {
      updated.copy(stuck = null)
    } else updated
    return state.copy(members = state.members.replaced(i, cleared))
  }
  private fun appendOp(state: CollaborationState, e: CollaborationEvent.OpAppended): CollaborationState {
    val i = state.members.indexOfFirst { it.index == e.index }
    if (i < 0) return state
    val old = state.members[i]
    if (old.operations.any { it.id == e.op.id }) return state
    val updated = old.copy(operations = old.operations + e.op)
    return state.copy(members = state.members.replaced(i, updated))
  }
  private fun raiseStuck(state: CollaborationState, e: CollaborationEvent.StuckRaised): CollaborationState {
    val i = state.members.indexOfFirst { it.index == e.index }
    if (i < 0) return state
    val old = state.members[i]
    val merged = if (old.stuck == null) e.basis else mergeBasis(old.stuck, e.basis)
    return state.copy(members = state.members.replaced(i, old.copy(stuck = merged)))
  }
  private fun mergeBasis(old: StuckBasis, incoming: StuckBasis): StuckBasis =
    StuckBasis(
      reason = incoming.reason ?: old.reason,
      stepsSinceProgress = maxOf(old.stepsSinceProgress, incoming.stepsSinceProgress),
      repeatedCount = maxOf(old.repeatedCount, incoming.repeatedCount),
      lastOperation = incoming.lastOperation ?: old.lastOperation,
      evidence = if (incoming.evidence.isNotEmpty()) incoming.evidence else old.evidence,
    )
  private fun resolveStuck(state: CollaborationState, e: CollaborationEvent.StuckResolved): CollaborationState {
    val i = state.members.indexOfFirst { it.index == e.index }
    if (i < 0) return state
    val old = state.members[i]
    if (old.stuck == null) return state
    return state.copy(members = state.members.replaced(i, old.copy(stuck = null)))
  }
  fun intervene(
    state: CollaborationState,
    index: Int,
    action: MemberAction,
    nowMillis: Long,
  ): Pair<CollaborationState, Intervention> {
    val i = state.members.indexOfFirst { it.index == index }
    val record = Intervention(action = action, index = index, atMillis = nowMillis)
    if (i < 0) return state to record
    val member = state.members[i]
    if (action == MemberAction.ShowHandoff) {
      return state to record
    }
    val (nextState, note) = when (action) {
      MemberAction.Stop -> MemberState.Cancelled to "已停止该成员"
      MemberAction.Interject -> member.state to "已插话，等待成员响应"
      MemberAction.Retry -> MemberState.Queued to "已重新排队"
      MemberAction.NewInstruction -> MemberState.Queued to "已下发新指令"
      MemberAction.PauseAndWait -> MemberState.Queued to "已暂停，等待你确认"
      MemberAction.ShowHandoff -> member.state to null
    }
    val updated = member.copy(
      state = nextState,
      note = note ?: member.note,
      stuck = if (action in RELEASING_ACTIONS) null else member.stuck,
    )
    return state.copy(members = state.members.replaced(i, updated)) to
      record.copy(expectState = nextState, note = note)
  }
  private val RELEASING_ACTIONS = setOf(
    MemberAction.Retry,
    MemberAction.NewInstruction,
    MemberAction.PauseAndWait,
  )
  fun changedWithin(intervention: Intervention, observedState: MemberState?, observedAtMillis: Long): Boolean {
    if (intervention.expectState == null) return true
    val within = observedAtMillis - intervention.atMillis <= 2000
    return within && observedState == intervention.expectState
  }
}
private fun <T> List<T>.replaced(index: Int, value: T): List<T> {
  if (index !in indices) return this
  val out = ArrayList<T>(size)
  for (i in indices) out.add(if (i == index) value else this[i])
  return out
}
object CollaborationProjection {
  fun fromState(state: MorrowUiState, base: CollaborationState): CollaborationState = base.copy(
    goal = state.superGoal.orEmpty(),
    members = (state.members ?: emptyList()).map(::memberOf),
    projectId = state.superProjectId ?: base.projectId,
    sessionId = state.superSessionId ?: base.sessionId,
  )
  fun memberOf(view: IgnoreBridges.MemberView): MemberProgress = MemberProgress(
    index = view.index,
    title = view.title,
    agent = view.agent,
    agentTitle = view.agentTitle,
    state = stateOf(view.state),
    stepCount = view.stepCount,
    note = view.note,
    summary = view.summary,
    error = view.error,
    taskId = view.taskId,
    stuck = view.stuck?.let { s ->
      StuckBasis(
        reason = s.reason,
        stepsSinceProgress = s.stepsSinceProgress ?: 0,
        lastOperation = s.lastOperation,
      )
    },
  )
  fun stateOf(raw: String): MemberState = when (raw) {
    "running" -> MemberState.Running
    "done", "completed", "succeeded" -> MemberState.Completed
    "failed", "error" -> MemberState.Failed
    "cancelled", "canceled" -> MemberState.Cancelled
    "exhausted" -> MemberState.Exhausted
    else -> MemberState.Queued
  }
}
@Composable
fun CollaborationScreen(
  state: CollaborationState,
  onBack: () -> Unit,
  onAction: (index: Int, action: MemberAction) -> Unit,
  onConcurrencyChange: (Int) -> Unit,
  onStuckAlertToggle: (Boolean) -> Unit,
  onStopAll: () -> Unit,
  onInstruction: ((index: Int, text: String) -> Unit)? = null,
  modifier: Modifier = Modifier,
  stuckFirst: Boolean = true,
  actionsEnabled: Boolean = true,
) {
  val p = MorrowTheme.palette
  var instructionFor by remember { mutableStateOf<Int?>(null) }
  var draft by remember { mutableStateOf("") }
  var handoffFor by remember { mutableStateOf<Int?>(null) }
  val ordered = if (stuckFirst) {
    state.members.sortedWith(compareByDescending<MemberProgress> { it.stuck != null }.thenBy { it.index })
  } else {
    state.members
  }
  Column(
    modifier
      .fillMaxSize()
      .background(MorrowTheme.bg)
      .testTag(CollaborationTags.SCREEN),
  ) {
    CollaborationHeader(state, onBack)
    if (!actionsEnabled) {
      Text(
        text = "实时状态来自桌面；停止 / 重试等干预请在桌面操作",
        color = p.hint,
        fontSize = MorrowType.xs,
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = MorrowSpacing.s4, vertical = MorrowSpacing.s1)
          .testTag(CollaborationTags.READONLY),
      )
    }
    if (state.members.isEmpty()) {
      EmptyCollaboration()
    } else {
      LazyColumn(
        modifier = Modifier.weight(1f).fillMaxWidth().testTag(CollaborationTags.LIST),
        contentPadding = PaddingValues(
          start = MorrowSpacing.s4,
          end = MorrowSpacing.s4,
          top = MorrowSpacing.s3,
          bottom = MorrowSpacing.s4,
        ),
        verticalArrangement = Arrangement.spacedBy(MorrowSpacing.s3),
      ) {
        item(key = "goal") { GoalCard(state) }
        items(ordered, key = { "m-${it.index}" }) { member ->
          MemberCard(
            member = member,
            onAction = { action ->
              if (action == MemberAction.ShowHandoff) {
                handoffFor = member.index
              } else if (onInstruction != null && (action == MemberAction.NewInstruction || action == MemberAction.Interject)) {
                instructionFor = member.index
                draft = ""
              } else {
                onAction(member.index, action)
              }
            },
            stuckAlertEnabled = state.stuckAlertEnabled,
            actionsEnabled = actionsEnabled,
          )
        }
        item(key = "controls") {
          CollaborationControls(
            state = state,
            onConcurrencyChange = onConcurrencyChange,
            onStuckAlertToggle = onStuckAlertToggle,
            onStopAll = onStopAll,
          )
        }
      }
    }
  }
  val target = instructionFor
  if (target != null) {
    AlertDialog(
      onDismissRequest = {
        instructionFor = null
        draft = ""
      },
      title = { Text("给 T$target 发新指令") },
      text = {
        OutlinedTextField(
          value = draft,
          onValueChange = { draft = it },
          placeholder = { Text("写清要它改什么、验收标准是什么") },
          minLines = 3,
          modifier = Modifier.fillMaxWidth().testTag(CollaborationTags.INSTRUCTION_INPUT),
        )
      },
      confirmButton = {
        TextButton(
          enabled = draft.isNotBlank(),
          modifier = Modifier.testTag(CollaborationTags.INSTRUCTION_SEND),
          onClick = {
            onInstruction?.invoke(target, draft.trim())
            instructionFor = null
            draft = ""
          },
        ) { Text("下发") }
      },
      dismissButton = {
        TextButton(onClick = {
          instructionFor = null
          draft = ""
        }) { Text("取消") }
      },
    )
  }
  val handoffMember = handoffFor?.let { idx -> state.members.firstOrNull { it.index == idx } }
  if (handoffMember != null) {
    AlertDialog(
      onDismissRequest = { handoffFor = null },
      title = { Text("T${handoffMember.index} 的交接记录") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(MorrowSpacing.s2)) {
          Text(
            "交接内容还没同步到手机。",
            color = p.text,
            fontSize = MorrowType.body,
          )
          Text(
            "桌面版还没把「交接」写进成员状态，所以这里没有可显示的内容。" +
              "成员的当前进展（${handoffMember.state.label}）与备注仍可在卡片上看到。" +
              "需要完整交接请回到桌面查看。",
            color = p.text2,
            fontSize = MorrowType.xs,
          )
        }
      },
      confirmButton = {
        TextButton(
          modifier = Modifier.testTag(CollaborationTags.HANDOFF_CLOSE),
          onClick = { handoffFor = null },
        ) { Text("知道了") }
      },
    )
  }
}
@Composable
private fun CollaborationHeader(state: CollaborationState, onBack: () -> Unit) {
  val p = MorrowTheme.palette
  Column(Modifier.fillMaxWidth().background(p.bgElev)) {
    Row(
      Modifier
        .fillMaxWidth()
        .height(56.dp)
        .padding(horizontal = MorrowSpacing.s2),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      BackButton(onClick = onBack, tag = CollaborationTags.BACK)
      Spacer(Modifier.width(MorrowSpacing.s1))
      Column(Modifier.weight(1f)) {
        Text(
          text = "团队协作",
          color = p.text,
          fontSize = MorrowType.body,
          fontWeight = FontWeight.Medium,
        )
        Text(
          text = state.headline(),
          color = p.hint,
          fontSize = MorrowType.xs,
          fontFamily = FontFamily.Monospace,
        )
      }
    }
    Box(Modifier.fillMaxWidth().height(0.5.dp).background(p.lineStrong))
  }
}
@Composable
private fun EmptyCollaboration() {
  val p = MorrowTheme.palette
  Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
      Text("还没有协作成员", color = p.text2, fontSize = MorrowType.body)
      Spacer(Modifier.height(MorrowSpacing.s2))
      Text("在对话页让 Morrow 派发任务", color = p.hint, fontSize = MorrowType.sm)
    }
  }
}
object CollaborationTags {
  const val SCREEN = "collaboration-screen"
  const val LIST = "collaboration-list"
  const val GOAL_CARD = "collaboration-goal"
  const val CONTROLS = "collaboration-controls"
  const val CONCURRENCY_NOTE = "collaboration.concurrency-note"
  const val BACK = "collaboration-back"
  const val STOP_ALL = "collaboration-stop-all"
    const val READONLY = "collaboration-readonly"
  const val INSTRUCTION_INPUT = "collaboration-instruction-input"
  const val INSTRUCTION_SEND = "collaboration-instruction-send"
  const val HANDOFF_CLOSE = "collaboration-handoff-close"
  fun card(index: Int) = "collaboration-card-$index"
  fun stuckBasis(index: Int) = "collaboration-stuck-basis-$index"
  fun action(index: Int, action: MemberAction) = "collaboration-action-$index-${action.name}"
  fun stepCount(index: Int) = "collaboration-steps-$index"
  fun note(index: Int) = "collaboration-note-$index"
}
@Composable
fun GoalCard(state: CollaborationState) {
  val p = MorrowTheme.palette
  Column(
    Modifier
      .fillMaxWidth()
      .testTag(CollaborationTags.GOAL_CARD)
      .clip(RoundedCornerShape(MorrowRadius.card))
      .background(p.surface)
      .border(0.5.dp, p.lineStrong, RoundedCornerShape(MorrowRadius.card))
      .padding(MorrowSpacing.s4),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text("总目标", color = p.hint, fontSize = MorrowType.xs, fontFamily = FontFamily.Monospace)
      Spacer(Modifier.weight(1f))
      Text(
        text = state.headline(),
        color = p.text2,
        fontSize = MorrowType.xs,
        fontFamily = FontFamily.Monospace,
      )
    }
    Spacer(Modifier.height(MorrowSpacing.s2))
    Text(
      text = state.goal,
      color = p.text,
      fontSize = MorrowType.ui,
      lineHeight = MorrowType.ui * MorrowType.lhCopy,
    )
    Spacer(Modifier.height(MorrowSpacing.s3))
    Row(horizontalArrangement = Arrangement.spacedBy(MorrowSpacing.s5)) {
      GoalStat("${state.completedCount} 完成", p.patina)
      GoalStat("${state.runningCount} 执行", p.gold)
      GoalStat(formatCompactTokens(state.totalTokens), p.text2)
      if (state.stuckMembers.isNotEmpty()) {
        GoalStat("${state.stuckMembers.size} 卡住", p.rust)
      }
    }
  }
}
@Composable
private fun GoalStat(text: String, color: Color) {
  Text(text = text, color = color, fontSize = MorrowType.sm, fontFamily = FontFamily.Monospace)
}
@Composable
fun MemberCard(
  member: MemberProgress,
  onAction: (MemberAction) -> Unit,
  modifier: Modifier = Modifier,
  stuckAlertEnabled: Boolean = true,
  actionsEnabled: Boolean = true,
) {
  val p = MorrowTheme.palette
  val isStuck = member.stuck != null
  val emphasize = isStuck && stuckAlertEnabled
  val accent = when {
    emphasize -> p.rust
    member.state == MemberState.Completed -> p.patina
    member.state == MemberState.Running -> p.gold
    member.state == MemberState.Failed || member.state == MemberState.Exhausted -> p.rust
    else -> p.hint
  }
  val bg = if (emphasize) p.rustDim else p.surface
  Row(
    modifier
      .fillMaxWidth()
      .testTag(CollaborationTags.card(member.index))
      .clip(RoundedCornerShape(MorrowRadius.card))
      .background(bg)
      .border(
        width = if (emphasize) 1.dp else 0.5.dp,
        color = if (emphasize) p.rust.copy(alpha = 0.55f) else p.lineStrong,
        shape = RoundedCornerShape(MorrowRadius.card),
      ),
  ) {
    Box(
      Modifier
        .width(2.5.dp)
        .height(intrinsicHeightPlaceholder())
        .background(accent)
    )
    Column(Modifier.padding(MorrowSpacing.s3).fillMaxWidth()) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
          Modifier
            .width(5.dp)
            .height(5.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(accent)
        )
        Spacer(Modifier.width(MorrowSpacing.s2))
        Text(
          text = statusLabel(member, emphasize),
          color = accent,
          fontSize = MorrowType.xs,
          fontWeight = if (isStuck) FontWeight.Medium else FontWeight.Normal,
        )
        Spacer(Modifier.weight(1f))
        Text(
          text = member.label,
          color = p.hint,
          fontSize = MorrowType.xs,
          fontFamily = FontFamily.Monospace,
        )
      }
      Spacer(Modifier.height(MorrowSpacing.s2))
      Text(
        text = member.title,
        color = p.text,
        fontSize = MorrowType.body,
        fontWeight = FontWeight.Medium,
        lineHeight = MorrowType.body * MorrowType.lhUi,
      )
      val detail = when {
        isStuck -> member.stuck!!.describe()
        member.error != null -> member.error
        else -> member.note
      }
      if (detail != null) {
        Spacer(Modifier.height(MorrowSpacing.s1))
        Text(
          text = detail,
          color = when {
            isStuck -> p.rust
            member.error != null -> p.rust
            else -> p.text2
          },
          fontSize = MorrowType.sm,
          lineHeight = MorrowType.sm * MorrowType.lhUi,
          modifier = Modifier
            .testTag(
              if (isStuck) CollaborationTags.stuckBasis(member.index)
              else CollaborationTags.note(member.index)
            ),
        )
      }
      Spacer(Modifier.height(MorrowSpacing.s2))
      Row(horizontalArrangement = Arrangement.spacedBy(MorrowSpacing.s4)) {
        member.stepCount?.let {
          Readout("第 $it 步", CollaborationTags.stepCount(member.index))
        }
        if (member.usage.elapsedMillis > 0) {
          Readout(formatDurationSpoken(member.usage.elapsedMillis), null)
        }
        if (member.usage.tokens > 0) {
          Readout("${formatCompactTokens(member.usage.tokens)} tok", null)
        }
      }
      val actions = if (actionsEnabled) actionsFor(member) else emptyList()
      if (actions.isNotEmpty()) {
        Spacer(Modifier.height(MorrowSpacing.s3))
        Row(horizontalArrangement = Arrangement.spacedBy(MorrowSpacing.s2)) {
          actions.forEach { action ->
            MemberActionChip(
              action = action,
              primary = isStuck && action == MemberAction.Retry,
              onClick = { onAction(action) },
              tag = CollaborationTags.action(member.index, action),
            )
          }
        }
      }
    }
  }
}
private fun intrinsicHeightPlaceholder() = 200.dp
private fun statusLabel(member: MemberProgress, emphasizeStuck: Boolean): String = when {
  member.stuck != null && emphasizeStuck -> "卡住"
  member.state == MemberState.Exhausted -> "上下文已耗尽"
  else -> member.state.label
}
@Composable
private fun Readout(text: String, tag: String?) {
  Text(
    text = text,
    color = MorrowTheme.palette.text3,
    fontSize = MorrowType.xs,
    fontFamily = FontFamily.Monospace,
    modifier = if (tag != null) Modifier.testTag(tag) else Modifier,
  )
}
@Composable
private fun MemberActionChip(
  action: MemberAction,
  primary: Boolean,
  onClick: () -> Unit,
  tag: String,
) {
  val p = MorrowTheme.palette
  val bg = if (primary) p.gold else Color.Transparent
  val fg = if (primary) p.textInvert else p.text2
  Box(
    Modifier
      .clip(RoundedCornerShape(MorrowRadius.control))
      .background(bg)
      .then(
        if (!primary) Modifier.border(0.5.dp, p.lineStrong, RoundedCornerShape(MorrowRadius.control))
        else Modifier
      )
      .clickable(onClick = onClick)
      .testTag(tag)
      .padding(horizontal = MorrowSpacing.s3, vertical = MorrowSpacing.s1),
  ) {
    Text(
      text = action.label,
      color = fg,
      fontSize = MorrowType.xs,
      fontWeight = if (primary) FontWeight.Medium else FontWeight.Normal,
    )
  }
}
@Composable
fun CollaborationControls(
  state: CollaborationState,
  onConcurrencyChange: (Int) -> Unit,
  onStuckAlertToggle: (Boolean) -> Unit,
  onStopAll: () -> Unit,
) {
  val p = MorrowTheme.palette
  Column(
    Modifier
      .fillMaxWidth()
      .testTag(CollaborationTags.CONTROLS)
      .clip(RoundedCornerShape(MorrowRadius.card))
      .background(p.surface)
      .border(0.5.dp, p.line, RoundedCornerShape(MorrowRadius.card))
      .padding(MorrowSpacing.s3),
  ) {
    ControlRow("并发上限") {
      Stepper(state.concurrencyLimit, onConcurrencyChange)
    }
    Text(
      text = "仅本机显示，不影响桌面实际派发",
      color = p.hint,
      fontSize = MorrowType.xs,
      modifier = Modifier
        .padding(start = MorrowSpacing.s1, top = MorrowSpacing.s1)
        .testTag(CollaborationTags.CONCURRENCY_NOTE),
    )
    Spacer(Modifier.height(MorrowSpacing.s2))
    ControlRow("卡住提醒") {
      Toggle(state.stuckAlertEnabled, onStuckAlertToggle)
    }
    Spacer(Modifier.height(MorrowSpacing.s2))
    ControlRow("计划版本") {
      Text(
        text = "${state.planVersion} · 局部修订",
        color = p.text2,
        fontSize = MorrowType.xs,
        fontFamily = FontFamily.Monospace,
      )
    }
    Spacer(Modifier.height(MorrowSpacing.s3))
    Box(
      Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(MorrowRadius.control))
        .border(0.5.dp, p.rust.copy(alpha = 0.55f), RoundedCornerShape(MorrowRadius.control))
        .clickable(onClick = onStopAll)
        .testTag(CollaborationTags.STOP_ALL)
        .padding(vertical = MorrowSpacing.s2),
      contentAlignment = Alignment.Center,
    ) {
      Text("停止全部成员", color = p.rust, fontSize = MorrowType.sm)
    }
  }
}
@Composable
private fun ControlRow(label: String, content: @Composable () -> Unit) {
  Row(verticalAlignment = Alignment.CenterVertically) {
    Text(label, color = MorrowTheme.text2, fontSize = MorrowType.sm)
    Spacer(Modifier.weight(1f))
    content()
  }
}
@Composable
private fun Stepper(value: Int, onChange: (Int) -> Unit) {
  val p = MorrowTheme.palette
  Row(verticalAlignment = Alignment.CenterVertically) {
    StepButton("−") { onChange((value - 1).coerceAtLeast(1)) }
    Text(
      text = value.toString(),
      color = p.text,
      fontSize = MorrowType.sm,
      fontFamily = FontFamily.Monospace,
      modifier = Modifier.padding(horizontal = MorrowSpacing.s3),
    )
    StepButton("+") { onChange((value + 1).coerceAtMost(8)) }
  }
}
@Composable
private fun StepButton(label: String, onClick: () -> Unit) {
  val p = MorrowTheme.palette
  Box(
    Modifier
      .width(24.dp)
      .height(24.dp)
      .clip(RoundedCornerShape(MorrowRadius.xs))
      .border(0.5.dp, p.lineStrong, RoundedCornerShape(MorrowRadius.xs))
      .clickable(onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    Text(label, color = p.text2, fontSize = MorrowType.sm)
  }
}
@Composable
private fun Toggle(on: Boolean, onChange: (Boolean) -> Unit) {
  val p = MorrowTheme.palette
  Row(verticalAlignment = Alignment.CenterVertically) {
    Text(
      text = if (on) "开" else "关",
      color = if (on) p.gold else p.hint,
      fontSize = MorrowType.xs,
      fontFamily = FontFamily.Monospace,
    )
    Spacer(Modifier.width(MorrowSpacing.s2))
    Box(
      Modifier
        .width(34.dp)
        .height(18.dp)
        .clip(RoundedCornerShape(999.dp))
        .background(if (on) p.gold.copy(alpha = 0.22f) else p.surfaceHover)
        .border(0.5.dp, if (on) p.gold else p.lineStrong, RoundedCornerShape(999.dp))
        .clickable { onChange(!on) },
      contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
      Box(
        Modifier
          .padding(horizontal = 2.dp)
          .width(14.dp)
          .height(14.dp)
          .clip(RoundedCornerShape(999.dp))
          .background(if (on) p.gold else p.hint)
      )
    }
  }
}
