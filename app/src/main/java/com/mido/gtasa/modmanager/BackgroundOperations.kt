package com.mido.gtasa.modmanager

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

const val OPERATION_WORK_NAME = "gta-sa-mod-manager-operation"
private const val OPERATION_NOTIFICATION_ID = 8412
private const val OPERATION_CHANNEL_ID = "mod_operations"
private const val OPERATION_CONTROL_ACTION = "com.mido.gtasa.modmanager.OPERATION_CONTROL"
private const val EXTRA_OPERATION_ID = "operation_id"
private const val EXTRA_PAUSE = "pause"

enum class OperationType { SCAN, INSTALL, OBB_PREVIEW, OBB_MERGE, UNINSTALL, RESTORE_BACKUP, TOGGLE }

data class OperationRequest(
    val type: OperationType,
    val source: ModSource? = null,
    val target: Uri? = null,
    val main: Uri? = null,
    val patch: Uri? = null,
    val output: Uri? = null,
    val newFilesTarget: String = "patch",
    val renameRules: String = "",
    val installCategory: String = "ALL",
    val textureVariant: String = "",
    val modId: String? = null,
    val enabled: Boolean = true,
)

fun enqueueOperation(context: Context, request: OperationRequest): UUID {
    val id = UUID.randomUUID().toString()
    context.getSharedPreferences("operation_control", Context.MODE_PRIVATE).edit()
        .putString("active_id", id)
        .putString("type:$id", request.type.name)
        .putBoolean("paused:$id", false)
        .putString("stage", "Queued")
        .putInt("percent", 0)
        .apply()
    val data = Data.Builder()
        .putString("operation_id", id)
        .putString("operation_type", request.type.name)
        .putString("rename_rules", request.renameRules)
        .putString("install_category", request.installCategory)
        .putString("texture_variant", request.textureVariant)
        .putString("new_files_target", request.newFilesTarget)
        .putBoolean("enabled", request.enabled)
    request.modId?.let { data.putString("mod_id", it) }
    request.source?.let {
        data.putString("source_uri", it.uri.toString())
        data.putBoolean("source_is_tree", it.isTree)
    }
    request.target?.let { data.putString("target_uri", it.toString()) }
    request.main?.let { data.putString("main_uri", it.toString()) }
    request.patch?.let { data.putString("patch_uri", it.toString()) }
    request.output?.let { data.putString("output_uri", it.toString()) }
    val work = OneTimeWorkRequestBuilder<ModOperationWorker>()
        .setInputData(data.build())
        .setId(UUID.fromString(id))
        .addTag(OPERATION_WORK_NAME)
        .setBackoffCriteria( androidx.work.BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
        .build()
    WorkManager.getInstance(context).enqueueUniqueWork(OPERATION_WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, work)
    return work.id
}

object OperationControl {
    private const val PREFS = "operation_control"

    fun setPaused(context: Context, id: String, paused: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("paused:$id", paused).apply()
        OperationNotification.refresh(context)
    }

    fun isPaused(context: Context, id: String): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("paused:$id", false)

    fun saveProgress(context: Context, id: String, stage: String, percent: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("active_id", id)
            .putString("stage", stage)
            .putInt("percent", percent)
            .apply()
    }
}

class OperationControlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != OPERATION_CONTROL_ACTION) return
        val id = intent.getStringExtra(EXTRA_OPERATION_ID) ?: return
        OperationControl.setPaused(context, id, intent.getBooleanExtra(EXTRA_PAUSE, false))
    }
}

private object OperationNotification {
    fun refresh(context: Context) {
        val prefs = context.getSharedPreferences("operation_control", Context.MODE_PRIVATE)
        val id = prefs.getString("active_id", null) ?: return
        val stage = prefs.getString("stage", "Working") ?: "Working"
        val percent = prefs.getInt("percent", 0)
        val paused = OperationControl.isPaused(context, id)
        context.getSystemService(NotificationManager::class.java).notify(
            OPERATION_NOTIFICATION_ID,
            build(context, id, stage, percent, paused),
        )
    }

