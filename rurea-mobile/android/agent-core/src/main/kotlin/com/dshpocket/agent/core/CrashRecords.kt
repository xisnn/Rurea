package com.dshpocket.agent.core

import kotlinx.serialization.json.*
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap

/**
 * 只存本机的崩溃记录。
 *
 * 异常消息里什么都可能有：模型回包、聊天正文、联系人、请求头。用正则挑出敏感片段再删，总会漏。
 * 所以这里反过来，只写入来自程序本身的信息：异常类型、栈帧位置、组件名和数字。
 * 异常消息原文一律不落盘，认得出的引擎报错换成一句固定说明。
 *
 * [CrashRecord] 的构造函数是 internal，:app 只能走 [CrashRecords] 的工厂方法，绕不开脱敏。
 */
enum class CrashKind(val wire: String) {
    JS("js"),
    RENDER("render"),
    KOTLIN("kotlin"),
    NATIVE_SIGNAL("native_signal"),
    ANR("anr"),
    LOW_MEMORY("low_memory"),
    STARTUP("startup"),
    RESOURCE_LIMIT("resource_limit"),
    KILLED("killed");

    companion object {
        fun fromWire(value: String?): CrashKind? = entries.firstOrNull { it.wire == value }
    }
}

/** 出错那一刻的进程信息，都不含用户数据。 */
data class CrashContext(val pid: Int, val appVersion: String, val foreground: Boolean?)

@ConsistentCopyVisibility
data class CrashRecord internal constructor(
    val time: Long,
    val kind: CrashKind,
    val type: String,
    val hint: String? = null,
    val frames: List<String> = emptyList(),
    val components: List<String> = emptyList(),
    val fatal: Boolean = true,
    val mainThread: Boolean? = null,
    val foreground: Boolean? = null,
    val memoryMb: Int? = null,
    val pid: Int = 0,
    val appVersion: String = "",
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("time", time)
        put("kind", kind.wire)
        put("type", type)
        hint?.let { put("hint", it) }
        putJsonArray("frames") { frames.forEach { add(it) } }
        putJsonArray("components") { components.forEach { add(it) } }
        put("fatal", fatal)
        mainThread?.let { put("mainThread", it) }
        foreground?.let { put("foreground", it) }
        memoryMb?.let { put("memoryMb", it) }
        put("pid", pid)
        put("appVersion", appVersion)
    }

    companion object {
        internal fun fromJson(json: JsonObject): CrashRecord? {
            val kind = CrashKind.fromWire(json["kind"]?.jsonPrimitive?.contentOrNull) ?: return null
            fun strings(key: String) = json[key]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
            return CrashRecord(
                time = json["time"]?.jsonPrimitive?.longOrNull ?: return null,
                kind = kind,
                type = json["type"]?.jsonPrimitive?.contentOrNull ?: return null,
                hint = json["hint"]?.jsonPrimitive?.contentOrNull,
                frames = strings("frames"),
                components = strings("components"),
                fatal = json["fatal"]?.jsonPrimitive?.booleanOrNull ?: true,
                mainThread = json["mainThread"]?.jsonPrimitive?.booleanOrNull,
                foreground = json["foreground"]?.jsonPrimitive?.booleanOrNull,
                memoryMb = json["memoryMb"]?.jsonPrimitive?.intOrNull,
                pid = json["pid"]?.jsonPrimitive?.intOrNull ?: 0,
                appVersion = json["appVersion"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            )
        }
    }
}

object CrashRecords {
    private const val REACT_JS_EXCEPTION = "com.facebook.react.common.JavascriptException"

    fun fromJs(
        name: String?,
        message: String?,
        stack: String?,
        componentStack: String?,
        fatal: Boolean,
        context: CrashContext,
        now: Long,
    ): CrashRecord = CrashRecord(
        time = now,
        kind = if (componentStack == null) CrashKind.JS else CrashKind.RENDER,
        type = CrashRedactor.jsType(name),
        hint = CrashRedactor.hint(message),
        frames = CrashRedactor.jsFrames(stack, message),
        components = CrashRedactor.componentFrames(componentStack),
        fatal = fatal,
        foreground = context.foreground,
        pid = context.pid,
        appVersion = CrashRedactor.version(context.appVersion),
    )

