package studio.morrow.android
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
interface SecretKeyProvider {
  fun keyOrCreate(alias: String): SecretKey?
  fun hasKey(alias: String): Boolean
  fun delete(alias: String)
  fun isAvailable(): Boolean
}
class AndroidKeystoreProvider : SecretKeyProvider {
  companion object {
    private const val PROVIDER = "AndroidKeyStore"
  }
  private fun keyStore(): java.security.KeyStore? = runCatching {
    java.security.KeyStore.getInstance(PROVIDER).apply { load(null) }
  }.getOrNull()
  override fun isAvailable(): Boolean = keyStore() != null
  override fun hasKey(alias: String): Boolean {
    val ks = keyStore() ?: return false
    return runCatching { ks.containsAlias(alias) }.getOrDefault(false)
  }
  override fun keyOrCreate(alias: String): SecretKey? {
    val ks = keyStore() ?: return null
    val existing = runCatching { ks.getKey(alias, null) as? SecretKey }.getOrNull()
    if (existing != null) return existing
    return runCatching {
      val spec = android.security.keystore.KeyGenParameterSpec.Builder(
        alias,
        android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or
          android.security.keystore.KeyProperties.PURPOSE_DECRYPT,
      )
        .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .setUserAuthenticationRequired(false)
        .build()
      val gen = javax.crypto.KeyGenerator.getInstance(
        android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, PROVIDER,
      )
      gen.init(spec)
      gen.generateKey()
      java.security.KeyStore.getInstance(PROVIDER).apply { load(null) }.getKey(alias, null) as? SecretKey
    }.getOrNull()
  }
  override fun delete(alias: String) {
    runCatching {
      val ks = java.security.KeyStore.getInstance(PROVIDER).apply { load(null) }
      if (ks.containsAlias(alias)) ks.deleteEntry(alias)
    }
  }
}
class InMemoryKeyProvider(
  private val available: Boolean = true,
) : SecretKeyProvider {
  private val keys = mutableMapOf<String, SecretKey>()
  override fun isAvailable(): Boolean = available
  override fun hasKey(alias: String): Boolean = available && keys.containsKey(alias)
  override fun keyOrCreate(alias: String): SecretKey? {
    if (!available) return null
    return keys.getOrPut(alias) {
      javax.crypto.spec.SecretKeySpec(ByteArray(32) { (0x40 + it).toByte() }, "AES")
    }
  }
  override fun delete(alias: String) {
    keys.remove(alias)
  }
  fun forgetAll() = keys.clear()
}
class PairingFlow(
  private val ticketTtlMillis: Long = 90_000,
  private val maxCodeAttempts: Int = 3,
) {
  enum class Failure(val code: String, val userHint: String, val canRetryFromScan: Boolean) {
    TICKET_INVALID(
      "TICKET_INVALID",
      "这个二维码不是 Morrow 的配对码",
      canRetryFromScan = true,
    ),
    TICKET_EXPIRED(
      "TICKET_EXPIRED",
      "配对码已过期（有效期 90 秒），请回电脑上重新生成",
      canRetryFromScan = true,
    ),
    CODE_MISMATCH(
      "CODE_MISMATCH",
      "六位码不对。请核对电脑上显示的数字后重新配对",
      canRetryFromScan = true,
    ),
    DESKTOP_REJECTED(
      "DESKTOP_REJECTED",
      "电脑拒绝了这次配对。请确认电脑上仍显示着配对码",
      canRetryFromScan = true,
    ),
    SAVE_FAILED(
      "SAVE_FAILED",
      "配对成功但保存失败，请检查设备存储后重试",
      canRetryFromScan = true,
    ),
    CANCELLED("CANCELLED", "已取消配对", canRetryFromScan = false),
  }
  sealed class State {
    object Idle : State()
    object Scanning : State()
    data class TicketReady(
      val ticket: EcdhPairing.Ticket,
      val expectedCode: String,
      val expiresAtMillis: Long,
    ) : State()
    data class CodeEntering(
      val ticket: EcdhPairing.Ticket,
      val expectedCode: String,
      val expiresAtMillis: Long,
      val attemptsLeft: Int,
      val lastMismatch: Boolean = false,
    ) : State()
    data class Verifying(
      val ticket: EcdhPairing.Ticket,
      val expectedCode: String,
    ) : State()
    data class Saving(
      val ticket: EcdhPairing.Ticket,
      val expectedCode: String,
      val sessionKey: String,
    ) : State()
    data class Paired(val deviceId: String) : State()
    data class Failed(val failure: Failure, val detail: String, val atMillis: Long) : State()
  }
  var state: State = State.Idle
    private set
  fun beginScan() {
    state = State.Scanning
  }
  fun onQrScanned(qrText: String, identity: EcdhPairing.Identity, nowMillis: Long) {
    if (state !is State.Scanning && state !is State.Failed) {
      return
    }
    val ticket = try {
      EcdhPairing.parseTicket(qrText, nowMillis)
    } catch (e: EcdhPairing.PairingException) {
      state = State.Failed(
        failure = if (e.code == EcdhPairing.TICKET_EXPIRED) Failure.TICKET_EXPIRED else Failure.TICKET_INVALID,
        detail = e.message ?: e.code,
        atMillis = nowMillis,
      )
      return
    }
    if (ticket.pubKey != identity.publicKeyB64) {
      state = State.Failed(
        Failure.TICKET_INVALID,
        "这张配对码是给另一台手机的（票据里的公钥与本机不符），请在电脑上重新生成",
        nowMillis,
      )
      return
    }
    val pair = try {
      EcdhPairing.pair(ticket, identity)
    } catch (e: EcdhPairing.PairingException) {
      state = State.Failed(Failure.TICKET_INVALID, e.message ?: e.code, nowMillis)
      return
    }
    state = State.TicketReady(
      ticket = ticket,
      expectedCode = pair.code,
      expiresAtMillis = ticket.exp,
    )
  }
  fun beginCodeEntry() {
    val s = state as? State.TicketReady ?: return
    state = State.CodeEntering(
      ticket = s.ticket,
      expectedCode = s.expectedCode,
      expiresAtMillis = s.expiresAtMillis,
      attemptsLeft = maxCodeAttempts,
    )
  }
  fun submitCode(code: String, nowMillis: Long, sessionKey: String): Boolean {
    val s = state as? State.CodeEntering ?: return false
    if (nowMillis > s.expiresAtMillis) {
      state = State.Failed(
        Failure.TICKET_EXPIRED,
        "票据在输码期间过期（exp=${s.expiresAtMillis} now=$nowMillis）",
        nowMillis,
      )
      return false
    }
    if (code != s.expectedCode) {
      val left = s.attemptsLeft - 1
      state = if (left <= 0) {
        State.Failed(
          Failure.CODE_MISMATCH,
          "六位码连续输错 $maxCodeAttempts 次",
          nowMillis,
        )
      } else {
        s.copy(attemptsLeft = left, lastMismatch = true)
      }
      return false
    }
    state = State.Verifying(s.ticket, s.expectedCode)
    pendingSessionKey = sessionKey
    return true
  }
  fun onVerified() {
    val s = state as? State.Verifying ?: return
    val key = pendingSessionKey ?: run {
      state = State.Failed(Failure.SAVE_FAILED, "内部状态丢失 sessionKey", 0)
      return
    }
    state = State.Saving(s.ticket, s.expectedCode, key)
  }
  fun onRejected(detail: String, nowMillis: Long) {
    if (state !is State.Verifying && state !is State.Saving) return
    pendingSessionKey = null
    state = State.Failed(Failure.DESKTOP_REJECTED, detail, nowMillis)
  }
  fun onSaved() {
    val s = state as? State.Saving ?: return
    pendingSessionKey = null
    state = State.Paired(s.ticket.deviceId)
  }
  fun onSaveFailed(detail: String, nowMillis: Long) {
    if (state !is State.Verifying && state !is State.Saving) return
    pendingSessionKey = null
    state = State.Failed(Failure.SAVE_FAILED, detail, nowMillis)
  }
  fun cancel(nowMillis: Long) {
    pendingSessionKey = null
    state = State.Failed(Failure.CANCELLED, "用户取消", nowMillis)
  }
  fun reset() {
    pendingSessionKey = null
    state = State.Idle
  }
  private var pendingSessionKey: String? = null
  val canStartPairing: Boolean
    get() = when (val s = state) {
      is State.Idle -> true
      is State.Failed -> s.failure != Failure.CANCELLED
      else -> false
    }
  fun remainingSeconds(nowMillis: Long): Long? = when (val s = state) {
    is State.TicketReady -> ((s.expiresAtMillis - nowMillis) / 1000).coerceAtLeast(0)
    is State.CodeEntering -> ((s.expiresAtMillis - nowMillis) / 1000).coerceAtLeast(0)
    else -> null
  }
  fun isExpired(nowMillis: Long): Boolean = when (val s = state) {
    is State.TicketReady -> nowMillis > s.expiresAtMillis
    is State.CodeEntering -> nowMillis > s.expiresAtMillis
    else -> false
  }
}
