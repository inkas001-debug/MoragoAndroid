package com.inkas001.morago.core

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/** 앱 설정 (화면이 자동으로 따라 바뀌도록 Compose 상태로 보관하고 기기에 저장) */
object AppSettings {
    private lateinit var prefs: SharedPreferences
    private var secure: SharedPreferences? = null

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.getSharedPreferences("morago", Context.MODE_PRIVATE)
        secure = try {
            val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            EncryptedSharedPreferences.create(
                context, "morago_keys", key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        } catch (e: Exception) {
            null
        }
        load()
    }

    // 동시통역 언어
    var theirLangId by mutableStateOf("en"); private set
    var myLangId by mutableStateOf("ko"); private set
    // AI 번역
    var aiRefine by mutableStateOf(false); private set
    /** 동시통역 AI: 핵심만 짧게 의역 */
    var aiShort by mutableStateOf(false); private set
    /** 동시통역 AI 자동: 평소 자세히, 읽기가 밀리면 짧게 */
    var aiAuto by mutableStateOf(true); private set
    /** 동시통역: 말이 멈출 때까지 다 듣고 번역 */
    var waitFull by mutableStateOf(true); private set
    var refineEngine by mutableStateOf(Engine.GEMINI); private set
    var aiDailyLimit by mutableIntStateOf(0); private set
    /** AI 는 Smart Talk 추천 답변에만 사용 (번역은 무료 기기 번역) */
    var aiRepliesOnly by mutableStateOf(false); private set
    // 음성
    var speechRate by mutableFloatStateOf(1.0f); private set
    var speechPitch by mutableFloatStateOf(1.0f); private set
    var voiceLangId by mutableStateOf("ko"); private set
    // 듣기
    var micMode by mutableStateOf(MicMode.AUTO); private set
    var speechEngine by mutableStateOf(SpeechEngine.AUTO); private set
    var pauseWhileSpeaking by mutableStateOf(false); private set
    var smartSplit by mutableStateOf(false); private set
    // My AI
    var chatApp by mutableStateOf(ChatApp.GEMINI); private set

    val theirLang get() = Lang.find(theirLangId)
    val myLang get() = Lang.find(myLangId)

    private fun load() {
        theirLangId = prefs.getString("theirLang", "en") ?: "en"
        myLangId = prefs.getString("myLang", "ko") ?: "ko"
        aiRefine = prefs.getBoolean("aiRefine", false)
        aiShort = prefs.getBoolean("aiShort", false)
        aiAuto = prefs.getBoolean("aiAuto", true)
        waitFull = prefs.getBoolean("waitFull", true)
        refineEngine = enumValue(prefs.getString("refineEngine", null), Engine.GEMINI)
        aiDailyLimit = prefs.getInt("aiDailyLimit", 0)
        aiRepliesOnly = prefs.getBoolean("aiRepliesOnly", false)
        speechRate = prefs.getFloat("speechRate", 1.0f)
        speechPitch = 1.0f
        voiceLangId = prefs.getString("voiceLang", "ko") ?: "ko"
        micMode = enumValue(prefs.getString("micMode", null), MicMode.AUTO)
        speechEngine = enumValue(prefs.getString("speechEngine2", null), SpeechEngine.AUTO)
        pauseWhileSpeaking = prefs.getBoolean("pauseWhileSpeaking", false)
        smartSplit = prefs.getBoolean("smartSplit", false)
        chatApp = enumValue(prefs.getString("chatApp", null), ChatApp.GEMINI)
        loadMore()
        setupDone = prefs.getBoolean("setupDone", false)
        ttsEngine = prefs.getString("ttsEngine", null)
        floatingWindow = false   // 다른 앱 위 자막 창 기능 없앰
    }

