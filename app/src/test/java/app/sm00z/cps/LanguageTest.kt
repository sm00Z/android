// SPDX-License-Identifier: MIT
// Copyright (c) 2026 The sm00Z Authors
package app.sm00z.cps

import org.junit.Assert.assertEquals
import org.junit.Test

class LanguageTest {
    private val have = setOf("es", "de", "sr", "fil")

    @Test fun theChosenOneWins() {
        assertEquals("de", pickLanguage("de", listOf("es"), have))
        assertEquals("en", pickLanguage("en", listOf("es"), have))
    }

    @Test fun elseThePhones() {
        assertEquals("es", pickLanguage("", listOf("es", "de"), have))
        assertEquals("de", pickLanguage("", listOf("sv", "de", "es"), have))	// the first of the phone's the app has
        assertEquals("en", pickLanguage("", listOf("en", "de"), have))
        assertEquals("fil", pickLanguage("", listOf("tl"), have))
    }

    @Test fun elseEnglish() {
        assertEquals("en", pickLanguage("", listOf("sv"), have))
        assertEquals("en", pickLanguage("", emptyList(), have))
        assertEquals("es", pickLanguage("xx", listOf("es"), have))	// one this version doesn't have (any more)
    }
}
