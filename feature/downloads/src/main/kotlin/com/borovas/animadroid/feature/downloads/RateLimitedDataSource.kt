@file:OptIn(UnstableApi::class)
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.borovas.animadroid.feature.downloads

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Makes downloads wait when a host answers HTTP 429 instead of failing: some hosts (Miruro's) allow only a burst of
 * segments at a time, so an episode never finished within the few automatic retries. The pause is per host and shared
 * by all download threads, otherwise the others would keep the limit alive.
 */
internal class RateLimitGate(
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val sleep: (Long) -> Unit = Thread::sleep,
) {
    private val blockedUntil = ConcurrentHashMap<String, Long>()

    /** Blocks the calling download thread while [host] is paused; cancelling the download interrupts the wait. */
    fun await(host: String) {
        while (true) {
            val left = (blockedUntil[host] ?: return) - now()
            if (left <= 0) return
            try {
                sleep(left)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("Cancelled while waiting for $host")
            }
        }
    }

    fun pause(host: String, ms: Long) {
        blockedUntil.merge(host, now() + ms, ::maxOf)
    }

    companion object {
        /** Consecutive 429s tolerated for one request (about 3 minutes) before the download fails and is retried later. */
        const val MAX_WAITS = 6
        private const val BASE_MS = 5_000L
        private const val MAX_MS = 60_000L

        /** `Retry-After` in seconds when the server sends one, else 5s, 10s, 20s, 40s, 60s. */
        fun waitMs(attempt: Int, retryAfter: String?): Long =
            (retryAfter?.trim()?.toLongOrNull()?.takeIf { it > 0 }?.coerceAtMost(MAX_MS / 1000)?.times(1000))
                ?: (BASE_MS shl attempt.coerceIn(0, 10)).coerceAtMost(MAX_MS)
    }
}

internal class RateLimitedDataSource(private val upstream: DataSource, private val gate: RateLimitGate) : DataSource by upstream {
    // Java default methods are not covered by Kotlin delegation.
    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun open(dataSpec: DataSpec): Long {
        val host = dataSpec.uri.host.orEmpty()
        var attempt = 0
        while (true) {
            gate.await(host)
            try {
                return upstream.open(dataSpec)
            } catch (e: HttpDataSource.InvalidResponseCodeException) {
                if (e.responseCode != 429 || attempt >= RateLimitGate.MAX_WAITS) throw e
                upstream.close()
                val retryAfter = e.headerFields.entries.firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }?.value?.firstOrNull()
                gate.pause(host, RateLimitGate.waitMs(attempt++, retryAfter))
            }
        }
    }

    class Factory(private val upstream: DataSource.Factory, private val gate: RateLimitGate) : DataSource.Factory {
        override fun createDataSource(): DataSource = RateLimitedDataSource(upstream.createDataSource(), gate)
    }
}
