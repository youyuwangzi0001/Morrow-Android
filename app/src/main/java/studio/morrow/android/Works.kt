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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
enum class StudioKind(val label: String) {
  Short("中短篇"),
  Novel("长篇"),
  Drama("漫剧"),
}
enum class StageStatus(val label: String) {
  Waiting("等待"),
  Ready("就绪"),
  Running("进行中"),
  Review("待检查"),
  Done("完成"),
  Failed("失败"),
  Stale("已过期"),
  Skipped("已跳过"),
  ;
  val isFinished: Boolean get() = this == Done || this == Skipped
  val isActive: Boolean get() = this == Running
  companion object {
    fun fromWire(raw: String): StageStatus = when (raw) {
      "waiting" -> Waiting
      "ready" -> Ready
      "running" -> Running
      "review" -> Review
      "done" -> Done
      "failed" -> Failed
      "stale" -> Stale
      "skipped" -> Skipped
      else -> Waiting
    }
  }
}
sealed interface StageProgress {
  data class Percent(val value: Int) : StageProgress {
    init {
      require(value in 0..100) { "百分比必须在 0..100，实际 $value" }
    }
  }
  data class Elapsed(val millis: Long) : StageProgress
  companion object {
    fun of(percent: Number?, startedAtMillis: Long, nowMillis: Long): StageProgress {
      if (percent != null) {
        return Percent(percent.toInt().coerceIn(0, 100))
      }
      return Elapsed((nowMillis - startedAtMillis).coerceAtLeast(0))
    }
  }
}
data class WorkStage(
  val id: String,
  val label: String,
  val short: String,
  val description: String,
  val status: StageStatus,
  val progress: StageProgress,
  val message: String?,
  val reported: Boolean = true,
)
object StageCatalog {
  val defs: Map<String, Triple<String, String, String>> = linkedMapOf(
    "blueprint" to Triple("故事蓝图", "蓝图", "故事主线、人物、结构、风格与预算"),
    "outline" to Triple("大纲与节拍", "大纲", "章节细纲、剧本节拍与镜头计划"),
    "writing" to Triple("正文写作", "写作", "纸页手稿、候选稿与版本"),
    "storyboard" to Triple("分镜", "分镜", "镜头、台词、运镜与连续性"),
    "visuals" to Triple("画面", "画面", "分镜图、参考锁定与视频升级"),
    "voice" to Triple("配音", "配音", "角色声线、逐句配音与时间码"),
    "music" to Triple("音乐", "音乐", "配乐、音效与混音"),
    "timeline" to Triple("时间线", "时间线", "多轨剪辑、字幕与预览"),
    "review" to Triple("检查", "检查", "连续性、视觉、响度与缺失素材"),
    "delivery" to Triple("交付", "交付", "成片、成书与可继续的工程包"),
  )
  fun chainOf(kind: StudioKind): List<String> = when (kind) {
    StudioKind.Drama -> listOf(
      "blueprint", "outline", "storyboard", "visuals",
      "voice", "music", "timeline", "review", "delivery",
    )
    StudioKind.Novel -> listOf(
      "blueprint", "outline", "writing", "visuals", "review", "delivery",
    )
    StudioKind.Short -> listOf(
      "blueprint", "outline", "writing", "review", "delivery",
    )
  }
  fun pipeline(kind: StudioKind): List<WorkStage> = chainOf(kind).map { id ->
    val (label, short, desc) = defs.getValue(id)
    WorkStage(
      id = id,
      label = label,
      short = short,
      description = desc,
      status = StageStatus.Waiting,
      progress = StageProgress.Elapsed(0L),
      message = null,
    )
  }
}
fun studioKindOf(raw: String?): StudioKind = when (raw) {
  "short" -> StudioKind.Short
  "novel" -> StudioKind.Novel
  "drama" -> StudioKind.Drama
  else -> StudioKind.Short
}
data class WorkProduct(
  val id: String,
  val label: String,
  val rawKind: String,
  val bytes: Long,
  val createdAtMillis: Long,
  val url: String?,
  val workId: String = "",
) {
  val previewKind: PreviewKind get() = PreviewKind.forRawKind(rawKind)
  val previewable: Boolean get() = previewKind != PreviewKind.None
}
enum class PreviewKind {
  Html,
  Image,
  Video,
  Pdf,
  None,
  ;
  companion object {
    fun forRawKind(raw: String): PreviewKind = when (raw) {
      "html", "htm" -> Html
      "png", "jpg", "jpeg", "webp", "gif", "cover" -> Image
      "mp4", "mov", "mkv", "webm" -> Video
      "pdf" -> Pdf
      "wav", "mp3", "m4a", "flac",
      "srt", "ass",
      "epub", "docx", "txt", "md",
      "comic", "package", "folder",
      -> None
      else -> None
    }
  }
}
data class Work(
  val id: String,
  val title: String,
  val kind: StudioKind,
  val logline: String,
  val stages: List<WorkStage>,
  val products: List<WorkProduct>,
  val updatedAtMillis: Long,
) {
  val activeStage: WorkStage?
    get() = stages.firstOrNull { !it.status.isFinished }
  fun stageProgress(): Pair<Int, Int> =
    stages.count { it.status.isFinished } to stages.size
}
object WorksLibrary {
  fun sorted(works: List<Work>): List<Work> = works.sortedByDescending { it.updatedAtMillis }
  fun running(works: List<Work>): List<Work> =
    works.filter { w -> w.stages.any { it.status.isActive } }
  fun failed(works: List<Work>): List<Work> =
    works.filter { w -> w.stages.any { it.status == StageStatus.Failed } }
}
object WorksProjection {
  fun from(views: List<WorkView>?, nowMillis: Long = System.currentTimeMillis()): List<Work>? =
    views?.map { workOf(it, nowMillis) }?.sortedByDescending { it.updatedAtMillis }
  fun workOf(view: WorkView, nowMillis: Long = System.currentTimeMillis()): Work {
    val kind = kindOf(view.kind)
    val chain = StageCatalog.chainOf(kind)
    val current = chain.indexOf(view.stage)
    val reported = view.stageStatuses
    val stages = chain.mapIndexed { index, id ->
      val (label, short, description) = StageCatalog.defs.getValue(id)
      val real = reported[id]
      val status = when {
        real != null -> StageStatus.fromWire(real.status)
        current < 0 -> StageStatus.Waiting
        index < current -> StageStatus.Done
        index > current -> StageStatus.Waiting
        view.progress >= 100 -> StageStatus.Done
        else -> StageStatus.Running
      }
      val progress: Number? = real?.progress ?: when {
        index < current -> 100
        index == current -> view.progress.takeIf { real == null && it > 0 }
        else -> 0
      }
      WorkStage(
        id = id,
        label = label,
        short = short,
        description = description,
        status = status,
        progress = StageProgress.of(progress, view.updatedAtMillis, nowMillis),
        message = real?.message,
        reported = real != null,
      )
    }
    return Work(
      id = view.id,
      title = view.title.ifBlank { "未命名作品" },
      kind = kind,
      logline = view.logline,
      stages = stages,
      products = view.products.map { product ->
        WorkProduct(
          id = product.id,
          label = product.label,
          rawKind = product.kind,
          bytes = product.bytes,
          createdAtMillis = product.createdAtMillis,
          url = null,
          workId = view.id,
        )
      },
      updatedAtMillis = view.updatedAtMillis,
    )
  }
  fun kindOf(raw: String): StudioKind = when (raw) {
    "novel" -> StudioKind.Novel
    "drama" -> StudioKind.Drama
    else -> StudioKind.Short
  }
}
@Composable
fun WorksScreen(
  works: List<Work>,
  onBack: () -> Unit,
  onOpenStage: (String) -> Unit,
  onOpenProduct: (WorkProduct) -> Unit,
  modifier: Modifier = Modifier,
  online: Boolean = true,
) {
  val p = MorrowTheme.palette
  val sorted = WorksLibrary.sorted(works)
  val running = WorksLibrary.running(sorted)
  val failed = WorksLibrary.failed(sorted)
  val ordered = failed + sorted.filter { it !in failed }
  Column(modifier.fillMaxSize().testTag(WorksTags.SCREEN)) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = MorrowSpacing.s4)
        .padding(top = MorrowSpacing.s4, bottom = MorrowSpacing.s2),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      BackButton(onClick = onBack, tag = "works-back")
      Spacer(Modifier.width(MorrowSpacing.s2))
      Column(Modifier.weight(1f)) {
        Text("作品", color = p.text, fontSize = MorrowType.title)
        Text(
          text = readout(online, sorted.size, running.size, failed.size),
          color = p.text3,
          fontSize = MorrowType.xs,
        )
      }
    }
    if (sorted.isEmpty()) {
      EmptyWorks(online = online, modifier = Modifier.weight(1f))
    } else {
      LazyColumn(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth()
          .testTag(WorksTags.LIST),
        contentPadding = PaddingValues(
          start = MorrowSpacing.s4,
          end = MorrowSpacing.s4,
          top = MorrowSpacing.s1,
          bottom = MorrowSpacing.s6,
        ),
        verticalArrangement = Arrangement.spacedBy(MorrowSpacing.s2),
      ) {
        items(ordered, key = { it.id }) { work ->
          WorkCard(
            work = work,
            onOpenStage = onOpenStage,
            onOpenProduct = onOpenProduct,
          )
        }
      }
    }
  }
}
private fun readout(online: Boolean, total: Int, running: Int, failed: Int): String {
  if (!online) return "未连接 · 读不到作品"
  if (total == 0) return "还没有作品"
  val parts = mutableListOf("$total 件")
  if (running > 0) parts += "$running 件在跑"
  if (failed > 0) parts += "$failed 件失败"
  return parts.joinToString(" · ")
}
@Composable
private fun EmptyWorks(online: Boolean, modifier: Modifier = Modifier) {
  val p = MorrowTheme.palette
  Box(
    modifier = modifier.fillMaxWidth().testTag(WorksTags.EMPTY),
    contentAlignment = Alignment.Center,
  ) {
    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(MorrowSpacing.s1),
      modifier = Modifier.padding(horizontal = MorrowSpacing.s6),
    ) {
      Text(
        text = if (online) "电脑上还没有作品" else "还不知道有没有作品",
        color = p.text2,
        fontSize = MorrowType.ui,
      )
      Text(
        text = if (online) {
          "在桌面的创作台里新建一个，进度和成品会出现在这里。"
        } else {
          "未连接桌面时读不到作品库 —— 它不代表「没有作品」，只代表「还没连上」。"
        },
        color = p.text3,
        fontSize = MorrowType.xs,
      )
    }
  }
}
object WorksTags {
  const val SCREEN = "works-screen"
  const val LIST = "works-list"
  const val EMPTY = "works-empty"
  fun card(id: String) = "works-card-$id"
  fun stage(id: String, stageId: String) = "works-stage-$id-$stageId"
  fun progress(id: String) = "works-progress-$id"
  fun product(workId: String, productId: String) = "works-product-$workId-$productId"
}
@Composable
fun StagePipeline(
  workId: String,
  stages: List<WorkStage>,
  modifier: Modifier = Modifier,
) {
  val p = MorrowTheme.palette
  Row(
    modifier = modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    stages.forEach { st ->
      val (fg, bg) = when (st.status) {
        StageStatus.Done -> p.patina to p.patina.copy(alpha = 0.14f)
        StageStatus.Skipped -> p.hint to p.hint.copy(alpha = 0.10f)
        StageStatus.Running -> p.gold to p.gold.copy(alpha = 0.16f)
        StageStatus.Review -> p.amber to p.amber.copy(alpha = 0.16f)
        StageStatus.Failed -> p.rust to p.rust.copy(alpha = 0.16f)
        StageStatus.Stale -> p.mauve to p.mauve.copy(alpha = 0.14f)
        StageStatus.Ready -> p.text2 to p.surfaceHover
        StageStatus.Waiting -> p.text3 to Color.Transparent
      }
      Column(
        modifier = Modifier
          .weight(1f)
          .testTag(WorksTags.stage(workId, st.id))
          .clip(RoundedCornerShape(MorrowRadius.xs))
          .background(bg)
          .then(
            if (st.status == StageStatus.Waiting) {
              Modifier.border(0.5.dp, p.lineStrong, RoundedCornerShape(MorrowRadius.xs))
            } else Modifier
          )
          .padding(vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(1.dp),
      ) {
        Text(
          text = st.short,
          color = fg,
          fontSize = 9.sp,
          fontFamily = FontFamily.Monospace,
          maxLines = 1,
        )
        Text(
          text = stageGlyph(st.status),
          color = fg.copy(alpha = 0.8f),
          fontSize = 8.sp,
          fontFamily = FontFamily.Monospace,
        )
      }
    }
  }
}
private fun stageGlyph(s: StageStatus): String = when (s) {
  StageStatus.Done -> "✓"
  StageStatus.Skipped -> "–"
  StageStatus.Running -> "▶"
  StageStatus.Review -> "?"
  StageStatus.Failed -> "!"
  StageStatus.Stale -> "~"
  StageStatus.Ready -> "·"
  StageStatus.Waiting -> "·"
}
@Composable
fun JobProgress(
  progress: StageProgress,
  modifier: Modifier = Modifier,
  tag: String = "",
) {
  val p = MorrowTheme.palette
  when (progress) {
    is StageProgress.Percent -> Row(
      modifier = modifier.fillMaxWidth().testTag(tag),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(
        modifier = Modifier
          .weight(1f)
          .height(3.dp)
          .clip(RoundedCornerShape(MorrowRadius.xs))
          .background(p.lineStrong)
      ) {
        Box(
          modifier = Modifier
            .fillMaxWidth(progress.value / 100f)
            .height(3.dp)
            .clip(RoundedCornerShape(MorrowRadius.xs))
            .background(p.gold)
        )
      }
      Spacer(Modifier.width(MorrowSpacing.s2))
      Text(
        text = "${progress.value}%",
        color = p.gold,
        fontSize = MorrowType.code,
        fontFamily = FontFamily.Monospace,
      )
    }
    is StageProgress.Elapsed -> Row(
      modifier = modifier.fillMaxWidth().testTag(tag),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = "已跑",
        color = p.text3,
        fontSize = MorrowType.xs,
      )
      Spacer(Modifier.width(MorrowSpacing.s1))
      Text(
        text = formatClockDuration(progress.millis),
        color = p.text2,
        fontSize = MorrowType.code,
        fontFamily = FontFamily.Monospace,
      )
      Spacer(Modifier.width(MorrowSpacing.s2))
      Text(
        text = "完成度暂不可算",
        color = p.text3,
        fontSize = MorrowType.xs,
      )
    }
  }
}
internal fun formatClockDuration(millis: Long): String = Formatters.durationClock(millis)
internal fun formatReadableBytes(bytes: Long): String = Formatters.bytes(bytes)
@Composable
fun ProductRow(
  workId: String,
  product: WorkProduct,
  onOpen: (WorkProduct) -> Unit,
  modifier: Modifier = Modifier,
) {
  val p = MorrowTheme.palette
  val canOpen = product.previewable
  Row(
    modifier = modifier
      .fillMaxWidth()
      .testTag(WorksTags.product(workId, product.id))
      .clip(RoundedCornerShape(MorrowRadius.control))
      .then(if (canOpen) Modifier.clickable { onOpen(product) } else Modifier)
      .padding(vertical = 6.dp, horizontal = 2.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text = previewLabel(product.previewKind),
      color = if (canOpen) p.gold else p.text3,
      fontSize = MorrowType.xs,
      fontFamily = FontFamily.Monospace,
      modifier = Modifier.width(42.dp),
    )
    Text(
      text = product.label,
      color = if (canOpen) p.text else p.text2,
      fontSize = MorrowType.base,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.weight(1f),
    )
    Text(
      text = formatReadableBytes(product.bytes),
      color = p.text3,
      fontSize = MorrowType.xs,
      fontFamily = FontFamily.Monospace,
    )
    Spacer(Modifier.width(MorrowSpacing.s2))
    Text(
      text = if (canOpen) "预览 →" else "在桌面",
      color = if (canOpen) p.gold else p.text3,
      fontSize = MorrowType.xs,
    )
  }
}
private fun previewLabel(k: PreviewKind): String = when (k) {
  PreviewKind.Html -> "HTML"
  PreviewKind.Image -> "图片"
  PreviewKind.Video -> "视频"
  PreviewKind.Pdf -> "PDF"
  PreviewKind.None -> "文件"
}
@Composable
fun WorkCard(
  work: Work,
  onOpenStage: (String) -> Unit,
  onOpenProduct: (WorkProduct) -> Unit,
  modifier: Modifier = Modifier,
) {
  val p = MorrowTheme.palette
  val (done, total) = work.stageProgress()
  val active = work.activeStage
  val failed = work.stages.firstOrNull { it.status == StageStatus.Failed }
  Column(
    modifier = modifier
      .fillMaxWidth()
      .testTag(WorksTags.card(work.id))
      .clip(RoundedCornerShape(MorrowRadius.card))
      .background(MorrowTheme.surface)
      .border(
        width = 0.5.dp,
        color = if (failed != null) p.rust.copy(alpha = 0.4f) else p.line,
        shape = RoundedCornerShape(MorrowRadius.card),
      )
      .padding(horizontal = MorrowSpacing.s4, vertical = MorrowSpacing.s3),
    verticalArrangement = Arrangement.spacedBy(MorrowSpacing.s2),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(
        text = work.title,
        color = p.text,
        fontSize = MorrowType.bodyLg,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
      )
      Spacer(Modifier.width(MorrowSpacing.s2))
      Text(
        text = work.kind.label,
        color = p.text3,
        fontSize = MorrowType.xs,
        fontFamily = FontFamily.Monospace,
      )
      Spacer(Modifier.width(MorrowSpacing.s1))
      Text(
        text = "$done/$total",
        color = if (done == total) p.patina else p.text2,
        fontSize = MorrowType.code,
        fontFamily = FontFamily.Monospace,
      )
    }
    StagePipeline(workId = work.id, stages = work.stages)
    if (failed != null) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text("失败在", color = p.rust, fontSize = MorrowType.xs)
        Spacer(Modifier.width(MorrowSpacing.s1))
        Text(failed.label, color = p.rust, fontSize = MorrowType.base)
        Spacer(Modifier.weight(1f))
        Text(
          text = failed.message ?: "原因未上报",
          color = p.text3,
          fontSize = MorrowType.xs,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    } else if (active != null) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
          text = active.label,
          color = p.text,
          fontSize = MorrowType.base,
        )
        Spacer(Modifier.width(MorrowSpacing.s2))
        JobProgress(
          progress = active.progress,
          modifier = Modifier.weight(1f),
          tag = WorksTags.progress(work.id),
        )
      }
    } else {
      Text(
        text = "全部 ${work.stages.size} 个阶段已完成",
        color = p.patina,
        fontSize = MorrowType.base,
      )
    }
    if (work.products.isNotEmpty()) {
      Spacer(Modifier.height(2.dp))
      work.products.forEach { product ->
        ProductRow(workId = work.id, product = product, onOpen = onOpenProduct)
      }
    }
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(MorrowRadius.control))
        .border(0.5.dp, p.lineGold, RoundedCornerShape(MorrowRadius.control))
        .clickable { onOpenStage(work.id) }
        .padding(horizontal = 10.dp, vertical = 7.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text("看阶段详情", color = p.gold, fontSize = MorrowType.base)
      Spacer(Modifier.weight(1f))
      Text("→", color = p.gold, fontSize = MorrowType.base, fontFamily = FontFamily.Monospace)
    }
  }
}
