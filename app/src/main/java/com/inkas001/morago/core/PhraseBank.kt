package com.inkas001.morago.core

/**
 * 미리 만든 답변 모음 (오프라인 · 즉시).
 * 상대가 한 말을 간단한 규칙으로 보고 상황(질문/인사/감사/사과/그 밖)을 고른 뒤 4개를 보여 줌.
 * 한국어 뜻과 한글 발음은 미리 넣어 둠.
 */
object PhraseBank {
    enum class Situation { QUESTION, GREETING, THANKS, APOLOGY, OTHER }

    private fun p(text: String, meaning: String, reading: String) = SmartReply(text, meaning, reading)

    private val bank: Map<String, Map<Situation, List<SmartReply>>> = mapOf(
        "ja" to mapOf(
            Situation.QUESTION to listOf(
                p("はい、そうです。", "네, 그래요.", "하이, 소오데스."),
                p("いいえ、違います。", "아니요, 아니에요.", "이이에, 치가이마스."),
                p("ちょっと分かりません。", "잘 모르겠어요.", "춋토 와카리마셍."),
                p("もう一度お願いします。", "한 번 더 말해 주세요.", "모오 이치도 오네가이시마스."),
                p("少し考えさせてください。", "조금 생각해 볼게요.", "스코시 캉가에사세테 쿠다사이."),
                p("いいと思います。", "좋다고 생각해요.", "이이토 오모이마스."),
            ),
            Situation.GREETING to listOf(
                p("こんにちは！", "안녕하세요!", "콘니치와!"),
                p("はじめまして、よろしくお願いします。", "처음 뵙겠습니다, 잘 부탁드려요.", "하지메마시테, 요로시쿠 오네가이시마스."),
                p("お会いできて嬉しいです。", "만나서 반가워요.", "오아이데키테 우레시이데스."),
                p("お元気ですか？", "잘 지내세요?", "오겡키데스카?"),
            ),
            Situation.THANKS to listOf(
                p("どういたしまして。", "천만에요.", "도오이타시마시테."),
                p("こちらこそ、ありがとうございます。", "저야말로 감사해요.", "코치라코소, 아리가토오 고자이마스."),
                p("いえいえ、大丈夫です。", "아니에요, 괜찮아요.", "이에이에, 다이죠오부데스."),
                p("お役に立ててよかったです。", "도움이 돼서 다행이에요.", "오야쿠니 타테테 요캇타데스."),
            ),
            Situation.APOLOGY to listOf(
                p("大丈夫ですよ。", "괜찮아요.", "다이죠오부데스요."),
                p("気にしないでください。", "신경 쓰지 마세요.", "키니 시나이데 쿠다사이."),
                p("全然問題ないです。", "전혀 문제없어요.", "젠젠 몬다이 나이데스."),
                p("こちらこそすみません。", "저야말로 죄송해요.", "코치라코소 스미마셍."),
            ),
            Situation.OTHER to listOf(
                p("そうですね。", "그렇네요.", "소오데스네."),
                p("本当ですか？", "정말요?", "혼토오데스카?"),
                p("いいですね！", "좋네요!", "이이데스네!"),
                p("なるほど。", "그렇군요.", "나루호도."),
                p("すごいですね！", "대단하네요!", "스고이데스네!"),
                p("もう少し詳しく教えてください。", "조금 더 자세히 알려 주세요.", "모오 스코시 쿠와시쿠 오시에테 쿠다사이."),
            ),
        ),
        "en" to mapOf(
            Situation.QUESTION to listOf(
                p("Yes, that's right.", "네, 맞아요.", "예스, 댓츠 라잇."),
                p("No, I don't think so.", "아니요, 그렇지 않은 것 같아요.", "노, 아이 돈트 띵크 쏘."),
                p("I'm not sure.", "잘 모르겠어요.", "아임 낫 슈어."),
                p("Could you say that again?", "다시 말해 주시겠어요?", "쿠쥬 세이 댓 어겐?"),
                p("Let me think about it.", "생각해 볼게요.", "렛 미 띵크 어바웃 잇."),
                p("Sounds good to me.", "좋은 것 같아요.", "사운즈 굿 투 미."),
            ),
            Situation.GREETING to listOf(
                p("Hello! Nice to meet you.", "안녕하세요! 만나서 반가워요.", "헬로! 나이스 투 밋 유."),
                p("Hi, how are you?", "안녕하세요, 잘 지내세요?", "하이, 하우 아 유?"),
                p("Good to see you.", "만나서 좋네요.", "굿 투 씨 유."),
                p("I'm doing well, thanks.", "잘 지내요, 고마워요.", "아임 두잉 웰, 땡스."),
            ),
            Situation.THANKS to listOf(
                p("You're welcome.", "천만에요.", "유어 웰컴."),
                p("No problem.", "별말씀을요.", "노 프라블럼."),
                p("My pleasure.", "도움이 돼서 기뻐요.", "마이 플레져."),
                p("Thank you, too.", "저도 고마워요.", "땡큐, 투."),
            ),
            Situation.APOLOGY to listOf(
                p("That's okay.", "괜찮아요.", "댓츠 오케이."),
                p("Don't worry about it.", "걱정하지 마세요.", "돈트 워리 어바웃 잇."),
                p("No worries at all.", "전혀 괜찮아요.", "노 워리즈 앳 올."),
                p("It's not a problem.", "문제없어요.", "잇츠 낫 어 프라블럼."),
            ),
            Situation.OTHER to listOf(
                p("I see.", "그렇군요.", "아이 씨."),
                p("Really?", "정말요?", "리얼리?"),
                p("That's great!", "멋지네요!", "댓츠 그레잇!"),
                p("I agree.", "동의해요.", "아이 어그리."),
                p("That sounds interesting.", "흥미롭네요.", "댓 사운즈 인터레스팅."),
                p("Could you tell me more?", "더 말해 줄래요?", "쿠쥬 텔 미 모어?"),
            ),
        ),
        "zh" to mapOf(
            Situation.QUESTION to listOf(
                p("是的，没错。", "네, 맞아요.", "스더, 메이춰."),
                p("不是的。", "아니에요.", "부스더."),
                p("我不太清楚。", "잘 모르겠어요.", "워 부타이 칭추."),
                p("请再说一遍。", "다시 한 번 말해 주세요.", "칭 짜이 숴 이볜."),
                p("让我想一想。", "생각 좀 해 볼게요.", "랑 워 샹이샹."),
                p("我觉得可以。", "괜찮은 것 같아요.", "워 쥐에더 커이."),
            ),
            Situation.GREETING to listOf(
                p("你好！", "안녕하세요!", "니하오!"),
                p("很高兴认识你。", "만나서 반가워요.", "헌 까오싱 런스 니."),
                p("你好吗？", "잘 지내세요?", "니 하오 마?"),
                p("我很好，谢谢。", "잘 지내요, 고마워요.", "워 헌 하오, 셰셰."),
            ),
            Situation.THANKS to listOf(
                p("不客气。", "천만에요.", "부 커치."),
                p("没关系，应该的。", "별말씀을요, 당연한 거예요.", "메이관시, 잉가이더."),
                p("不用谢。", "고마워할 필요 없어요.", "부융 셰."),
                p("也谢谢你。", "저도 고마워요.", "예 셰셰 니."),
            ),
            Situation.APOLOGY to listOf(
                p("没关系。", "괜찮아요.", "메이관시."),
                p("别担心。", "걱정 마세요.", "볘 단신."),
                p("没问题。", "문제없어요.", "메이 원티."),
                p("不要紧。", "괜찮아요.", "부야오진."),
            ),
            Situation.OTHER to listOf(
                p("是啊。", "그렇네요.", "스아."),
                p("真的吗？", "정말요?", "전더 마?"),
                p("太好了！", "정말 잘됐네요!", "타이 하오 러!"),
                p("原来如此。", "그렇군요.", "위안라이 루츠."),
                p("好厉害！", "대단해요!", "하오 리하이!"),
                p("能再详细说说吗？", "좀 더 자세히 말해 줄래요?", "넝 짜이 샹시 숴숴 마?"),
            ),
        ),
        // 그 밖의 언어: 기본 표현만
        "es" to mapOf(Situation.OTHER to listOf(
            p("Sí, claro.", "네, 물론이죠.", "시, 클라로."), p("¿De verdad?", "정말요?", "데 베르닫?"),
            p("¡Qué bien!", "좋네요!", "케 비엔!"), p("Gracias.", "고마워요.", "그라시아스."))),
        "fr" to mapOf(Situation.OTHER to listOf(
            p("Oui, bien sûr.", "네, 물론이죠.", "위, 비앙 쉬르."), p("Vraiment ?", "정말요?", "브레망?"),
            p("C'est super !", "멋지네요!", "쎄 쉬페르!"), p("Merci.", "고마워요.", "메르시."))),
        "de" to mapOf(Situation.OTHER to listOf(
            p("Ja, genau.", "네, 맞아요.", "야, 게나우."), p("Wirklich?", "정말요?", "비르클리히?"),
            p("Das ist toll!", "멋지네요!", "다스 이스트 톨!"), p("Danke.", "고마워요.", "당케."))),
        "vi" to mapOf(Situation.OTHER to listOf(
            p("Vâng, đúng rồi.", "네, 맞아요.", "벙, 둥 조이."), p("Thật không?", "정말요?", "텃 콩?"),
            p("Tuyệt quá!", "정말 좋네요!", "뚜옛 꽈!"), p("Cảm ơn.", "고마워요.", "깜 언."))),
        "th" to mapOf(Situation.OTHER to listOf(
            p("ใช่ครับ", "네, 맞아요.", "차이 크랍"), p("จริงเหรอ", "정말요?", "찡 르어?"),
            p("ดีมากเลย", "아주 좋네요!", "디 막 러이"), p("ขอบคุณครับ", "고마워요.", "컵쿤 크랍"))),
    )

