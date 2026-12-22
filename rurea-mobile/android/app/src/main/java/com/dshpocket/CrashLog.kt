package com.dshpocket

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Looper
import android.os.Process
import androidx.annotation.RequiresApi
import com.dshpocket.agent.core.CrashContext
import com.dshpocket.agent.core.CrashKind
import com.dshpocket.agent.core.CrashRecordStore
import com.dshpocket.agent.core.CrashRecords
import com.dshpocket.agent.core.CrashRedactor
import com.dshpocket.agent.core.ExitReasonPolicy
import com.facebook.react.ReactPackage
import com.facebook.react.bridge.NativeModule
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.uimanager.ViewManager
import kotlinx.serialization.json.JsonArray
import java.io.File
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/** 只存本机的崩溃记录。这里没有任何上传；导出只由用户在设置里点出来。 */
internal object CrashLog {
    private const val PREFS = "rurea_crash_log"
    private const val LAST_EXIT = "last_exit_time"
    private const val SAME_CRASH_MS = 60_000L
    private const val SAME_PROCESS_MS = 10 * 60_000L

    @Volatile private var store: CrashRecordStore? = null

    /** noBackupFilesDir：换机迁移和云备份都不会带走。 */
    fun store(context: Context): CrashRecordStore = store ?: synchronized(this) {
        store ?: CrashRecordStore(File(context.applicationContext.noBackupFilesDir, "crash-records")).also { store = it }
    }

    fun install(context: Context) {
        val app = context.applicationContext ?: context
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { failed, error ->
            try {
                record(app, failed, error)
            } catch (_: Throwable) {
                // 记录失败不能影响系统自己的崩溃处理。
            }
            if (previous != null) {
                previous.uncaughtException(failed, error)
            } else {
                Process.killProcess(Process.myPid())
                exitProcess(10)
            }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            thread(name = "crash-log-backfill", isDaemon = true, priority = Thread.MIN_PRIORITY) {
                runCatching { backfillExits(app) }
            }
        }
    }

    fun context() = CrashContext(Process.myPid(), BuildConfig.VERSION_NAME, AppForegroundTracker.isForeground)

    private fun record(app: Context, failed: Thread, error: Throwable) {
        val now = System.currentTimeMillis()
        val records = store(app)
        if (CrashRecords.isJsCrash(error) && records.hasFatalNear(Process.myPid(), now, SAME_CRASH_MS)) return
        records.append(CrashRecords.fromThrowable(error, failed === Looper.getMainLooper().thread, context(), now))
    }

    /** 上次进程是怎么没的，只有系统知道；下次启动时补记，每条退出信息只处理一次。 */
    @RequiresApi(30)
    private fun backfillExits(app: Context) {
        val manager = app.getSystemService(ActivityManager::class.java) ?: return
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val seen = prefs.getLong(LAST_EXIT, 0)
        val exits = manager.getHistoricalProcessExitReasons(app.packageName, 0, 0)
            .filter { it.timestamp > seen && it.processName == app.packageName }
            .sortedBy { it.timestamp }
        if (exits.isEmpty()) return
        val records = store(app)
        exits.forEach { exit ->
            val kind = ExitReasonPolicy.classify(
                exit.reason, exit.status, exit.importance, ActivityManager.isLowMemoryKillReportSupported(),
            ) ?: return@forEach
            // 崩溃当时已经写过带栈的记录，就不再补。崩溃后进程可能停在系统弹窗里，
            // 最后以别的原因结束，所以这里不看退出原因，只看是不是同一个进程。
            if (records.hasFatalNear(exit.pid, exit.timestamp, SAME_PROCESS_MS)) return@forEach
            records.append(
                CrashRecords.fromExit(
                    kind = kind,
                    status = exit.status,
                    foreground = exit.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE,
                    memoryKb = if (exit.rss > 0) exit.rss else exit.pss,
                    frames = if (kind == CrashKind.ANR) anrFrames(exit) else emptyList(),
                    pid = exit.pid,
                    time = exit.timestamp,
                ),
            )
        }
        prefs.edit().putLong(LAST_EXIT, exits.last().timestamp).commit()
    }

    @RequiresApi(30)
    private fun anrFrames(exit: ApplicationExitInfo): List<String> = runCatching {
        exit.traceInputStream?.bufferedReader()?.useLines { CrashRedactor.mainThreadFrames(it) }
    }.getOrNull().orEmpty()
}

class CrashLogModule(private val react: ReactApplicationContext) : ReactContextBaseJavaModule(react) {
    override fun getName() = "RureaCrashLog"

    /** 同步写盘：致命错误之后进程随时会结束，排队等异步写就来不及了。 */
    @ReactMethod(isBlockingSynchronousMethod = true)
    fun record(name: String?, message: String?, stack: String?, componentStack: String?, fatal: Boolean): Boolean =
        try {
            CrashLog.store(react).append(
                CrashRecords.fromJs(name, message, stack, componentStack, fatal, CrashLog.context(), System.currentTimeMillis()),
            )
        } catch (_: Throwable) {
            false
        }

    @ReactMethod
    fun list(promise: Promise) {
        try {
            promise.resolve(JsonArray(CrashLog.store(react).list().map { it.toJson() }).toString())
        } catch (error: Exception) {
            promise.reject("CRASH_LOG_READ", "无法读取崩溃记录", error)
        }
    }

    @ReactMethod
    fun clear(promise: Promise) {
        try {
            promise.resolve(CrashLog.store(react).clear())
        } catch (error: Exception) {
            promise.reject("CRASH_LOG_CLEAR", "无法清空崩溃记录", error)
        }
    }
}

class CrashLogPackage : ReactPackage {
    override fun createNativeModules(reactContext: ReactApplicationContext): List<NativeModule> = listOf(CrashLogModule(reactContext))
    override fun createViewManagers(reactContext: ReactApplicationContext): List<ViewManager<*, *>> = emptyList()
}
