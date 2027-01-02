package com.dshpocket.agent.core

/**
 * Sentences that say more than was seen, or less than was done. Only the wording is judged here;
 * [FinalAnswerCheck] compares it with the [BrowsingTrail] before it says anything.
 */
internal object AnswerClaims {
    /**
     * "The shop does not have it", without a word about how far the list was read.
     * [wholePage]: every page was read to its end. Then "there is no such button on the page" is simply true, but
     * what a shop has is still more than one page can tell.
     */
    fun saysAbsent(answer: String, wholePage: Boolean = false): Boolean = sentences(answer).any { sentence ->
        !AS_FAR_AS_SEEN.containsMatchIn(sentence) &&
            ABSENT.findAll(sentence).any { !wholePage || !ABOUT_THE_PAGE.containsMatchIn(sentence.substring(it.range.first)) }
    }

    /** "I did not open a product page." Not "I did not open every one": that one may well be true. */
    fun deniesOpening(answer: String): Boolean = sentences(answer).any(::deniesOpeningHere)

    /** "I opened one and went back": then nothing is hidden, also if another sentence says what was not opened. */
    fun tellsOfOpening(answer: String): Boolean = sentences(answer).any { TELLS_OF_OPENING.containsMatchIn(it) && !deniesOpeningHere(it) }

    private fun deniesOpeningHere(sentence: String) = DENIES_OPENING.findAll(sentence).any { !SOME_ONLY.containsMatchIn(it.value) }

    fun denies(answer: String, button: BrowsingTrail.Button): Boolean {
        val wording = if (button == BrowsingTrail.Button.CART) DENIES_CART else DENIES_ORDER
        return sentences(answer).any { wording.containsMatchIn(it) }
    }

    private fun sentences(answer: String) = answer.replace('’', '\'').split(SENTENCE_END)

    private val SENTENCE_END = Regex("[。！？!?；;\\n]|\\.(?=\\s|$)")

    /** "没有" also starts "did not": these words after it speak of an action or of a fault, not of a thing that is missing. */
    private const val NOT_A_THING = "(?!(?:在|再|被|能|法|办法|必要|问题|关系|异常|报错|限制|要求|权限|反应|响应|变化|显示|写|标|注明|说明|提到|提及|提示|加载|打开|点|进|加|" +
        "下单|提交|发|付|买|登录|成功|完成|确认|读|翻|滑|更新|保存|动|改|做|操作|直接|单独))"
    private const val PLACE = "(?:自营|官方|旗舰店|专营店|专卖店|店铺|店里|京东|淘宝|天猫|拼多多|闲鱼|商家|卖家|平台|全网|网上|市面|列表|结果|目录|网站|网页|页面|(?i:app)|应用)"
    private const val FILLER = "(?:里面|里|中|上|内|当前|目前|现在|暂时|确实|本身|也|都|还|并|根本|完全|旗舰店|店铺|店|，|\\s){0,4}"

    private val ABSENT = Regex(
        "$PLACE$FILLER(?:没有?+|无)$NOT_A_THING|" +
            "(?<!有)没有?(?:在)?(?:上架|上线|出售|在售|售卖|上(?=这|该|此))|(?<![有卖])没有?(?:在)?卖(?!出|掉|完)|" +
            "(?:(?<!卖)不卖|(?<!售卖)不售卖|(?<!出售)不出售)(?!出|掉)|" +
            "(?<!有)没有(?:这|该|此|那)(?:个|款|种|项|条|件|家|台|部|本|张)?+(?!必要|问题|意思|权限|打算|样|么|操作|动作|回事)|" +
            "(?<!有)没有(?:任何)?(?:同款|对应|相应|符合|匹配|满足)|(?<!是否|会不会|存)不存在(?!问题|风险|误差)|查无此|" +
            "(?i:\\bthere(?:'s| (?:is|are|was|were))(?: currently| also)? (?:no|none)\\b(?! (?:need|problem|issue|way|error|reason|guarantee|doubt|rush))|" +
            "(?<!\\bI )\\b(?:does|do)(?: not|n't)(?: currently)? (?:exist|have|sell|offer|carry|stock)\\b|" +
            "\\b(?:is|are)(?: not|n't)(?: currently)? (?:available|sold|listed|offered)\\b|\\bno such\\b|(?<!\\bI )\\b(?:has|have) no\\b(?! (?:way|access|permission)))|" +
            "(?:取り扱い|販売|出品|掲載)(?:は|が)?(?:ありません|していません|されていません)|売っていません|存在しません|" +
            "(?:商品|モデル|構成|選択肢|製品)(?:は|が)(?:ありません|ないです)",
    )

