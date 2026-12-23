package com.inkas001.morago.core

import org.json.JSONArray

data class SmartReply(val text: String, val meaning: String, val reading: String)

/** Smart Talk 추천 답변 (AI 키 필요 · 안드로이드 태블릿은 기기 안 AI를 대부분 지원하지 않음) */
object ReplySuggester {
    class Failure(msg: String) : Exception(msg)

    /** 추천 답변 언어: 고른 두 언어 중 외국어(한국어가 아닌 쪽). 뜻은 한국어 */
    fun replyLanguage(left: Lang, right: Lang): Lang = if (left.id == "ko" && right.id != "ko") right else left

    suspend fun suggest(heard: String, context: List<String>, heardLang: Lang, rightLang: Lang): List<SmartReply> {
        val their = replyLanguage(heardLang, rightLang)          // 외국어로 답변
        val my = if (their.id == heardLang.id) rightLang else heardLang   // 한국어로 뜻
        val engine = TranslationService.activeAIEngine
            ?: throw Failure("추천 답변은 AI가 필요합니다. 위쪽 ✨AI를 켜 주세요. (설정에서 API 키 저장)")
        // 일본어 발음은 앱이 직접 만들므로 AI 에는 답변과 뜻만 요청 (더 빠름)
        val wantReading = their.id != "ja" && their.id != "ko"
        val format = if (wantReading)
            """[{"text": "reply in ${their.englishName}", "meaning": "meaning in ${my.englishName}", "reading": "how it sounds, written only in Korean Hangul letters"}]"""
        else """[{"text": "reply in ${their.englishName}", "meaning": "meaning in ${my.englishName}"}]"""
        var system = "You help a ${my.englishName} speaker reply in a face-to-face conversation in ${their.englishName}. " +
            "The user's message is what the other person just said (in ${heardLang.englishName}). " +
            "Give exactly 4 short, natural one-sentence replies in ${their.englishName}: agree or empathize, a follow-up question, " +
            "a cheerful reply, and a polite short answer. Match the politeness level. Return ONLY a JSON array like: $format"
        if (context.isNotEmpty()) system += "\n\nEarlier lines of the conversation, for context only:\n" + context.joinToString("\n") { "- $it" }
        val raw = TranslationService.within(20000) { AIClient.complete(engine, system, heard, maxTokens = 500) }
            ?: throw Failure("AI 응답이 없습니다. 인터넷과 API 키를 확인하세요.")
        AIUsage.record(heard.length + 200)
        val start = raw.indexOf('['); val end = raw.lastIndexOf(']')
        if (start < 0 || end <= start) throw Failure("추천 답변을 만들지 못했습니다.")
        val arr = try { JSONArray(raw.substring(start, end + 1)) } catch (e: Exception) { throw Failure("추천 답변을 만들지 못했습니다.") }
        val list = mutableListOf<SmartReply>()
        for (i in 0 until minOf(arr.length(), 4)) {
            val o = arr.optJSONObject(i) ?: continue
            val text = o.optString("text").trim()
            if (text.isEmpty()) continue
            var meaning = o.optString("meaning").trim()
            if (meaning.isEmpty()) meaning = try { MlTranslate.translate(text, their, my) } catch (e: Exception) { "" }
            var reading = o.optString("reading").trim()
            if (their.id == "ja") reading = JapaneseReading.hangul(text).ifBlank { reading }
            if (their.id == "ko") reading = ""
            list.add(SmartReply(text, meaning, reading))
        }
        if (list.isEmpty()) throw Failure("추천 답변을 만들지 못했습니다.")
        return list
    }
}
