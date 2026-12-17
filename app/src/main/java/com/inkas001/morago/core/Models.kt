package com.inkas001.morago.core

import java.util.Locale

/** 언어: 화면 이름 / AI용 영어 이름 / 음성인식·TTS 로케일 / ML Kit 번역 코드 */
data class Lang(
    val id: String,
    val name: String,
    val englishName: String,
    val locale: String,
    val mlKitCode: String,
) {
    val javaLocale: Locale get() = Locale.forLanguageTag(locale)
    /** 단어 사이에 띄어쓰기가 없는 언어 */
    val isCjk: Boolean get() = id == "ja" || id == "zh" || id == "zh-Hant"
    val isChinese: Boolean get() = id == "zh" || id == "zh-Hant"

    companion object {
        val all = listOf(
            Lang("ko", "한국어", "Korean", "ko-KR", "ko"),
            Lang("en", "영어", "English", "en-US", "en"),
            Lang("ja", "일본어", "Japanese", "ja-JP", "ja"),
            Lang("zh", "중국어(간체)", "Simplified Chinese", "zh-CN", "zh"),
            Lang("zh-Hant", "중국어(번체)", "Traditional Chinese (Taiwan)", "zh-TW", "zh"),
            Lang("es", "스페인어", "Spanish", "es-ES", "es"),
            Lang("fr", "프랑스어", "French", "fr-FR", "fr"),
            Lang("de", "독일어", "German", "de-DE", "de"),
            Lang("it", "이탈리아어", "Italian", "it-IT", "it"),
            Lang("pt", "포르투갈어", "Portuguese", "pt-BR", "pt"),
            Lang("ru", "러시아어", "Russian", "ru-RU", "ru"),
            Lang("vi", "베트남어", "Vietnamese", "vi-VN", "vi"),
            Lang("th", "태국어", "Thai", "th-TH", "th"),
            Lang("id", "인도네시아어", "Indonesian", "id-ID", "id"),
            Lang("ar", "아랍어", "Arabic", "ar-SA", "ar"),
            Lang("hi", "힌디어", "Hindi", "hi-IN", "hi"),
            Lang("tr", "튀르키예어", "Turkish", "tr-TR", "tr"),
            Lang("nl", "네덜란드어", "Dutch", "nl-NL", "nl"),
            Lang("pl", "폴란드어", "Polish", "pl-PL", "pl"),
            Lang("uk", "우크라이나어", "Ukrainian", "uk-UA", "uk"),
        )

        fun find(id: String): Lang = all.firstOrNull { it.id == id } ?: all[0]
    }
}

/** AI 번역 엔진 (API 키 필요) */
enum class Engine(val title: String, val keyUrl: String, val defaultModel: String) {
    GEMINI("Gemini", "https://aistudio.google.com/apikey", "gemini-3.5-flash-lite"),
    OPENAI("ChatGPT", "https://platform.openai.com/api-keys", "gpt-5-mini"),
    CLAUDE("Claude", "https://console.anthropic.com/settings/keys", "claude-haiku-5-5"),
    DEEPSEEK("DeepSeek", "https://platform.deepseek.com/api_keys", "deepseek-flash");
}

/** My AI: 열어 줄 AI 앱 */
enum class ChatApp(val title: String, val packageName: String, val webUrl: String) {
    CLAUDE("Claude", "com.anthropic.claude", "https://claude.ai"),
    CHATGPT("ChatGPT", "com.openai.chatgpt", "https://chatgpt.com"),
    GEMINI("Gemini", "com.google.android.apps.bard", "https://gemini.google.com"),
    DEEPSEEK("DeepSeek", "com.deepseek.chat", "https://chat.deepseek.com");
}

/** 마이크 선택 */
enum class MicMode(val title: String) {
    AUTO("자동"),
    BLUETOOTH("블루투스 이어폰 마이크"),
    BUILT_IN("태블릿 마이크"),
}

/** 동시통역 음성인식 방식 */
enum class SpeechEngine(val title: String) {
    AUTO("자동 (추천)"),
    MLKIT("구글 기기 안 인식 (ML Kit)"),
    VOSK("Vosk 오프라인 인식"),
    GOOGLE("Google 음성인식"),
    SYSTEM("폰 기본 인식기"),
}

/** 중국어 간체 ↔ 번체 변환 (폰 내장 ICU, 안드로이드 10 이상) */
object ChineseScript {
    private val toHantT by lazy { try { if (android.os.Build.VERSION.SDK_INT >= 29) android.icu.text.Transliterator.getInstance("Hans-Hant") else null } catch (e: Throwable) { null } }
    private val toHansT by lazy { try { if (android.os.Build.VERSION.SDK_INT >= 29) android.icu.text.Transliterator.getInstance("Hant-Hans") else null } catch (e: Throwable) { null } }
    fun toHant(s: String): String = try { toHantT?.transliterate(s) ?: s } catch (e: Throwable) { s }
    fun toHans(s: String): String = try { toHansT?.transliterate(s) ?: s } catch (e: Throwable) { s }
}
