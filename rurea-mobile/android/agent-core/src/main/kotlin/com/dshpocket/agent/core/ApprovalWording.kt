package com.dshpocket.agent.core

import java.text.Normalizer

/**
 * What an approval card says. The safety policy explains itself to the model in English; every card the user
 * sees (in the chat and floating over other apps) takes its Chinese from here.
 */
object ApprovalWording {
    private const val GENERIC_REASON = "这一步需要你确认后才会执行"
    private val chinese = Regex("[\\u4e00-\\u9fff]")

    private val reasons = mapOf(
        "outward or high-risk action requires user approval" to "这一步会对外发送内容或风险较高",
        "outward-sending or destructive action requires user approval" to "这一步会对外发送内容，或造成难以撤销的改动",
        "making workspace content available outside Rurea requires user approval" to
            "内容将离开 Rurea，其他应用可以看到",
        "WeChat sending requires approval unless the file and sole File Transfer recipient are verified" to
            "即将在微信中发送，请核对文件和收件人",
        "tap target or screen requires user approval" to "无法确认这个按钮或页面是否安全",
        "tap action requires user approval" to "将点击屏幕上的按钮",
        "tap would check or switch an option" to "这一下会勾选或切换一个选项",
        "tap needs a verified accessibility click target" to "无法确认点到的是不是这个按钮",
        "coordinate tap on visual/canvas screen requires user approval" to "将按坐标点击，请核对点的位置",
        "touch gesture requires user approval" to "将在屏幕上执行手势",
        "text input requires user approval" to "将在应用里输入文字",
        "unknown key requires approval" to "将按下一个不常用的按键",
        "opening an app shortcut requires user approval" to "将打开应用内的快捷入口",
        "sensitive or invalid package requires approval" to "将打开敏感或无法识别的应用",
        "opening external link requires user approval" to "将在其他应用中打开链接",
        "workspace write requires user approval" to "将写入工作区文件",
        "writing clipboard requires user approval" to "将替换手机剪贴板里的内容",
        "scheduling a phone reminder requires user approval" to "将添加一条定时提醒",
        "changing a schedule requires user approval" to "将改动定时任务",
        "saving phone memory requires user approval" to "将保存到长期记忆",
    )

    private val labels = mapOf(
        "package" to "应用包名",
        "packageName" to "应用包名",
        "app" to "目标应用",
        "nodeId" to "目标元素",
        "element" to "目标元素",
        "x" to "横坐标 X",
        "y" to "纵坐标 Y",
        "width" to "参考宽度",
        "height" to "参考高度",
        "text" to "输入内容",
        "submit" to "打完之后",
        "direction" to "滚动方向",
        "key" to "按键",
        "path" to "文件路径",
        "pages" to "页码范围",
        "file" to "文件路径",
        "content" to "写入内容",
        "reason" to "说明",
        "query" to "筛选关键词",
        "command" to "执行命令",
        "timeoutMs" to "超时上限(ms)",
        "networkAllowed" to "允许联网",
        "cwd" to "工作目录",
        "repo" to "代码仓库",
        "branch" to "分支",
        "url" to "目标地址",
        "delaySeconds" to "倒计时(秒)",
        "title" to "标题",
        "body" to "内容",
        "subject" to "主题",
        "value" to "记忆内容",
        "kind" to "分类",
        "pinned" to "置顶",
        "freshness" to "时效范围",
        "count" to "结果条数",
        "maxChars" to "最大字数",
        "miniappId" to "小工具编号",
        "name" to "名称",
        "description" to "说明",
        "icon" to "图标",
        "html" to "页面内容",
        "permissions" to "申请的权限",
        "note" to "改动说明",
        "edits" to "改动内容",
        "find" to "查找内容",
        "offset" to "起始位置",
        "version" to "版本",
        "op" to "写入方式",
        "valueJson" to "数据内容",
        "attachmentPath" to "图片",
        "iconAttachment" to "图标图片",
        "id" to "编号",
        "shortcutId" to "快捷方式编号",
        "workspacePath" to "文件路径",
        "fileName" to "文件名",
        "target" to "目标",
        "targetPackage" to "应用包名",
        "goal" to "任务目标",
        "instruction" to "任务内容",
        "schedule" to "时间安排",
        "time" to "时间",
        "at" to "时间",
        "start" to "开始",
        "end" to "结束",
        "weekdays" to "星期",
        "steps" to "步骤",
        "route" to "路线",
        "tool" to "工具",
        "arguments" to "工具参数",
        "slides" to "幻灯片内容",
        "sheets" to "表格内容",
        "rows" to "表格内容",
        "blocks" to "文档内容",
        "format" to "格式",
        "summary" to "摘要",
        "level" to "级别",
        "condition" to "条件",
    )

    /** Arguments that hold the package of an app on this phone. */
    private val appArguments = setOf("package", "packageName", "targetPackage")
    private const val MAX_APP_NAME = 40

    fun namesApp(toolName: String, arguments: Map<String, Any?>): Boolean =
        !toolName.startsWith("mcp__") && arguments.keys.any { it in appArguments }

