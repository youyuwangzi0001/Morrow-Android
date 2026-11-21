package studio.morrow.android
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
class RelayConnectionController(
  private val scope: CoroutineScope,
  private val loadCredentials: () -> RelayCredentials.Load,
  private val state: RelayConnectionState,
  private val clientFactory: (RelayCredentials.Stored, RelaySocketClient.Listener) -> RelayClient,
  private val onEventJson: (String) -> Unit,
  private val nowMillis: () -> Long = System::currentTimeMillis,
  private val onReadyAction: () -> Unit = {},
  private val onWelcome: (RelayProtocol.Welcome) -> Unit = {},
  private val backoffMillis: List<Long> = listOf(1_000, 2_000, 4_000, 8_000, 16_000, 30_000),
) {
  companion object {
    const val MAX_CONSECUTIVE_FAILURES = 6
  }
  private var job: Job? = null
  @Volatile
  private var client: RelayClient? = null
  fun send(json: String): Boolean = client?.send(json) ?: false
  fun interruptConnection() {
    client?.close()
    client = null
  }
  val lastSendFailure: String? get() = (client as? RelaySocketClient)?.lastSendFailure
  @Volatile
  var isRunning: Boolean = false
    private set
  @Volatile
  var stopCallCount: Int = 0
    private set
  fun start() {
    if (isRunning) return
    isRunning = true
    job = scope.launch { runLoop() }
  }
  fun stop() {
    stopCallCount++
    isRunning = false
    client?.close()
    client = null
    job?.cancel()
    job = null
  }
  fun retryNow() {
    stop()
    start()
  }
  private suspend fun runLoop() {
    val load = loadCredentials()
    val stored = when (load) {
      is RelayCredentials.Load.Empty -> {
        state.markUnpaired()
        isRunning = false
        return
      }
      is RelayCredentials.Load.Unreadable -> {
        state.markUnpaired()
        state.recordUnreadable(load.reason, load.detail)
        isRunning = false
        return
      }
      is RelayCredentials.Load.Ok -> load.stored
    }
    if (!stored.hasEndpoint) {
      state.recordUnreadable(
        "NO_ENDPOINT",
        "配对信息里没有中继地址（票据缺 relayHint），请重新配对",
      )
      isRunning = false
      return
    }
    var failures = 0
    while (scope.isActive && isRunning) {
      state.markConnecting(deviceName = stored.deviceId)
      val ended = connectOnce(stored)
      if (state.connection.phase == ConnectionPhase.Online) {
        failures = 0
      }
      when {
        !isRunning -> return
        ended.shouldRetry -> {
          failures++
          if (failures >= MAX_CONSECUTIVE_FAILURES) {
            state.giveUp(ended, failures)
            isRunning = false
            return
          }
          val wait = backoffMillis[minOf(failures - 1, backoffMillis.size - 1)]
          delay(wait)
        }
        else -> {
          state.markClosed(ended)
          isRunning = false
          return
        }
      }
    }
  }
  private suspend fun connectOnce(stored: RelayCredentials.Stored): RelayProtocol.DisconnectInfo {
    var result: RelayProtocol.DisconnectInfo? = null
    val listener = object : RelaySocketClient.Listener {
      override fun onReady(welcome: RelayProtocol.Welcome) {
        state.markOnline(deviceName = stored.deviceId, nowMillis = nowMillis())
        onWelcome(welcome)
        try {
          onReadyAction()
        } catch (_: Throwable) {
        }
      }
      override fun onEvent(json: String) {
        state.markEvent(nowMillis())
        onEventJson(json)
      }
      override fun onClosed(info: RelayProtocol.DisconnectInfo) {
        result = info
      }
    }
    val c = clientFactory(stored, listener)
    client = c
    kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO) {
      c.runBlockingLoop()
    }
    client = null
    return result ?: RelayProtocol.DisconnectInfo(
      RelayProtocol.Disconnect.PROTOCOL,
      "客户端未上报断开原因（实现缺陷）",
    )
  }
}