    fun fromThrowable(error: Throwable, mainThread: Boolean, context: CrashContext, now: Long): CrashRecord {
        val js = causes(error).firstOrNull { it.javaClass.name == REACT_JS_EXCEPTION }
        val base = CrashRecord(
            time = now,
            kind = CrashKind.KOTLIN,
            type = CrashRedactor.className(error.javaClass.name),
            hint = CrashRedactor.hint(error.message),
            frames = CrashRedactor.throwableFrames(error),
            mainThread = mainThread,
            foreground = context.foreground,
            pid = context.pid,
            appVersion = CrashRedactor.version(context.appVersion),
        )
        if (js == null) return base
        // RN 把致命 JS 错误包成 JavascriptException 再抛一次，JS 栈在它的消息尾部。
        return base.copy(
            kind = CrashKind.JS,
            type = "JavascriptException",
            hint = CrashRedactor.hint(js.message),
            frames = CrashRedactor.jsFrames(js.message.orEmpty().substringAfterLast(", stack:\n", ""), null),
        )
    }

    /** 致命 JS 错误在 JS 侧已经写过一条，原生侧看到同一个错误时不必再写。 */
    fun isJsCrash(error: Throwable): Boolean = causes(error).any { it.javaClass.name == REACT_JS_EXCEPTION }

    fun fromExit(
        kind: CrashKind,
        status: Int,
        foreground: Boolean,
        memoryKb: Long,
        frames: List<String>,
        pid: Int,
        time: Long,
    ): CrashRecord = CrashRecord(
        time = time,
        kind = kind,
        type = if (kind == CrashKind.NATIVE_SIGNAL && status > 0) "signal $status" else kind.wire,
        frames = frames.take(CrashRedactor.MAX_FRAMES),
        foreground = foreground,
        memoryMb = memoryKb.takeIf { it > 0 }?.let { (it / 1024).toInt() },
        pid = pid,
    )

    internal fun causes(error: Throwable): List<Throwable> {
        val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        return generateSequence(error) { it.cause }.takeWhile { seen.add(it) }.take(4).toList()
    }
}

/** 白名单式脱敏：每个方法只返回固定文案，或能通过代码标识符格式检查的内容。 */
object CrashRedactor {
    const val MAX_FRAMES = 40
    const val MAX_COMPONENTS = 24
    private const val UNKNOWN = "?"

    // Android 的正则引擎里 \w、\d 会匹配中文等 Unicode 字符，JVM 不会。白名单必须写明 ASCII 范围。
    private val jsTypeName = Regex("(?:[A-Z][A-Za-z]{0,48})?(?:Error|Exception|Violation)|Invariant Violation")
    private val symbolName = Regex("""[A-Za-z_$][A-Za-z0-9_$]{0,79}(?:\.[A-Za-z_$][A-Za-z0-9_$]{0,79}){0,5}""")
    private val atLine = Regex("""^\s*(?:at|in) (.{1,200}?)(?: \((.{1,1000})\))?\s*$""")
    private val reactNativeLine = Regex("""^([^@\s]{0,200})@(?:[A-Za-z0-9_-]{1,40}\.js:)?([0-9]{1,9}):([0-9]{1,9})$""")
    private val sourceLocation =
        Regex("""(?:^|[/\\ ])([A-Za-z0-9_.-]{1,80}\.bundle)(?:[?/&]\S*)?:([0-9]{1,9}):([0-9]{1,9})$""")
    private val skippedLine = Regex("""^\s*\.\.\. skipping [0-9]+ frames\s*$""")
    private val dumpFrame = Regex("""^\s+at ([A-Za-z0-9_$.<>/-]{1,240})\(([A-Za-z0-9_$.-]{1,80}(?::[0-9]{1,9})?|Native method|Unknown Source(?::[0-9]{1,9})?)\)\s*$""")
    private val versionName = Regex("""[A-Za-z0-9_.+-]{1,32}""")
    private val unsafeCodeChar = Regex("""[^A-Za-z0-9_$.<>/-]""")

