package studio.morrow.android
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
class RelayConnectionState(
  private val post: (() -> Unit) -> Unit = defaultMainPost(),
) {
  var connection: Connection by mutableStateOf(Connection.unpaired)
    private set
  var lastDisconnect: RelayProtocol.DisconnectInfo? by mutableStateOf(null)
    private set
  var lastEventMillis: Long? by mutableStateOf(null)
    private set
  val isPaired: Boolean get() = connection.phase != ConnectionPhase.Unpaired
  fun markConnecting(deviceName: String? = null) = writeOnMain {
    connection = Connection(
      phase = ConnectionPhase.Connecting,
      deviceName = deviceName ?: connection.deviceName,
      sinceMillis = null,
      lastEventMillis = lastEventMillis,
      tierLabel = connection.tierLabel,
    )
  }
  fun markOnline(deviceName: String?, nowMillis: Long, tierLabel: String? = null) = writeOnMain {
    connection = Connection(
      phase = ConnectionPhase.Online,
      deviceName = deviceName ?: connection.deviceName,
      sinceMillis = nowMillis,
      lastEventMillis = lastEventMillis,
      tierLabel = tierLabel ?: connection.tierLabel,
    )
    lastDisconnect = null
  }
  fun markClosed(info: RelayProtocol.DisconnectInfo) = writeOnMain {
    lastDisconnect = info
    connection = Connection(
      phase = if (connection.phase == ConnectionPhase.Unpaired) {
        ConnectionPhase.Unpaired
      } else {
        ConnectionPhase.Offline
      },
      deviceName = connection.deviceName,
      sinceMillis = null,
      lastEventMillis = lastEventMillis,
      tierLabel = null,
    )
  }
  fun markEvent(nowMillis: Long) = writeOnMain {
    lastEventMillis = nowMillis
    if (connection.phase == ConnectionPhase.Online) {
      connection = connection.copy(lastEventMillis = nowMillis)
    }
  }
  fun markUnpaired() = writeOnMain {
    connection = Connection.unpaired
    lastDisconnect = null
    lastEventMillis = null
  }
  fun recordUnreadable(reason: String, detail: String) = writeOnMain {
    lastUnreadable = UnreadableInfo(reason, detail)
    lastDisconnect = null
    connection = Connection.unpaired
  }
  var lastUnreadable: UnreadableInfo? by mutableStateOf(null)
    private set
  data class UnreadableInfo(val reason: String, val detail: String)
  fun giveUp(info: RelayProtocol.DisconnectInfo, failures: Int) = writeOnMain {
    lastDisconnect = info
    lastGiveUpFailures = failures
    connection = Connection(
      phase = ConnectionPhase.Offline,
      deviceName = connection.deviceName,
      sinceMillis = null,
      lastEventMillis = lastEventMillis,
      tierLabel = null,
    )
  }
  var lastGiveUpFailures: Int? by mutableStateOf(null)
    private set
  fun clearGiveUp() = writeOnMain {
    lastGiveUpFailures = null
  }
  fun snapshot(): Connection = connection
  private inline fun writeOnMain(crossinline block: () -> Unit) {
    post { block() }
  }
  companion object {
    fun defaultMainPost(): (() -> Unit) -> Unit = { block ->
      MainThreadHolder.post(Runnable { block() })
    }
  }
}