    fun build(context: Context, id: String, stage: String, percent: Int, paused: Boolean): Notification {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(OPERATION_CHANNEL_ID, "Mod operations", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val control = Intent(context, OperationControlReceiver::class.java)
            .setAction(OPERATION_CONTROL_ACTION)
            .putExtra(EXTRA_OPERATION_ID, id)
            .putExtra(EXTRA_PAUSE, !paused)
        val action = PendingIntent.getBroadcast(
            context, id.hashCode(), control, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val title = if (paused) "Mod operation paused" else "Mod operation in progress"
        val builder = NotificationCompat.Builder(context, OPERATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText("$stage · $percent%")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent.coerceIn(0, 100), false)
            .setContentIntent(PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ))
            .addAction(0, if (paused) "Resume" else "Pause", action)
        return builder.build()
    }

    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(OPERATION_NOTIFICATION_ID)
    }
}

class ModOperationWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val operationId = inputData.getString("operation_id") ?: id.toString()
    private val prefs = applicationContext.getSharedPreferences("operation_control", Context.MODE_PRIVATE)

    override suspend fun doWork(): Result {
        val reporter = WorkerProgress()
        return try {
            setForeground(createForegroundInfo("Preparing", 0, false))
            val type = OperationType.valueOf(inputData.getString("operation_type") ?: error("Unknown operation."))
            when (type) {
                OperationType.SCAN -> scan(reporter)
                OperationType.INSTALL -> install(reporter)
                OperationType.OBB_PREVIEW -> previewObb(reporter)
                OperationType.OBB_MERGE -> mergeObb(reporter)
                OperationType.UNINSTALL -> uninstall(reporter)
                OperationType.RESTORE_BACKUP -> restoreBackup(reporter)
                OperationType.TOGGLE -> toggle(reporter)
            }
            reporter.update("Complete", 100, "Operation finished")
            OperationNotification.cancel(applicationContext)
            Result.success(workDataOf("operation_type" to type.name, "operation_id" to operationId))
        } catch (error: kotlinx.coroutines.CancellationException) {
            OperationNotification.cancel(applicationContext)
            throw error
        } catch (error: Exception) {
            OperationNotification.cancel(applicationContext)
            Result.failure(workDataOf(
                "operation_type" to inputData.getString("operation_type"),
                "operation_id" to operationId,
                "error" to (error.message ?: error.javaClass.simpleName),
            ))
        }
    }

    private fun scan(progress: OperationProgress) {
        val source = requiredSource()
        val report = analyze(source, progress)
        ReportStore.write(applicationContext, operationId, report)
    }

    private fun install(progress: OperationProgress) {
        val source = requiredSource()
        val target = Uri.parse(inputData.getString("target_uri") ?: error("Install destination is missing."))
        var report = analyze(source, progress)
        val rules = parseRenameRules(inputData.getString("rename_rules").orEmpty())
        report = report.copy(files = applyRenameRules(report.files, rules))
        val category = inputData.getString("install_category") ?: "ALL"
        require(category.isNotBlank() && category != "ALL") { "Choose one installation method before installing a mixed mod." }
        val kind = FileInstallKind.valueOf(category)
        report = report.copy(files = report.files.filter { ModDetector.classifyFile(it) == kind })
        require(report.files.isNotEmpty()) { "No files match the selected installation method." }
        progress.update("Creating backups and installing files", 5)
        val cacheId = if (source.isTree) null else UUID.randomUUID().toString()
        try {
            if (cacheId != null) {
                report = report.copy(files = ModAnalyzer.materializeArchive(
                    applicationContext, source.uri, report.files, cacheId, progress,
                ))
            }
            InstallManager(applicationContext).install(
                report, target, progress = progress, operationKey = operationId,
            )
        } finally {
            cacheId?.let { id ->
                val cache = File(applicationContext.cacheDir, "mod-input-$id")
                if (cache.exists() && !cache.deleteRecursively()) {
                    InstallManager(applicationContext).recordEvent("Temporary mod cache could not be removed: ${cache.name}")
                }
            }
        }
    }

    private fun previewObb(progress: OperationProgress) {
        val preview = ObbMerger.preview(applicationContext, obbInputs(progress))
        PreviewStore.write(applicationContext, operationId, preview)
    }

    private fun mergeObb(progress: OperationProgress) {
        val result = ObbMerger.merge(applicationContext, obbInputs(progress))
        PreviewStore.write(applicationContext, operationId, result.preview)
        prefs.edit().putString("result:$operationId", JSONObject()
            .put("mainName", result.mainName)
            .put("patchName", result.patchName)
            .put("warnings", JSONArray(result.warnings))
            .toString()).apply()
        InstallManager(applicationContext).recordEvent(
            "Created ${result.mainName} and ${result.patchName}; " +
                "${result.preview.replaceMain} main replacements, " +
                "${result.preview.replacePatch} patch replacements, ${result.preview.additions} additions.",
        )
    }

    private fun uninstall(progress: OperationProgress) {
        progress.update("Restoring files and uninstalling mod", 5)
        InstallManager(applicationContext).uninstall(requiredModId(), progress)
        progress.update("Uninstall complete", 100)
    }

    private fun restoreBackup(progress: OperationProgress) {
        progress.update("Restoring original backup", 5)
        InstallManager(applicationContext).restoreBackup(requiredModId(), progress)
        progress.update("Backup restored", 100)
    }

    private fun toggle(progress: OperationProgress) {
        progress.update(if (inputData.getBoolean("enabled", true)) "Enabling mod" else "Disabling mod", 5)
        InstallManager(applicationContext).setEnabled(requiredModId(), inputData.getBoolean("enabled", true), progress)
        progress.update("Mod state updated", 100)
    }

    private fun requiredModId(): String = inputData.getString("mod_id") ?: error("Installed mod id is missing.")

    private fun readObbResult(): String? = prefs.getString("result:$operationId", null)

    private fun analyze(source: ModSource, progress: OperationProgress): CompatibilityReport {
        val ownedPaths = InstallManager(applicationContext).all().filter { it.installed }
            .flatMap { it.files }.map { it.path }.toSet()
        return ModAnalyzer.analyze(applicationContext, source, ownedPaths, progress)
    }

    private fun requiredSource(): ModSource {
        val uri = inputData.getString("source_uri") ?: error("Mod folder or archive is missing.")
        return ModSource(Uri.parse(uri), inputData.getBoolean("source_is_tree", false))
    }

    private fun obbInputs(progress: OperationProgress): ObbInputs {
        val main = Uri.parse(inputData.getString("main_uri") ?: error("main.obb is missing."))
        val patch = Uri.parse(inputData.getString("patch_uri") ?: error("patch.obb is missing."))
        val mod = requiredSource()
        val output = Uri.parse(inputData.getString("output_uri") ?: error("Output folder is missing."))
        val rules = parseRenameRules(inputData.getString("rename_rules").orEmpty())
        val variant = inputData.getString("texture_variant")
            ?.takeIf(String::isNotBlank)
            ?.let { TextureVariant.valueOf(it) }
        return ObbInputs(
            main, patch, mod, output, inputData.getString("new_files_target") ?: "patch",
            rules, progress, variant,
        )
    }

    private fun createForegroundInfo(stage: String, percent: Int, paused: Boolean): ForegroundInfo {
        val notification = OperationNotification.build(applicationContext, operationId, stage, percent, paused)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                OPERATION_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else ForegroundInfo(OPERATION_NOTIFICATION_ID, notification)
    }

    private inner class WorkerProgress : OperationProgress {
        private var lastPercent = 0
        private var lastNotifyAt = 0L
        private var lastReportedPercent = -1
        private var lastReportedStage = ""

        override fun checkpoint() {
            while (OperationControl.isPaused(applicationContext, operationId)) {
                if (isStopped) throw kotlinx.coroutines.CancellationException("Operation cancelled.")
                OperationControl.saveProgress(applicationContext, operationId, "Paused", lastPercent)
                val now = System.currentTimeMillis()
                if (now - lastNotifyAt > 1_000) {
                    publishProgress(workDataOf(
                        "operation_id" to operationId,
                        "operation_type" to inputData.getString("operation_type"),
                        "stage" to "Paused",
                        "percent" to lastPercent,
                        "paused" to true,
                    ))
                    lastNotifyAt = now
                }
                try {
                    Thread.sleep(250)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw kotlinx.coroutines.CancellationException("Operation interrupted.")
                }
            }
            if (isStopped) throw kotlinx.coroutines.CancellationException("Operation cancelled.")
        }

        override fun update(stage: String, percent: Int, detail: String) {
            checkpoint()
            lastPercent = maxOf(lastPercent, percent.coerceIn(0, 100))
            val paused = OperationControl.isPaused(applicationContext, operationId)
            val now = System.currentTimeMillis()
            val reportUpdate = lastPercent != lastReportedPercent ||
                stage != lastReportedStage || now - lastNotifyAt >= 500 || lastPercent == 100
            if (reportUpdate) {
                OperationControl.saveProgress(applicationContext, operationId, stage, lastPercent)
                publishProgress(workDataOf(
                    "operation_id" to operationId,
                    "operation_type" to inputData.getString("operation_type"),
                    "stage" to stage,
                    "detail" to detail,
                    "percent" to lastPercent,
                    "paused" to paused,
                ))
                contextNotification(stage, lastPercent, paused)
                lastNotifyAt = now
                lastReportedPercent = lastPercent
                lastReportedStage = stage
            }
        }

        private fun publishProgress(data: Data) {
            try {
                setProgressAsync(data).get()
            } catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
                throw kotlinx.coroutines.CancellationException("Interrupted while recording operation progress.")
            } catch (error: ExecutionException) {
                throw IllegalStateException(
                    "Could not persist operation progress: ${error.cause?.message ?: error.message}",
                    error.cause ?: error,
                )
            }
        }

        private fun contextNotification(stage: String, percent: Int, paused: Boolean) {
            applicationContext.getSystemService(NotificationManager::class.java).notify(
                OPERATION_NOTIFICATION_ID,
                OperationNotification.build(applicationContext, operationId, stage, percent, paused),
            )
        }
    }
}

