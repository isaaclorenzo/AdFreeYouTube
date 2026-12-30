package com.adfreeyoutube

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdDomainFilterTest {

    private val filter = AdDomainFilter(
        setOf("doubleclick.net", "googleadservices.com", "2mdn.net")
    )

    @Test
    fun matchesExactDomain() {
        assertTrue(filter.matches("doubleclick.net"))
    }

    @Test
    fun matchesSubdomains() {
        assertTrue(filter.matches("ads.doubleclick.net"))
        assertTrue(filter.matches("a.b.c.googleadservices.com"))
    }

    @Test
    fun matchesCaseInsensitiveAndTrailingDot() {
        assertTrue(filter.matches("DoubleClick.NET"))
        assertTrue(filter.matches("doubleclick.net."))
    }

    @Test
    fun doesNotMatchSimilarNames() {
        assertFalse(filter.matches("notdoubleclick.net"))
        assertFalse(filter.matches("doubleclick.org"))
        assertFalse(filter.matches("youtube.com"))
    }

    @Test
    fun doesNotMatchEmpty() {
        assertFalse(filter.matches(""))
    }
}