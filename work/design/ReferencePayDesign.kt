/**
 * 参考骨架：从 VPhoneGaGa 的 Material/bitmask 模型改进而来。
 * 设计目标：
 *  1) 权益服务端签名（Ed25519），客户端只验签，不做"私钥加密公钥解"。
 *  2) 席位（maxInstances）由服务端租约控制，native 与 Java 双侧校验。
 *  3) 本地不持久化 isVip，仅缓存签名包 + Keystore HMAC 完整性。
 */
package com.example.vm.pay

import android.content.Context
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

// ---------- 1. 权益模型 ----------
enum class Feature(val bit: Int) {
    VULKAN(4), MAGISK(8), ANDROID10(16), TABLET(32),
    BIT64_ONLY(64), CUSTOM_ROOT(128), SPEED_UP(256)
}

data class Grant(
    val feature: Feature,
    val expireAtSec: Long,     // 0 = 永久（服务端允许时才出现）
    val quota: Int = 1
) {
    fun active(nowSec: Long) = expireAtSec == 0L || nowSec < expireAtSec
}

data class Entitlement(
    val payload: String,       // 服务端原样 JSON（用于验签，勿解析后再签）
    val sigB64: String,
    val kid: String,           // 公钥版本，支持轮换
    val uid: String,
    val planId: String,
    val maxInstances: Int,
    val grants: List<Grant>,
    val issuedAtSec: Long,
    val serverTimeSec: Long
)

data class Lease(
    val leaseId: String,
    val slots: Int,
    val expireAtSec: Long,
    val challenge: String
)

// ---------- 2. 验签 ----------
interface KeyStore {
    /** kid -> X.509 DER 的公钥；旧 kid 保留一个版本以支持轮换 */
    fun publicKey(kid: String): ByteArray?
}

class EntitlementVerifier(private val keys: KeyStore) {
    /** 用 Ed25519 验签；payload 必须是服务端返回的原始字节 */
    fun verify(payload: ByteArray, sigB64: String, kid: String): Boolean = runCatching {
        val der = keys.publicKey(kid) ?: return false
        val pub = KeyFactory.getInstance("Ed25519")
            .generatePublic(X509EncodedKeySpec(der))
        val s = Signature.getInstance("Ed25519")
        s.initVerify(pub)
        s.update(payload)
        s.verify(android.util.Base64.decode(sigB64, android.util.Base64.NO_WRAP))
    }.getOrDefault(false)
}

// ---------- 3. 门禁（唯一入口，任何功能开关都必须走这里）----------
class FeatureGate(
    private val clock: () -> Long,          // 单调时钟 + 服务端时间校准
    private val leaseSource: () -> Lease?
) {
    @Volatile private var ent: Entitlement? = null

    fun install(e: Entitlement) { ent = e }        // 只在验签通过后调用
    fun clear() { ent = null }

    private fun grant(f: Feature): Grant? =
        ent?.grants?.firstOrNull { it.feature == f }

    /** 功能位是否允许（等价于它的 material.isEnable && isLogin && errorCode==0） */
    fun isAllowed(f: Feature): Boolean {
        val now = clock()
        val lease = leaseSource() ?: return false          // 无租约 = 未授权
        if (now >= lease.expireAtSec) return false          // 租约过期 = 未授权
        val g = grant(f) ?: return false
        return g.active(now)
    }

    /** 并发实例席位（它这里是客户端常量 1，我们改为服务端租约） */
    fun canStartInstance(running: Int): Boolean {
        val lease = leaseSource() ?: return false
        if (clock() >= lease.expireAtSec) return false
        val limit = minOf(ent?.maxInstances ?: 0, lease.slots)
        return running < limit
    }

    /** 下发给 native 的位掩码（与它 SetNativeInfoCommon(type=12) 等价） */
    fun bitmask(): Int =
        Feature.entries.fold(0) { acc, f -> if (isAllowed(f)) acc or f.bit else acc }
}

