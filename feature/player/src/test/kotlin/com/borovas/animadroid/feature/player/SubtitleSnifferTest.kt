package com.borovas.animadroid.feature.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubtitleSnifferTest {
    private fun sniff(s: String) = SubtitleSniffer.mimeType(s.toByteArray())

    @Test fun recognisesFormatsByContent() {
        assertEquals("text/vtt", sniff("WEBVTT\n\n00:01.000 --> 00:02.000\nHi"))
        assertEquals("text/x-ssa", sniff("[Script Info]\r\nTitle: English (US)\r\n"))
        assertEquals("application/x-subrip", sniff("1\r\n00:00:01,000 --> 00:00:02,000\r\nHi"))
        assertEquals("application/x-subrip", sniff("00:00:01,000 --> 00:00:02,000\nHi"))
    }

    @Test fun toleratesByteOrderMarkAndLeadingBlankLines() {
        assertEquals("text/x-ssa", sniff("\uFEFF[Script Info]\n"))
        assertEquals("text/vtt", sniff("\uFEFF\n\nWEBVTT\n"))
    }

    @Test fun unknownContentKeepsDeclaredType() {
        assertNull(sniff(""))
        assertNull(sniff("<html><title>403 Forbidden</title></html>"))
    }

    @Test fun honoursOffsetAndLength() {
        val data = "xxxx[Script Info]\n".toByteArray()
        assertEquals("text/x-ssa", SubtitleSniffer.mimeType(data, 4, data.size - 4))
        assertNull(SubtitleSniffer.mimeType(data, 4, 3))
    }
}
