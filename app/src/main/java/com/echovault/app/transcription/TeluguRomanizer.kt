package com.echovault.app.transcription

import java.util.Locale

internal object TeluguRomanizer {
    private const val VIRAMA = 0x0C4D
    private const val ANUSVARA = 0x0C02

    private val consonants = mapOf(
        0x0C15 to "k",
        0x0C16 to "kh",
        0x0C17 to "g",
        0x0C18 to "gh",
        0x0C19 to "ng",
        0x0C1A to "ch",
        0x0C1B to "chh",
        0x0C1C to "j",
        0x0C1D to "jh",
        0x0C1E to "ny",
        0x0C1F to "t",
        0x0C20 to "th",
        0x0C21 to "d",
        0x0C22 to "dh",
        0x0C23 to "n",
        0x0C24 to "t",
        0x0C25 to "th",
        0x0C26 to "d",
        0x0C27 to "dh",
        0x0C28 to "n",
        0x0C29 to "n",
        0x0C2A to "p",
        0x0C2B to "ph",
        0x0C2C to "b",
        0x0C2D to "bh",
        0x0C2E to "m",
        0x0C2F to "y",
        0x0C30 to "r",
        0x0C31 to "r",
        0x0C32 to "l",
        0x0C33 to "l",
        0x0C34 to "l",
        0x0C35 to "v",
        0x0C36 to "sh",
        0x0C37 to "sh",
        0x0C38 to "s",
        0x0C39 to "h",
        0x0C58 to "ts",
        0x0C59 to "dz",
        0x0C5A to "r",
    )

    private val vowels = mapOf(
        0x0C05 to "a",
        0x0C06 to "a",
        0x0C07 to "i",
        0x0C08 to "i",
        0x0C09 to "u",
        0x0C0A to "u",
        0x0C0B to "ru",
        0x0C0C to "lu",
        0x0C0E to "e",
        0x0C0F to "e",
        0x0C10 to "ai",
        0x0C12 to "o",
        0x0C13 to "o",
        0x0C14 to "au",
        0x0C60 to "ru",
        0x0C61 to "lu",
    )

    private val vowelSigns = mapOf(
        0x0C3E to "a",
        0x0C3F to "i",
        0x0C40 to "i",
        0x0C41 to "u",
        0x0C42 to "u",
        0x0C43 to "ru",
        0x0C44 to "ru",
        0x0C46 to "e",
        0x0C47 to "e",
        0x0C48 to "ai",
        0x0C4A to "o",
        0x0C4B to "o",
        0x0C4C to "au",
        0x0C62 to "lu",
        0x0C63 to "lu",
    )

    private val tokenPattern = Regex("[\\p{L}\\p{M}\\p{N}]+")

    fun transliterate(text: String): String {
        val result = StringBuilder(text.length)
        var offset = 0
        while (offset < text.length) {
            val codePoint = text.codePointAt(offset)
            val width = Character.charCount(codePoint)
            val consonant = consonants[codePoint]
            if (consonant != null) {
                result.append(consonant)
                val signOffset = offset + width
                val sign = text.codePointAtOrNull(signOffset)
                when {
                    sign == VIRAMA -> offset = signOffset + Character.charCount(VIRAMA)
                    sign != null && sign in vowelSigns -> {
                        result.append(vowelSigns.getValue(sign))
                        offset = signOffset + Character.charCount(sign)
                    }
                    else -> {
                        result.append('a')
                        offset += width
                    }
                }
                continue
            }

            when {
                codePoint in vowels -> result.append(vowels.getValue(codePoint))
                codePoint in vowelSigns -> result.append(vowelSigns.getValue(codePoint))
                codePoint == ANUSVARA || codePoint == 0x0C00 || codePoint == 0x0C01 ||
                    codePoint == 0x0C04 -> result.append(anusvaraFor(text, offset + width))
                codePoint == 0x0C03 -> result.append('h')
                codePoint in 0x0C66..0x0C6F ->
                    result.append(('0'.code + codePoint - 0x0C66).toChar())
                codePoint == VIRAMA || codePoint == 0x0C55 || codePoint == 0x0C56 ||
                    codePoint == 0x200C || codePoint == 0x200D -> Unit
                else -> result.appendCodePoint(codePoint)
            }
            offset += width
        }
        return result.toString()
    }

    fun matchesSearch(text: String, query: String): Boolean {
        val terms = tokens(transliterate(query))
        if (terms.isEmpty()) return false
        val transcriptTerms = tokens(transliterate(text)).toSet()
        return terms.all(transcriptTerms::contains)
    }

    private fun anusvaraFor(text: String, nextOffset: Int): String {
        val nextCodePoint = text.codePointAtOrNull(nextOffset) ?: return "m"
        return when (nextCodePoint) {
            in 0x0C15..0x0C19 -> "ng"
            in 0x0C2A..0x0C2E -> "m"
            else -> "n"
        }
    }

    private fun tokens(text: String): List<String> =
        tokenPattern.findAll(text.lowercase(Locale.ROOT)).map { it.value }.toList()

    private fun String.codePointAtOrNull(index: Int): Int? =
        if (index < length) codePointAt(index) else null
}
