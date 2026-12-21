package com.inkas001.morago.core

/**
 * AI 없이 기기 번역을 조금 더 자연스럽게:
 * 1) 번역 전 영어 다듬기 (군말·반복·더듬은 부분)
 * 2) 번역 후 한국어 다듬기 (띄어쓰기·문장 끝 말투 통일 ~습니다)
 */
object TextPolish {
    private val I = RegexOption.IGNORE_CASE

    /** 1) 영어 원문 다듬기 */
    fun englishBefore(text: String): String {
        var t = " $text "
        // 군말
        t = t.replace(Regex("""[\s,]+\b(um+|uh+|erm|hmm+|ah)\b[,.]?""", I), " ")
        t = t.replace(Regex(""",?\s*\byou know\b,?""", I), " ")
        t = t.replace(Regex(""",?\s*\bI mean\b,""", I), " ")
        // 문장 맨 앞 So, / Well, / Okay so
        t = t.replace(Regex("""(^\s*|[.!?]\s+)(so|well|okay so|ok so|now|alright so),\s+""", I)) { it.groupValues[1] }
        // 같은 단어 반복: their their → their
        t = t.replace(Regex("""\b(\w+)(?:[\s,]+\1\b)+""", I)) { it.groupValues[1] }
        // 두세 단어 반복(다시 말하기): "in the, in the" → "in the"
        t = t.replace(Regex("""\b(\w+\s+\w+(?:\s+\w+)?)[\s,]+\1\b""", I)) { it.groupValues[1] }
        // 정리
        t = t.replace(Regex("""\s+([,.!?])"""), "$1").replace(Regex(""",\s*,+"""), ",")
            .replace(Regex("""^[\s,.]+"""), "").replace(Regex("""\s{2,}"""), " ").trim()
        if (t.isEmpty()) return text.trim()
        return t.replaceFirstChar { if (it.isLowerCase()) it.uppercaseChar() else it }
    }

    // ---- 한글 받침 ----
    private fun isHangul(c: Char) = c in '\uAC00'..'\uD7A3'
    private fun jong(c: Char) = (c - '\uAC00') % 28
    private fun withJong(c: Char, j: Int) = (c - jong(c) + j)

    /** 2) 한국어 번역 다듬기 */
    fun koreanAfter(text: String): String {
        var t = text
        // '수 있다/없다' 띄어쓰기: 할수있는 → 할 수 있는
        t = Regex("""(\S)수\s*(있|없)""").replace(t) { m ->
            val c = m.groupValues[1][0]
            if (isHangul(c) && jong(c) == 8) "$c 수 ${m.groupValues[2]}" else m.value
        }
        t = t.replace(Regex("""수(있|없)"""), "수 $1")
        // 문장 끝 '~다.' → '~습니다/~ㅂ니다'
        t = Regex("""([\uAC00-\uD7A3])다(?=\s*(?:[.!]|$))""").replace(t) { m -> endPolite(m.groupValues[1][0]) ?: m.value }
        // ~이야/~야 → ~이에요/~예요
        t = Regex("""([\uAC00-\uD7A3])(이)?야(?=\s*(?:[.!?]|$))""").replace(t) { m ->
            val prev = m.groupValues[1][0]
            if (m.groupValues[2].isNotEmpty()) "${prev}이에요" else if (jong(prev) == 0) "${prev}예요" else "${prev}이에요"
        }
        // 반말 끝 → ~요: 고마워 → 고마워요, 거짓이야 → 거짓이에요
        t = Regex("""([\uAC00-\uD7A3])(?=\s*(?:[.!?]|$))""").replace(t) { m -> politeBanmal(m.groupValues[1][0]) ?: m.value }
        return t
    }

    private fun politeBanmal(c: Char): String? = when (c) {
        '워', '줘', '해', '와', '봐', '돼', '어', '아', '지', '게', '네', '래', '대' -> "${c}요"
        else -> null
    }

    private fun endPolite(c: Char): String? {
        if (c == '니' || c == '까' || c == '요') return null      // 이미 ~니다 등
        return when (jong(c)) {
            0 -> withJong(c, 17) + "니다"                         // 크다→큽니다, 이다→입니다, 하다→합니다
            4, 8 -> withJong(c, 17) + "니다"                      // 한다→합니다, 된다→됩니다, 만들다→만듭니다
            else -> c + "습니다"                                   // 했다→했습니다, 있다→있습니다, 좋다→좋습니다
        }
    }
}
