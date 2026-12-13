package com.inkas001.morago.core

import com.atilika.kuromoji.ipadic.Token
import com.atilika.kuromoji.ipadic.Tokenizer

/** 일본어 → 한글 발음 (AI 없이, 형태소 분석기 Kuromoji 사용) */
object JapaneseReading {
    private val tokenizer by lazy { Tokenizer() }

    /** 앱 시작 때 미리 준비 (처음 1~2초 걸림) */
    fun warmUp() { Thread { try { tokenizer.tokenize("準備") } catch (_: Throwable) {} }.start() }

    fun hangul(text: String): String {
        val tokens: List<Token> = try { tokenizer.tokenize(text) } catch (e: Throwable) { return "" }
        val words = mutableListOf<String>()
        for (t in tokens) {
            val surface = t.surface
            val pos1 = t.partOfSpeechLevel1
            val pos2 = t.partOfSpeechLevel2
            if (pos1 == "記号") {
                when (surface) {
                    "。", "．" -> if (words.isNotEmpty()) words[words.size - 1] += "."
                    "？", "?" -> if (words.isNotEmpty()) words[words.size - 1] += "?"
                    "！", "!" -> if (words.isNotEmpty()) words[words.size - 1] += "!"
                    "、", "，", "," -> if (words.isNotEmpty()) words[words.size - 1] += ","
                }
                continue
            }
            val kana = when {
                pos1 == "助詞" && surface == "は" -> "わ"
                pos1 == "助詞" && surface == "へ" -> "え"
                t.reading != null && t.reading != "*" -> toHiragana(t.reading)
                else -> toHiragana(surface)
            }
            val reading = kanaToHangul(kana)
            if (reading.isEmpty()) continue
            val attach = words.isNotEmpty() && (pos1 == "助詞" || pos1 == "助動詞" || pos2 == "非自立" || pos2 == "接尾")
            if (attach) words[words.size - 1] += reading else words.add(reading)
        }
        return words.joinToString(" ")
    }

    private fun toHiragana(s: String): String = buildString {
        for (c in s) append(if (c in 'ァ'..'ヶ') (c - 0x60) else c)
    }

    private val table: Map<String, String> = run {
        val t = mutableMapOf(
            "あ" to "아", "い" to "이", "う" to "우", "え" to "에", "お" to "오",
            "か" to "카", "き" to "키", "く" to "쿠", "け" to "케", "こ" to "코",
            "が" to "가", "ぎ" to "기", "ぐ" to "구", "げ" to "게", "ご" to "고",
            "さ" to "사", "し" to "시", "す" to "스", "せ" to "세", "そ" to "소",
            "ざ" to "자", "じ" to "지", "ず" to "즈", "ぜ" to "제", "ぞ" to "조",
            "た" to "타", "ち" to "치", "つ" to "츠", "て" to "테", "と" to "토",
            "だ" to "다", "ぢ" to "지", "づ" to "즈", "で" to "데", "ど" to "도",
            "な" to "나", "に" to "니", "ぬ" to "누", "ね" to "네", "の" to "노",
            "は" to "하", "ひ" to "히", "ふ" to "후", "へ" to "헤", "ほ" to "호",
            "ば" to "바", "び" to "비", "ぶ" to "부", "べ" to "베", "ぼ" to "보",
            "ぱ" to "파", "ぴ" to "피", "ぷ" to "푸", "ぺ" to "페", "ぽ" to "포",
            "ま" to "마", "み" to "미", "む" to "무", "め" to "메", "も" to "모",
            "や" to "야", "ゆ" to "유", "よ" to "요",
            "ら" to "라", "り" to "리", "る" to "루", "れ" to "레", "ろ" to "로",
            "わ" to "와", "ゐ" to "이", "ゑ" to "에", "を" to "오", "ゔ" to "부",
            "ぁ" to "아", "ぃ" to "이", "ぅ" to "우", "ぇ" to "에", "ぉ" to "오",
            "ゃ" to "야", "ゅ" to "유", "ょ" to "요", "ゎ" to "와",
            "ふぁ" to "화", "ふぃ" to "휘", "ふぇ" to "훼", "ふぉ" to "훠",
            "てぃ" to "티", "でぃ" to "디", "とぅ" to "투", "どぅ" to "두",
            "うぃ" to "위", "うぇ" to "웨", "うぉ" to "워", "しぇ" to "셰", "じぇ" to "제", "ちぇ" to "체",
        )
        val yoon = listOf(
            "き" to listOf("캬", "큐", "쿄"), "ぎ" to listOf("갸", "규", "교"),
            "し" to listOf("샤", "슈", "쇼"), "じ" to listOf("자", "주", "조"),
            "ち" to listOf("차", "추", "초"), "ぢ" to listOf("자", "주", "조"),
            "に" to listOf("냐", "뉴", "뇨"), "ひ" to listOf("햐", "휴", "효"),
            "び" to listOf("뱌", "뷰", "뵤"), "ぴ" to listOf("퍄", "퓨", "표"),
            "み" to listOf("먀", "뮤", "묘"), "り" to listOf("랴", "류", "료"),
        )
        for ((head, out) in yoon) {
            t[head + "ゃ"] = out[0]; t[head + "ゅ"] = out[1]; t[head + "ょ"] = out[2]
        }
        t
    }

    private fun kanaToHangul(kana: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < kana.length) {
            if (i + 1 < kana.length) {
                val two = table[kana.substring(i, i + 2)]
                if (two != null) { sb.append(two); i += 2; continue }
            }
            val c = kana[i].toString()
            when {
                c == "っ" -> addFinal(sb, 19, "")
                c == "ん" -> addFinal(sb, 4, "응")
                c == "ー" || c == "～" -> sb.append(longVowel(sb))
                c == "う" && lastVowel(sb) in setOf(8, 12) -> sb.append("오")
                table.containsKey(c) -> sb.append(table[c])
                kana[i].isLetterOrDigit() -> sb.append(c)
            }
            i++
        }
        return sb.toString().trim()
    }

    private fun parts(ch: Char): Triple<Int, Int, Int>? {
        val code = ch.code
        if (code !in 0xAC00..0xD7A3) return null
        val idx = code - 0xAC00
        return Triple(idx / 588, (idx % 588) / 28, idx % 28)
    }

    private fun compose(l: Int, v: Int, t: Int): Char = (0xAC00 + l * 588 + v * 28 + t).toChar()

    private fun lastVowel(sb: StringBuilder): Int? {
        if (sb.isEmpty()) return null
        val p = parts(sb[sb.length - 1]) ?: return null
        return if (p.third == 0) p.second else null
    }

    private fun addFinal(sb: StringBuilder, t: Int, fallback: String) {
        val p = if (sb.isNotEmpty()) parts(sb[sb.length - 1]) else null
        if (p != null && p.third == 0) sb.setCharAt(sb.length - 1, compose(p.first, p.second, t)) else sb.append(fallback)
    }

    private fun longVowel(sb: StringBuilder): String {
        if (sb.isEmpty()) return ""
        val p = parts(sb[sb.length - 1]) ?: return ""
        val simple = mapOf(2 to 0, 12 to 8, 17 to 13, 9 to 0, 14 to 4, 16 to 20, 15 to 5)
        return compose(11, simple[p.second] ?: p.second, 0).toString()
    }
}
