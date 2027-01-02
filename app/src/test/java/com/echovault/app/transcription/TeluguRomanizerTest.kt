package com.echovault.app.transcription

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TeluguRomanizerTest {
    @Test
    fun transliteratesTeluguAndPreservesOtherText() {
        assertEquals(
            "nenu intiki veltunnanu",
            TeluguRomanizer.transliterate("నేను ఇంటికి వెళ్తున్నాను"),
        )
        assertEquals(
            "Hello, nenu!",
            TeluguRomanizer.transliterate("Hello, నేను!"),
        )
    }

    @Test
    fun romanizedSearchMatchesAllTermsAndAlsoAcceptsTeluguQueries() {
        val transcript = "నేను ఇంటికి వెళ్తున్నాను"

        assertTrue(TeluguRomanizer.matchesSearch(transcript, "nenu intiki"))
        assertTrue(TeluguRomanizer.matchesSearch(transcript, "నేను వెళ్తున్నాను"))
        assertFalse(TeluguRomanizer.matchesSearch(transcript, "nenu school"))
    }
}
