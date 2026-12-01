package com.dannycom888.myreading.model

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Open-failure diagnostics (v1.0.17) — the pure half: an ordered
 * record of what the image reader's open path observed, stage by
 * stage, plus the failure that ended it. The Android half (who
 * calls [begin]/[note]/[fail], the log-file write, the dialog)
 * lives in ui/ImageReaderActivity and data/OpenFailureLog.
 *
 * Why this exists: folder-of-images books failed on the user's
 * device through three releases (v1.0.13 fromSingleUri, v1.0.14
 * fromTreeUri, v1.0.16 DocumentsContract + scanner-primed cache),
 * and every failure surfaced as the same bare toast
 * 「这本书打开失败」 — the funnel swallowed the exception, so the
 * real stage and cause were never observed. This record is what
 * the app now writes to Documents/MyReading/打开失败日志.txt and
 * summarises in the failure dialog, so the next fix is driven by
 * the device's own evidence instead of another inference.
 *
 * Threading: the open path runs on a background thread, page loads
 * on others; notes are lock-guarded and the failure fields are
 * volatile. Only the FIRST page-bytes observation is kept — the
 * first page loaded is the open's first page.
 */
class OpenDiagnostic(
    val kind: String,
    val bookUri: String,
    val title: String,
    val appVersion: String,
    val startedAtMillis: Long = System.currentTimeMillis(),
) {
    private val lock = Any()
    private val notes = ArrayList<Pair<String, String>>()
    private var bytesRecorded = false

    /** The stage most recently begun or completed. */
    @Volatile
    var currentStage: String = "start"
        private set

    @Volatile
    private var failureStage: String? = null

    @Volatile
    private var failure: Throwable? = null

    /** Mark [stage] as the step now executing; a failure lands on it. */
    fun begin(stage: String) {
        currentStage = stage
    }

    /** Record a completed stage's observed values. */
    fun note(stage: String, detail: String) {
        synchronized(lock) { notes.add(stage to detail) }
        currentStage = stage
    }

    /** Source byte count of the first page load; later loads are ignored. */
    fun notePageBytes(bytes: Int) {
        synchronized(lock) {
            if (bytesRecorded) return
            bytesRecorded = true
            notes.add("bytes" to bytes.toString())
        }
    }

    /** Attribute [t] to the stage in flight and keep it for the record. */
    fun fail(t: Throwable) {
        failureStage = currentStage
        failure = t
    }

    val failedStage: String? get() = failureStage
    val failureError: Throwable? get() = failure

    /** Stage snapshot in observation order: (stage, detail) pairs. */
    fun stageNotes(): List<Pair<String, String>> =
        synchronized(lock) { ArrayList(notes) }

    /** The dialog version: failing stage + exception class + message. */
    fun formatShort(): String {
        val sb = StringBuilder()
        sb.append("阶段：").append(failureStage ?: currentStage)
        val t = failure
        if (t != null) {
            sb.append('\n').append(t.javaClass.name)
            val msg = t.message?.takeIf { it.isNotBlank() }
            if (msg != null) sb.append(": ").append(msg)
        }
        return sb.toString()
    }

    /** The log-file version: header, every stage, exception + top frames. */
    fun formatFull(): String {
        val sb = StringBuilder()
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            .format(Date(startedAtMillis))
        sb.append("==== 打开失败记录 ====\n")
        sb.append("时间：").append(time).append('\n')
        sb.append("版本：").append(appVersion).append('\n')
        sb.append("类型：").append(kind).append('\n')
        sb.append("书名：").append(title).append('\n')
        sb.append("地址：").append(bookUri).append('\n')
        for ((stage, detail) in stageNotes()) {
            sb.append("阶段 ").append(stage).append("：").append(detail).append('\n')
        }
        val t = failure
        if (t != null) {
            sb.append("失败阶段：").append(failureStage ?: currentStage).append('\n')
            sb.append("异常：").append(t.javaClass.name)
                .append(": ").append(t.message ?: "").append('\n')
            sb.append("堆栈：\n")
            for (frame in t.stackTrace.take(MAX_FRAMES)) {
                sb.append("    at ").append(frame).append('\n')
            }
            val cause = t.cause
            if (cause != null && cause !== t) {
                sb.append("起因：").append(cause.javaClass.name)
                    .append(": ").append(cause.message ?: "").append('\n')
            }
        }
        sb.append('\n')
        return sb.toString()
    }

    private companion object {
        const val MAX_FRAMES = 8
    }
}
