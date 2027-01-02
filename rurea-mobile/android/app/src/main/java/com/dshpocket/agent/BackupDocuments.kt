package com.dshpocket.agent

import android.app.Activity
import android.content.Intent
import com.facebook.react.bridge.*
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executor

internal class BackupDocuments(private val react: ReactApplicationContext, private val io: Executor) : BaseActivityEventListener() {
    private data class Transfer(val export: Boolean, val password: CharArray, val style: String, val promise: Promise)
    private var pending: Transfer? = null
    private var closed = false
    init { react.addActivityEventListener(this) }
    fun close() = react.runOnUiQueueThread {
        closed = true; react.removeActivityEventListener(this)
        pending?.let { it.password.fill('\u0000'); it.promise.reject("BACKUP_CLOSED", "已关闭文件选择器") }; pending = null
    }
    fun choose(export: Boolean, password: String, style: String, promise: Promise) = react.runOnUiQueueThread {
        if (closed || pending != null) { promise.reject("BACKUP_BUSY", "文件选择器暂不可用"); return@runOnUiQueueThread }
        try {
            require(password.length in (if (export) 8 else 1)..512) { if (export) "口令至少 8 位" else "请输入备份口令" }
            val intent = if (export) Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, "Rurea-${java.time.LocalDate.now()}.rurea")
                else Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
            pending = Transfer(export, password.toCharArray(), style, promise)
            requireNotNull(react.currentActivity).startActivityForResult(intent.addCategory(Intent.CATEGORY_OPENABLE), 19251)
        } catch (e: Exception) { pending?.password?.fill('\u0000'); pending = null; promise.reject("BACKUP_PICKER", e) }
    }
    override fun onActivityResult(activity: Activity, requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != 19251) return
        val task = pending ?: return; pending = null
        if (resultCode != Activity.RESULT_OK) { task.password.fill('\u0000'); task.promise.resolve(null); return }
        val work = Runnable {
            try {
                val uri = react.externalDocument(requireNotNull(data?.data))
                val runtime = AgentRuntime.get(react)
                if (task.export) {
                    // Finished here first, so a failure never leaves half a backup where the user keeps it.
                    val sealed = File.createTempFile("backup-", ".rurea", react.cacheDir)
                    try {
                        val counts = runtime.exportBackup(JSONObject(task.style), sealed.outputStream().buffered(), task.password)
                        requireNotNull(react.contentResolver.openOutputStream(uri, "wt")).use { out -> sealed.inputStream().use { it.copyTo(out) } }
                        task.promise.resolve(counts.toString())
                    } finally { sealed.delete() }
                } else {
                    val counts = requireNotNull(react.contentResolver.openInputStream(uri)).buffered().use { runtime.restoreBackup(it, task.password) }
                    task.promise.resolve(counts.toString())
                }
            } catch (e: Exception) {
                val full = e is java.io.IOException && react.filesDir.usableSpace < 64L * 1024 * 1024
                task.promise.reject("BACKUP_TRANSFER", if (full) "手机存储空间不足，请清理后再试" else e.message ?: "无法读取备份", e)
            }
            finally { task.password.fill('\u0000') }
        }
        try { io.execute(work) } catch (e: Exception) { task.password.fill('\u0000'); task.promise.reject("BACKUP_CLOSED", e) }
    }
}