object ReportStore {
    fun write(context: Context, id: String, report: CompatibilityReport) {
        val root = File(context.filesDir, "operation-results").apply { mkdirs() }
        val files = JSONArray()
        report.files.forEach { file ->
            files.put(JSONObject()
                .put("path", file.path)
                .put("sourcePath", file.sourcePath)
                .put("uri", file.uri?.toString() ?: "")
                .put("archiveUri", file.archiveUri?.toString() ?: "")
                .put("size", file.size))
        }
        val findings = JSONArray()
        report.findings.forEach { findings.put(JSONObject().put("level", it.level.name).put("message", it.message)) }
        val methods = JSONObject()
        report.detectedMethods.forEach { (key, value) -> methods.put(key, value) }
        val evidence = JSONArray()
        report.architectureEvidence.forEach(evidence::put)
        File(root, "$id.json").writeText(JSONObject()
            .put("modName", report.modName)
            .put("risk", report.risk.name)
            .put("installMethod", report.installMethod.name)
            .put("totalBytes", report.totalBytes)
            .put("files", files)
            .put("findings", findings)
            .put("methods", methods)
            .put("architectureEvidence", evidence)
            .toString())
    }

    fun read(context: Context, id: String): CompatibilityReport? = runCatching {
        val value = JSONObject(File(File(context.filesDir, "operation-results"), "$id.json").readText())
        val filesJson = value.getJSONArray("files")
        val files = (0 until filesJson.length()).map { index ->
            val file = filesJson.getJSONObject(index)
            ModFile(
                path = file.getString("path"),
                uri = file.optString("uri").takeIf(String::isNotEmpty)?.let(Uri::parse),
                archiveUri = file.optString("archiveUri").takeIf(String::isNotEmpty)?.let(Uri::parse),
                size = file.optLong("size"),
                sourcePath = file.optString("sourcePath", file.getString("path")),
            )
        }
        val findingsJson = value.getJSONArray("findings")
        val findings = (0 until findingsJson.length()).map { index ->
            val finding = findingsJson.getJSONObject(index)
            Finding(FindingLevel.valueOf(finding.getString("level")), finding.getString("message"))
        }
        val methodJson = value.getJSONObject("methods")
        val methods = methodJson.keys().asSequence().associateWith { methodJson.getInt(it) }
        val evidenceJson = value.getJSONArray("architectureEvidence")
        CompatibilityReport(
            value.getString("modName"), files, RiskLevel.valueOf(value.getString("risk")),
            findings, methods, value.optLong("totalBytes"),
            InstallMethod.valueOf(value.getString("installMethod")),
            (0 until evidenceJson.length()).map(evidenceJson::getString),
        )
    }.getOrNull()
}