    private val thanks = listOf("ありがと", "thank", "谢谢", "多谢", "감사", "고마", "gracias", "merci", "danke", "cảm ơn", "ขอบคุณ")
    private val apology = listOf("すみません", "ごめん", "申し訳", "sorry", "excuse me", "对不起", "不好意思", "미안", "죄송",
        "perdón", "lo siento", "pardon", "désolé", "entschuldigung", "xin lỗi", "ขอโทษ")
    private val greeting = listOf("こんにちは", "はじめまして", "おはよう", "こんばんは", "hello", "good morning", "nice to meet",
        "你好", "您好", "早上好", "안녕", "처음 뵙", "반갑", "hola", "buenos", "bonjour", "salut", "hallo", "guten tag", "xin chào", "สวัสดี")
    private val questionWords = listOf("何", "どう", "どこ", "いつ", "なぜ", "誰", "いくら", "どれ",
        "what", "where", "when", "why", "how", "who", "which",
        "什么", "哪", "怎么", "几", "多少", "谁", "为什么",
        "뭐", "무엇", "어디", "언제", "왜", "어떻게", "누구", "몇", "얼마", "qué", "dónde", "cuándo", "pourquoi", "comment", "warum", "wie")
    private val questionEnds = listOf("?", "？", "か", "かな", "の", "吗", "呢", "까", "나요", "니", "가요", "죠")
    private val englishStarts = listOf("do ", "does ", "did ", "are ", "is ", "can ", "could ", "will ", "would ", "have ", "should ")

