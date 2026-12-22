package com.inkas001.morago.core

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * AI 로 번역한 문장을 기기 안에 저장해 두고 다시 씀 (오프라인에서도, AI 를 켰을 때도 먼저).
 * 1) 짧은 문장(12단어 이하): 같은 문장이면 그대로
 * 2) 긴 문장: 단어가 85% 이상 같으면 그대로
 * 3) 이름·용어 사전: AI 가 알려 준 짝으로 기기 번역의 이름·용어를 바로잡음
 */
object TranslationMemory {
    private const val MAX_ROWS = 20000
    private const val SHORT_WORDS = 12
    private const val SIMILAR = 0.85

    private var db: SQLiteDatabase? = null
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 설정 화면 표시용 */
    var sentenceCount by mutableIntStateOf(0); private set
    var termCount by mutableIntStateOf(0); private set

    fun init(context: Context) {
        if (db != null) return
        db = object : SQLiteOpenHelper(context.applicationContext, "memory.db", null, 1) {
            override fun onCreate(d: SQLiteDatabase) {
                d.execSQL("CREATE TABLE tm(pair TEXT, norm TEXT, src TEXT, dst TEXT, words INT, ts INT, PRIMARY KEY(pair, norm))")
                d.execSQL("CREATE INDEX tm_words ON tm(pair, words)")
                d.execSQL("CREATE TABLE term(pair TEXT, src TEXT, dst TEXT, ts INT, PRIMARY KEY(pair, src))")
            }
            override fun onUpgrade(d: SQLiteDatabase, o: Int, n: Int) {}
        }.writableDatabase
        io.launch { refreshCounts() }
    }

    private fun pair(from: Lang, to: Lang) = "${from.id}>${to.id}"

