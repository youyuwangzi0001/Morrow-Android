package studio.morrow.android
object IgnoreBridges {
  data class TodayAccumulator(
    val rounds: Int = 0,
    val tokens: Long = 0L,
    val completed: Int = 0,
    val running: Int = 0,
    val failed: Int = 0,
    val artifacts: Int = 0,
    val sawAnything: Boolean = false,
    val epochDay: Long = NO_DAY,
  ) {
    fun toStats(): TodayStatsSnapshot = TodayStatsSnapshot(
      rounds = rounds, tokens = tokens, completed = completed,
      running = running, failed = failed, artifacts = artifacts,
    )
  }
  const val NO_DAY = -1L
  fun epochDayOf(millis: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Long =
    java.time.Instant.ofEpochMilli(millis).atZone(zone).toLocalDate().toEpochDay()
  fun forToday(acc: TodayAccumulator?, nowMillis: Long): TodayAccumulator {
    val today = epochDayOf(nowMillis)
    if (acc != null && acc.epochDay == today) return acc
    return TodayAccumulator(epochDay = today)
  }
  data class TodayStatsSnapshot(
    val rounds: Int,
    val tokens: Long,
    val completed: Int,
    val running: Int,
    val failed: Int,
    val artifacts: Int,
  )
  fun accumulateUsage(acc: TodayAccumulator, raw: Map<String, Any?>): TodayAccumulator {
    val usage = raw["usage"] as? Map<*, *> ?: return acc
    val input = (usage["inputTokens"] as? Number)?.toLong() ?: 0L
    val output = (usage["outputTokens"] as? Number)?.toLong() ?: 0L
    val hasAny = usage.containsKey("inputTokens") || usage.containsKey("outputTokens")
    return acc.copy(
      tokens = acc.tokens + input + output,
      sawAnything = acc.sawAnything || hasAny,
    )
  }
  fun onRunStarted(acc: TodayAccumulator): TodayAccumulator = acc.copy(
    rounds = acc.rounds + 1,
    running = acc.running + 1,
    sawAnything = true,
  )
  fun onRunFinished(acc: TodayAccumulator, reason: String?): TodayAccumulator {
    val isFailed = reason == "error" || reason == "max-steps" || reason == "cancelled"
    return acc.copy(
      running = maxOf(0, acc.running - 1),
      completed = acc.completed + if (isFailed) 0 else 1,
      failed = acc.failed + if (isFailed) 1 else 0,
      sawAnything = true,
    )
  }
  fun onArtifactsCount(acc: TodayAccumulator, count: Int): TodayAccumulator =
    acc.copy(artifacts = count, sawAnything = acc.sawAnything || count > 0)
  data class ArtifactView(
    val name: String,
    val format: String,
    val bytes: Long?,
    val atMillis: Long,
  )
  private val KIND_TO_FORMAT = mapOf(
    "html" to "HTML",
    "markdown" to "MD",
    "code" to "CODE",
    "svg" to "SVG",
    "text" to "TXT",
    "file" to "FILE",
  )
  fun artifactsOf(raw: Map<String, Any?>): List<ArtifactView>? {
    val arr = raw["artifacts"] as? List<*> ?: return null
    return arr.mapNotNull { item ->
      val m = item as? Map<*, *> ?: return@mapNotNull null
      val title = (m["title"] as? String)?.takeIf { it.isNotBlank() }
      val path = m["path"] as? String
      val kind = m["kind"] as? String ?: "file"
      val name = title
        ?: path?.substringAfterLast('/')?.substringAfterLast('\\')?.takeIf { it.isNotBlank() }
        ?: "未命名产物"
      val at = (m["updatedAt"] as? Number)?.toLong()
        ?: (m["createdAt"] as? Number)?.toLong()
        ?: 0L
      val content = m["content"] as? String
      val bytes = content?.toByteArray(Charsets.UTF_8)?.size?.toLong()
      ArtifactView(
        name = name,
        format = KIND_TO_FORMAT[kind] ?: kind.uppercase(),
        bytes = bytes,
        atMillis = at,
      )
    }
  }
  data class MemberView(
    val index: Int,
    val title: String,
    val agent: String,
    val agentTitle: String?,
    val state: String,
    val stepCount: Int?,
    val note: String?,
    val summary: String?,
    val error: String?,
    val taskId: String? = null,
    val stuck: MemberStuckView? = null,
  )
  data class MemberStuckView(
    val reason: String,
    val stepsSinceProgress: Int?,
    val lastOperation: String?,
  )
  fun worksOf(raw: Map<String, Any?>): List<WorkView>? {
    val arr = raw["works"] as? List<*> ?: return null
    return arr.mapNotNull { item ->
      val m = item as? Map<*, *> ?: return@mapNotNull null
      val id = m["id"] as? String ?: return@mapNotNull null
      WorkView(
        id = id,
        title = (m["title"] as? String)?.takeIf { it.isNotBlank() } ?: "未命名作品",
        kind = (m["kind"] as? String) ?: "short",
        logline = (m["logline"] as? String).orEmpty(),
        updatedAtMillis = (m["updatedAtMillis"] as? Number)?.toLong() ?: 0L,
        stage = (m["stage"] as? String) ?: "blueprint",
        progress = ((m["progress"] as? Number)?.toInt() ?: 0).coerceIn(0, 100),
        chapters = (m["chapters"] as? Number)?.toInt() ?: 0,
        shots = (m["shots"] as? Number)?.toInt() ?: 0,
        assets = (m["assets"] as? Number)?.toInt() ?: 0,
        words = (m["words"] as? Number)?.toLong() ?: 0L,
        blockingChecks = (m["blockingChecks"] as? Number)?.toInt()?.coerceAtLeast(0) ?: 0,
        stageStatuses = (m["stageStatuses"] as? Map<*, *>).orEmpty().mapNotNull { (k, v) ->
          val stageId = k as? String ?: return@mapNotNull null
          val sm = v as? Map<*, *> ?: return@mapNotNull null
          val status = (sm["status"] as? String)?.takeIf { it.isNotBlank() }
            ?: return@mapNotNull null
          stageId to StageStatusView(
            status = status,
            progress = (sm["progress"] as? Number)?.toInt()?.coerceIn(0, 100),
            message = (sm["message"] as? String)?.takeIf { it.isNotBlank() },
          )
        }.toMap(),
        products = (m["products"] as? List<*>).orEmpty().mapNotNull { item ->
          val pm = item as? Map<*, *> ?: return@mapNotNull null
          val productId = pm["id"] as? String ?: return@mapNotNull null
          WorkProductView(
            id = productId,
            label = (pm["label"] as? String)?.takeIf { it.isNotBlank() } ?: "未命名产物",
            kind = (pm["kind"] as? String) ?: "other",
            bytes = (pm["bytes"] as? Number)?.toLong() ?: 0L,
            createdAtMillis = (pm["createdAtMillis"] as? Number)?.toLong() ?: 0L,
          )
        },
      )
    }
  }
  fun goalOf(raw: Map<String, Any?>): String? {
    val state = raw["state"] as? Map<*, *> ?: return null
    return (state["goal"] as? String)?.takeIf { it.isNotBlank() }
  }
  fun projectIdOf(raw: Map<String, Any?>): String? =
    ((raw["state"] as? Map<*, *>)?.get("projectId") as? String)?.takeIf { it.isNotBlank() }
  fun sessionIdOf(raw: Map<String, Any?>): String? =
    (raw["sessionId"] as? String)?.takeIf { it.isNotBlank() }
  fun membersOf(raw: Map<String, Any?>): List<MemberView> {
    val state = raw["state"] as? Map<*, *> ?: return emptyList()
    val tasks = state["tasks"] as? List<*> ?: return emptyList()
    return tasks.mapNotNull { t ->
      val m = t as? Map<*, *> ?: return@mapNotNull null
      val idx = (m["index"] as? Number)?.toInt() ?: return@mapNotNull null
      MemberView(
        index = idx,
        title = (m["title"] as? String)?.takeIf { it.isNotBlank() } ?: "成员 $idx",
        agent = (m["agent"] as? String) ?: "general",
        agentTitle = m["agentTitle"] as? String,
        state = (m["status"] as? String) ?: "queued",
        stepCount = (m["stepCount"] as? Number)?.toInt(),
        note = m["note"] as? String,
        summary = m["summary"] as? String,
        error = m["error"] as? String,
        taskId = (m["taskId"] as? String)?.takeIf { it.isNotBlank() },
        stuck = stuckOf(m),
      )
    }
  }
  private fun stuckOf(m: Map<*, *>): MemberStuckView? {
    val s = m["stuck"] as? Map<*, *> ?: return null
    val reason = (s["reason"] as? String)?.takeIf { it.isNotBlank() } ?: return null
    return MemberStuckView(
      reason = reason,
      stepsSinceProgress = (s["stepsSinceProgress"] as? Number)?.toInt(),
      lastOperation = (s["lastOperation"] as? String)?.takeIf { it.isNotBlank() },
    )
  }
  fun mergeMember(existing: List<MemberView>, raw: Map<String, Any?>): List<MemberView> {
    val mt = raw["memberTask"] as? Map<*, *> ?: return existing
    val idx = (mt["index"] as? Number)?.toInt() ?: return existing
    val prev = existing.firstOrNull { it.index == idx }
    val merged = MemberView(
      index = idx,
      title = if (mt.containsKey("title")) (mt["title"] as? String) ?: "" else prev?.title ?: "成员 $idx",
      agent = if (mt.containsKey("agent")) (mt["agent"] as? String) ?: "general" else prev?.agent ?: "general",
      agentTitle = if (mt.containsKey("agentTitle")) mt["agentTitle"] as? String else prev?.agentTitle,
      state = if (mt.containsKey("status")) (mt["status"] as? String) ?: "queued" else prev?.state ?: "queued",
      stepCount = if (mt.containsKey("stepCount")) (mt["stepCount"] as? Number)?.toInt() else prev?.stepCount,
      note = if (mt.containsKey("note")) mt["note"] as? String else prev?.note,
      summary = if (mt.containsKey("summary")) mt["summary"] as? String else prev?.summary,
      error = if (mt.containsKey("error")) mt["error"] as? String else prev?.error,
    )
    return if (prev == null) existing + merged
    else existing.map { if (it.index == idx) merged else it }
  }
}