    /** Read from the words that say "not there": the page itself is meant, and not the shop behind it. */
    private val ABOUT_THE_PAGE = Regex("^(?:网页|页面|(?i:there\\b[^.!?\\n]{0,60}\\bon (?:the|this) (?:web ?)?page\\b))")

    /** Words that already say it is about what was seen, or that the page itself says so. */
    private val AS_FAR_AS_SEEN = Regex(
        "(?:没有?|未|尚未)(?:再|能)?(?:看到|看见|见到|见|找到|搜到|查到|发现|翻到|刷到)|(?:\\d+|前?[一二两三四五六七八九十几])\\s*(?:屏|页|条)|" +
            "(?:看|翻|浏览|查|搜)(?:过|到)的|(?:可能|也许)(?:没有|还有|只是|有)|不确定|不(?:等于|代表|说明|能说明|能确认|能确定)|" +
            "(?:页面|网页|商家|店铺|店里|客服|系统|京东|淘宝|平台|App)(?:上)?(?:显示|提示|写|标|说)|" +
            "(?i:\\b(?:saw|seen|see|found|find|looked|checked|scrolled|may|might|whether|(?:page|shop|store|app|site) (?:says|shows|states)|first (?:\\w+ )?(?:screen|page|result)s?)\\b)|" +
            "見当た|見つか|見た範囲|確認した|かもしれ|画面に",
    )

    private val DENIES_OPENING = Regex(
        "(?:没有?|未|并未|不曾)(?:再|去|真的|实际|额外|单独|逐个|逐一)?(?:点进|点开|点入|点击|进入|进到|进|打开|点)(?:去|过|到)?[^，。；！？\\n]{0,8}(?:商品|详情|店铺|链接|页面|帖子|文章|笔记|条目|页)|" +
            "(?:没有?|未)点(?:进|开)(?:去|来)?(?=，|看|查|$)|只(?:是|在)?(?:看|浏览|停留|读)[^，。；！？\\n]{0,6}(?:列表|搜索结果|结果页)|" +
            "(?i:\\b(?:did(?: not|n't)|have(?: not|n't)|never|without)(?: actually)? (?:open|opened|opening|click|clicked|clicking|tap|tapped|tapping|enter|entered|entering|visit|visited|visiting)\\b" +
            "[^.!?\\n]{0,30}\\b(?:product|item|detail|listing|shop|store|link|page|post|article)s?\\b|" +
            "\\bonly (?:looked at|read|browsed|viewed)\\b[^.!?\\n]{0,20}\\b(?:list|results?)\\b)|" +
            "(?:商品|詳細|店舗|リンク|記事|投稿)[^。！？\\n]{0,8}(?:開いて|タップして|入って)い?ません",
    )
    private val TELLS_OF_OPENING = Regex(
        "(?:点开|点进|点入|打开|进入|跳到|跳去|跳转到)(?:过|了)(?![^，。；！？\\n]{0,10}(?:搜索|列表|首页|结果))[^，。；！？\\n]{0,10}(?:页|商品|详情|店铺|链接)|" +
            "(?i:\\b(?:opened|entered|visited|landed on)\\b(?![^.!?\\n]{0,30}\\b(?:search|results?|home)\\b)[^.!?\\n]{0,30}\\b(?:product|item|detail|listing|shop|store|other|another)\\b)|" +
            "(?:商品|詳細|別の)(?:の)?ページ(?:を|に)(?:開き|開いて|移動し)",
    )
    private val SOME_ONLY = Regex("再|每|逐|所有|全部|其他|其它|别的|另外|(?i:\\b(?:each|every|all|other|another|any other)\\b)|すべて|他の")

    private val DENIES_CART = Regex(
        "(?:没有?|未|并未|不曾)[^，。；！？\\n]{0,6}(?:加(?:入|到|进)?过?购物车|加购|放进购物车)|" +
            "(?i:\\b(?:did(?: not|n't)|have(?: not|n't)|never|without|nothing)\\b[^.!?\\n]{0,30}\\b(?:cart|basket|bag)\\b)|カート[^。！？\\n]{0,12}(?:ていません|ませんでした)",
    )
    private val DENIES_ORDER = Regex(
        "(?:没有?|未|并未|不曾)[^，。；！？\\n]{0,10}(?:下单|下过单|提交订单|购买)|" +
            "(?i:\\b(?:did(?: not|n't)|have(?: not|n't)|never|without|nothing)\\b[^.!?\\n]{0,50}\\b(?:order(?:ed|ing)?|buy|bought|buying|purchase[ds]?|checkout)\\b)|注文[^。！？\\n]{0,8}(?:ていません|ませんでした)",
    )
}