    /** 只存右边的固定说明，绝不拼接消息原文。 */
    private val hints = listOf(
        """Cannot (?:read|set) propert(?:y|ies) .*of (?:undefined|null)""" to "读写了空值的属性",
        """null object reference""" to "使用了空对象",
        """is not a function""" to "调用了不是函数的值",
        """is not iterable|non-iterable""" to "遍历了不可遍历的值",
        """Property '[^']*' doesn't exist|is not defined""" to "使用了未定义的变量",
        """Maximum call stack|stack size \d+""" to "调用层级过深",
        """Maximum update depth""" to "界面更新陷入循环",
        """Rendered (?:more|fewer) hooks|Invalid hook call""" to "界面 Hook 调用顺序有误",
        """not valid as a React child|Element type is invalid""" to "渲染了无效的界面元素",
        """rendered within a <Text>""" to "文字没有放在文本组件里",
        """JSON Parse error|is not valid JSON|Unexpected token""" to "解析数据格式失败",
        """Requiring unknown module|Unable to resolve module""" to "缺少脚本模块",
        """TurboModuleRegistry|Native module .*(?:null|not)""" to "缺少原生模块",
        """Failed to allocate|OutOfMemory|out of memory""" to "内存不足",
        """lateinit property""" to "对象尚未初始化就被使用",
        """out of bounds|Invalid array length""" to "下标或长度越界",
        """did not then call .*startForeground""" to "前台服务未及时启动",
        """Only the original thread|Can't create handler""" to "在错误的线程上操作界面",
        """Permission Denial|requires? .*permission""" to "缺少系统权限",
        """Unable to add window""" to "无法添加窗口",
    ).map { (pattern, text) -> Regex(pattern, RegexOption.IGNORE_CASE) to text }

    fun hint(message: String?): String? {
        val head = message?.take(2_000) ?: return null
        return hints.firstOrNull { (pattern, _) -> pattern.containsMatchIn(head) }?.second
    }

    fun jsType(name: String?): String = name?.takeIf(jsTypeName::matches) ?: "Error"

    fun className(name: String): String = name.replace(unsafeCodeChar, UNKNOWN).take(160)

    fun version(value: String): String = value.takeIf(versionName::matches).orEmpty()

    /**
     * 引擎把栈帧连续排在 stack 末尾，消息排在前面。去掉消息后从末尾往回取，
     * 遇到不像栈帧的行就停，消息正文里仿冒的 "at …" 不会混进来。
     */
    fun jsFrames(stack: String?, message: String?): List<String> {
        if (stack.isNullOrBlank()) return emptyList()
        // 标题行是「错误名: 消息」。只在这个位置去掉消息，避免短消息误切到栈帧里。
        val title = if (message.isNullOrEmpty()) -1 else stack.indexOf(": $message")
        val body = if (title in 0..80) stack.substring(title + 2 + message!!.length) else stack
        return body.trimEnd().lines().asReversed()
            .takeWhile { skippedLine.matches(it) || atLine.matches(it) || reactNativeLine.matches(it) }
            .asReversed()
            .mapNotNull(::jsFrame)
            .take(MAX_FRAMES)
    }

    /** 组件栈由 React 生成，可能只有组件名而没有位置。 */
    fun componentFrames(stack: String?): List<String> = stack.orEmpty().lineSequence()
        .mapNotNull { atLine.matchEntire(it)?.groupValues?.get(1) }
        .mapNotNull(::symbol)
        .take(MAX_COMPONENTS)
        .toList()

    fun throwableFrames(error: Throwable): List<String> = buildList {
        CrashRecords.causes(error).forEachIndexed { depth, cause ->
            if (depth > 0) add("Caused by: ${className(cause.javaClass.name)}")
            cause.stackTrace.take(if (depth == 0) 24 else 12).forEach { frame ->
                val position = when {
                    frame.isNativeMethod -> "native"
                    frame.fileName == null -> UNKNOWN
                    else -> "${className(frame.fileName!!)}:${frame.lineNumber}"
                }
                add("${className("${frame.className}.${frame.methodName}")}($position)")
            }
        }
    }.take(MAX_FRAMES)

    /** ANR 转储含全部线程，线程名里会有请求地址，这里只取主线程的代码位置。 */
    fun mainThreadFrames(trace: Sequence<String>): List<String> = trace.take(20_000)
        .dropWhile { !it.startsWith("\"main\" ") }
        .drop(1)
        .takeWhile { it.isNotBlank() && !it.startsWith("\"") }
        .mapNotNull { dumpFrame.matchEntire(it)?.destructured }
        .map { (method, position) -> "$method($position)" }
        .take(MAX_FRAMES)
        .toList()

    private fun jsFrame(line: String): String? {
        reactNativeLine.matchEntire(line)?.destructured?.let { (name, row, column) ->
            return "${symbol(name) ?: UNKNOWN} ($row:$column)"
        }
        val (rawName, rawPlace) = atLine.matchEntire(line)?.destructured ?: return null
        // 匿名函数没有括号，整段就是位置。
        val place = location(rawPlace.ifEmpty { rawName }) ?: return null
        val name = if (rawPlace.isEmpty()) null else symbol(rawName)
        return "${name ?: UNKNOWN} ($place)"
    }