    /**
     * The names of the apps in [arguments], by argument: "设置" says more than "com.android.settings". Any app can
     * give itself any name, so one that another app of the [launcher] has too keeps its package beside it. An app
     * nobody knows is left out, and the card shows the package.
     */
    fun apps(toolName: String, arguments: Map<String, Any?>, launcher: List<AppCatalog.InstalledApp>, label: (String) -> String?): Map<String, String> = buildMap {
        if (!namesApp(toolName, arguments)) return@buildMap
        for ((argument, value) in arguments) {
            val id = (value as? String)?.trim().orEmpty()
            if (argument !in appArguments || id.isEmpty()) continue
            val name = ApprovalTarget.tidy(launcher.firstOrNull { it.packageName == id }?.label ?: label(id).orEmpty())
            if (name.isEmpty() || name == id) continue
            val taken = launcher.any { it.packageName != id && sameName(it.label, name) }
            put(argument, ApprovalTarget.cut(name, MAX_APP_NAME) + if (taken) "（$id）" else "")
        }
    }

    private fun sameName(a: String, b: String): Boolean {
        fun plain(name: String) = Normalizer.normalize(ApprovalTarget.tidy(name), Normalizer.Form.NFKC).lowercase().filterNot(Char::isWhitespace)
        return plain(a) == plain(b)
    }

    const val AFTERWARDS = "打完之后"
    const val PRESSES_ENTER = "按回车，文字马上交出去；在聊天里就是发送"
    /** Said instead of the words when there are none. */
    const val NO_WORDS = "没有读到文字，请看一眼屏幕再决定"
    const val NAMELESS_FIELD = "一个没有名字的输入框"
    /** These only say where it is, which [ApprovalTarget] says in words. */
    private val pointing = setOf("element", "nodeId", "x", "y", "width", "height", "requireApproval")

    /** One line of a card. [ours] is false for words from elsewhere, such as a button's: they are never translated. */
    data class Row(val label: String, val value: String, val ours: Boolean = false)

    fun reminder(minutes: Int): String = when {
        minutes <= 0 -> "开始时提醒"
        minutes % 1440 == 0 -> "提前 ${minutes / 1440} 天"
        minutes % 60 == 0 -> "提前 ${minutes / 60} 小时"
        else -> "提前 $minutes 分钟"
    }

    /** What the app read about the target comes first, then what the model wants to do with it. */
    fun rows(toolName: String, arguments: Map<String, Any?>, target: ApprovalTarget): List<Row> = buildList {
        if (target.gesture.isNotEmpty()) {
            add(Row("手势", target.gesture, ours = true))
            if (target.words.isNotEmpty()) add(Row("从这里开始", target.words))
            if (target.place.isNotEmpty()) add(Row("屏幕位置", target.place, ours = true))
            if (target.app.isNotEmpty()) add(Row("所在应用", target.app))
            return@buildList
        }
        val name = if (toolName == "phone_type") "输入到" else "要点的是"
        if (target.typed.isNotEmpty()) {
            add(Row(name, NAMELESS_FIELD, ours = true))
            add(Row("框里已经写着", target.typed))
        } else add(if (target.words.isEmpty()) Row(name, NO_WORDS, ours = true) else Row(if (target.pictured) "图上写着" else name, target.words))
        if (target.beside.isNotEmpty()) add(Row("旁边写着", target.beside))
        if (target.place.isNotEmpty()) add(Row("屏幕位置", target.place, ours = true))
        for ((argument, value) in arguments) {
            val text = value?.toString()?.trim().orEmpty()
            if (argument == "submit") { if (value == true) add(Row(AFTERWARDS, PRESSES_ENTER, ours = true)) }
            else if (argument !in pointing && text.isNotEmpty()) add(Row(if (argument == "reason") "模型的说法" else label(toolName, argument) ?: argument, text))
        }
        if (target.app.isNotEmpty()) add(Row("所在应用", target.app))
    }

    fun reason(policyReason: String?): String {
        val text = policyReason?.trim().orEmpty()
        return if (text.isEmpty() || chinese.containsMatchIn(text)) text else reasons[text] ?: GENERIC_REASON
    }

    /** Null when the argument has no name of its own worth showing. */
    fun label(toolName: String, argument: String): String? = when {
        argument == "key" && toolName == "memory_save" -> "记忆键"
        argument == "key" && toolName.startsWith("miniapp_") -> "数据项"
        argument == "query" && toolName == "web_search" -> "搜索词"
        else -> labels[argument]
    }

    /** [apps]: what [apps] found. These arguments show a name and are not called "应用包名" any more. */
    fun labels(toolName: String, arguments: Map<String, Any?>, apps: Map<String, String> = emptyMap()): Map<String, String> =
        arguments.keys.mapNotNull { name -> (if (name in apps) labels["app"] else label(toolName, name))?.let { name to it } }.toMap()

    /** The arguments as short readable lines. An unknown one keeps its raw name: nothing is approved unseen. */
    fun lines(toolName: String, arguments: Map<String, Any?>, limit: Int = 3, maxLength: Int = 90, apps: Map<String, String> = emptyMap()): List<String> {
        val labels = labels(toolName, arguments, apps)
        val shown = arguments.entries.sortedBy { it.key !in labels }.mapNotNull { (name, value) ->
            val text = if (name == "submit") PRESSES_ENTER.takeIf { value == true }.orEmpty() else (apps[name] ?: value?.toString()).orEmpty().trim()
            if (text.isEmpty()) null else {
                "${labels[name] ?: name}：" + if (text.length > maxLength) text.take(maxLength) + "…" else text
            }
        }
        return if (shown.size <= limit) shown else shown.take(limit) + "还有 ${shown.size - limit} 项，打开 Rurea 查看"
    }
}
