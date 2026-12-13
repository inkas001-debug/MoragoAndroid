package com.inkas001.morago.core

import org.json.JSONArray

data class SmartReply(val text: String, val meaning: String, val reading: String)

/** Smart Talk 추천 답변 (AI 키 필요 · 안드로이드 태블릿은 기기 안 AI를 대부분 지원하지 않음) */
object ReplySuggester {
    class Failure(msg: String) : Exception(msg)

    /** 추천 답변 언어: 들은 말이 한국어면 오른쪽 언어로, 아니면 들은 언어로 */
    fun replyLanguage(heard: Lang, right: Lang): Lang = if (heard.id == "ko" && right.id != "ko") right else heard

    suspend fun suggest(heard: String, context: List<String>, heardLang: Lang, rightLang: Lang): List<SmartReply> {
        val their = replyLanguage(heardLang, rightLang)
        val my = if (their.id == heardLang.id) rightLang else heardLang
        val engine = TranslationService.activeAIEngine
            ?: throw Failure("추천 답변은 AI가 필요합니다. 위쪽 ✨AI를 켜 주세요. (설정에서 API 키 저장)")
        var system = """
            You help a ${my.englishName} speaker reply in a face-to-face conversation held in ${their.englishName}.
            The user's message is what was just said (in ${heardLang.englishName}). Suggest exactly 4 short, natural replies (one sentence each) that the user could say back in ${their.englishName}.
            Make them different: 1) agree or empathize, 2) keep the conversation going with a question or comment, 3) a positive or cheerful reply, 4) a polite, natural short answer. Match the other person's politeness level.
            Return ONLY a JSON array, no other text, in this form:
            [{"text": "reply in ${their.englishName}", "meaning": "its meaning in ${my.englishName}", "reading": "how the reply sounds, written only in Korean Hangul letters (e.g. English 'I'm fine' -> '아임 파인')"}]
        """.trimIndent()
        if (context.isNotEmpty()) system += "\n\nEarlier lines of the conversation, for context only:\n" + context.joinToString("\n") { "- $it" }
        val raw = TranslationService.within(20000) { AIClient.complete(engine, system, heard, maxTokens = 900) }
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
