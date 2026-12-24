@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.borovas.animadroid.feature.downloads

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.InterruptedIOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RateLimitedDataSourceTest {
    private val spec = DataSpec(Uri.parse("https://cdn.example/seg1.ts"))
    private var clock = 0L
    private val sleeps = ArrayList<Long>()
    private val gate = RateLimitGate({ clock }) { sleeps += it; clock += it }

    /** Fails with [codes] in turn, then opens fine. */
    private inner class Fake(vararg codes: Int, val headers: Map<String, List<String>> = emptyMap()) : DataSource {
        val left = codes.toMutableList()
        var opens = 0
        override fun open(dataSpec: DataSpec): Long {
            opens++
            if (left.isEmpty()) return 42
            throw HttpDataSource.InvalidResponseCodeException(left.removeAt(0), null, null, headers, dataSpec, ByteArray(0))
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int) = -1
        override fun getUri(): Uri? = null
        override fun close() = Unit
        override fun addTransferListener(transferListener: TransferListener) = Unit
    }

    @Test fun waitsWithBackoffAndContinues() {
        val f = Fake(429, 429, 429)
        assertEquals(42, RateLimitedDataSource(f, gate).open(spec))
        assertEquals(listOf(5_000L, 10_000L, 20_000L), sleeps)
    }

    @Test fun honoursRetryAfterUpToAMinute() {
        RateLimitedDataSource(Fake(429, headers = mapOf("retry-after" to listOf("17"))), gate).open(spec)
        assertEquals(listOf(17_000L), sleeps)
        assertEquals(60_000L, RateLimitGate.waitMs(0, "9999"))
        assertEquals(5_000L, RateLimitGate.waitMs(0, "Wed, 21 Oct 2026 07:28:00 GMT"))
    }

    @Test fun otherErrorsFailAtOnceAndEndlessLimitGivesUp() {
        val notFound = Fake(404)
        assertEquals(404, (runCatching { RateLimitedDataSource(notFound, gate).open(spec) }.exceptionOrNull() as HttpDataSource.InvalidResponseCodeException).responseCode)
        assertEquals(1, notFound.opens)
        val endless = Fake(*IntArray(50) { 429 })
        assertTrue(runCatching { RateLimitedDataSource(endless, gate).open(spec) }.isFailure)
        assertEquals(RateLimitGate.MAX_WAITS + 1, endless.opens)
    }

    @Test fun pauseIsSharedPerHost() {
        gate.pause("cdn.example", 7_000)
        RateLimitedDataSource(Fake(), gate).open(DataSpec(Uri.parse("https://other.example/a.ts")))
        assertEquals(emptyList<Long>(), sleeps)
        RateLimitedDataSource(Fake(), gate).open(spec)
        assertEquals(listOf(7_000L), sleeps)
    }

    @Test fun cancellingInterruptsTheWait() {
        val g = RateLimitGate({ 0 }) { throw InterruptedException() }
        g.pause("cdn.example", 1_000)
        assertTrue(runCatching { RateLimitedDataSource(Fake(), g).open(spec) }.exceptionOrNull() is InterruptedIOException)
        assertTrue(Thread.interrupted()) // flag kept for the caller, and cleared here for the next test
    }
}