    fun situation(heard: String): Situation {
        val t = heard.trim().lowercase()
        val core = t.trimEnd('.', '。', '!', '！', ' ')
        return when {
            thanks.any { it in t } -> Situation.THANKS
            apology.any { it in t } -> Situation.APOLOGY
            greeting.any { it in t } || t.startsWith("hi ") || t == "hi" -> Situation.GREETING
            questionEnds.any { core.endsWith(it) } || questionWords.any { it in t } || englishStarts.any { t.startsWith(it) } ->
                Situation.QUESTION
            else -> Situation.OTHER
        }
    }

    /** 기본 답변 4개 (그 언어 표현이 없으면 빈 목록). 뜻은 한국어로 들어 있음 */
    fun replies(heard: String, replyLang: Lang): List<SmartReply> {
        if (replyLang.id == "zh-Hant") {
            // 번체: 간체 표현을 번체로 바꿔서
            return replies(heard, Lang.find("zh")).map { it.copy(text = ChineseScript.toHant(it.text)) }
        }
        val byLang = bank[replyLang.id] ?: return emptyList()
        val list = byLang[situation(heard)] ?: byLang[Situation.OTHER] ?: return emptyList()
        if (list.size <= 4) return list
        // 같은 말이 매번 나오지 않게 들은 말에 따라 시작 위치를 바꿈 (첫 줄은 그대로)
        val rest = list.drop(1)
        val start = (heard.hashCode() and 0x7fffffff) % rest.size
        return listOf(list[0]) + (0 until 3).map { rest[(start + it) % rest.size] }
    }
}
