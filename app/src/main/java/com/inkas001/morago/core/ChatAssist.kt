package com.inkas001.morago.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * 채팅 앱 도우미: 받은 메시지(타일 번역)를 기억하고, 내 답장을 채팅 말투로 자연스럽게 번역.
 * - 답장 언어 = 마지막으로 받은 외국어 메시지의 언어 (없으면 동시통역의 상대 언어)
 * - 상대가 쓴 최근 메시지를 참고해 말투·흐름을 맞춤
 */
object ChatAssist {
    data class Option(val text: String, val style: String, val meaning: String)

    /** 말투: friend(친구) · polite(정중하게) · work(업무) */
    val tones = listOf("friend" to "친구처럼", "polite" to "정중하게", "work" to "업무")

    private val recent = ArrayDeque<String>()   // 상대가 보낸 최근 메시지 (최대 6)

    /** 받은 메시지를 번역했을 때 기억 */
    fun recordIncoming(text: String, lang: Lang) {
        if (lang.id == mine().id) return
        synchronized(recent) { recent.addLast(text.take(300)); while (recent.size > 6) recent.removeFirst() }
    }

    /** 고른 두 언어 중 외국어(상대)와 한국어(나). 위치(왼쪽·오른쪽)와 상관없음, 글자로 짐작하지 않음 */
    fun foreign(): Lang = ReplySuggester.replyLanguage(AppSettings.theirLang, AppSettings.myLang)
    fun mine(): Lang = if (foreign().id == AppSettings.theirLangId) AppSettings.myLang else AppSettings.theirLang

    /** 채팅 상대 언어: 번역 팝업에서 왼쪽 언어를 바꾸면 그 언어를 기억, 없으면 동시통역의 외국어 */
    fun replyTarget(): Lang =
        AppSettings.chatLangId.takeIf { it.isNotBlank() && it != mine().id }?.let { Lang.find(it) } ?: foreign()
    fun setReplyTarget(l: Lang) { if (l.id != mine().id) AppSettings.updateChatLang(l.id) }

    private fun toneText() = when (AppSettings.chatTone) {
        "friend" -> "casual and friendly, like texting a friend"
        "work" -> "professional and courteous, like a work chat"
        else -> "polite but warm"
    }

    private fun system(my: Lang, target: Lang, variants: Boolean): String {
        var s = "You help a ${my.englishName} speaker reply in a chat app to someone who writes in ${target.englishName}. " +
            "Rewrite the user's ${my.englishName} message as the reply a native ${target.englishName} speaker would actually send in a chat: " +
            "natural, idiomatic and concise, tone: ${toneText()}. Keep the meaning; do not add facts. " +
            "Match the other person's style (formality, emoji) from their recent messages when it fits."
        s += if (variants)
            " Write how local people really text in ${target.englishName}-speaking countries today: everyday chat wording, " +
                "common casual phrases and fillers, natural sentence endings, emoji only if locals would use them. Avoid textbook or literal translation. " +
                "Return ONLY JSON: {\"options\":[{\"text\":\"...\",\"style\":\"short label in ${my.englishName}, e.g. 친구처럼 / 정중하게 / 짧게\",\"meaning\":\"back-translation in ${my.englishName}\"}]} " +
                "with exactly 3 different options; put the most natural first."
        else " Output only the reply text, nothing else."
        val r = synchronized(recent) { recent.toList() }
        if (r.isNotEmpty()) s += "\nRecent messages from the other person, for context only:\n" + r.joinToString("\n") { "- $it" }
        return s
    }

    /** 가장 자연스러운 답장 하나. AI 가 없으면 기기 번역 */
    suspend fun translateReply(text: String, target: Lang = replyTarget()): String? {
        val my = mine()
        TranslationMemory.lookup(text, my, target)?.let { return it }
        val engine = TranslationService.activeAIEngine
        if (engine != null) {
            val out = TranslationService.within(10000) { AIClient.complete(engine, system(my, target, false), text, maxTokens = 300) }
                ?.trim()?.trim('"')
            if (!out.isNullOrBlank()) {
                AIUsage.record(text.length + 150)
                return out
            }
        }
        return try { MlTranslate.translate(text, my, target) } catch (e: Exception) { null }
    }

    /** 고를 수 있게 2~3가지 */
    suspend fun replyOptions(text: String, target: Lang = replyTarget()): List<Option> {
        val my = mine()
        val engine = TranslationService.activeAIEngine
            ?: return listOfNotNull(translateReply(text, target)?.let { Option(it, "기기 번역", text) })
        val raw = TranslationService.within(15000) { AIClient.complete(engine, system(my, target, true), text, maxTokens = 600) } ?: return emptyList()
        AIUsage.record(text.length + 300)
        return try {
            val arr = JSONObject(raw.substring(raw.indexOf('{'), raw.lastIndexOf('}') + 1)).getJSONArray("options")
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i); val t = o.optString("text").trim()
                if (t.isEmpty()) null else Option(t, when (o.optString("style")) {
                    "friendly" -> "친근하게"; "polite" -> "정중하게"; "short" -> "짧게"; else -> o.optString("style") }, o.optString("meaning").trim())
            }
        } catch (e: Exception) { emptyList() }
    }

    /** 고른 답장을 저장해서 비슷한 답장에 다시 씀 */
    fun remember(original: String, chosen: String) =
        TranslationMemory.put(original, chosen, mine(), replyTarget())

    @Suppress("unused") private fun unused(a: JSONArray) = a
}
