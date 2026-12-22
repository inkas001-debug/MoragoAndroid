package com.inkas001.morago.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.content.Context
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 구글 기기 번역 (ML Kit, 무료·오프라인, 언어팩 필요) */
object MlTranslate {
    private val clients = mutableMapOf<String, Translator>()

    private fun code(l: Lang): String? = TranslateLanguage.fromLanguageTag(l.mlKitCode)

    fun supported(l: Lang) = code(l) != null

    private fun client(from: Lang, to: Lang): Translator? {
        val s = code(from) ?: return null
        val t = code(to) ?: return null
        return clients.getOrPut("$s>$t") {
            Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(s).setTargetLanguage(t).build())
        }
    }

    /** 두 언어팩이 모두 받아져 있는지 */
    suspend fun isReady(from: Lang, to: Lang): Boolean {
        val s = code(from) ?: return false
        val t = code(to) ?: return false
        val mm = RemoteModelManager.getInstance()
        return try {
            mm.isModelDownloaded(TranslateRemoteModel.Builder(s).build()).await() &&
                mm.isModelDownloaded(TranslateRemoteModel.Builder(t).build()).await()
        } catch (e: Exception) { false }
    }

    /** 언어팩 내려받기 (와이파이·데이터 모두 허용) */
    suspend fun download(from: Lang, to: Lang): Boolean {
        val c = client(from, to) ?: return false
        return try {
            c.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
            true
        } catch (e: Exception) { false }
    }

    /** 언어 하나의 번역 언어팩만 받기 (처음 설정용) */
    suspend fun downloadLanguage(l: Lang): Boolean {
        val c = code(l) ?: return false
        return try {
            RemoteModelManager.getInstance().download(TranslateRemoteModel.Builder(c).build(), DownloadConditions.Builder().build()).await()
            true
        } catch (e: Exception) { false }
    }

    suspend fun isLanguageReady(l: Lang): Boolean {
        val c = code(l) ?: return false
        return try { RemoteModelManager.getInstance().isModelDownloaded(TranslateRemoteModel.Builder(c).build()).await() } catch (e: Exception) { false }
    }

    suspend fun translate(text: String, from: Lang, to: Lang): String {
        if (from.id == to.id) return text
        if (from.isChinese && to.isChinese) return if (to.id == "zh-Hant") ChineseScript.toHant(text) else ChineseScript.toHans(text)
        val c = client(from, to) ?: throw IllegalStateException("지원하지 않는 언어입니다")
        // 구글 기기 번역은 간체만 지원: 번체는 간체로 바꿔 넣고, 결과는 번체로 바꿈
        val input = if (from.id == "zh-Hant") ChineseScript.toHans(text) else text
        val out = c.translate(input).await()
        return if (to.id == "zh-Hant") ChineseScript.toHant(out) else out
    }
}

/** 사진 속 글자의 언어 알아내기 */
object LangDetect {
    private val client by lazy { LanguageIdentification.getClient() }
    suspend fun detect(text: String): Lang? = try {
        val tag = client.identifyLanguage(text).await()
        if (tag == "und") null else Lang.all.firstOrNull { it.mlKitCode == tag.substringBefore('-') }
    } catch (e: Exception) { null }
}

/** AI 사용량 (하루 글자 수) */
object AIUsage {
    private fun today() = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
    fun todayChars(): Int = AppSettings.prefsInt("usage.${today()}")
    fun totalChars(): Int = AppSettings.prefsInt("usage.total")
    fun record(chars: Int) {
        AppSettings.prefsAdd("usage.${today()}", chars)
        AppSettings.prefsAdd("usage.total", chars)
    }
    fun underLimit(): Boolean = AppSettings.aiDailyLimit == 0 || todayChars() < AppSettings.aiDailyLimit
}

