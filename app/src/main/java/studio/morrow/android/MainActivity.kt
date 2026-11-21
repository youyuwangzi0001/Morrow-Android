package studio.morrow.android
import android.app.Application
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.FragmentActivity
import androidx.core.app.NotificationManagerCompat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import studio.morrow.android.ApprovalDecisionInbox
import studio.morrow.android.FcmReceiver
import studio.morrow.android.ForegroundSyncService
import studio.morrow.android.ForegroundSyncState
import studio.morrow.android.MorrowDeepLink
import studio.morrow.android.MorrowDestination
import studio.morrow.android.NotifyChannels
import studio.morrow.android.PendingPull
import studio.morrow.android.RelayNotifications
import studio.morrow.android.RelaySyncTracking
import studio.morrow.android.AndroidKeystoreProvider
import studio.morrow.android.EcdhPairing
import studio.morrow.android.PairRequest
import studio.morrow.android.PairingFlow
import studio.morrow.android.RelayConnectionController
import studio.morrow.android.RelayConnectionState
import studio.morrow.android.RelayCredentials
import studio.morrow.android.RelayEventSink
import studio.morrow.android.RelayHint
import studio.morrow.android.RelayProtocol
import studio.morrow.android.RelaySocketClient
import studio.morrow.android.SecretKeyProvider
import studio.morrow.android.IgnoreBridges
import studio.morrow.android.EventStreamViewModel
class MainActivity : FragmentActivity() {
  private val streamScope = CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
  private val stream by lazy { EventStreamViewModel(streamScope) }
  private val relayNotifications by lazy { RelayNotifications(this) }
  private val relaySyncTracking by lazy {
    RelaySyncTracking(
      onStart = { id, step -> ForegroundSyncService.start(this, id, step, 0) },
      onUpdate = { id, step, startedAt -> ForegroundSyncService.update(this, id, step, 0, startedAt) },
      onStop = {
        ForegroundSyncService.stop(this)
        if (!appForeground) relayController.stop()
      },
    )
  }
  private var deepLink by mutableStateOf<MorrowDestination?>(null)
  private var biometricCapability by mutableStateOf(BiometricGate.Capability.Unavailable)
  private var themeMode by mutableStateOf(MorrowThemeMode.Ink)
  private var notificationsEnabled by mutableStateOf(true)
  private var preview by mutableStateOf<PreviewState?>(null)
  private var pendingPreviewTitle: String? = null
  private var appForeground = false
  private val notificationPermission =
    registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
  private val pairingFlow = PairingFlow()
  private val pairingScope =
    CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
  private var pairingState by mutableStateOf<PairingFlow.State>(PairingFlow.State.Idle)
  private var pendingIdentity: EcdhPairing.Identity? = null
  internal fun pendingIdentityForTest(): EcdhPairing.Identity =
    pendingIdentity ?: EcdhPairing.generateIdentity().also { pendingIdentity = it }
  private var confirmForTest: (() -> PairConfirmClient.Outcome)? = null
  internal fun setConfirmOutcomeForTest(outcome: PairConfirmClient.Outcome) {
    confirmForTest = { outcome }
  }
  private fun currentPairRequestText(): String {
    val identity = pendingIdentity ?: EcdhPairing.generateIdentity().also { pendingIdentity = it }
    return PairRequest.encode(deviceId = null, publicKeyB64 = identity.publicKeyB64)
  }
  private var pairRequestState by mutableStateOf<String?>(null)
  private fun syncPairingState() {
    pairingState = pairingFlow.state
    if (pairingState is PairingFlow.State.Paired) {
      pairRequestState = null
    } else if (pendingIdentity == null || pairRequestState == null) {
      pairRequestState = currentPairRequestText()
    }
  }
  private fun copyPairRequest(text: String) {
    val clipboard = getSystemService(android.content.ClipboardManager::class.java)
    if (clipboard == null) {
      android.widget.Toast
        .makeText(this, "复制失败：系统剪贴板不可用，请手动选中复制", android.widget.Toast.LENGTH_LONG)
        .show()
      return
    }
    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Morrow 配对请求", text))
    android.widget.Toast.makeText(this, "已复制，粘到电脑的「手机配对」里", android.widget.Toast.LENGTH_SHORT).show()
  }
  private fun onPairingTicket(raw: String) {
    val identity = pendingIdentity ?: EcdhPairing.generateIdentity().also { pendingIdentity = it }
    pairingFlow.beginScan()
    pairingFlow.onQrScanned(raw, identity, System.currentTimeMillis())
    syncPairingState()
  }
  private fun onPairingContinue() {
    pairingFlow.beginCodeEntry()
    syncPairingState()
  }
  private fun onPairingCode(code: String) {
    val identity = pendingIdentity
    val current = pairingFlow.state as? PairingFlow.State.CodeEntering
    if (identity == null || current == null) {
      syncPairingState()
      return
    }
    val now = System.currentTimeMillis()
    val shared = runCatching {
      EcdhPairing.sharedSecret(identity.privateKey, current.ticket.desktopPub)
    }.getOrNull()
    if (shared == null) {
      pairingFlow.onQrScanned("", identity, now)
      syncPairingState()
      return
    }
    val sessionKey = EcdhPairing.sessionKey(shared)
    val passed = pairingFlow.submitCode(code, now, sessionKey)
    syncPairingState()
    if (!passed) return
    val ticket = current.ticket
    val endpoint = RelayHint.parse(ticket.relayHint)
    if (endpoint == null) {
      pairingFlow.onSaveFailed(
        "配对码里没有中继地址（relayHint 缺失），无法连接。请在电脑上重新生成配对码",
        now,
      )
      syncPairingState()
      return
    }
    val fingerprint = ticket.desktopFingerprint
    if (fingerprint.isNullOrBlank()) {
      pairingFlow.onSaveFailed(
        "配对码里没有电脑的证书指纹，无法安全连接。" +
          "这是电脑端配对信息的缺口，请更新电脑版后重新生成配对码",
        now,
      )
      syncPairingState()
      return
    }
    if (!RelaySocketClient.SSLSocketFactoryFactory.canParseFingerprint(fingerprint)) {
      pairingFlow.onSaveFailed(
        "配对码里的证书指纹格式不对（应为 43 字符的 base64url 或 64 位 hex）。" +
          "请在电脑上重新生成配对码",
        now,
      )
      syncPairingState()
      return
    }
    confirmPairingOnDesktop(
      endpoint = endpoint,
      fingerprint = fingerprint,
      nonce = ticket.nonce,
      code = code.trim(),
      deviceId = ticket.deviceId,
      identity = identity,
      sessionKey = sessionKey,
      atMillis = now,
    )
  }
  private fun confirmPairingOnDesktop(
    endpoint: RelayHint.Endpoint,
    fingerprint: String,
    nonce: String,
    code: String,
    deviceId: String,
    identity: EcdhPairing.Identity,
    sessionKey: String,
    atMillis: Long,
  ) {
    pairingFlow.onVerified()
    syncPairingState()
    pairingScope.launch(kotlinx.coroutines.Dispatchers.IO) {
      val outcome = confirmForTest?.invoke() ?: PairConfirmClient.confirm(
        host = endpoint.host,
        port = endpoint.port,
        expectedFingerprint = fingerprint,
        nonce = nonce,
        code = code,
        expectedDeviceId = deviceId,
      )
      kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
        when (outcome) {
          is PairConfirmClient.Outcome.Confirmed -> {
            persistPairedCredentials(
              deviceId = deviceId,
              identity = identity,
              sessionKey = sessionKey,
              fingerprint = fingerprint,
              endpoint = endpoint,
              atMillis = atMillis,
            )
          }
          is PairConfirmClient.Outcome.Rejected ->
            pairingFlow.onRejected(outcome.reason, System.currentTimeMillis())
          is PairConfirmClient.Outcome.Unreachable ->
            pairingFlow.onRejected(
              "没能联系上电脑（${outcome.reason}）。请确认手机与电脑在同一局域网、电脑上的远程通道仍开着",
              System.currentTimeMillis(),
            )
        }
        syncPairingState()
      }
    }
  }
  private fun persistPairedCredentials(
    deviceId: String,
    identity: EcdhPairing.Identity,
    sessionKey: String,
    fingerprint: String,
    endpoint: RelayHint.Endpoint,
    atMillis: Long,
  ) {
    val stored = RelayCredentials.Stored(
      deviceId = deviceId,
      privateKeyB64 = identity.privateKeyB64,
      publicKeyB64 = identity.publicKeyB64,
      sessionKeyB64 = sessionKey,
      desktopFingerprint = fingerprint,
      relayHost = endpoint.host,
      relayPort = endpoint.port,
    )
    when (val result = credentials.save(stored)) {
      is RelayCredentials.SaveResult.Ok -> {
        pairingFlow.onSaved()
        pendingIdentity = null
        relayController.retryNow()
      }
      is RelayCredentials.SaveResult.Failed -> {
        pairingFlow.onSaveFailed("${result.reason}: ${result.detail}", atMillis)
      }
    }
  }
  private fun onPairingCancel() {
    pairingFlow.reset()
    pendingIdentity = null
    syncPairingState()
  }
  val relaySink: RelayEventSink by lazy {
    RelayEventSink(
      stream,
      sendAck = { seq -> runCatching { sendFrameOffMainThread(RelayProtocol.ackFrame(seq)) } },
    ).also { sink ->
      sink.onResult = { frame ->
        pendingInvokes.remove(frame.id)?.complete(frame)
        stream.onInvokeResult(frame.ok, frame.error)
        if (frame.ok) {
          frame.result?.let { result ->
            IgnoreBridges.worksOf(result)?.let(stream::onWorksLoaded)
            val ready = PreviewPayload.readyOf(result)
            if (ready != null) {
              pendingPreviewTitle = null
              preview = ready
            } else {
              pendingPreviewTitle?.let { title ->
                pendingPreviewTitle = null
                preview = PreviewState.Failed(title, PREVIEW_UNUSABLE)
              }
            }
          }
        } else {
          pendingPreviewTitle?.let { title ->
            pendingPreviewTitle = null
            preview = PreviewState.Failed(title, frame.error ?: "桌面没有返回这件产物")
          }
        }
      }
    }
  }
  val relayState: RelayConnectionState by lazy { RelayConnectionState() }
  protected open val credentials: RelayCredentials
    get() = credentialsOverride ?: realCredentials
  private val realCredentials: RelayCredentials by lazy {
    RelayCredentials(
      context = this,
      fileName = CREDENTIALS_FILE,
      keyProvider = secretKeyProvider,
    )
  }
  private var credentialsOverride: RelayCredentials? = null
  private var testKeyProvider: SecretKeyProvider? = null
  protected open val secretKeyProvider: SecretKeyProvider
    get() = testKeyProvider ?: AndroidKeystoreProvider()
  private val relayController: RelayConnectionController by lazy {
    RelayConnectionController(
      scope = streamScope,
      loadCredentials = { credentials.load() },
      state = relayState,
      clientFactory = { stored, listener ->
        RelaySocketClient(
          host = stored.relayHost!!,
          port = stored.relayPort!!,
          deviceId = stored.deviceId,
          sessionKeyBase64 = stored.sessionKeyB64,
          expectedFingerprint = stored.desktopFingerprint,
          listener = listener,
          lastSeq = maxOf(stream.state.lastSeq, MorrowPreferences.lastSeq(this)),
        )
      },
      onEventJson = { relaySink.onText(it) },
      onWelcome = { welcome ->
        val knownSeq = maxOf(stream.state.lastSeq, MorrowPreferences.lastSeq(this))
        if (welcome.hasGap(knownSeq)) {
          sendInvoke("snapshot.get", emptyMap())
        }
      },
      onReadyAction = {
        ApprovalDecisionInbox.flush(this)
        requestWorks()
      },
    )
  }
  internal fun relayControllerForTest(): RelayConnectionController = relayController
  private val invokeCounter = java.util.concurrent.atomic.AtomicLong(0)
  private val pendingInvokes =
    java.util.concurrent.ConcurrentHashMap<String, CompletableDeferred<RelayEventSink.ResultFrame>>()
  private val INVOKE_TIMEOUT_MS = 15_000L
  private fun sendInvoke(method: String, params: Map<String, Any?>): Boolean {
    val seq = invokeCounter.incrementAndGet()
    val frame = RelayProtocol.invokeFrame(id = "phone-$seq", method = method, params = params, seq = seq)
    return sendFrameOffMainThread(frame)
  }
  private fun sendFrameOffMainThread(frame: String): Boolean {
    if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
      return relayController.send(frame)
    }
    return kotlinx.coroutines.runBlocking {
      coroutineScope {
        val send = async(kotlinx.coroutines.Dispatchers.IO) {
          relayController.send(frame)
        }
        val result = kotlinx.coroutines.withTimeoutOrNull(2_000L) { send.await() }
        if (result == null) {
          relayController.interruptConnection()
          send.cancel()
          false
        } else {
          result
        }
      }
    }
  }
  private suspend fun sendInvokeAwaiting(
    method: String,
    params: Map<String, Any?>,
    timeoutMillis: Long = INVOKE_TIMEOUT_MS,
  ): Pair<Boolean, String?> {
    val seq = invokeCounter.incrementAndGet()
    val id = "phone-$seq"
    val frame = RelayProtocol.invokeFrame(id = id, method = method, params = params, seq = seq)
    val waiter = CompletableDeferred<RelayEventSink.ResultFrame>()
    pendingInvokes[id] = waiter
    try {
      if (!sendFrameOffMainThread(frame)) {
        val detail = relayController.lastSendFailure
        return false to if (detail != null) "未连接桌面，指令没有发出去（$detail）" else "未连接桌面，指令没有发出去"
      }
      val result = withTimeoutOrNull(timeoutMillis) { waiter.await() }
        ?: return false to "桌面没有在 ${timeoutMillis / 1000} 秒内确认，指令可能没有执行"
      return result.ok to result.error
    } finally {
      pendingInvokes.remove(id)
    }
  }
  private suspend fun sendMessageAwaiting(sessionId: String, text: String): Pair<Boolean, String?> =
    sendInvokeAwaiting("message.send", mapOf("sessionId" to sessionId, "text" to text))
  private suspend fun stopRunAwaiting(sessionId: String, runId: String): Boolean {
    val (ok, _) = sendInvokeAwaiting(
      "run.stop",
      mapOf("sessionId" to sessionId, "runId" to runId),
      timeoutMillis = 8_000L,
    )
    return ok
  }
  private fun decideApproval(id: String, allow: Boolean): Boolean =
    ApprovalActions.dispatchOnce(id, allow) { approvalId, allowIt ->
      sendInvoke(
        "approval.decide",
        mapOf(
          "requestId" to approvalId,
          "decision" to (if (allowIt) ApprovalDecision.Once else ApprovalDecision.Deny).wire,
        ),
      )
    }
  private fun clearPairing() {
    relayController.stop()
    RelayCredentials(this).clear()
    ApprovalDecisionInbox.clear(this)
    pairingFlow.reset()
    pairingState = pairingFlow.state
    pairRequestState = currentPairRequestText()
  }
  private fun openDndAccessSettings() {
    runCatching {
      startActivity(Intent(AndroidSettings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
    }
  }
  private fun openNotificationSettings() {
    runCatching {
      startActivity(
        Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS)
          .putExtra(AndroidSettings.EXTRA_APP_PACKAGE, packageName)
      )
    }
  }
  private fun requestWorks() {
    sendInvoke("works.get", emptyMap())
  }
  private fun requestPreview(workId: String, productId: String, title: String) {
    pendingPreviewTitle = title
    preview = PreviewState.Loading(title)
    if (!sendInvoke("works.preview", mapOf("workId" to workId, "productId" to productId))) {
      pendingPreviewTitle = null
      preview = PreviewState.Failed(title, "未连接桌面，取不到这件产物")
    }
  }
  private fun sendCollaborationCommand(command: CollaborationCommand) {
    val (method, params) = when (command) {
      is CollaborationCommand.Stop -> COLLABORATION_METHOD_STOP to mapOf(
        "projectId" to command.projectId,
        "taskId" to command.taskId,
      )
      is CollaborationCommand.Retry -> COLLABORATION_METHOD_RETRY to mapOf(
        "sessionId" to command.sessionId,
        "projectId" to command.projectId,
        "taskId" to command.taskId,
      )
      is CollaborationCommand.Instruction -> COLLABORATION_METHOD_INSTRUCTION to mapOf(
        "sessionId" to command.sessionId,
        "projectId" to command.projectId,
        "taskId" to command.taskId,
        "text" to command.text,
      )
    }
    sendInvoke(method, params)
  }
  internal fun controllerStopForTest() = relayController.stop()
  internal fun installTestKeystore(provider: SecretKeyProvider) {
    testKeyProvider = provider
    credentialsOverride = RelayCredentials(
      context = this,
      fileName = CREDENTIALS_FILE,
      keyProvider = provider,
    )
  }
  internal fun credentialsForTest(): RelayCredentials = credentialsOverride ?: credentials
  internal fun pairingContinueForTest() = onPairingContinue()
  internal fun pairingSubmitCodeForTest(code: String) = onPairingCode(code)
  internal fun pairingStateForTest(): PairingFlow.State = pairingState
  internal fun lastTicketForTest(): EcdhPairing.Ticket? = when (val s = pairingState) {
    is PairingFlow.State.TicketReady -> s.ticket
    is PairingFlow.State.CodeEntering -> s.ticket
    is PairingFlow.State.Verifying -> s.ticket
    is PairingFlow.State.Saving -> s.ticket
    else -> null
  }
  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    deepLink = intent.dataString?.takeIf { it.isNotBlank() }?.let { MorrowDeepLink.parse(it) }
  }
  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
    )
    super.onCreate(savedInstanceState)
    themeMode = MorrowPreferences.theme(this)
    notificationsEnabled = NotificationManagerCompat.from(this).areNotificationsEnabled()
    deepLink = intent?.dataString?.takeIf { it.isNotBlank() }?.let { MorrowDeepLink.parse(it) }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
      checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
      notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    stream.onBatchApplied = { before, after, events ->
      relayNotifications.onBatch(before, after, events)
      relaySyncTracking.onBatch(after)
      if (after.lastSeq > before.lastSeq) {
        MorrowPreferences.setLastSeq(this, after.lastSeq)
      }
    }
    ApprovalDecisionInbox.registerSink { approvalId, allow ->
      decideApproval(approvalId, allow)
    }
    ApprovalDecisionInbox.flush(this)
    if (pairingFlow.state !is PairingFlow.State.Paired) {
      pairRequestState = currentPairRequestText()
    }
    setContent {
      MorrowTheme(mode = themeMode) {
        MorrowApp(
          stream = stream,
          relayConnection = relayState.connection,
          pairingState = pairingState,
          pairRequest = pairRequestState,
          onCopyPairRequest = ::copyPairRequest,
          onPairingTicket = ::onPairingTicket,
          onPairingCode = ::onPairingCode,
          onPairingContinue = ::onPairingContinue,
          onPairingCancel = ::onPairingCancel,
          onApprovalDecision = { id, decision ->
            decideApproval(id, allow = ApprovalDecision.fromWire(decision) == ApprovalDecision.Once)
          },
          onApprovalAllowRequest = { id ->
            AndroidBiometricGate.authenticate(this, title = "批准这次操作") { result ->
              decideApproval(id, allow = BiometricGate.resolve(result) == BiometricGate.Decision.Allow)
            }
          },
          biometricCapability = biometricCapability,
          onSendMessage = { sessionId, text, onResult ->
            streamScope.launch {
              val (ok, error) = sendMessageAwaiting(sessionId, text)
              onResult(ok, error)
            }
          },
          onStopRun = { sessionId, runId, onResult ->
            streamScope.launch {
              onResult(stopRunAwaiting(sessionId, runId))
            }
          },
          onWorksOpened = { requestWorks() },
          deepLink = deepLink,
          onDeepLinkHandled = { deepLink = null },
          themeMode = themeMode,
          onThemeChange = { mode ->
            themeMode = mode
            MorrowPreferences.setTheme(this, mode)
          },
          onClearPairing = ::clearPairing,
          notificationsEnabled = notificationsEnabled,
          dndAccessGranted = DoNotDisturb.canBypass(this),
          syncNotificationHidden = ForegroundSyncState.isRunning() &&
            ForegroundSyncState.visibility(this) != ForegroundSyncService.Visibility.Visible,
          onOpenDndAccessSettings = ::openDndAccessSettings,
          onOpenNotificationSettings = ::openNotificationSettings,
          preview = preview,
          onRequestPreview = ::requestPreview,
          onClosePreview = {
            preview = null
            pendingPreviewTitle = null
          },
          onCollaborationCommand = ::sendCollaborationCommand,
        )
      }
    }
  }
  override fun onResume() {
    super.onResume()
    notificationsEnabled = NotificationManagerCompat.from(this).areNotificationsEnabled()
    val request = FcmReceiver.onResume(this) ?: return
    pendingPullRequest.value = request
  }
  fun clearPendingPull() {
    pendingPullRequest.value = null
  }
  override fun onStart() {
    super.onStart()
    appForeground = true
    relayController.start()
    biometricCapability = AndroidBiometricGate.capability(this)
  }
  override fun onStop() {
    appForeground = false
    if (ForegroundSyncState.runningTaskId() == null) {
      relayController.stop()
    }
    super.onStop()
  }
  override fun onDestroy() {
    stream.onCleared()
    streamScope.cancel()
    super.onDestroy()
  }
  companion object {
    internal const val PREVIEW_UNUSABLE = "这件产物手机上显示不了（可能超过 4 MB），请在桌面打开"
    val pendingPullRequest = mutableStateOf<PendingPull.Request?>(null)
    fun resetPendingPullForTest() {
      pendingPullRequest.value = null
    }
    const val CREDENTIALS_FILE = "relay-credentials.bin"
  }
}
class MorrowApplication : Application() {
  override fun onCreate() {
    super.onCreate()
    NotifyChannels.register(this)
    ApprovalDecisionInbox.restore(this)
  }
}
