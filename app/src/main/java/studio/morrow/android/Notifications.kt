package studio.morrow.android
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.compose.runtime.mutableStateOf
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import studio.morrow.android.MainActivity
import studio.morrow.android.MorrowUiState
object NotifyImportance {
  const val MIN = 1
  const val LOW = 2
  const val DEFAULT = 3
  const val HIGH = 4
}
enum class NotifyKind(
  val channelId: String,
  val channelName: String,
  val importance: Int,
  val survivesDoNotDisturb: Boolean,
  val summarizable: Boolean,
  val channelDescription: String
) {
  Approval(
    channelId = "morrow_approval",
    channelName = "审批请求",
    importance = NotifyImportance.HIGH,
    survivesDoNotDisturb = true,
    summarizable = false,
    channelDescription = "桌面上的 agent 在等你批准某个操作。关掉它，那些任务会一直停着"
  ),
  Completed(
    channelId = "morrow_completed",
    channelName = "任务完成",
    importance = NotifyImportance.DEFAULT,
    survivesDoNotDisturb = false,
    summarizable = true,
    channelDescription = "任务跑完了。免打扰期间这类通知合并成一条汇总"
  ),
  Stuck(
    channelId = "morrow_stuck",
    channelName = "任务卡住",
    importance = NotifyImportance.DEFAULT,
    survivesDoNotDisturb = false,
    summarizable = true,
    channelDescription = "任务停下来等人看一眼。免打扰期间这类通知合并成一条汇总"
  ),
  Progress(
    channelId = "morrow_progress",
    channelName = "长任务进度",
    importance = NotifyImportance.LOW,
    survivesDoNotDisturb = false,
    summarizable = true,
    channelDescription = "正在跑的任务的进度更新。不挂角标、不发出声音"
  );
  companion object {
    fun all(): List<NotifyKind> = entries.toList()
    fun fromChannelId(channelId: String): NotifyKind? = entries.firstOrNull { it.channelId == channelId }
  }
}
object NotifyChannels {
  data class Registration(
    val channelIds: List<String>,
    val importanceMismatches: Map<String, Int>
  ) {
    val isClean: Boolean get() = importanceMismatches.isEmpty()
  }
  fun register(context: Context): Registration {
    val manager = context.getSystemService(NotificationManager::class.java)
      ?: return Registration(emptyList(), emptyMap())
    for (kind in NotifyKind.all()) {
      manager.createNotificationChannel(kind.toChannel())
    }
    val mismatches = buildMap {
      for (kind in NotifyKind.all()) {
        val stored = manager.getNotificationChannel(kind.channelId) ?: continue
        if (stored.importance != kind.importance) {
          put(kind.channelId, stored.importance)
        }
      }
    }
    return Registration(
      channelIds = NotifyKind.all().map { it.channelId },
      importanceMismatches = mismatches
    )
  }
  private fun NotifyKind.toChannel(): NotificationChannel =
    NotificationChannel(channelId, channelName, importance).apply {
      description = channelDescription
      setShowBadge(importance >= NotifyImportance.DEFAULT)
      enableVibration(survivesDoNotDisturb)
      setBypassDnd(survivesDoNotDisturb)
    }
}
data class DigestState(
  val suppressedCount: Int,
  val lastKind: NotifyKind?
) {
  val isEmpty: Boolean get() = suppressedCount == 0
}
sealed interface NotifyDecision {
  data class Deliver(val content: NotifyContent) : NotifyDecision
  data class SuppressIntoDigest(val digest: NotifyContent, val silent: Boolean) : NotifyDecision
  data object Drop : NotifyDecision
}
internal object DigestCounter {
  var suppressed: Int = 0
    private set
  var lastKind: NotifyKind? = null
    private set
  fun record(kind: NotifyKind): Int {
    suppressed += 1
    lastKind = kind
    return suppressed
  }
  fun clear() {
    suppressed = 0
    lastKind = null
  }
  fun resetForTest() = clear()
}
class NotifyPolicy {
  fun digestNotificationId(): Int = DIGEST_ID
  fun digestState(): DigestState = DigestState(DigestCounter.suppressed, DigestCounter.lastKind)
  fun decide(content: NotifyContent, doNotDisturb: Boolean): NotifyDecision {
    if (content.kind.survivesDoNotDisturb || !doNotDisturb) {
      return NotifyDecision.Deliver(content)
    }
    if (!content.kind.summarizable) {
      return NotifyDecision.Drop
    }
    val count = DigestCounter.record(content.kind)
    val digest = NotifyContent.digest(
      kind = content.kind,
      suppressedCount = count,
      lastKindLabel = DigestCounter.lastKind?.let { kindLabel(it) } ?: ""
    )
    return NotifyDecision.SuppressIntoDigest(digest = digest, silent = true)
  }
  fun clearDigest() {
    DigestCounter.clear()
  }
  private fun kindLabel(kind: NotifyKind): String = when (kind) {
    NotifyKind.Approval -> "审批"
    NotifyKind.Completed -> "完成"
    NotifyKind.Stuck -> "卡住"
    NotifyKind.Progress -> "进度"
  }
  companion object {
    const val DIGEST_ID = 0x4D4F52
    internal const val REQUEST_CLEAR_DIGEST = 3003
  }
}
object NotifyPhrase {
  const val APPROVAL_TITLE = "等待你批准"
  const val COMPLETED_TITLE = "任务完成"
  const val STUCK_TITLE = "任务卡住"
  const val PROGRESS_TITLE = "正在执行"
  const val DIGEST_TITLE = "Morrow 有新的进展"
  const val DIGEST_ACTION_CLEAR = "全部清除"
  fun completedTitle(reason: String?): String = when (reason) {
    "cancelled" -> "已取消"
    "max-steps" -> "跑满步数上限"
    else -> COMPLETED_TITLE
  }
  const val APPROVAL_ACTION_ALLOW = "允许"
  const val APPROVAL_ACTION_DENY = "拒绝"
  fun moreItems(n: Int): String = "另有 $n 条"
}
class NotifyContent private constructor(
  val kind: NotifyKind,
  val title: String,
  val body: String,
  val deepLink: String?,
  val actions: List<NotifyAction>,
  val groupKey: String
) {
  override fun toString(): String =
    "NotifyContent(kind=$kind, title=$title, body=$body, deepLink=$deepLink, actions=$actions, groupKey=$groupKey)"
  companion object {
    fun of(
      kind: NotifyKind,
      fileName: String? = null,
      detail: String? = null,
      extraCount: Int = 0,
      seconds: Long = 0,
      tool: String? = null,
      deepLink: String? = null,
      groupKey: String = kind.channelId,
      reason: String? = null,
    ): NotifyContent {
      val title = when (kind) {
        NotifyKind.Approval -> NotifyPhrase.APPROVAL_TITLE
        NotifyKind.Completed -> NotifyPhrase.completedTitle(reason)
        NotifyKind.Stuck -> NotifyPhrase.STUCK_TITLE
        NotifyKind.Progress -> NotifyPhrase.PROGRESS_TITLE
      }
      val parts = buildList {
        fileName?.let { name ->
          fileNameOf(name)?.let { add(it) }
        }
        tool?.let { t -> if (isSafeToolId(t)) add(t) }
        detail?.let { d -> if (isSafeDetail(d)) add(d) }
        if (seconds > 0) add(formatDuration(seconds))
        if (extraCount > 0) add(NotifyPhrase.moreItems(extraCount))
      }
      val body = parts.joinToString(" · ")
      val actions = when (kind) {
        NotifyKind.Approval -> listOf(
          NotifyAction(NotifyActionId.ALLOW, NotifyPhrase.APPROVAL_ACTION_ALLOW),
          NotifyAction(NotifyActionId.DENY, NotifyPhrase.APPROVAL_ACTION_DENY)
        )
        else -> emptyList()
      }
      return NotifyContent(
        kind = kind,
        title = title,
        body = body,
        deepLink = deepLink?.takeIf { isSafeDeepLink(it) },
        actions = actions,
        groupKey = groupKey
      )
    }
    fun fileNameOf(raw: String): String? {
      val trimmed = raw.trim()
      if (trimmed.isEmpty()) return null
      if (trimmed.any { it.code < 0x20 || it.code == 0x7f }) return null
      val idx = maxOf(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'))
      val base = if (idx >= 0) trimmed.substring(idx + 1) else trimmed
      if (base.isEmpty() || base == "." || base == "..") return null
      if (base.contains('/') || base.contains('\\')) return null
      if (base.length > MAX_FILE_NAME) return null
      if (!SAFE_FILE_NAME.matches(base)) return null
      if (base.count { it == ' ' } > MAX_FILE_NAME_SPACES) return null
      return base
    }
    fun isSafeToolId(tool: String): Boolean =
      tool.length in 1..32 && tool.matches(Regex("^[a-z][a-z0-9_]*$"))
    fun isSafeDetail(detail: String): Boolean {
      if (detail.isEmpty() || detail.length > MAX_DETAIL) return false
      if (detail.any { it == '\n' || it == '\r' || it.code < 0x20 || it.code == 0x7f }) return false
      if (detail.contains('/') || detail.contains('\\')) return false
      return true
    }
    fun isSafeDeepLink(link: String): Boolean {
      if (link.length > MAX_DEEP_LINK) return false
      if (link.any { it.code < 0x20 || it.code == 0x7f }) return false
      return link.startsWith("morrow://")
    }
    fun digest(kind: NotifyKind, suppressedCount: Int, lastKindLabel: String): NotifyContent {
      val head = "共 $suppressedCount 条进展"
      val body = if (lastKindLabel.isEmpty()) head else "$head · 最近：$lastKindLabel"
      return NotifyContent(
        kind = kind,
        title = NotifyPhrase.DIGEST_TITLE,
        body = body,
        deepLink = "morrow://activity",
        actions = emptyList(),
        groupKey = DIGEST_GROUP
      )
    }
    const val DIGEST_GROUP = "morrow_digest"
    fun formatDuration(seconds: Long): String = Formatters.durationNotice(seconds)
    const val MAX_FILE_NAME = 64
    const val MAX_DETAIL = 24
    const val MAX_DEEP_LINK = 256
    const val MAX_FILE_NAME_SPACES = 2
    private val SAFE_FILE_NAME = Regex("^[\\p{L}\\p{N} ._\\-()\\[\\]]{1,64}$")
  }
}
data class NotifyAction(val id: NotifyActionId, val label: String)
enum class NotifyActionId { ALLOW, DENY }
class MorrowNotifier(private val context: Context) {
  sealed interface PostResult {
    data class Posted(val notificationId: Int) : PostResult
    data class ChannelBlocked(val channelId: String) : PostResult
    data class TakenOverByForegroundService(val taskId: String) : PostResult
  }
  fun post(content: NotifyContent, decision: NotifyDecision.Deliver): PostResult {
    val channelId = content.kind.channelId
    if (!isChannelEnabled(channelId)) return PostResult.ChannelBlocked(channelId)
    if (content.kind == NotifyKind.Progress) {
      val running = ForegroundSyncState.runningTaskId()
      if (running != null && running == content.progressTaskId()) {
        return PostResult.TakenOverByForegroundService(running)
      }
    }
    val builder = NotificationCompat.Builder(context, channelId)
      .setSmallIcon(android.R.drawable.stat_notify_chat)
      .setContentTitle(content.title)
      .setContentText(content.body)
      .setStyle(NotificationCompat.BigTextStyle().bigText(content.body))
      .setPriority(priorityOf(content.kind))
      .setCategory(categoryOf(content.kind))
      .setAutoCancel(true)
      .setOnlyAlertOnce(content.kind == NotifyKind.Progress)
      .setContentIntent(contentIntent(content))
    for (action in content.actions) {
      actionIntent(content, action)?.let { builder.addAction(actionIcon(action), action.label, it) }
    }
    val id = content.notificationId()
    NotificationManagerCompat.from(context).notify(id, builder.build())
    return PostResult.Posted(id)
  }
  fun postDigest(decision: NotifyDecision.SuppressIntoDigest): PostResult {
    val content = decision.digest
    val channelId = content.kind.channelId
    if (!isChannelEnabled(channelId)) return PostResult.ChannelBlocked(channelId)
    val builder = NotificationCompat.Builder(context, channelId)
      .setSmallIcon(android.R.drawable.stat_notify_chat)
      .setContentTitle(content.title)
      .setContentText(content.body)
      .setStyle(NotificationCompat.BigTextStyle().bigText(content.body))
      .setPriority(NotificationCompat.PRIORITY_LOW)
      .setCategory(NotificationCompat.CATEGORY_STATUS)
      .setSilent(decision.silent)
      .setAutoCancel(true)
      .setOnlyAlertOnce(true)
      .addAction(
        0,
        NotifyPhrase.DIGEST_ACTION_CLEAR,
        PendingIntent.getBroadcast(
          context,
          NotifyPolicy.REQUEST_CLEAR_DIGEST,
          Intent(context, DigestActionReceiver::class.java).apply {
            action = DigestActionReceiver.ACTION_CLEAR_DIGEST
          },
          PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        ),
      )
      .setContentIntent(contentIntent(content))
    NotificationManagerCompat.from(context).notify(NotifyPolicy.DIGEST_ID, builder.build())
    return PostResult.Posted(NotifyPolicy.DIGEST_ID)
  }
  fun cancelDigest() {
    NotificationManagerCompat.from(context).cancel(NotifyPolicy.DIGEST_ID)
  }
  fun cancelSingleProgress(taskId: String) {
    val id = progressNotificationId(taskId)
    NotificationManagerCompat.from(context).cancel(id)
  }
  private fun isChannelEnabled(channelId: String): Boolean {
    if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
    val manager = context.getSystemService(android.app.NotificationManager::class.java)
      ?: return false
    val channel = manager.getNotificationChannel(channelId) ?: return false
    return channel.importance != android.app.NotificationManager.IMPORTANCE_NONE
  }
  private fun contentIntent(content: NotifyContent): PendingIntent {
    val dest = MorrowDeepLink.parse(content.deepLink)
    return activityIntent(MorrowDeepLink.toUri(dest))
  }
  private fun actionIntent(content: NotifyContent, action: NotifyAction): PendingIntent? {
    val approvalId = (MorrowDeepLink.parse(content.deepLink) as? MorrowDestination.Approvals)
      ?.focusId
      ?: return null
    val base = "${MorrowDeepLink.SCHEME}://${MorrowDeepLink.HOST_APPROVALS}?focus=$approvalId"
    return when (action.id) {
      NotifyActionId.ALLOW -> activityIntent("$base&${MorrowDeepLink.PARAM_DECISION}=allow")
      NotifyActionId.DENY -> {
        val intent = Intent(context, ApprovalActionReceiver::class.java).apply {
          data = Uri.parse("$base&${MorrowDeepLink.PARAM_DECISION}=deny")
          setPackage(context.packageName)
        }
        PendingIntent.getBroadcast(
          context,
          REQUEST_DENY,
          intent,
          PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
      }
    }
  }
  private fun activityIntent(uri: String): PendingIntent {
    val intent = Intent(context, MainActivity::class.java).apply {
      action = Intent.ACTION_VIEW
      data = Uri.parse(uri)
      flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    return PendingIntent.getActivity(
      context,
      REQUEST_OPEN,
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
  }
  private fun actionIcon(action: NotifyAction): Int = when (action.id) {
    NotifyActionId.ALLOW -> android.R.drawable.checkbox_on_background
    NotifyActionId.DENY -> android.R.drawable.checkbox_off_background
  }
  private fun priorityOf(kind: NotifyKind): Int = when (kind.importance) {
    NotifyImportance.HIGH -> NotificationCompat.PRIORITY_HIGH
    NotifyImportance.DEFAULT -> NotificationCompat.PRIORITY_DEFAULT
    NotifyImportance.LOW -> NotificationCompat.PRIORITY_LOW
    else -> NotificationCompat.PRIORITY_MIN
  }
  private fun categoryOf(kind: NotifyKind): String = when (kind) {
    NotifyKind.Approval -> NotificationCompat.CATEGORY_CALL
    NotifyKind.Stuck -> NotificationCompat.CATEGORY_ERROR
    NotifyKind.Completed -> NotificationCompat.CATEGORY_STATUS
    NotifyKind.Progress -> NotificationCompat.CATEGORY_PROGRESS
  }
  private companion object {
    const val REQUEST_OPEN = 1001
    const val REQUEST_DENY = 1002
  }
}
internal fun NotifyContent.notificationId(): Int {
  val focusId = when (val dest = MorrowDeepLink.parse(deepLink)) {
    is MorrowDestination.Approvals -> dest.focusId
    is MorrowDestination.Activity -> dest.focusId
    MorrowDestination.Workbench -> null
  }
  val key = focusId ?: groupKey
  return stableNotificationId(key)
}
internal fun progressNotificationId(taskId: String): Int = stableNotificationId(taskId)
internal fun NotifyContent.progressTaskId(): String {
  val focusId = when (val dest = MorrowDeepLink.parse(deepLink)) {
    is MorrowDestination.Approvals -> dest.focusId
    is MorrowDestination.Activity -> dest.focusId
    MorrowDestination.Workbench -> null
  }
  return focusId ?: groupKey
}
private fun stableNotificationId(key: String): Int {
  val h = key.hashCode()
  return if (h == Int.MIN_VALUE) 1 else kotlin.math.abs(h) % 100_000 + 1
}
object ApprovalActions {
  class ApprovalRequest private constructor(
    val approvalId: String,
    val allow: Boolean
  ) {
    override fun toString(): String = "ApprovalRequest(id=$approvalId, allow=$allow)"
    companion object {
      fun verified(approvalId: String, allow: Boolean): ApprovalRequest? {
        if (!SAFE_APPROVAL_ID.matches(approvalId)) return null
        return ApprovalRequest(approvalId, allow)
      }
      private val SAFE_APPROVAL_ID = Regex("^[A-Za-z0-9_-]{1,64}$")
    }
  }
  sealed interface Result {
    data class Dispatched(val approvalId: String, val allow: Boolean) : Result
    data class AlreadyHandled(val approvalId: String) : Result
    data class Unknown(val approvalId: String) : Result
  }
  private val handled = object : LinkedHashSet<String>() {
    override fun add(element: String): Boolean {
      val added = super.add(element)
      while (size > MAX_REMEMBERED) remove(first())
      return added
    }
  }
  const val MAX_REMEMBERED = 256
  fun perform(
    request: ApprovalRequest,
    knownApprovalIds: Set<String>,
    sink: (approvalId: String, allow: Boolean) -> Boolean
  ): Result {
    if (request.approvalId !in knownApprovalIds) return Result.Unknown(request.approvalId)
    synchronized(handled) {
      if (!handled.add(request.approvalId)) return Result.AlreadyHandled(request.approvalId)
    }
    val ok = sink(request.approvalId, request.allow)
    if (!ok) {
      synchronized(handled) { handled.remove(request.approvalId) }
      return Result.Unknown(request.approvalId)
    }
    return Result.Dispatched(request.approvalId, request.allow)
  }
  fun dispatchOnce(
    approvalId: String,
    allow: Boolean,
    sink: (approvalId: String, allow: Boolean) -> Boolean
  ): Boolean {
    synchronized(handled) {
      if (!handled.add(approvalId)) return false
    }
    val ok = runCatching { sink(approvalId, allow) }.getOrDefault(false)
    if (!ok) synchronized(handled) { handled.remove(approvalId) }
    return ok
  }
  fun resetForTest() {
    synchronized(handled) { handled.clear() }
  }
}
object ApprovalDecisionInbox {
  data class Pending(val approvalId: String, val allow: Boolean, val atMillis: Long)
  private var sink: ((approvalId: String, allow: Boolean) -> Boolean)? = null
  private val queue = mutableListOf<Pending>()
  const val MAX_QUEUE = 64
  fun registerSink(newSink: ((String, Boolean) -> Boolean)?) {
    sink = newSink
  }
  fun offer(approvalId: String, allow: Boolean, nowMillis: Long, context: Context? = null): Boolean {
    val current = sink
    if (current != null && current(approvalId, allow)) return true
    synchronized(queue) {
      queue.removeAll { it.approvalId == approvalId }
      queue.add(Pending(approvalId, allow, nowMillis))
      while (queue.size > MAX_QUEUE) queue.removeAt(0)
    }
    if (context != null) persist(context)
    return false
  }
  fun pending(): List<Pending> = synchronized(queue) { queue.toList() }
  fun flush(context: Context? = null): Int {
    val current = sink ?: return 0
    var sent = 0
    synchronized(queue) {
      val iterator = queue.iterator()
      while (iterator.hasNext()) {
        val item = iterator.next()
        if (current(item.approvalId, item.allow)) {
          iterator.remove()
          sent++
        } else {
          break
        }
      }
    }
    if (context != null) persist(context)
    return sent
  }
  fun restore(context: Context) {
    val raw = prefs(context).getString(KEY_PENDING, null) ?: return
    val restored = raw.lineSequence().mapNotNull { line ->
      val parts = line.split('|')
      if (parts.size != 3) return@mapNotNull null
      val id = parts[0].takeIf { it.isNotBlank() } ?: return@mapNotNull null
      val at = parts[2].toLongOrNull() ?: return@mapNotNull null
      Pending(id, parts[1] == "1", at)
    }.toList()
    synchronized(queue) {
      queue.clear()
      queue.addAll(restored.takeLast(MAX_QUEUE))
    }
  }
  private fun persist(context: Context) {
    val raw = synchronized(queue) {
      queue.joinToString("\n") { "${it.approvalId}|${if (it.allow) 1 else 0}|${it.atMillis}" }
    }
    prefs(context).edit().putString(KEY_PENDING, raw).apply()
  }
  private fun prefs(context: Context) =
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
  fun clearForTest(context: Context? = null, clearDisk: Boolean = true) {
    sink = null
    synchronized(queue) { queue.clear() }
    if (context != null && clearDisk) prefs(context).edit().clear().apply()
  }
  fun clear(context: Context) {
    clearForTest(context, clearDisk = true)
  }
  private const val PREFS = "morrow.approval_inbox"
  private const val KEY_PENDING = "pending"
}
class DigestActionReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != ACTION_CLEAR_DIGEST) return
    MorrowNotifier(context.applicationContext).cancelDigest()
  }
  companion object {
    const val ACTION_CLEAR_DIGEST = "studio.morrow.android.DIGEST_CLEAR"
  }
}
class ApprovalActionReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val uri = intent.data ?: return
    if (uri.scheme != MorrowDeepLink.SCHEME) return
    val allow = MorrowDeepLink.requestedDecision(uri) ?: return
    if (allow) return
    val approvalId = MorrowDeepLink.parse(uri.toString())
      .let { it as? MorrowDestination.Approvals }
      ?.focusId
      ?: return
    ApprovalDecisionInbox.offer(
      approvalId = approvalId,
      allow = false,
      nowMillis = System.currentTimeMillis(),
      context = context.applicationContext,
    )
  }
}
object DoNotDisturb {
  fun canBypass(context: Context): Boolean {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return false
    return try {
      manager.isNotificationPolicyAccessGranted
    } catch (_: SecurityException) {
      false
    } catch (_: Throwable) {
      false
    }
  }
  fun isOn(context: Context): Boolean {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return false
    return try {
      manager.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
    } catch (_: SecurityException) {
      false
    }
  }
}
object FcmPayload {
  const val KEY_KIND = "kind"
  const val KEY_TASK_ID = "taskId"
  const val KEY_FOCUS = "focus"
  const val KEY_DETAIL_CODE = "detailCode"
  const val KEY_SNAPSHOT_REQUIRED = "snapshotRequired"
  val ALLOWED_KEYS: Set<String> = setOf(
    KEY_KIND, KEY_TASK_ID, KEY_FOCUS, KEY_DETAIL_CODE, KEY_SNAPSHOT_REQUIRED
  )
  private val KIND_MAP: Map<String, NotifyKind> = mapOf(
    "approval" to NotifyKind.Approval,
    "completed" to NotifyKind.Completed,
    "stuck" to NotifyKind.Stuck,
    "progress" to NotifyKind.Progress
  )
  private val DETAIL_MAP: Map<String, String> = mapOf(
    "tool_run" to "需要你允许执行工具",
    "permission_change" to "需要你确认权限变更",
    "dangerous_action" to "需要你确认危险操作",
    "needs_input" to "等着你补充信息",
    "tool_failed" to "工具执行失败",
    "step_done" to "又完成一步"
  )
  fun knownDetailCodes(): Set<String> = DETAIL_MAP.keys
  const val MAX_VALUE_LENGTH = 128
  const val MAX_DATA_KEYS = 12
  enum class Reason {
    HAS_NOTIFICATION_BLOCK,
    MISSING_KIND,
    UNKNOWN_KIND,
    UNSAFE_DATA,
    EMPTY_OR_OVERSIZED,
  }
  data class Parsed(
    val kind: NotifyKind,
    val taskId: String?,
    val focus: String?,
    val detailCode: String?,
    val snapshotRequired: Boolean
  ) {
    val detailText: String? get() = detailCode?.let { DETAIL_MAP[it] }
  }
  sealed interface Result {
    data class Accepted(val parsed: Parsed) : Result
    data class Rejected(val reason: Reason, val atMillis: Long) : Result
  }
  fun parse(
    data: Map<String, String>?,
    hasNotificationBlock: Boolean,
    nowMillis: Long = System.currentTimeMillis()
  ): Result {
    if (hasNotificationBlock) {
      return reject(Reason.HAS_NOTIFICATION_BLOCK, nowMillis)
    }
    if (data.isNullOrEmpty() || data.size > MAX_DATA_KEYS) {
      return reject(Reason.EMPTY_OR_OVERSIZED, nowMillis)
    }
    for ((key, value) in data) {
      if (key in ALLOWED_KEYS && !isSafeValue(value)) {
        return reject(Reason.UNSAFE_DATA, nowMillis)
      }
    }
    val rawKind = data[KEY_KIND]?.takeIf { it.isNotBlank() }
      ?: return reject(Reason.MISSING_KIND, nowMillis)
    val kind = KIND_MAP[rawKind]
      ?: return reject(Reason.UNKNOWN_KIND, nowMillis)
    val detailCode = data[KEY_DETAIL_CODE]
      ?.takeIf { it.isNotBlank() }
      ?.takeIf { it in DETAIL_MAP }
    FcmDiagnostics.recordAccepted()
    return Result.Accepted(
      Parsed(
        kind = kind,
        taskId = data[KEY_TASK_ID]?.takeIf { it.isNotBlank() },
        focus = data[KEY_FOCUS]?.takeIf { it.isNotBlank() },
        detailCode = detailCode,
        snapshotRequired = data[KEY_SNAPSHOT_REQUIRED] == "true"
      )
    )
  }
  private fun reject(reason: Reason, nowMillis: Long): Result.Rejected {
    FcmDiagnostics.record(reason, nowMillis)
    return Result.Rejected(reason, nowMillis)
  }
  private fun isSafeValue(value: String): Boolean {
    if (value.isEmpty() || value.length > MAX_VALUE_LENGTH) return false
    if (value.any { it.code < 0x20 || it.code == 0x7f }) return false
    return true
  }
  fun toContent(parsed: Parsed): NotifyContent {
    val safeFocus = parsed.focus?.takeIf { MorrowDeepLink.isSafeFocusId(it) }
    val deepLink = when (parsed.kind) {
      NotifyKind.Approval ->
        "${MorrowDeepLink.SCHEME}://${MorrowDeepLink.HOST_APPROVALS}" +
          (safeFocus?.let { "?focus=$it" } ?: "")
      else ->
        "${MorrowDeepLink.SCHEME}://${MorrowDeepLink.HOST_ACTIVITY}" +
          (safeFocus?.let { "?focus=$it" } ?: "")
    }
    return NotifyContent.of(
      kind = parsed.kind,
      detail = parsed.detailText,
      deepLink = deepLink,
      groupKey = parsed.taskId ?: parsed.kind.channelId
    )
  }
}
object FcmDiagnostics {
  data class Entry(val reason: FcmPayload.Reason, val atMillis: Long)
  const val MAX_ENTRIES = 200
  private val entries = ArrayDeque<Entry>()
  @Volatile
  var rejectedTotal: Long = 0L
    private set
  @Volatile
  var acceptedTotal: Long = 0L
    private set
  fun record(reason: FcmPayload.Reason, atMillis: Long) {
    synchronized(entries) {
      entries.addLast(Entry(reason, atMillis))
      while (entries.size > MAX_ENTRIES) entries.removeFirst()
      rejectedTotal++
    }
  }
  fun recordAccepted() {
    acceptedTotal++
  }
  fun recent(): List<Entry> = synchronized(entries) { entries.toList() }
  fun lastReason(): FcmPayload.Reason? = synchronized(entries) { entries.lastOrNull()?.reason }
  fun resetForTest() {
    synchronized(entries) {
      entries.clear()
      rejectedTotal = 0
      acceptedTotal = 0
    }
  }
}
object FcmReceiver {
  private val policy = NotifyPolicy()
  fun onMessage(
    context: Context,
    data: Map<String, String>?,
    hasNotificationBlock: Boolean
  ): FcmPayload.Result {
    val result = FcmPayload.parse(data, hasNotificationBlock)
    when (result) {
      is FcmPayload.Result.Rejected -> {
        return result
      }
      is FcmPayload.Result.Accepted -> {
        val parsed = result.parsed
        PendingPull.mark(context, parsed.snapshotRequired)
        val content = FcmPayload.toContent(parsed)
        val decision = policy.decide(content, doNotDisturb = DoNotDisturb.isOn(context))
        val notifier = MorrowNotifier(context)
        when (decision) {
          is NotifyDecision.Deliver -> notifier.post(content, decision)
          is NotifyDecision.SuppressIntoDigest -> notifier.postDigest(decision)
          NotifyDecision.Drop -> Unit
        }
        return result
      }
    }
  }
  fun onResume(context: Context): PendingPull.Request? = PendingPull.consume(context)
  fun clearDigest() = policy.clearDigest()
  fun digestState() = policy.digestState()
}
sealed interface MorrowDestination {
  data object Workbench : MorrowDestination
  data class Approvals(val focusId: String?) : MorrowDestination
  data class Activity(val focusId: String?) : MorrowDestination
}
object MorrowDeepLink {
  const val SCHEME = "morrow"
  const val HOST_WORKBENCH = "workbench"
  const val HOST_APPROVALS = "approvals"
  const val HOST_ACTIVITY = "activity"
  private val SAFE_ID = Regex("^[A-Za-z0-9_-]{1,64}$")
  fun isSafeFocusId(value: String): Boolean = SAFE_ID.matches(value)
  fun parse(raw: String?): MorrowDestination {
    if (raw.isNullOrBlank()) return MorrowDestination.Workbench
    val uri = runCatching { android.net.Uri.parse(raw) }.getOrNull()
      ?: return MorrowDestination.Workbench
    if (uri.scheme != SCHEME) return MorrowDestination.Workbench
    val host = uri.host ?: return MorrowDestination.Workbench
    val focus = focusIdOf(uri)
    return when (host) {
      HOST_WORKBENCH -> MorrowDestination.Workbench
      HOST_APPROVALS -> MorrowDestination.Approvals(focus)
      HOST_ACTIVITY -> MorrowDestination.Activity(focus)
      else -> MorrowDestination.Workbench
    }
  }
  private fun focusIdOf(uri: android.net.Uri): String? {
    val fromQuery = runCatching { uri.getQueryParameter("focus") }.getOrNull()
    val candidate = fromQuery?.takeIf { it.isNotBlank() }
      ?: uri.pathSegments?.firstOrNull()?.takeIf { it.isNotBlank() }
    return candidate?.takeIf { isSafeFocusId(it) }
  }
  fun toUri(dest: MorrowDestination): String = when (dest) {
    is MorrowDestination.Workbench -> "$SCHEME://$HOST_WORKBENCH"
    is MorrowDestination.Approvals -> buildString {
      append("$SCHEME://$HOST_APPROVALS")
      dest.focusId?.let { append("?focus=$it") }
    }
    is MorrowDestination.Activity -> buildString {
      append("$SCHEME://$HOST_ACTIVITY")
      dest.focusId?.let { append("?focus=$it") }
    }
  }
  const val PARAM_DECISION = "decision"
  fun requestedDecision(uri: android.net.Uri): Boolean? =
    when (uri.getQueryParameter(PARAM_DECISION)) {
      "allow" -> true
      "deny" -> false
      else -> null
    }
}
class ForegroundSyncService : Service() {
  sealed interface Visibility {
    data object Visible : Visibility
    data object NotificationSuppressed : Visibility
    data object ChannelBlocked : Visibility
  }
  override fun onBind(intent: Intent?): IBinder? = null
  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_STOP -> {
        stopSync(SyncStopReason.USER_CANCELLED)
        return START_NOT_STICKY
      }
      ACTION_UPDATE -> {
        val taskId = intent.getStringExtra(EXTRA_TASK_ID) ?: return START_NOT_STICKY
        val step = intent.getIntExtra(EXTRA_STEP, 0)
        val total = intent.getIntExtra(EXTRA_TOTAL, 0)
        val startedAt = intent.getLongExtra(EXTRA_STARTED_AT, System.currentTimeMillis())
        if (ForegroundSyncState.runningTaskId() == null) {
          start(taskId, step, total)
          return START_NOT_STICKY
        }
        update(taskId, step, total, startedAt)
        return START_NOT_STICKY
      }
    }
    val taskId = intent?.getStringExtra(EXTRA_TASK_ID).orEmpty()
    if (taskId.isBlank()) {
      stopSelf()
      return START_NOT_STICKY
    }
    val step = intent?.getIntExtra(EXTRA_STEP, 0) ?: 0
    val total = intent?.getIntExtra(EXTRA_TOTAL, 0) ?: 0
    start(taskId, step, total)
    return START_REDELIVER_INTENT
  }
  private fun start(taskId: String, step: Int, totalSteps: Int) {
    val running = SyncState.Running(
      taskId = taskId,
      step = step,
      totalSteps = totalSteps,
      startedAtMillis = System.currentTimeMillis()
    )
    ForegroundSyncState.set(running)
    MorrowNotifier(this).cancelSingleProgress(taskId)
    val notification = buildNotification(running)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      startForeground(
        ForegroundSyncState.SYNC_NOTIFICATION_ID,
        notification,
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
      )
    } else {
      startForeground(ForegroundSyncState.SYNC_NOTIFICATION_ID, notification)
    }
  }
  private fun update(taskId: String, step: Int, totalSteps: Int, startedAtMillis: Long) {
    val running = SyncState.Running(taskId, step, totalSteps, startedAtMillis)
    ForegroundSyncState.set(running)
    val manager = getSystemService(NotificationManager::class.java) ?: return
    manager.notify(ForegroundSyncState.SYNC_NOTIFICATION_ID, buildNotification(running))
  }
  override fun onTimeout(startId: Int) {
    stopSync(SyncStopReason.SYSTEM_TIMEOUT)
  }
  override fun onTimeout(startId: Int, fgsType: Int) {
    stopSync(SyncStopReason.SYSTEM_TIMEOUT)
  }
  override fun onTaskRemoved(rootIntent: Intent?) {
    if (ForegroundSyncState.isRunning()) {
      stopSync(SyncStopReason.USER_CANCELLED)
    }
    super.onTaskRemoved(rootIntent)
  }
  override fun onDestroy() {
    if (ForegroundSyncState.isRunning()) {
      ForegroundSyncState.recordStop(SyncStopReason.SYSTEM_DESTROYED)
    }
    super.onDestroy()
  }
  private fun stopSync(reason: SyncStopReason) {
    ForegroundSyncState.recordStop(reason)
    stopForeground(STOP_FOREGROUND_REMOVE)
    stopSelf()
  }
  private fun buildNotification(state: SyncState.Running): Notification {
    val channelId = NotifyKind.Progress.channelId
    val percent = state.percent
    val builder = NotificationCompat.Builder(this, channelId)
      .setSmallIcon(android.R.drawable.stat_sys_download)
      .setContentTitle("正在跟盯任务")
      .setContentText(progressText(state))
      .setStyle(NotificationCompat.BigTextStyle().bigText(progressText(state)))
      .setPriority(NotificationCompat.PRIORITY_LOW)
      .setCategory(NotificationCompat.CATEGORY_PROGRESS)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setShowWhen(false)
      .setContentIntent(openIntent(state.taskId))
      .addAction(0, "停止跟盯", stopIntent())
    if (percent != null) {
      builder.setProgress(100, percent, false)
    } else {
      builder.setProgress(0, 0, true)
    }
    return builder.build()
  }
  private fun progressText(state: SyncState.Running): String {
    val percent = state.percent
    val elapsed = formatElapsed(state.elapsedSeconds(System.currentTimeMillis()))
    return if (percent == null) {
      "已完成 ${state.step} 步 · 已用时 $elapsed"
    } else {
      "$percent% · ${state.step}/${state.totalSteps} 步 · 已用时 $elapsed"
    }
  }
  private fun formatElapsed(seconds: Long): String = Formatters.durationNotice(seconds)
  private fun openIntent(taskId: String): PendingIntent {
    val uri = Uri.parse("${MorrowDeepLink.SCHEME}://${MorrowDeepLink.HOST_ACTIVITY}?focus=$taskId")
    val intent = Intent(this, MainActivity::class.java).apply {
      action = Intent.ACTION_VIEW
      data = uri
      flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    return PendingIntent.getActivity(
      this,
      REQUEST_OPEN,
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
  }
  private fun stopIntent(): PendingIntent {
    val intent = Intent(this, ForegroundSyncService::class.java).apply {
      action = ACTION_STOP
    }
    return PendingIntent.getService(
      this,
      REQUEST_STOP,
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
  }
  companion object {
    const val ACTION_START = "studio.morrow.android.FOREGROUND_SYNC_START"
    const val ACTION_UPDATE = "studio.morrow.android.FOREGROUND_SYNC_UPDATE"
    const val ACTION_STOP = "studio.morrow.android.FOREGROUND_SYNC_STOP"
    const val EXTRA_TASK_ID = "task_id"
    const val EXTRA_STEP = "step"
    const val EXTRA_TOTAL = "total"
    const val EXTRA_STARTED_AT = "started_at"
    private const val REQUEST_OPEN = 2001
    private const val REQUEST_STOP = 2002
    fun start(context: Context, taskId: String, step: Int, totalSteps: Int) {
      val intent = Intent(context, ForegroundSyncService::class.java).apply {
        action = ACTION_START
        putExtra(EXTRA_TASK_ID, taskId)
        putExtra(EXTRA_STEP, step)
        putExtra(EXTRA_TOTAL, totalSteps)
      }
      context.startForegroundService(intent)
    }
    fun update(context: Context, taskId: String, step: Int, totalSteps: Int, startedAtMillis: Long) {
      val intent = Intent(context, ForegroundSyncService::class.java).apply {
        action = ACTION_UPDATE
        putExtra(EXTRA_TASK_ID, taskId)
        putExtra(EXTRA_STEP, step)
        putExtra(EXTRA_TOTAL, totalSteps)
        putExtra(EXTRA_STARTED_AT, startedAtMillis)
      }
      context.startForegroundService(intent)
    }
    fun stop(context: Context) {
      context.startService(
        Intent(context, ForegroundSyncService::class.java).apply { action = ACTION_STOP }
      )
    }
  }
}
object PendingPull {
  private const val PREFS = "morrow.pending_pull"
  private const val KEY_PENDING = "pending"
  private const val KEY_SNAPSHOT = "snapshot_required"
  private const val KEY_MARK_COUNT = "mark_count"
  private const val KEY_FIRST_AT = "first_at"
  data class Request(
    val snapshotRequired: Boolean,
    val sinceFirstMarkMillis: Long,
    val markCount: Int,
    val firstMarkedAtMillis: Long
  )
  fun mark(context: Context, needsSnapshot: Boolean, nowMillis: Long = System.currentTimeMillis()) {
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val editor = prefs.edit()
    val firstAt = prefs.getLong(KEY_FIRST_AT, 0L)
    if (firstAt == 0L) editor.putLong(KEY_FIRST_AT, nowMillis)
    editor.putBoolean(KEY_PENDING, true)
    if (needsSnapshot || prefs.getBoolean(KEY_SNAPSHOT, false)) {
      editor.putBoolean(KEY_SNAPSHOT, true)
    }
    editor.putInt(KEY_MARK_COUNT, prefs.getInt(KEY_MARK_COUNT, 0) + 1)
    editor.apply()
  }
  fun isPending(context: Context): Boolean =
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_PENDING, false)
  fun consume(context: Context, nowMillis: Long = System.currentTimeMillis()): Request? {
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    if (!prefs.getBoolean(KEY_PENDING, false)) return null
    val firstAt = prefs.getLong(KEY_FIRST_AT, nowMillis)
    val request = Request(
      snapshotRequired = prefs.getBoolean(KEY_SNAPSHOT, false),
      sinceFirstMarkMillis = (nowMillis - firstAt).coerceAtLeast(0),
      markCount = prefs.getInt(KEY_MARK_COUNT, 0),
      firstMarkedAtMillis = firstAt
    )
    prefs.edit()
      .putBoolean(KEY_PENDING, false)
      .putBoolean(KEY_SNAPSHOT, false)
      .putInt(KEY_MARK_COUNT, 0)
      .putLong(KEY_FIRST_AT, 0L)
      .commit()
    return request
  }
  fun restore(context: Context, request: Request) {
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    prefs.edit()
      .putBoolean(KEY_PENDING, true)
      .putBoolean(KEY_SNAPSHOT, request.snapshotRequired)
      .putInt(KEY_MARK_COUNT, request.markCount)
      .putLong(KEY_FIRST_AT, request.firstMarkedAtMillis)
      .commit()
  }
  fun clearForTest(context: Context) {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit()
  }
}
sealed interface SyncState {
  data object Idle : SyncState
  data class Running(
    val taskId: String,
    val step: Int,
    val totalSteps: Int,
    val startedAtMillis: Long
  ) : SyncState {
    val percent: Int?
      get() = if (totalSteps <= 0) null
      else ((step.toLong() * 100) / totalSteps).toInt().coerceIn(0, 100)
    fun elapsedSeconds(nowMillis: Long): Long =
      ((nowMillis - startedAtMillis) / 1000).coerceAtLeast(0)
  }
}
enum class SyncStopReason {
  COMPLETED,
  USER_CANCELLED,
  SYSTEM_TIMEOUT,
  SYSTEM_DESTROYED,
}
object ForegroundSyncState {
  const val SYNC_NOTIFICATION_ID = 0x53594E43
  private val stateHolder = mutableStateOf<SyncState>(SyncState.Idle)
  @Volatile
  private var lastStop: SyncStopReason? = null
  fun current(): SyncState = stateHolder.value
  fun lastStopReason(): SyncStopReason? = lastStop
  fun runningTaskId(): String? = (stateHolder.value as? SyncState.Running)?.taskId
  fun isRunning(): Boolean = stateHolder.value is SyncState.Running
  fun visibility(context: android.content.Context): ForegroundSyncService.Visibility {
    val manager = context.getSystemService(android.app.NotificationManager::class.java)
      ?: return ForegroundSyncService.Visibility.NotificationSuppressed
    if (!androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()) {
      return ForegroundSyncService.Visibility.NotificationSuppressed
    }
    val channel = manager.getNotificationChannel(NotifyKind.Progress.channelId)
      ?: return ForegroundSyncService.Visibility.ChannelBlocked
    if (channel.importance == android.app.NotificationManager.IMPORTANCE_NONE) {
      return ForegroundSyncService.Visibility.ChannelBlocked
    }
    return ForegroundSyncService.Visibility.Visible
  }
  internal fun set(newState: SyncState) {
    stateHolder.value = newState
  }
  internal fun recordStop(reason: SyncStopReason) {
    stateHolder.value = SyncState.Idle
    lastStop = reason
  }
  fun resetForTest() {
    stateHolder.value = SyncState.Idle
    lastStop = null
  }
}
sealed interface NotificationSignal {
  data class Approval(
    val requestId: String,
    val toolName: String,
    val requestedAtMillis: Long,
  ) : NotificationSignal
  data class RunFinished(
    val sessionId: String,
    val runId: String,
    val failed: Boolean,
    val elapsedSeconds: Long,
    val reason: String? = null,
  ) : NotificationSignal
  data class MemberStuck(val index: Int, val title: String) : NotificationSignal
  data class Progress(
    val sessionId: String,
    val runId: String,
    val stepCount: Int,
    val elapsedSeconds: Long,
  ) : NotificationSignal
}
object NotificationSignals {
  private val FAILED_MEMBER_STATES = setOf("failed", "error", "exhausted")
  private val COMPLETED_REASONS = setOf("complete", "cancelled", "max-steps")
  fun of(
    before: MorrowUiState,
    after: MorrowUiState,
    events: List<Map<String, Any?>>,
    nowMillis: Long,
  ): List<NotificationSignal> {
    val out = mutableListOf<NotificationSignal>()
    after.pendingApprovals.values
      .filter { it.requestId !in before.pendingApprovals }
      .sortedBy { if (it.requestedAtMillis > 0L) it.requestedAtMillis else Long.MAX_VALUE }
      .forEach { out += NotificationSignal.Approval(it.requestId, it.toolName, it.requestedAtMillis) }
    events.filter { it["type"] == "run_finished" }.forEach { event ->
      val sessionId = event["sessionId"] as? String ?: return@forEach
      val prior = before.runs[sessionId] ?: return@forEach
      val reason = event["reason"] as? String
      out += NotificationSignal.RunFinished(
        sessionId = sessionId,
        runId = prior.runId,
        failed = reason == "error",
        elapsedSeconds = secondsSince(prior.startedAtMillis, nowMillis),
        reason = reason,
      )
    }
    before.members?.let { priorMembers ->
      val alreadyFailed = priorMembers
        .filter { it.state in FAILED_MEMBER_STATES }
        .map { it.index }
        .toSet()
      after.members.orEmpty()
        .filter { it.state in FAILED_MEMBER_STATES && it.index !in alreadyFailed }
        .forEach { out += NotificationSignal.MemberStuck(it.index, it.title) }
    }
    after.runs.forEach { (sessionId, run) ->
      val prior = before.runs[sessionId] ?: return@forEach
      if (prior.runId == run.runId && run.stepCount > prior.stepCount) {
        out += NotificationSignal.Progress(
          sessionId = sessionId,
          runId = run.runId,
          stepCount = run.stepCount,
          elapsedSeconds = secondsSince(run.startedAtMillis, nowMillis),
        )
      }
    }
    return out
  }
  private fun secondsSince(startMillis: Long, nowMillis: Long): Long =
    ((nowMillis - startMillis).coerceAtLeast(0L)) / 1_000L
}
class RelayNotifications(
  context: Context,
  private val now: () -> Long = System::currentTimeMillis,
) {
  private val appContext = context.applicationContext
  private val notifier = MorrowNotifier(appContext)
  private val policy = NotifyPolicy()
  private val notifiedApprovals = LinkedHashSet<String>()
  private val lastProgressAt = mutableMapOf<String, Long>()
  fun onBatch(
    before: MorrowUiState,
    after: MorrowUiState,
    events: List<Map<String, Any?>>,
  ) {
    val at = now()
    for (signal in NotificationSignals.of(before, after, events, at)) {
      when (signal) {
        is NotificationSignal.Approval -> {
          if (!notifiedApprovals.add(signal.requestId)) continue
          while (notifiedApprovals.size > MAX_SEEN) {
            notifiedApprovals.remove(notifiedApprovals.first())
          }
          deliver(
            NotifyContent.of(
              kind = NotifyKind.Approval,
              tool = signal.toolName,
              deepLink = approvalsLink(signal.requestId),
              groupKey = signal.requestId,
            )
          )
        }
        is NotificationSignal.RunFinished -> {
          deliver(
            NotifyContent.of(
              kind = if (signal.failed) NotifyKind.Stuck else NotifyKind.Completed,
              seconds = signal.elapsedSeconds,
              reason = signal.reason,
              deepLink = activityLink(signal.sessionId),
              groupKey = signal.runId.ifBlank { "run-${signal.sessionId}" },
            )
          )
          sendStopIntent()
        }
        is NotificationSignal.MemberStuck -> deliver(
          NotifyContent.of(
            kind = NotifyKind.Stuck,
            deepLink = "morrow://${MorrowDeepLink.HOST_WORKBENCH}",
            groupKey = "member-${signal.index}",
          )
        )
        is NotificationSignal.Progress -> {
          val key = signal.runId.ifBlank { signal.sessionId }
          val last = lastProgressAt[key] ?: 0L
          if (at - last < PROGRESS_INTERVAL_MILLIS) continue
          lastProgressAt[key] = at
          deliver(
            NotifyContent.of(
              kind = NotifyKind.Progress,
              seconds = signal.elapsedSeconds,
              deepLink = activityLink(signal.sessionId),
              groupKey = key,
            )
          )
        }
      }
    }
  }
  private fun deliver(content: NotifyContent) {
    when (val decision = policy.decide(content, DoNotDisturb.isOn(appContext))) {
      is NotifyDecision.Deliver -> notifier.post(content, decision)
      is NotifyDecision.SuppressIntoDigest -> notifier.postDigest(decision)
      NotifyDecision.Drop -> Unit
    }
  }
  private fun sendStopIntent() {
    runCatching {
      appContext.startService(
        android.content.Intent(appContext, ForegroundSyncService::class.java).apply {
          action = ForegroundSyncService.ACTION_STOP
        }
      )
    }
  }
  private fun approvalsLink(requestId: String): String =
    "morrow://${MorrowDeepLink.HOST_APPROVALS}" +
      if (MorrowDeepLink.isSafeFocusId(requestId)) "?focus=$requestId" else ""
  private fun activityLink(sessionId: String): String =
    if (MorrowDeepLink.isSafeFocusId(sessionId)) {
      "morrow://${MorrowDeepLink.HOST_ACTIVITY}?focus=$sessionId"
    } else {
      "morrow://${MorrowDeepLink.HOST_WORKBENCH}"
    }
  private companion object {
    const val MAX_SEEN = 200
    const val PROGRESS_INTERVAL_MILLIS = 5_000L
  }
}
class RelaySyncTracking(
  private val onStart: (taskId: String, step: Int) -> Unit,
  private val onUpdate: (taskId: String, step: Int, startedAtMillis: Long) -> Unit,
  private val onStop: () -> Unit,
) {
  private var taskId: String? = null
  fun onBatch(after: MorrowUiState) {
    val active = after.runs.entries.firstOrNull()
    if (active == null) {
      if (taskId != null) {
        taskId = null
        onStop()
      }
      return
    }
    val run = active.value
    val id = run.runId.ifBlank { "run-${active.key}" }
    if (taskId != id) {
      taskId = id
      onStart(id, run.stepCount)
    } else {
      onUpdate(id, run.stepCount, run.startedAtMillis)
    }
  }
}
