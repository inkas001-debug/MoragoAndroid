package com.inkas001.morago.core

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.inkas001.morago.ui.SmartTalkModel
import kotlinx.coroutines.*

/**
 * Smart Talk 내부 소리(In): 영상 소리를 늘 최근 15초만 들고 있다가
 * [방금 들은 것 가져오기] 또는 [● 녹음]~[■ 끝] 으로 잘라서 글자로 바꾸고 Smart Talk 에 추가.
 */
object ClipGrabber {
    const val SECONDS = 15
    private const val BYTES_PER_SEC = InternalAudio.SAMPLE_RATE * 2
    private const val RING = SECONDS * BYTES_PER_SEC
    private const val MAX_REC = 60 * BYTES_PER_SEC

    private val ring = ByteArray(RING)
    private var ringPos = 0
    private var ringFilled = 0
    private val rec = java.io.ByteArrayOutputStream()
    private val lock = Any()

    /** 녹음 중 (알림·화면 버튼 표시용) */
    var recording by mutableStateOf(false)
    /** 글자로 바꾸는 중 */
    var busy by mutableStateOf(false)
    /** 마지막으로 가져온 문장 (알림에 표시) */
    var lastText by mutableStateOf("")
    /** 가져오기에 성공할 때마다 +1 (영상 위 막대에 ✓·문장 잠깐 표시) */
    var doneCount by androidx.compose.runtime.mutableIntStateOf(0)
    /** 알림 다시 그리기 */
    @Volatile var onStateChanged: (() -> Unit)? = null

    fun reset() = synchronized(lock) { ringPos = 0; ringFilled = 0; rec.reset(); recording = false }

    /** 캡처 스레드에서 0.1초마다 호출 */
    fun feed(b: ByteArray, n: Int) = synchronized(lock) {
        var off = 0
        while (off < n) {
            val k = minOf(n - off, RING - ringPos)
            System.arraycopy(b, off, ring, ringPos, k)
            ringPos = (ringPos + k) % RING; off += k
        }
        ringFilled = minOf(RING, ringFilled + n)
        if (recording) {
            if (rec.size() < MAX_REC) rec.write(b, 0, n) else main { stopRecording(appCtx ?: return@main) }
        }
    }

    private fun recent(): ByteArray = synchronized(lock) {
        val out = ByteArray(ringFilled)
        val start = (ringPos - ringFilled + RING) % RING
        val first = minOf(ringFilled, RING - start)
        System.arraycopy(ring, start, out, 0, first)
        if (first < ringFilled) System.arraycopy(ring, 0, out, first, ringFilled - first)
        out
    }

    @Volatile private var appCtx: Context? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private fun main(f: () -> Unit) { scope.launch { f() } }
    private fun toast(c: Context, s: String) = Toast.makeText(c, s, Toast.LENGTH_SHORT).show()

    /** 방금 들은 최근 15초 가져오기 */
    fun grabRecent(context: Context) {
        appCtx = context.applicationContext
        if (recording) { stopRecording(context); return }
        val pcm = recent()
        if (pcm.size < BYTES_PER_SEC / 2) { toast(context, "아직 들은 소리가 없습니다"); return }
        process(context, pcm)
    }

    fun toggleRecording(context: Context) {
        appCtx = context.applicationContext
        if (recording) { stopRecording(context); return }
        synchronized(lock) { rec.reset(); recording = true }
        toast(context, "녹음을 시작했습니다. 끝나면 [■ 녹음 끝]을 누르세요")
        onStateChanged?.invoke()
    }

    private fun stopRecording(context: Context) {
        if (!recording) return
        val pcm = synchronized(lock) { recording = false; rec.toByteArray().also { rec.reset() } }
        onStateChanged?.invoke()
        if (pcm.size < BYTES_PER_SEC / 2) { toast(context, "녹음된 소리가 너무 짧습니다"); return }
        process(context, pcm)
    }

    private fun process(context: Context, pcm: ByteArray) {
        if (busy) { toast(context, "앞의 소리를 글자로 바꾸는 중입니다"); return }
        val app = context.applicationContext
        val their = Lang.find(AppSettings.smartTheirLangId)
        val my = Lang.find(AppSettings.smartMyLangId)
        busy = true; onStateChanged?.invoke()
        toast(app, "가져오는 중…")
        scope.launch {
            val text = try { transcribe(app, pcm, their) } catch (e: Throwable) { null }
            busy = false
            when {
                text == null -> toast(app, "${their.name} 내부 소리 인식을 쓸 수 없습니다 (설정 → 오프라인 데이터)")
                text.isBlank() -> toast(app, "말소리를 알아듣지 못했습니다")
                else -> {
                    lastText = text
                    doneCount++
                    SmartTalkModel.load(app)
                    SmartTalkModel.addFromClip(text, their, my)
                    toast(app, "Smart Talk에 추가했습니다")
                }
            }
            onStateChanged?.invoke()
        }
    }

    /** 잘라 온 소리를 글자로: ML Kit 기기 안 인식 → Vosk. 둘 다 안 되면 null */
    private suspend fun transcribe(context: Context, pcm: ByteArray, lang: Lang): String? {
        val makers: List<() -> Hearing> = listOf({ MlKitPcmHearing() }, { VoskPcmHearing(context) })
        for (make in makers) {
            val h = make()
            val ok = try { h.prepare(lang) } catch (e: Throwable) { false }
            if (!ok) { h.stop(); continue }
            val finals = mutableListOf<String>()
            var partial = ""
            var failed = false
            h.onPartial = { partial = it }
            h.onFinal = { finals.add(it); partial = "" }
            h.onFail = { failed = true }
            h.start()
            val sink = InternalAudio.sink
            try {
                withContext(Dispatchers.IO) {
                    val chunk = 3200
                    var off = 0
                    // 실제보다 4배쯤 빠르게 흘려보냄
                    while (off < pcm.size && !failed) {
                        val n = minOf(chunk, pcm.size - off)
                        sink?.invoke(pcm.copyOfRange(off, off + n), n)
                        off += n; delay(25)
                    }
                    // 끝에 조용한 소리를 붙여 마지막 문장을 마무리
                    val silence = ByteArray(chunk)
                    repeat(15) { sink?.invoke(silence, chunk); delay(25) }
                }
                // 마지막 결과 기다리기
                var waited = 0
                while (partial.isNotBlank() && waited < 3000 && !failed) { delay(100); waited += 100 }
            } finally { h.stop() }
            if (failed && finals.isEmpty() && partial.isBlank()) continue
            val all = (finals + listOfNotNull(partial.ifBlank { null }))
            return all.joinToString(if (lang.isCjk) "" else " ").trim()
        }
        return null
    }
}