    private fun location(raw: String): String? {
        if (raw == "native") return raw
        val (file, row, column) = sourceLocation.find(raw)?.destructured ?: return null
        return "${if (looksLikeSecret(file)) UNKNOWN else file}:$row:$column"
    }

    private fun symbol(raw: String): String? = raw.removePrefix("async ").removePrefix("new ")
        .takeIf { symbolName.matches(it) && !looksLikeSecret(it) }

    /** 函数名来自源码，不会是长串字母数字混排；真遇到就当成密钥。 */
    private fun looksLikeSecret(value: String): Boolean =
        value.split('.').any { part -> part.length >= 20 && part.any(Char::isDigit) }
}

/** 把系统给的退出原因归类；返回 null 表示正常退出，不用记。 */
object ExitReasonPolicy {
    // 与 android.app.ApplicationExitInfo 的常量一致。
    const val SIGNALED = 2
    const val LOW_MEMORY = 3
    const val CRASH = 4
    const val CRASH_NATIVE = 5
    const val ANR = 6
    const val INITIALIZATION_FAILURE = 7
    const val EXCESSIVE_RESOURCE_USAGE = 9
    private const val SIGKILL = 9
    private const val IMPORTANCE_CACHED = 400

    fun classify(reason: Int, status: Int, importance: Int, lowMemoryReported: Boolean): CrashKind? = when (reason) {
        ANR -> CrashKind.ANR
        CRASH -> CrashKind.KOTLIN
        CRASH_NATIVE -> CrashKind.NATIVE_SIGNAL
        INITIALIZATION_FAILURE -> CrashKind.STARTUP
        EXCESSIVE_RESOURCE_USAGE -> CrashKind.RESOURCE_LIMIT
        // 缓存在后台的进程被回收是系统的日常行为，记下来只会挤掉真正的故障。
        LOW_MEMORY -> CrashKind.LOW_MEMORY.takeIf { importance < IMPORTANCE_CACHED }
        SIGNALED -> when {
            status != SIGKILL -> CrashKind.NATIVE_SIGNAL
            importance >= IMPORTANCE_CACHED -> null
            // 有些机型不单独上报低内存，只留下一个 SIGKILL。
            lowMemoryReported -> CrashKind.KILLED
            else -> CrashKind.LOW_MEMORY
        }
        else -> null
    }
}

/** 一条记录一个文件：崩溃时只新增一次小写入，写坏了也只影响这一条。 */
class CrashRecordStore(
    private val directory: File,
    private val maxRecords: Int = MAX_RECORDS,
    private val maxTotalBytes: Long = MAX_TOTAL_BYTES,
) {
    @Synchronized
    fun append(record: CrashRecord): Boolean = try {
        directory.mkdirs()
        val stamp = record.time.coerceAtLeast(0).toString().padStart(13, '0')
        val target = generateSequence(0) { it + 1 }
            .map { File(directory, "$stamp-${it.toString().padStart(3, '0')}$SUFFIX") }
            .first { !it.exists() }
        val pending = File(directory, target.name + ".tmp")
        pending.writeText(record.toJson().toString())
        val saved = pending.renameTo(target)
        trim(target)
        saved
    } catch (_: Exception) {
        false
    }

    /** 新的在前；读不出来的文件跳过。 */
    @Synchronized
    fun list(): List<CrashRecord> = files().mapNotNull { file ->
        runCatching { CrashRecord.fromJson(Json.parseToJsonElement(file.readText()).jsonObject) }.getOrNull()
    }

    fun hasFatalNear(pid: Int, time: Long, windowMs: Long): Boolean =
        list().any { it.fatal && it.pid == pid && kotlin.math.abs(it.time - time) <= windowMs }

    @Synchronized
    fun clear(): Boolean {
        directory.listFiles()?.forEach { it.delete() }
        return directory.listFiles().isNullOrEmpty()
    }

    private fun files(): List<File> =
        directory.listFiles { file -> file.name.endsWith(SUFFIX) }.orEmpty().sortedByDescending { it.name }

    /** 刚写入的那条总是保留，手机时间被调回过去时也不会一写就被删。 */
    private fun trim(newest: File) {
        directory.listFiles { file -> file.name.endsWith(".tmp") }?.forEach { it.delete() }
        var count = 1
        var bytes = newest.length()
        files().filter { it != newest }.forEach { file ->
            count += 1
            bytes += file.length()
            if (count > maxRecords || bytes > maxTotalBytes) file.delete()
        }
    }

    companion object {
        const val MAX_RECORDS = 30
        const val MAX_TOTAL_BYTES = 256L * 1024
        private const val SUFFIX = ".json"
    }
}
