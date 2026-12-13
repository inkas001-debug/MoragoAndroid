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
    var refineEngine by mutableStateOf(Engine.GEMINI); private set
    var aiDailyLimit by mutableIntStateOf(0); private set
    // 음성
    var speechRate by mutableFloatStateOf(1.0f); private set
    var speechPitch by mutableFloatStateOf(1.0f); private set
    var voiceLangId by mutableStateOf("ko"); private set
    // 듣기
    var micMode by mutableStateOf(MicMode.AUTO); private set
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
        refineEngine = enumValue(prefs.getString("refineEngine", null), Engine.GEMINI)
        aiDailyLimit = prefs.getInt("aiDailyLimit", 0)
        speechRate = prefs.getFloat("speechRate", 1.0f)
        speechPitch = prefs.getFloat("speechPitch", 1.0f)
        voiceLangId = prefs.getString("voiceLang", "ko") ?: "ko"
        micMode = enumValue(prefs.getString("micMode", null), MicMode.AUTO)
        pauseWhileSpeaking = prefs.getBoolean("pauseWhileSpeaking", false)
        smartSplit = prefs.getBoolean("smartSplit", false)
        chatApp = enumValue(prefs.getString("chatApp", null), ChatApp.GEMINI)
    }

    private inline fun <reified T : Enum<T>> enumValue(name: String?, fallback: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: fallback

    fun updateTheirLang(id: String) { theirLangId = id; prefs.edit().putString("theirLang", id).apply() }
    fun updateMyLang(id: String) { myLangId = id; prefs.edit().putString("myLang", id).apply() }
    fun updateAiRefine(on: Boolean) { aiRefine = on; prefs.edit().putBoolean("aiRefine", on).apply() }
    fun updateRefineEngine(e: Engine) { refineEngine = e; prefs.edit().putString("refineEngine", e.name).apply() }
    fun updateAiDailyLimit(v: Int) { aiDailyLimit = v; prefs.edit().putInt("aiDailyLimit", v).apply() }
    fun updateSpeechRate(v: Float) { speechRate = v; prefs.edit().putFloat("speechRate", v).apply() }
    fun updateSpeechPitch(v: Float) { speechPitch = v; prefs.edit().putFloat("speechPitch", v).apply() }
    fun updateVoiceLang(id: String) { voiceLangId = id; prefs.edit().putString("voiceLang", id).apply() }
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

    /** 키가 바뀌면 화면을 다시 그리기 위한 값 */
    var keyVersion by mutableIntStateOf(0); private set
}
