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

    /** 한자(중국 글자)가 들어 있는지 */
    fun hasHan(t: String) = t.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }

    private val fillerWords = setOf("uh", "uhh", "um", "umm", "erm", "hmm", "ah", "oh", "eh", "like", "well", "so", "okay", "ok",
        "right", "yeah", "yes", "and", "but", "i", "think", "mean", "you", "know", "huh", "mm", "mhm")
    /** 영어 군말만 있는 줄인지 ("Uh, you know?", "Like?", "I think.") */
    fun isEnglishFillerOnly(text: String): Boolean {
        val w = text.lowercase().split(Regex("[^a-z']+")).filter { it.isNotEmpty() }
        if (w.isEmpty() || w.size > 4) return false
        if (!w.all { it in fillerWords }) return false
        // 'you'·'i'·'and' 같은 단어만 따로 있으면 군말로 보지 않음: 군말 표현이 하나라도 있어야 함
        val j = w.joinToString(" ")
        return Regex("""\b(uh+|um+|erm|hmm|ah|oh|eh|huh|mm|mhm|like|well|you know|i mean|i think)\b""").containsMatchIn(j)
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
        // 숫자와 단위 붙이기: 12 시 → 12시, 3 명 → 3명
        t = t.replace(Regex("""(\d)\s+(시|분|초|년|월|일|개|명|번|살|원|달러|퍼센트|시간|주|층|대|권|잔|병)(?![가-힣])"""), "$1$2")
        t = t.replace(Regex("""(\d)\s+(시|분|초|년|월|일|개|명|번|살|원|시간)(까지|부터|에|에는|이|가|은|는|도|만|쯤|밖에)"""), "$1$2$3")
        // 잘못 띄운 조사: 시까 지 → 시까지, 밖 에 → 밖에
        t = t.replace(Regex("""까 지(?![가-힣])"""), "까지").replace(Regex("""까 지"""), "까지")
        t = t.replace(" 밖에 없", "밖에 없").replace("밖 에", "밖에")
        // 문장 끝 '~다.' → '~습니다/~ㅂ니다'
        t = Regex("""([\uAC00-\uD7A3])다(?=\s*(?:[.!]|$))""").replace(t) { m -> endPolite(m.groupValues[1][0]) ?: m.value }
        // ~이야 → ~이에요 (받침 있는 말 뒤만: 거짓이야 → 거짓이에요. '분야' 같은 낱말은 그대로)
        t = Regex("""([\uAC00-\uD7A3])이야(?=\s*(?:[.!?]|$))""").replace(t) { m ->
            val prev = m.groupValues[1][0]
            if (jong(prev) != 0) "${prev}이에요" else m.value
        }
        // 반말 끝 → ~요 (확실한 형태만): 고마워 → 고마워요, 했어 → 했어요, 할게 → 할게요
        t = Regex("""([\uAC00-\uD7A3])([\uAC00-\uD7A3])(?=\s*(?:[.!?]|$))""").replace(t) { m ->
            val prev = m.groupValues[1][0]; val last = m.groupValues[2][0]
            if (politeBanmal(prev, last)) "$prev${last}요" else m.value
        }
        return t
    }

    private fun politeBanmal(prev: Char, last: Char): Boolean = when (last) {
        '워', '줘', '봐', '돼' -> true                                  // 고마워, 해 줘, 봐, 돼
        '어', '아', '지' -> jong(prev) == 20                             // 했어, 있어, 갔어, 했지 (ㅆ 받침 뒤)
        '게' -> jong(prev) == 8                                         // 할게, 줄게
        '네' -> jong(prev) == 20 || prev == '렇' || prev == '하'          // 했네, 그렇네
        else -> false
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