object PreviewStore {
    fun write(context: Context, id: String, preview: ArchivePreview) {
        val changes = JSONArray()
        preview.changes.forEach { change ->
            changes.put(JSONObject()
                .put("path", change.path)
                .put("main", change.replaceMain)
                .put("patch", change.replacePatch)
                .put("target", change.additionTarget ?: ""))
        }
        File(File(context.filesDir, "operation-results").apply { mkdirs() }, "$id-preview.json")
            .writeText(JSONObject()
                .put("mainEntries", preview.mainEntries)
                .put("patchEntries", preview.patchEntries)
                .put("modFiles", preview.modFiles)
                .put("replaceMain", preview.replaceMain)
                .put("replacePatch", preview.replacePatch)
                .put("additions", preview.additions)
                .put("excludedFiles", JSONArray(preview.excludedFiles))
                .put("changes", changes)
                .toString())
    }

    fun read(context: Context, id: String): ArchivePreview? = runCatching {
        val value = JSONObject(File(File(context.filesDir, "operation-results"), "$id-preview.json").readText())
        val changes = value.getJSONArray("changes")
        val excluded = value.optJSONArray("excludedFiles") ?: JSONArray()
        ArchivePreview(
            value.getInt("mainEntries"), value.getInt("patchEntries"), value.getInt("modFiles"),
            value.getInt("replaceMain"), value.getInt("replacePatch"), value.getInt("additions"),
            (0 until changes.length()).map { index ->
                val item = changes.getJSONObject(index)
                ArchiveChange(item.getString("path"), item.getBoolean("main"), item.getBoolean("patch"),
                    item.optString("target").takeIf(String::isNotEmpty))
            },
            (0 until excluded.length()).map(excluded::getString),
        )
    }.getOrNull()
}

fun pauseOperation(context: Context, info: WorkInfo) {
    val id = info.progress.getString("operation_id") ?: info.id.toString()
    OperationControl.setPaused(context, id, true)
}

fun resumeOperation(context: Context, info: WorkInfo) {
    val id = info.progress.getString("operation_id") ?: info.id.toString()
    OperationControl.setPaused(context, id, false)
}

fun readObbOperationResult(context: Context, id: String): JSONObject? = runCatching {
    val json = context.getSharedPreferences("operation_control", Context.MODE_PRIVATE)
        .getString("result:$id", null) ?: return null
    JSONObject(json)
}.getOrNull()