    private fun refreshCounts() {
        val d = db ?: return
        sentenceCount = d.rawQuery("SELECT COUNT(*) FROM tm", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
        termCount = d.rawQuery("SELECT COUNT(*) FROM term", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
    }

    /** 비교용: 소문자, 군말·문장부호 빼기 */
    fun normalize(text: String, lang: Lang): String {
        var t = if (lang.id == "en") TextPolish.englishBefore(text) else text
        t = t.lowercase().replace(Regex("[\\p{P}\\p{S}]+"), " ").replace(Regex("\\s+"), " ").trim()
        return t
    }

    private fun tokens(norm: String, lang: Lang): List<String> =
        if (lang.isCjk) norm.replace(" ", "").windowed(2, 1, partialWindows = false).ifEmpty { listOf(norm) }
        else norm.split(" ").filter { it.isNotBlank() }

    private fun wordCount(norm: String, lang: Lang) = if (lang.isCjk) (norm.replace(" ", "").length / 2).coerceAtLeast(1) else tokens(norm, lang).size

    /** 단어 겹침 정도 (0~1) */
    private fun similarity(a: List<String>, b: List<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val ca = a.groupingBy { it }.eachCount(); val cb = b.groupingBy { it }.eachCount()
        val common = ca.entries.sumOf { (k, v) -> minOf(v, cb[k] ?: 0) }
        return 2.0 * common / (a.size + b.size)
    }

    /** 저장된 번역 찾기 (없으면 null) */
    fun lookup(text: String, from: Lang, to: Lang): String? {
        val d = db ?: return null
        val norm = normalize(text, from)
        if (norm.isEmpty()) return null
        val p = pair(from, to)
        d.rawQuery("SELECT dst FROM tm WHERE pair=? AND norm=?", arrayOf(p, norm)).use { if (it.moveToFirst()) return it.getString(0) }
        val words = wordCount(norm, from)
        if (words <= 5) return null
        // 긴 문장: 길이가 비슷한 문장들 중 85% 이상 같은 것
        val toks = tokens(norm, from)
        val lo = (words * 0.8).toInt(); val hi = (words * 1.25).toInt() + 1
        var best: String? = null; var bestScore = SIMILAR
        d.rawQuery("SELECT norm, dst FROM tm WHERE pair=? AND words BETWEEN ? AND ? ORDER BY ts DESC LIMIT 3000",
            arrayOf(p, lo.toString(), hi.toString())).use { c ->
            while (c.moveToNext()) {
                val s = similarity(toks, tokens(c.getString(0), from))
                if (s >= bestScore) { bestScore = s; best = c.getString(1) }
            }
        }
        return best
    }

    /** AI 번역을 저장 */
    fun put(text: String, translated: String, from: Lang, to: Lang) {
        val d = db ?: return
        if (translated.isBlank() || translated.trim() == TranslationService.NOISE || translated.startsWith("⚠️")) return
        val norm = normalize(text, from)
        if (norm.isEmpty()) return
        io.launch {
            try {
                d.insertWithOnConflict("tm", null, ContentValues().apply {
                    put("pair", pair(from, to)); put("norm", norm); put("src", text.trim()); put("dst", translated.trim())
                    put("words", wordCount(norm, from)); put("ts", System.currentTimeMillis())
                }, SQLiteDatabase.CONFLICT_REPLACE)
                if (sentenceCount + 1 > MAX_ROWS)
                    d.execSQL("DELETE FROM tm WHERE rowid IN (SELECT rowid FROM tm ORDER BY ts ASC LIMIT 500)")
                refreshCounts()
            } catch (_: Exception) {}
        }
        queueForTerms(text, translated, from, to)
    }

    fun isShort(text: String, lang: Lang) = wordCount(normalize(text, lang), lang) <= SHORT_WORDS

    // ---- 이름·용어 사전 ----
    private val pending = mutableListOf<Pair<String, String>>()
    private var pendingPair: Pair<Lang, Lang>? = null

    /** AI 번역 5줄마다 한 번, 이름·용어 짝을 뽑아 달라고 AI 에 부탁 (뒤에서 조용히) */
    private fun queueForTerms(src: String, dst: String, from: Lang, to: Lang) {
        val batch: List<Pair<String, String>>
        synchronized(pending) {
            if (pendingPair != from to to) { pending.clear(); pendingPair = from to to }
            pending.add(src to dst)
            if (pending.size < 5) return
            batch = pending.toList(); pending.clear()
        }
        val engine = TranslationService.translationEngine ?: return
        io.launch {
            try {
                val system = "From these ${from.englishName} → ${to.englishName} translation pairs, list proper names " +
                    "(people, places, organisations) and specialist terms together with how they were translated. " +
                    "Return ONLY a JSON object mapping the ${from.englishName} term to its ${to.englishName} translation, " +
                    "e.g. {\"Attorney General\":\"법무장관\"}. Skip ordinary words. Return {} if there are none."
                val out = AIClient.complete(engine, system, batch.joinToString("\n") { "${it.first} → ${it.second}" }, maxTokens = 300)
                val json = out.substring(out.indexOf('{').coerceAtLeast(0), (out.lastIndexOf('}') + 1).coerceAtLeast(0))
                val o = JSONObject(json)
                val d = db ?: return@launch
                o.keys().forEach { k ->
                    val v = o.optString(k).trim()
                    if (k.isNotBlank() && v.isNotBlank() && k.length <= 60 && v.length <= 60)
                        d.insertWithOnConflict("term", null, ContentValues().apply {
                            put("pair", pair(from, to)); put("src", k.trim()); put("dst", v); put("ts", System.currentTimeMillis())
                        }, SQLiteDatabase.CONFLICT_REPLACE)
                }
                refreshCounts()
            } catch (_: Exception) {}
        }
    }

    /** 이 문장에 들어 있는 사전 용어 (긴 것부터) */
    fun termsIn(text: String, from: Lang, to: Lang): List<Pair<String, String>> {
        val d = db ?: return emptyList()
        val lower = text.lowercase()
        val out = mutableListOf<Pair<String, String>>()
        d.rawQuery("SELECT src, dst FROM term WHERE pair=?", arrayOf(pair(from, to))).use { c ->
            while (c.moveToNext()) {
                val s = c.getString(0)
                if (lower.contains(s.lowercase())) out.add(s to c.getString(1))
            }
        }
        return out.sortedByDescending { it.first.length }
    }

    /**
     * 기기 번역 전에 이름·용어를 번역된 말로 바꿔 넣음 (기기 번역은 이미 바뀐 말을 그대로 둠)
     * 예: "Pete Hegseth's Pentagon" → "피트 헤그세스's 국방부"
     */
    fun applyTermsBefore(text: String, terms: List<Pair<String, String>>, from: Lang): String {
        var t = text
        for ((s, dst) in terms) {
            val re = if (from.isCjk) Regex(Regex.escape(s)) else Regex("(?i)\\b" + Regex.escape(s) + "\\b")
            t = re.replace(t, Regex.escapeReplacement(dst))
        }
        return t
    }

    /** 기기 번역 뒤에도 영어 그대로 남은 용어가 있으면 바꿈 */
    fun applyTermsAfter(out: String, terms: List<Pair<String, String>>): String {
        var t = out
        for ((s, dst) in terms) t = Regex("(?i)\\b" + Regex.escape(s) + "\\b").replace(t, Regex.escapeReplacement(dst))
        return t
    }

    fun clearAll() {
        val d = db ?: return
        io.launch { d.delete("tm", null, null); d.delete("term", null, null); refreshCounts() }
    }
}
