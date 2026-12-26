package com.mobilemail.notifications

import java.security.SecureRandom
import java.util.Base64

internal object PushIntentTokenStore {
    const val EXTRA_TOKEN = "push_intent_token"

    private const val TOKEN_BYTES = 32
    private const val MAX_PENDING_TOKENS = 32
    private const val TOKEN_TTL_MILLIS = 2 * 60 * 1_000L

    private data class Entry(
        val target: PushMessageTarget,
        val expiresAtMillis: Long,
    )

    private val random = SecureRandom()
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val lock = Any()
    private val pending = LinkedHashMap<String, Entry>()

    fun issue(
        target: PushMessageTarget,
        nowMillis: Long = System.currentTimeMillis(),
    ): String {
        val bytes = ByteArray(TOKEN_BYTES)
        random.nextBytes(bytes)
        val token = encoder.encodeToString(bytes)
        synchronized(lock) {
            pruneLocked(nowMillis)
            pending[token] = Entry(
                target = target,
                expiresAtMillis = nowMillis + TOKEN_TTL_MILLIS,
            )
            while (pending.size > MAX_PENDING_TOKENS) {
                val oldestKey = pending.entries.firstOrNull()?.key ?: break
                pending.remove(oldestKey)
            }
        }
        return token
    }

    fun consume(
        token: String?,
        nowMillis: Long = System.currentTimeMillis(),
    ): PushMessageTarget? {
        val normalized = token?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        synchronized(lock) {
            pruneLocked(nowMillis)
            val entry = pending.remove(normalized) ?: return null
            return if (nowMillis <= entry.expiresAtMillis) entry.target else null
        }
    }

    private fun pruneLocked(nowMillis: Long) {
        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            if (nowMillis > entry.expiresAtMillis) {
                iterator.remove()
            }
        }
    }
}