// ---------- 4. 刷新策略（借鉴它的数值，但改为事件驱动 + 租约）----------
class EntitlementRepository(
    private val api: PayApi,
    private val gate: FeatureGate,
    private val verifier: EntitlementVerifier,
    private val clock: () -> Long
) {
    private var lastFetchSec = 0L
    private var lastFailCount = 0

    suspend fun refresh(force: Boolean = false) {
        val now = clock()
        val jitter = (0..300L).random()
        val ttl = if (gate.isAllowed(Feature.SPEED_UP)) 12 * 3600 else 18 * 3600
        if (!force && now - lastFetchSec < ttl - jitter) return

        runCatching { api.entitlements(force) }
            .onSuccess { resp ->
                if (!verifier.verify(resp.payloadRaw, resp.sigB64, resp.kid)) {
                    // 验签失败：静默降级，不清空已有权益（避免误伤），只上报
                    reportAnomaly("bad_sig", resp.kid)
                    return@onSuccess
                }
                gate.install(resp.entitlement)
                lastFetchSec = now
                lastFailCount = 0
                LeaseManager.onEntitlementChanged(resp.entitlement)
            }
            .onFailure {
                lastFailCount++
                // 指数退避，最多 N 次后降级到"仅本地已验签权益"
                if (lastFailCount >= 7) reportAnomaly("refresh_failed", lastFailCount.toString())
            }
    }

    private fun reportAnomaly(type: String, detail: String) { /* 埋点 */ }
}

// ---------- 5. 席位租约（对应服务端账号-设备绑定）----------
object LeaseManager {
    private var lease: Lease? = null

    fun current(): Lease? = lease

    /** 挑战-应答，防重放；心跳 15 分钟，提前 3 分钟续租 */
    suspend fun renew(api: PayApi, deviceId: String, activeSlots: Int) {
        val old = lease
        if (old != null && old.expireAtSec - nowSec() > 180) return
        val resp = api.acquireLease(deviceId, activeSlots, old?.leaseId)
        lease = resp
    }

    fun onEntitlementChanged(e: Entitlement) { /* 若 maxInstances 变化，收缩 slot 并通知 VM */ }

    private fun nowSec() = System.currentTimeMillis() / 1000
}

// ---------- 6. 启动实例（对应它的 VPhoneManager.startInstance）----------
class VmLauncher(
    private val gate: FeatureGate,
    private val running: () -> Int
) {
    sealed interface StartResult {
        data object Ok : StartResult
        data object ErrQuota : StartResult        // 对应它 "return 0"
        data object ErrNoLease : StartResult
        data object ErrEnv : StartResult
    }

    fun start(): StartResult {
        if (!gate.canStartInstance(running())) {
            // 关键差异：先向用户展示"升级/关闭一台"，而不是静默失败
            return if (LeaseManager.current() == null) StartResult.ErrNoLease
            else StartResult.ErrQuota
        }
        return StartResult.Ok
    }
}

// ---------- 7. 支付闭环（替掉它的"到期时间是否变大"）----------
class OrderPoller(private val api: PayApi) {
    /** 下单后调用；返回 true 表示服务端已确认收款（唯一真值） */
    suspend fun waitPaid(orderId: String, timeoutSec: Int = 60): Boolean {
        var delay = 1000L
        val deadline = System.currentTimeMillis() + timeoutSec * 1000L
        while (System.currentTimeMillis() < deadline) {
            val st = runCatching { api.queryOrder(orderId) }.getOrNull()
            if (st == OrderState.PAID) return true
            if (st == OrderState.CLOSED) return false
            kotlinx.coroutines.delay(delay)
            delay = (delay * 1.5).toLong().coerceAtMost(5000L)
        }
        return false     // 超时：提示"支付结果确认中，可手动刷新"，绝不当成功
    }
}

enum class OrderState { PENDING, PAID, CLOSED }

// ---------- 8. 服务端最小接口 ----------
interface PayApi {
    suspend fun plans(): List<Plan>
    suspend fun createOrder(planId: String, payType: String): OrderHandle
    suspend fun queryOrder(orderId: String): OrderState
    suspend fun entitlements(force: Boolean): EntSigned
    suspend fun acquireLease(deviceId: String, slots: Int, prevLease: String?): Lease
    suspend fun cancelSubscription(): Boolean
}

data class Plan(val id: String, val priceCents: Int, val periodDays: Int, val grants: List<String>, val maxInstances: Int)
data class OrderHandle(val orderId: String, val payParams: String)
data class EntSigned(
    val payloadRaw: ByteArray,
    val sigB64: String,
    val kid: String,
    val entitlement: Entitlement
)