/** AI API (유료 키) */
object AIClient {
    suspend fun complete(engine: Engine, system: String, user: String, maxTokens: Int = 800): String =
        withContext(Dispatchers.IO) {
            val key = AppSettings.apiKey(engine)
            val model = engine.defaultModel
            val (url, headers, body) = when (engine) {
                Engine.OPENAI, Engine.DEEPSEEK -> {
                    val endpoint = if (engine == Engine.OPENAI) "https://api.openai.com/v1/chat/completions"
                    else "https://api.deepseek.com/chat/completions"
                    val msgs = JSONArray()
                        .put(JSONObject().put("role", "system").put("content", system))
                        .put(JSONObject().put("role", "user").put("content", user))
                    val b = JSONObject().put("model", model).put("messages", msgs)
                    if (engine == Engine.OPENAI) b.put("max_completion_tokens", maxTokens * 4) else b.put("max_tokens", maxTokens)
                    Triple(endpoint, mapOf("Authorization" to "Bearer $key"), b)
                }
                Engine.GEMINI -> {
                    val b = JSONObject()
                        .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
                        .put("contents", JSONArray().put(JSONObject().put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", user)))))
                        .put("generationConfig", JSONObject().put("maxOutputTokens", maxTokens * 4))
                    Triple("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent",
                        mapOf("x-goog-api-key" to key), b)
                }
                Engine.CLAUDE -> {
                    val b = JSONObject().put("model", model).put("max_tokens", maxTokens).put("system", system)
                        .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", user)))
                    Triple("https://api.anthropic.com/v1/messages",
                        mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01"), b)
                }
            }
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText() ?: ""
            if (code !in 200..299) {
                val msg = try { JSONObject(text).optJSONObject("error")?.optString("message") } catch (e: Exception) { null }
                throw IllegalStateException("AI 오류 $code: ${msg ?: text.take(120)}")
            }
            val j = JSONObject(text)
            when (engine) {
                Engine.OPENAI, Engine.DEEPSEEK ->
                    j.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")
                Engine.GEMINI -> {
                    val parts = j.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
                    (0 until parts.length()).joinToString("") { parts.getJSONObject(it).optString("text") }
                }
                Engine.CLAUDE -> {
                    val arr = j.getJSONArray("content")
                    (0 until arr.length()).joinToString("") { arr.getJSONObject(it).optString("text") }
                }
            }.trim()
        }
}

/** 번역 서비스: 무료(구글 기기 번역) + 선택적 AI */
object TranslationService {
    /** AI 를 지금 쓸 수 있으면 그 엔진 */
    val activeAIEngine: Engine?
        get() {
            val e = AppSettings.refineEngine
            return if (AppSettings.aiRefine && AppSettings.hasKey(e) && AIUsage.underLimit()) e else null
        }

    /** 번역에 쓸 AI ('추천 답변에만 AI' 를 켜면 번역은 무료 기기 번역만) */
    val translationEngine: Engine?
        get() = if (AppSettings.aiRepliesOnly) null else activeAIEngine

    suspend fun aiTranslate(text: String, from: Lang, to: Lang, context: List<String> = emptyList(), engine: Engine,
                            short: Boolean = false): String {
        var system = if (short)
            // 동시통역 '짧게': 핵심만 짧게 의역해서 바로 읽을 수 있게
            "You are a live simultaneous interpreter who must keep up with fast speech. Render the user's text from " +
            "${from.englishName} into ${to.englishName} as a SHORT spoken paraphrase: keep only the core meaning, " +
            "drop filler words, repetitions, hedges and minor details, and aim for about half the length of a full translation. " +
            "Always keep names, numbers, negations and questions. Output only the paraphrase, natural and spoken-style, " +
            "with no explanations, quotes or notes. The text comes from speech recognition and may contain " +
            "misheard words; use the context to infer what was really said."
        else "You are a professional simultaneous interpreter. Translate the user's text from " +
            "${from.englishName} to ${to.englishName}. Output only the translation, natural and spoken-style, " +
            "with no explanations, quotes or notes. The text comes from speech recognition and may contain " +
            "misheard words; use the context to infer what was really said and translate that."
        system += " From the earlier lines, work out what kind of content this is (topic, setting, who is talking to whom) " +
            "and translate in a way that fits it; keep names and terms consistent with the earlier translations."
        if (to.id == "ko") {
            system += if (short)
                " Write in short, casual-polite Korean 해요체 (~요), keeping only the core point."
            else
                " Choose the Korean speech level that fits the content, as a Korean interpreter would: for news, reports, lectures, " +
                "speeches and formal statements use 합쇼체 (~습니다/~입니다); for vlogs, dramas, interviews and everyday conversation use " +
                "polite 해요체 (~요). Keep the same speech level from line to line unless the content clearly changes."
            system += " Omit subject pronouns such as 나, 너, 당신, 그, 그녀 wherever natural Korean would drop them, and paraphrase " +
                "the way a Korean speaker would actually say it rather than translating word for word. Keep a subject only when " +
                "leaving it out would make it unclear who did what."
        }
        system += " Never add meaning, opinions, praise or facts that are not in the text; if a fragment is unclear, translate " +
            "only what is clearly said, briefly."
        system += " Speech recognition often glues the end of one sentence to the start of the next (e.g. \"the CEO of Microsoft. " +
            "In recent days, central bankers urged...\"). Never join such unrelated pieces into one claim and never invent who said " +
            "or did what: translate each piece on its own as it was said, and drop a dangling leftover phrase that has no meaning by itself."
        system += " Fillers and backchannels (uh, um, you know, like, I mean, right, okay) are never translated; if the text is only those, output exactly: -"
        if (to.id == "ko") system += " Write only in Hangul. Never output Chinese characters (Hanja/漢字) or any other script, except Latin letters for names, brands and abbreviations."
        system += " If the text is only noise, a meaningless fragment or words that make no sense even with the context, output exactly: -"
        if (context.isNotEmpty()) {
            system += "\nEarlier lines, for context only (do not translate them):\n" + context.joinToString("\n") { "- $it" }
        }
        var out = AIClient.complete(engine, system, text, maxTokens = if (short) 200 else 400)
        AIUsage.record(text.length + 60)
        // 한국어인데 한자가 섞이면(예: 내阁) 한 번 더 한글로만 고쳐 쓰게 함
        if (to.id == "ko" && TextPolish.hasHan(out)) {
            val fixed = try {
                AIClient.complete(engine, "Rewrite this Korean text using only Hangul: replace every Chinese character (Hanja) " +
                    "with the correct Korean word and change nothing else. Output only the rewritten text.", out, maxTokens = 400)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { "" }
            AIUsage.record(out.length + 40)
            if (fixed.isNotBlank() && !TextPolish.hasHan(fixed)) out = fixed
        }
        return out
    }

    /** 밀린 번역 여러 줄을 한 문장으로 짧게 요약 (읽기 따라잡기) */
    suspend fun aiSummarize(sentences: List<String>, lang: Lang, engine: Engine): String {
        val system = "These are consecutive ${lang.englishName} sentences from a live interpretation that fell behind. " +
            "Combine them into ONE short spoken ${lang.englishName} sentence that keeps the essential meaning. " +
            "Output only that sentence." + if (lang.id == "ko") " Use short casual-polite 해요체 (~요) and drop unnecessary subject pronouns." else ""
        val out = AIClient.complete(engine, system, sentences.joinToString("\n"), maxTokens = 150)
        AIUsage.record(sentences.sumOf { it.length } + 60)
        return out
    }

    /** 제한 시간 안에 끝나면 결과, 아니면 null */
    suspend fun <T> within(ms: Long, block: suspend () -> T): T? =
        try {
            withTimeoutOrNull(ms) { block() }.also { if (it == null) lastAIError = "AI 응답이 ${ms / 1000}초 넘게 없습니다" else lastAIError = null }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Exception) { lastAIError = e.message ?: e.javaClass.simpleName; null }

    /** 마지막 AI 실패 이유 (화면에 알려 주기용) */
    var lastAIError by androidx.compose.runtime.mutableStateOf<String?>(null)

    /** AI 번역을 켰는데 못 쓰는 이유 (쓸 수 있으면 null) */
    fun aiUnavailableReason(): String? {
        if (!AppSettings.aiRefine) return null
        val e = AppSettings.refineEngine
        return when {
            !AppSettings.hasKey(e) -> "${e.title} API 키가 없어 AI 번역을 쓰지 않습니다 (설정 → AI 번역)"
            !AIUsage.underLimit() -> "오늘 AI 사용 한도에 도달해 기기 번역만 씁니다 (설정 → AI 번역)"
            AppSettings.aiRepliesOnly -> "설정에서 'AI는 추천 답변에만'이 켜져 있어 번역은 기기 번역만 씁니다"
            else -> null
        }
    }

    /** 설정의 [AI 연결 시험]: 걸린 시간과 결과 또는 오류 */
    suspend fun testAI(): String {
        val e = AppSettings.refineEngine
        if (!AppSettings.hasKey(e)) return "✗ ${e.title} API 키가 없습니다"
        val t0 = System.currentTimeMillis()
        return try {
            val out = withTimeoutOrNull(20000) {
                aiTranslate("Thank you for coming today. Let's get started.", Lang.find("en"), Lang.find("ko"), emptyList(), e)
            }
            val ms = System.currentTimeMillis() - t0
            if (out == null) "✗ 20초 동안 응답이 없습니다 (${e.title} · ${e.defaultModel})"
            else "✓ ${"%.1f".format(ms / 1000f)}초 · ${e.title} · ${e.defaultModel}\n$out"
        } catch (ex: kotlinx.coroutines.CancellationException) { throw ex
        } catch (ex: Exception) { "✗ ${ex.message ?: ex.javaClass.simpleName}\n(${e.title} · ${e.defaultModel})" }
    }

    /** 시작할 때 AI 연결을 미리 열어 둠 (첫 문장도 AI 번역이 제때 오도록) */
    fun warmUp() {
        val e = translationEngine ?: return
        if (aiUnavailableReason() != null) return
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            try { withTimeoutOrNull(15000) { AIClient.complete(e, "Reply with: -", "ok", maxTokens = 5) } } catch (ex: Exception) { }
        }
    }

    /** AI 가 '뜻 없는 소리'라고 판단했을 때 돌려주는 표시 */
    const val NOISE = "-"

    /** AI(있으면 제한 시간) → 실패하면 구글 기기 번역 */
    suspend fun translate(text: String, from: Lang, to: Lang, aiTimeoutMs: Long = 6000, context: List<String> = emptyList()): String? {
        // 저장해 둔 AI 번역 먼저
        (try { withContext(Dispatchers.IO) { TranslationMemory.lookup(text, from, to) } } catch (e: Exception) { null })?.let { return it }
        translationEngine?.let { e ->
            within(aiTimeoutMs) { aiTranslate(text, from, to, context, e) }?.let {
                if (it.isNotBlank() && it.trim() != NOISE) { TranslationMemory.put(text, it, from, to); return it }
            }
        }
        return try {
            val terms = withContext(Dispatchers.IO) { TranslationMemory.termsIn(text, from, to) }
            TranslationMemory.applyTermsAfter(MlTranslate.translate(TranslationMemory.applyTermsBefore(text, terms, from), from, to), terms)
        } catch (e: Exception) { null }
    }
}