    private inline fun <reified T : Enum<T>> enumValue(name: String?, fallback: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: fallback

    fun updateTheirLang(id: String) { theirLangId = id; prefs.edit().putString("theirLang", id).apply() }
    fun updateMyLang(id: String) { myLangId = id; prefs.edit().putString("myLang", id).apply() }
    fun updateAiAuto(on: Boolean) { aiAuto = on; prefs.edit().putBoolean("aiAuto", on).apply() }
    fun updateWaitFull(on: Boolean) { waitFull = on; prefs.edit().putBoolean("waitFull", on).apply() }
    /** 동시통역 AI 모드: 0 끄기 · 1 자세히 · 2 짧게 · 3 자동 */
    val aiMode: Int get() = if (!aiRefine) 0 else if (aiAuto) 3 else if (aiShort) 2 else 1
    fun setAiMode(mode: Int) {
        updateAiRefine(mode != 0)
        if (mode != 0) { updateAiShort(mode == 2); updateAiAuto(mode == 3) }
    }
    fun updateAiShort(on: Boolean) { aiShort = on; prefs.edit().putBoolean("aiShort", on).apply() }
    fun updateAiRefine(on: Boolean) { aiRefine = on; prefs.edit().putBoolean("aiRefine", on).apply() }
    fun updateRefineEngine(e: Engine) { refineEngine = e; prefs.edit().putString("refineEngine", e.name).apply() }
    fun updateAiRepliesOnly(on: Boolean) { aiRepliesOnly = on; prefs.edit().putBoolean("aiRepliesOnly", on).apply() }
    fun updateAiDailyLimit(v: Int) { aiDailyLimit = v; prefs.edit().putInt("aiDailyLimit", v).apply() }
    fun updateSpeechRate(v: Float) { speechRate = v; prefs.edit().putFloat("speechRate", v).apply() }
    fun updateSpeechPitch(v: Float) { speechPitch = v; prefs.edit().putFloat("speechPitch", v).apply() }
    fun updateVoiceLang(id: String) { voiceLangId = id; prefs.edit().putString("voiceLang", id).apply() }
    /** 음성 엔진 패키지 (null: 폰 기본) */
    var ttsEngine by mutableStateOf<String?>(null); private set
    fun updateTtsEngine(pkg: String?) { ttsEngine = pkg; prefs.edit().putString("ttsEngine", pkg).apply() }
    // 다른 앱 위 자막 창 크기 (픽셀, 0 이면 기본)
    fun overlaySize(): Pair<Int, Int> = prefs.getInt("overlayW", 0) to prefs.getInt("overlayH", 0)
    fun saveOverlaySize(w: Int, h: Int) { prefs.edit().putInt("overlayW", w).putInt("overlayH", h).apply() }

    /** 동시통역 구분선 위치 (원문 칸 비율) */
    fun splitRatio(landscape: Boolean): Float = prefs.getFloat(if (landscape) "splitL" else "splitP", if (landscape) 0.5f else 0.47f)
    fun saveSplitRatio(landscape: Boolean, v: Float) { prefs.edit().putFloat(if (landscape) "splitL" else "splitP", v).apply() }

    var setupDone by mutableStateOf(false); private set
    /** 내부 소리 통역 때 다른 앱 위에 작은 자막 창 띄우기 */
    var floatingWindow by mutableStateOf(false); private set
    fun updateFloatingWindow(on: Boolean) { floatingWindow = on; prefs.edit().putBoolean("floatingWindow", on).apply() }
    fun markSetupDone() { setupDone = true; prefs.edit().putBoolean("setupDone", true).apply() }

    fun updateSpeechEngine(e: SpeechEngine) { speechEngine = e; prefs.edit().putString("speechEngine2", e.name).apply() }
    fun updateMicMode(m: MicMode) { micMode = m; prefs.edit().putString("micMode", m.name).apply() }
    fun updatePauseWhileSpeaking(on: Boolean) { pauseWhileSpeaking = on; prefs.edit().putBoolean("pauseWhileSpeaking", on).apply() }
    fun updateSmartSplit(on: Boolean) { smartSplit = on; prefs.edit().putBoolean("smartSplit", on).apply() }
    fun updateChatApp(a: ChatApp) { chatApp = a; prefs.edit().putString("chatApp", a.name).apply() }

    // 언어별로 고른 목소리 이름
    fun voiceName(langId: String): String? = prefs.getString("voice.$langId", null)
    fun setVoiceName(langId: String, name: String?) {
        prefs.edit().apply { if (name == null) remove("voice.$langId") else putString("voice.$langId", name) }.apply()
    }

    // API 키 (암호화 저장, GitHub 에는 올라가지 않음)
    fun apiKey(e: Engine): String = (secure ?: prefs).getString("key.${e.name}", "") ?: ""
    fun setApiKey(e: Engine, key: String) {
        (secure ?: prefs).edit().putString("key.${e.name}", key.trim()).apply()
        keyVersion++
    }
    fun hasKey(e: Engine) = apiKey(e).isNotBlank()

    // 숫자 저장 (사용량 등)

    fun prefsInt(key: String): Int = prefs.getInt(key, 0)
    fun prefsAdd(key: String, add: Int) { prefs.edit().putInt(key, prefs.getInt(key, 0) + add).apply() }

    // Smart Talk / 대화 번역 언어
    /** AI 음성 (Gemini) — 입력 카드·답변 추천·대화 번역에서 */
    var aiVoice by mutableStateOf(false); private set
    var aiVoiceName by mutableStateOf("Kore"); private set
    /** 채팅 도우미 켜기/끄기: 끄면 접근성이 켜져 있어도 팝업·🌐 버튼이 아무것도 안 함 */
    var chatHelperOn by mutableStateOf(true); private set
    fun updateChatHelperOn(on: Boolean) { chatHelperOn = on; prefs.edit().putBoolean("chatHelperOn", on).apply() }
    /** 💬 떠 있는 버튼: 0 안 보임 · 1 채팅 앱에서만 · 2 모든 앱 */
    /** 💬: 0 Morago를 켜 둔 동안만(기본) · 1 답장 입력할 때만 · 2 항상 · 3 접근성 버튼으로만 */
    var bubbleMode by mutableStateOf(0); private set
    fun updateBubbleMode(m: Int) { bubbleMode = m; prefs.edit().putInt("bubbleMode4", m).apply() }
    /** 🌐 답장 버튼을 보일 곳: 0 안 보임 · 1 번역 팝업을 쓴 채팅 앱에서만 · 2 모든 앱 */
    var replyButtonMode by mutableStateOf(1); private set
    fun updateReplyButtonMode(m: Int) { replyButtonMode = m; prefs.edit().putInt("replyButtonMode", m).apply() }
    /** 번역 팝업을 쓴 채팅 앱들 */
    fun chatApps(): Set<String> = prefs.getStringSet("chatApps", emptySet()) ?: emptySet()
    fun addChatApp(pkg: String) { if (pkg !in chatApps()) prefs.edit().putStringSet("chatApps", chatApps() + pkg).apply() }
    fun clearChatApps() { prefs.edit().remove("chatApps").apply() }
    /** 채팅 앱에서 '복사'를 누르면 바로 번역 창 */
    var popupOnCopy by mutableStateOf(true); private set
    fun updatePopupOnCopy(on: Boolean) { popupOnCopy = on; prefs.edit().putBoolean("popupOnCopy", on).apply() }
    /** 채팅 답장: 마지막으로 받은 메시지의 언어, 말투 */
    var chatLangId by mutableStateOf(""); private set
    var chatTone by mutableStateOf("polite"); private set
    fun updateChatLang(id: String) { chatLangId = id; prefs.edit().putString("chatLang", id).apply() }
    fun updateChatTone(t: String) { chatTone = t; prefs.edit().putString("chatTone", t).apply() }
    /** 동시통역 실시간 읽기도 AI 음성으로 */
    var aiVoiceLive by mutableStateOf(false); private set
    fun updateAiVoiceLive(on: Boolean) { aiVoiceLive = on; prefs.edit().putBoolean("aiVoiceLive", on).apply() }
    fun updateAiVoice(on: Boolean) { aiVoice = on; prefs.edit().putBoolean("aiVoice", on).apply() }
    fun updateAiVoiceName(n: String) { aiVoiceName = n; prefs.edit().putString("aiVoiceName", n).apply() }
    /** AI별 목소리 (Gemini는 예전 설정 그대로) */
    private val voiceTick = mutableStateOf(0)
    fun voiceFor(e: Engine): String {
        voiceTick.value
        return when (e) {
            Engine.GEMINI -> aiVoiceName
            Engine.DEEPSEEK -> prefs.getString("voice_DEEPSEEK", "stella") ?: "stella"
            Engine.OPENAI -> prefs.getString("voice_OPENAI", "nova") ?: "nova"
            else -> ""
        }
    }
    fun updateVoiceFor(e: Engine, v: String) {
        if (e == Engine.GEMINI) updateAiVoiceName(v) else prefs.edit().putString("voice_${e.name}", v).apply()
        voiceTick.value++
    }
    /** 대화 번역 보기: true = 대면(위쪽 뒤집힘), false = 옆으로 나란히 */
    var convFace by mutableStateOf(false); private set
    fun updateConvFace(on: Boolean) { convFace = on; prefs.edit().putBoolean("convFace", on).apply() }
    var convTheirLangId by mutableStateOf("ja"); private set
    var convMyLangId by mutableStateOf("ko"); private set
    var smartTheirLangId by mutableStateOf("ja"); private set
    var smartMyLangId by mutableStateOf("ko"); private set
    var photoSourceLangId by mutableStateOf("auto"); private set
    var photoTargetLangId by mutableStateOf("ko"); private set

    fun loadMore() {
        convTheirLangId = prefs.getString("convTheirLang", "ja") ?: "ja"
        convFace = prefs.getBoolean("convFace", false)
        aiVoice = prefs.getBoolean("aiVoice", false)
        aiVoiceLive = prefs.getBoolean("aiVoiceLive", false)
        chatLangId = prefs.getString("chatLang", "") ?: ""
        chatTone = prefs.getString("chatTone", "polite") ?: "polite"
        popupOnCopy = prefs.getBoolean("popupOnCopy", true)
        replyButtonMode = prefs.getInt("replyButtonMode", 1)
        chatHelperOn = prefs.getBoolean("chatHelperOn", true)
        bubbleMode = prefs.getInt("bubbleMode4", 0)
        aiVoiceName = prefs.getString("aiVoiceName", "Kore") ?: "Kore"
        convMyLangId = prefs.getString("convMyLang", "ko") ?: "ko"
        smartTheirLangId = prefs.getString("smartTheirLang", "ja") ?: "ja"
        smartMyLangId = prefs.getString("smartMyLang", "ko") ?: "ko"
        photoSourceLangId = prefs.getString("photoSourceLang", "auto") ?: "auto"
        photoTargetLangId = prefs.getString("photoTargetLang", "ko") ?: "ko"
    }

    fun updateConvTheirLang(id: String) { convTheirLangId = id; prefs.edit().putString("convTheirLang", id).apply() }
    fun updateConvMyLang(id: String) { convMyLangId = id; prefs.edit().putString("convMyLang", id).apply() }
    fun updateSmartTheirLang(id: String) { smartTheirLangId = id; prefs.edit().putString("smartTheirLang", id).apply() }
    fun updateSmartMyLang(id: String) { smartMyLangId = id; prefs.edit().putString("smartMyLang", id).apply() }
    fun updatePhotoSourceLang(id: String) { photoSourceLangId = id; prefs.edit().putString("photoSourceLang", id).apply() }
    fun updatePhotoTargetLang(id: String) { photoTargetLangId = id; prefs.edit().putString("photoTargetLang", id).apply() }

    /** 키가 바뀌면 화면을 다시 그리기 위한 값 */
    var keyVersion by mutableIntStateOf(0); private set
}
