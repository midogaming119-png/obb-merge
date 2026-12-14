package com.mido.gtasa.modmanager

import android.content.Intent
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.flowOf
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.text.DateFormat
import java.util.Date
import java.util.UUID

private enum class Page(val icon: String) {
    DASHBOARD("⌂"), INSTALL("+"), SCANNER("◉"), INSTALLED("▤"), OBB("▣"), BACKUPS("↻"), SETTINGS("⚙")
}

class MainActivity : ComponentActivity() {
    private val installManager by lazy { InstallManager(this) }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val preferences = getSharedPreferences("settings", MODE_PRIVATE)
        setContent {
            var arabic by remember { mutableStateOf(preferences.getBoolean("arabic", false)) }
            var dark by remember { mutableStateOf(preferences.getBoolean("dark", true)) }
            var page by remember { mutableStateOf(Page.DASHBOARD) }
            var status by remember { mutableStateOf("") }
            var modFile by rememberSaveable { mutableStateOf<Uri?>(null) }
            var modTree by rememberSaveable { mutableStateOf<Uri?>(null) }
            var installTarget by rememberSaveable { mutableStateOf<Uri?>(null) }
            var report by remember { mutableStateOf<CompatibilityReport?>(null) }
            var renameRulesText by rememberSaveable { mutableStateOf("") }
            var installCategory by rememberSaveable { mutableStateOf("ALL") }
            var obbMain by rememberSaveable { mutableStateOf<Uri?>(null) }
            var obbPatch by rememberSaveable { mutableStateOf<Uri?>(null) }
            var obbModFile by rememberSaveable { mutableStateOf<Uri?>(null) }
            var obbModTree by rememberSaveable { mutableStateOf<Uri?>(null) }
            var obbOutput by rememberSaveable { mutableStateOf<Uri?>(null) }
            var newFilesTarget by remember { mutableStateOf("patch") }
            var obbTextureVariant by rememberSaveable { mutableStateOf("") }
            var obbPreview by remember { mutableStateOf<ArchivePreview?>(null) }
            var installed by remember { mutableStateOf(installManager.all()) }
            var confirmation by remember { mutableStateOf<ConfirmDialog?>(null) }
            var pendingOperation by remember { mutableStateOf<OperationRequest?>(null) }
            val workManager = remember { WorkManager.getInstance(this@MainActivity) }
            var activeOperationId by rememberSaveable {
                mutableStateOf(getSharedPreferences("operation_control", MODE_PRIVATE).getString("active_id", "").orEmpty())
            }
            var handledOperationId by rememberSaveable { mutableStateOf("") }
            val operationFlow = remember(activeOperationId) {
                val id = runCatching { UUID.fromString(activeOperationId) }.getOrNull()
                if (id == null) flowOf(null) else workManager.getWorkInfoByIdFlow(id)
            }
            val operationInfo by operationFlow.collectAsState(initial = null)
            val requestNotificationPermission = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission(),
            ) {
                val request = pendingOperation
                pendingOperation = null
                if (request != null) {
                    activeOperationId = enqueueOperation(this@MainActivity, request).toString()
                    handledOperationId = ""
                    status = tr(arabic, "بدأت العملية بالخلفية.", "Background operation started.")
                }
            }

            fun submitOperation(request: OperationRequest) {
                if (operationInfo?.state in setOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED)) {
                    status = tr(arabic, "توجد عملية تعمل بالفعل.", "An operation is already running.")
                    return
                }
                if (Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    pendingOperation = request
                    requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    return
                }
                activeOperationId = enqueueOperation(this@MainActivity, request).toString()
                handledOperationId = ""
                status = tr(arabic, "أُضيفت العملية إلى قائمة الخلفية.", "Operation queued in background.")
            }

            LaunchedEffect(operationInfo?.id, operationInfo?.state) {
                val info = operationInfo ?: return@LaunchedEffect
                if (info.state !in setOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.FAILED, WorkInfo.State.CANCELLED) ||
                    handledOperationId == info.id.toString()
                ) return@LaunchedEffect
                handledOperationId = info.id.toString()
                val operationType = info.outputData.getString("operation_type")
                    ?: getSharedPreferences("operation_control", MODE_PRIVATE)
                        .getString("type:${info.id}", null)
                if (info.state == WorkInfo.State.FAILED) {
                    status = "${tr(arabic, "فشلت العملية", "Operation failed")}: " +
                        (info.outputData.getString("error") ?: tr(arabic, "خطأ غير معروف", "Unknown error"))
                    return@LaunchedEffect
                }
                if (info.state == WorkInfo.State.CANCELLED) {
                    status = tr(arabic, "أُلغيت العملية.", "Operation was cancelled.")
                    return@LaunchedEffect
                }
                when (operationType) {
                    OperationType.SCAN.name -> {
                        report = ReportStore.read(this@MainActivity, info.id.toString())
                        installCategory = when (report?.installMethod) {
                            InstallMethod.CLEO -> FileInstallKind.CLEO.name
                            InstallMethod.AML_NATIVE -> FileInstallKind.AML_NATIVE.name
                            InstallMethod.MOD_LOADER -> FileInstallKind.MOD_LOADER.name
                            InstallMethod.OBB_ASSETS -> FileInstallKind.OBB_ASSET.name
                            else -> report?.let { installCategoryOptions(it).singleOrNull() }.orEmpty()
                        }
                        status = tr(arabic, "اكتمل تقدير التوافق. النتيجة ليست ضمانًا للتشغيل.", "Compatibility estimate complete; it is not a guarantee.")
                    }
                    OperationType.INSTALL.name -> {
                        installed = installManager.all()
                        status = tr(arabic, "اكتمل التثبيت مع تسجيل النسخ الاحتياطية.", "Install complete; backups and ownership recorded.")
                    }
                    OperationType.OBB_PREVIEW.name -> {
                        obbPreview = PreviewStore.read(this@MainActivity, info.id.toString())
                        status = if (obbPreview == null) {
                            tr(arabic,
                                "انتهى التحليل لكن تعذر تحميل المعاينة. أعد الفحص أو تحقق من مساحة التطبيق.",
                                "Analysis finished, but the preview could not be loaded. Run it again or check app storage.")
                        } else {
                            tr(arabic, "اكتمل تحليل OBB. راجع المعاينة ثم تابع إلى إنشاء الملفات.", "OBB analysis complete. Review the preview, then continue to build.")
                        }
                    }
                    OperationType.OBB_MERGE.name -> {
                        obbPreview = PreviewStore.read(this@MainActivity, info.id.toString())
                        val result = readObbOperationResult(this@MainActivity, info.id.toString())
                        status = if (result == null) tr(arabic,
                            "انتهى العامل دون تفاصيل الملفات. تحقق من مجلد الإخراج المحدد.", "The worker finished without output details. Check the selected output folder.")
                        else "Verified: ${result.optString("mainName")} and ${result.optString("patchName")}. " +
                            result.optJSONArray("warnings")?.let { warnings ->
                                (0 until warnings.length()).joinToString(" ") { warnings.optString(it) }
                            }.orEmpty()
                    }
                    OperationType.UNINSTALL.name -> {
                        installed = installManager.all()
                        status = tr(arabic, "تمت إزالة المود واستعادة ملفاته.", "Mod uninstalled and files restored.")
                    }
                    OperationType.RESTORE_BACKUP.name ->
                        status = tr(arabic, "تمت استعادة النسخة الاحتياطية.", "Backup restored.")
                    OperationType.TOGGLE.name -> {
                        installed = installManager.all()
                        status = tr(arabic, "تم تحديث حالة المود.", "Mod state updated.")
                    }
                }
            }

            fun persistPermission(uri: Uri?) {
                if (uri == null) return
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri, flags,
                    )
                }.getOrElse {
                    runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                }
            }

            val chooseFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) {
                    persistPermission(uri)
                    modFile = uri
                    modTree = null
                    report = null
                    status = tr(arabic, "تم اختيار الأرشيف.", "Archive selected.")
                }
            }
            val chooseFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                if (uri != null) {
                    persistPermission(uri)
                    modTree = uri
                    modFile = null
                    report = null
                    status = tr(arabic, "تم اختيار مجلد المود.", "Mod folder selected.")
                }
            }
            val chooseInstallTarget = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                if (uri != null) { persistPermission(uri); installTarget = uri }
            }
            val chooseMain = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) { persistPermission(uri); obbMain = uri; obbPreview = null }
            }
            val choosePatch = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) { persistPermission(uri); obbPatch = uri; obbPreview = null }
            }
            val chooseObbModFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) { persistPermission(uri); obbModFile = uri; obbModTree = null; obbPreview = null }
            }
            val chooseObbModTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                if (uri != null) { persistPermission(uri); obbModTree = uri; obbModFile = null; obbPreview = null }
            }
            val chooseObbOutput = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                if (uri != null) { persistPermission(uri); obbOutput = uri }
            }

            val source = when {
                modTree != null -> ModSource(modTree!!, true)
                modFile != null -> ModSource(modFile!!, false)
                else -> null
            }
            val obbMod = when {
                obbModTree != null -> ModSource(obbModTree!!, true)
                obbModFile != null -> ModSource(obbModFile!!, false)
                else -> null
            }
            val strings = pageTitle(page, arabic)

            CompositionLocalProvider(LocalLayoutDirection provides if (arabic) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                    Scaffold(
                        topBar = {
                            TopAppBar(
                                title = { Text("GTA SA Mod Manager", fontWeight = FontWeight.SemiBold) },
                                actions = {
                                    TextButton(onClick = {
                                        arabic = !arabic
                                        preferences.edit().putBoolean("arabic", arabic).apply()
                                    }) { Text(if (arabic) "EN" else "عربي") }
                                },
                            )
                        },
                        bottomBar = {
                            NavigationBar {
                                Page.entries.forEach { item ->
                                    NavigationBarItem(
                                        selected = page == item,
                                        onClick = { page = item },
                                        icon = { Text(item.icon, fontSize = 18.sp) },
                                        label = { Text(pageTitle(item, arabic), fontSize = 9.sp, maxLines = 1) },
                                    )
                                }
                            }
                        },
                    ) { padding ->
                        Column(
                            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                        ) {
                            Text(strings, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(10.dp))
                            operationInfo?.let { info ->
                                OperationProgressCard(
                                    arabic,
                                    info,
                                    onPause = { pauseOperation(this@MainActivity, info) },
                                    onResume = { resumeOperation(this@MainActivity, info) },
                                    onDismiss = {
                                        getSharedPreferences("operation_control", MODE_PRIVATE).edit().remove("active_id").apply()
                                        activeOperationId = ""
                                        handledOperationId = ""
                                    },
                                )
                            }
                            if (status.isNotBlank()) {
                                Text(status, color = MaterialTheme.colorScheme.secondary)
                                Spacer(Modifier.height(8.dp))
                            }

                            when (page) {
                                Page.DASHBOARD -> Dashboard(
                                    arabic, installed.count { it.installed }, installTarget, source, report,
                                    onNavigate = { page = it }, onPickModFile = { chooseFile.launch(arrayOf("*/*")) },
                                    onPickModFolder = { chooseFolder.launch(null) },
                                    onAnalyze = {
                                        val selected = source
                                        if (selected == null) status = tr(arabic, "اختر ملف ZIP أو مجلد مود أولًا.", "Choose a ZIP or mod folder first.")
                                        else submitOperation(OperationRequest(OperationType.SCAN, source = selected))
                                    },
                                )
                                Page.INSTALL -> InstallPage(
                                    arabic, modFile, modTree, installTarget, report, installCategory, renameRulesText,
                                    onPickFile = { chooseFile.launch(arrayOf("*/*")) },
                                    onPickFolder = { chooseFolder.launch(null) },
                                    onPickTarget = { chooseInstallTarget.launch(null) },
                                    onCategory = { installCategory = it },
                                    onRenameRules = { renameRulesText = it },
                                    onOpenObb = {
                                        val selected = source
                                        if (selected != null) {
                                            if (selected.isTree) {
                                                obbModTree = selected.uri
                                                obbModFile = null
                                            } else {
                                                obbModFile = selected.uri
                                                obbModTree = null
                                            }
                                            obbPreview = null
                                            page = Page.OBB
                                        }
                                    },
                                    onAnalyze = {
                                        val selected = source
                                        if (selected == null) status = tr(arabic, "اختر ملف ZIP أو مجلد مود أولًا.", "Choose a ZIP or mod folder first.")
                                        else submitOperation(OperationRequest(OperationType.SCAN, source = selected))
                                    },
                                    onInstall = {
                                        val currentReport = report
                                        val selected = source
                                        val target = installTarget
                                        if (currentReport == null || selected == null || target == null) status = tr(
                                            arabic, "افحص المود واختر مجلد الوجهة أولًا.", "Analyze the mod and select a destination folder first.",
                                        ) else confirmation = ConfirmDialog(
                                            tr(arabic, "تأكيد التثبيت", "Confirm installation"),
                                            tr(arabic,
                                                "الطريقة المكتشفة: ${currentReport.installMethod}. ستُنسخ ملفات المجموعة المحددة إلى الوجهة المختارة، مع نسخ الملفات الموجودة احتياطيًا. ستستمر العملية بالخلفية عند مغادرة الشاشة.",
                                                "Detected method: ${currentReport.installMethod}. Files in the selected group will be copied to the chosen destination with existing files backed up first. Work continues in the background.",
                                            ),
                                            tr(arabic, "تثبيت", "Install"),
                                        ) {
                                            submitOperation(OperationRequest(
                                                type = OperationType.INSTALL,
                                                source = selected,
                                                target = target,
                                                renameRules = renameRulesText,
                                                installCategory = installCategory,
                                            ))
                                        }
                                    },
                                )
                                Page.SCANNER -> ScannerPage(
                                    arabic, modFile, modTree, report,
                                    onPickFile = { chooseFile.launch(arrayOf("*/*")) },
                                    onPickFolder = { chooseFolder.launch(null) },
                                    onAnalyze = {
                                        val selected = source
                                        if (selected == null) status = tr(arabic, "اختر ملف ZIP أو مجلدًا لتحليله.", "Choose a ZIP or folder to analyze.")
                                        else submitOperation(OperationRequest(OperationType.SCAN, source = selected))
                                    },
                                )
                                Page.INSTALLED -> InstalledPage(
                                    arabic, installed.filter { it.installed },
                                    onToggle = { mod, enabled ->
                                        submitOperation(OperationRequest(OperationType.TOGGLE, modId = mod.id, enabled = enabled))
                                    },
                                    onUninstall = { mod -> confirmation = ConfirmDialog(
                                        tr(arabic, "إزالة المود", "Uninstall mod"),
                                        tr(arabic,
                                            "ستُستعاد الملفات الأصلية من النسخ الاحتياطية إن وجدت. لن تُحذف النسخ الاحتياطية.",
                                            "Original files will be restored from backups where available. Backup copies are retained.",
                                        ), tr(arabic, "إزالة", "Uninstall"),
                                    ) {
                                        submitOperation(OperationRequest(OperationType.UNINSTALL, modId = mod.id))
                                    } },
                                )
                                Page.OBB -> ObbPage(
                                    arabic, obbMain, obbPatch, obbModFile, obbModTree, obbOutput,
                                    newFilesTarget, obbPreview, renameRulesText, obbTextureVariant,
                                    onMain = { chooseMain.launch(arrayOf("*/*")) },
                                    onPatch = { choosePatch.launch(arrayOf("*/*")) },
                                    onModFile = { chooseObbModFile.launch(arrayOf("*/*")) },
                                    onModFolder = { chooseObbModTree.launch(null) },
                                    onOutput = { chooseObbOutput.launch(null) },
                                    onTarget = { newFilesTarget = it; obbPreview = null },
                                    onRenameRules = { renameRulesText = it; obbPreview = null },
                                    onTextureVariant = { obbTextureVariant = it; obbPreview = null },
                                    onPreview = {
                                        if (obbInputs(obbMain, obbPatch, obbMod, obbOutput, newFilesTarget) == null) status = tr(
                                            arabic, "اختر main.obb وpatch.obb والمود ومجلد الإخراج.", "Select main.obb, patch.obb, a mod, and an output folder.",
                                        ) else {
                                            obbPreview = null
                                            submitOperation(OperationRequest(
                                                type = OperationType.OBB_PREVIEW,
                                                source = obbMod,
                                                main = obbMain,
                                                patch = obbPatch,
                                                output = obbOutput,
                                                newFilesTarget = newFilesTarget,
                                                renameRules = renameRulesText,
                                                textureVariant = obbTextureVariant,
                                            ))
                                        }
                                    },
                                    onMerge = {
                                        if (obbInputs(obbMain, obbPatch, obbMod, obbOutput, newFilesTarget) == null || obbPreview == null) status = tr(arabic, "حلّل التغييرات أولًا ثم راجع المعاينة.", "Analyze and review the changes first.")
                                        else confirmation = ConfirmDialog(
                                            tr(arabic, "إنشاء نسخ OBB", "Create OBB copies"),
                                            tr(arabic,
                                                "سيُنشأ ملفان جديدان في مجلد الإخراج. لن تتغير ملفات المصدر. يعاد ضغط الأرشيفات؛ توافق اللعبة غير مضمون.",
                                                "Two new files will be created in the output folder. Sources remain untouched. Archives are recompressed; in-game compatibility is not guaranteed.",
                                            ), tr(arabic, "إنشاء", "Create"),
                                        ) {
                                            submitOperation(OperationRequest(
                                                type = OperationType.OBB_MERGE,
                                                source = obbMod,
                                                main = obbMain,
                                                patch = obbPatch,
                                                output = obbOutput,
                                                newFilesTarget = newFilesTarget,
                                                renameRules = renameRulesText,
                                                textureVariant = obbTextureVariant,
                                            ))
                                        }
                                    },
                                )
                                Page.BACKUPS -> BackupsPage(
                                    arabic, installed, installManager.backupsBytes(), installManager.logs(),
                                    onRestore = { mod -> confirmation = ConfirmDialog(
                                        tr(arabic, "استعادة نسخة احتياطية", "Restore backup"),
                                        tr(arabic,
                                            "ستُكتب الملفات الأصلية المحفوظة فوق أي ملفات موجودة في مساراتها. تابع فقط إذا كنت تريد ذلك.",
                                            "Saved originals will overwrite files currently at their original paths. Continue only if this is intended.",
                                        ), tr(arabic, "استعادة", "Restore"),
                                    ) {
                                        submitOperation(OperationRequest(OperationType.RESTORE_BACKUP, modId = mod.id))
                                    } },
                                )
                                Page.SETTINGS -> SettingsPage(arabic, dark, onDarkChange = {
                                    dark = it
                                    preferences.edit().putBoolean("dark", it).apply()
                                })
                            }
                        }
                    }
                }
            }

            confirmation?.let { dialog ->
                CompositionLocalProvider(LocalLayoutDirection provides if (arabic) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                    MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                        AlertDialog(
                            onDismissRequest = { confirmation = null },
                            title = { Text(dialog.title) },
                            text = { Text(dialog.message) },
                            confirmButton = {
                                Button(onClick = {
                                    confirmation = null
                                    dialog.onConfirm()
                                }) { Text(dialog.confirmLabel) }
                            },
                            dismissButton = { TextButton(onClick = { confirmation = null }) { Text(tr(arabic, "إلغاء", "Cancel")) } },
                        )
                    }
                }
            }
        }
    }

}

private data class ConfirmDialog(
    val title: String,
    val message: String,
    val confirmLabel: String,
    val onConfirm: () -> Unit,
)

private fun obbInputs(
    main: Uri?, patch: Uri?, mod: ModSource?, output: Uri?, target: String,
): ObbInputs? = if (main != null && patch != null && mod != null && output != null) {
    ObbInputs(main, patch, mod, output, target)
} else null

private fun installCategoryOptions(report: CompatibilityReport): List<String> =
    report.files.map { ModDetector.classifyFile(it).name }.distinct()

private fun installCategoryLabel(category: String, arabic: Boolean): String = when (category) {
    FileInstallKind.CLEO.name -> tr(arabic, "CLEO", "CLEO")
    FileInstallKind.AML_NATIVE.name -> tr(arabic, "AML / إضافات أصلية", "AML / native")
    FileInstallKind.MOD_LOADER.name -> tr(arabic, "Mod Loader", "Mod Loader")
    FileInstallKind.OBB_ASSET.name -> tr(arabic, "أصول OBB", "OBB assets")
    else -> tr(arabic, "أخرى", "Other")
}

private fun installMethodLabel(method: InstallMethod, arabic: Boolean): String = when (method) {
    InstallMethod.CLEO -> "CLEO"
    InstallMethod.AML_NATIVE -> "AML / ${tr(arabic, "ملفات أصلية", "native files")}"
    InstallMethod.MOD_LOADER -> "Mod Loader"
    InstallMethod.OBB_ASSETS -> tr(arabic, "أصول OBB", "OBB assets")
    InstallMethod.MIXED -> tr(arabic, "مختلط — اختر مجموعة", "Mixed — choose a group")
    InstallMethod.UNKNOWN -> tr(arabic, "غير معروف — تحقق يدويًا", "Unknown — review manually")
}

private fun tr(arabic: Boolean, ar: String, en: String): String = if (arabic) ar else en

private fun pageTitle(page: Page, arabic: Boolean): String = when (page) {
    Page.DASHBOARD -> tr(arabic, "الرئيسية", "Dashboard")
    Page.INSTALL -> tr(arabic, "تثبيت مود", "Install Mod")
    Page.SCANNER -> tr(arabic, "فحص التوافق", "Compatibility")
    Page.INSTALLED -> tr(arabic, "المودات المثبتة", "Installed")
    Page.OBB -> tr(arabic, "مدير OBB", "OBB Manager")
    Page.BACKUPS -> tr(arabic, "النسخ والسجل", "Backups")
    Page.SETTINGS -> tr(arabic, "الإعدادات", "Settings")
}

@Composable
private fun Dashboard(
    arabic: Boolean,
    installedCount: Int,
    target: Uri?,
    source: ModSource?,
    report: CompatibilityReport?,
    onNavigate: (Page) -> Unit,
    onPickModFile: () -> Unit,
    onPickModFolder: () -> Unit,
    onAnalyze: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr(arabic, "إدارة تعديلات GTA San Andreas", "Manage your GTA San Andreas mods"),
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(tr(arabic, "تثبيت موجّه، تقدير توافق، نسخ احتياطية، ومعالجة OBB آمنة.",
                "Guided installs, estimated compatibility, backups, and safe OBB processing."))
            Text(tr(arabic, "$installedCount مود مثبت", "$installedCount installed mods"),
                color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
        }
    }
    Spacer(Modifier.height(12.dp))
    Text(tr(arabic, "بداية سريعة", "Quick start"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onPickModFile, modifier = Modifier.weight(1f)) {
            Text(tr(arabic, "اختيار ZIP", "Select ZIP"))
        }
        OutlinedButton(onClick = onPickModFolder, modifier = Modifier.weight(1f)) {
            Text(tr(arabic, "اختيار مجلد", "Select folder"))
        }
    }
    Text(
        "${tr(arabic, "المصدر", "Source")}: ${source?.uri?.lastPathSegment ?: tr(arabic, "غير محدد", "Not selected")}",
        style = MaterialTheme.typography.bodySmall,
    )
    Button(onClick = onAnalyze, enabled = source != null, modifier = Modifier.fillMaxWidth()) {
        Text(tr(arabic, "فحص التوافق التقديري", "Run estimated compatibility scan"))
    }
    report?.let { RiskCard(it, arabic) }
    Spacer(Modifier.height(14.dp))
    listOf(Page.INSTALL, Page.SCANNER, Page.INSTALLED, Page.OBB, Page.BACKUPS, Page.SETTINGS).forEach { destination ->
        OutlinedButton(onClick = { onNavigate(destination) }, modifier = Modifier.fillMaxWidth()) {
            Text("${destination.icon}  ${pageTitle(destination, arabic)}")
        }
    }
    if (target == null) {
        Text(tr(arabic, "لم يتم اختيار مجلد تثبيت بعد.", "No install destination selected yet."),
            modifier = Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun OperationProgressCard(
    arabic: Boolean,
    info: WorkInfo,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDismiss: () -> Unit,
) {
    val active = info.state in setOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED)
    val percent = when (info.state) {
        WorkInfo.State.SUCCEEDED -> 100
        else -> info.progress.getInt("percent", 0).coerceIn(0, 100)
    }
    val paused = info.progress.getBoolean("paused", false)
    val stage = info.progress.getString("stage")
        ?: if (info.state == WorkInfo.State.ENQUEUED) tr(arabic, "في قائمة الانتظار", "Queued") else info.state.name
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text(tr(arabic, "عملية خلفية", "Background operation"), fontWeight = FontWeight.Bold)
                Text("$percent%", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            }
            LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
            Text("${if (paused) tr(arabic, "متوقف مؤقتًا", "Paused") else stage}" +
                info.progress.getString("detail")?.takeIf(String::isNotBlank)?.let { " · $it" }.orEmpty(),
                style = MaterialTheme.typography.bodySmall)
            Text(
                tr(arabic, "يمكن مغادرة التطبيق؛ ستبقى العملية محفوظة وتظهر هنا عند العودة.",
                    "You can leave the app; the operation continues and its progress appears here when you return."),
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (active && !paused) OutlinedButton(onClick = onPause) { Text(tr(arabic, "إيقاف مؤقت", "Pause")) }
                if (active && paused) Button(onClick = onResume) { Text(tr(arabic, "استئناف", "Resume")) }
                if (!active) TextButton(onClick = onDismiss) { Text(tr(arabic, "إخفاء", "Dismiss")) }
            }
        }
    }
}

@Composable
private fun InstallPage(
    arabic: Boolean, file: Uri?, folder: Uri?, target: Uri?, report: CompatibilityReport?,
    installCategory: String, renameRules: String,
    onPickFile: () -> Unit, onPickFolder: () -> Unit, onPickTarget: () -> Unit,
    onCategory: (String) -> Unit, onRenameRules: (String) -> Unit,
    onOpenObb: () -> Unit,
    onAnalyze: () -> Unit, onInstall: () -> Unit,
) {
    Text(tr(arabic, "اختر مجلدًا أو أرشيف ZIP. تُحفظ المسارات النسبية في مجلد تختاره عبر SAF؛ لا يملك التطبيق صلاحية تجاوز قيود Android/data.",
        "Choose a folder or ZIP. Relative paths are copied into a SAF-selected destination; Android storage protections are not bypassed."))
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onPickFolder, modifier = Modifier.weight(1f)) { Text(tr(arabic, "مجلد مود", "Mod folder")) }
        OutlinedButton(onClick = onPickFile, modifier = Modifier.weight(1f)) { Text(tr(arabic, "ملف ZIP", "ZIP file")) }
    }
    Text(selectionLabel(arabic, folder ?: file), style = MaterialTheme.typography.bodySmall)
    val targetLabel = when (installCategory) {
        FileInstallKind.CLEO.name -> tr(arabic, "مجلد CLEO scripts", "CLEO scripts folder")
        FileInstallKind.AML_NATIVE.name -> tr(arabic, "مجلد AML", "AML folder")
        FileInstallKind.MOD_LOADER.name -> tr(arabic, "مجلد Mod Loader", "Mod Loader folder")
        FileInstallKind.OBB_ASSET.name -> tr(arabic, "مجلد ملفات اللعبة أو Mod Loader", "Game assets or Mod Loader folder")
        else -> tr(arabic, "مجلد التثبيت", "Install folder")
    }
    OutlinedButton(onClick = onPickTarget, modifier = Modifier.fillMaxWidth()) { Text("${tr(arabic, "اختيار", "Choose")} $targetLabel") }
    Text("${tr(arabic, "الوجهة", "Destination")}: ${selectionLabel(arabic, target)}", style = MaterialTheme.typography.bodySmall)
    Button(onClick = onAnalyze, enabled = file != null || folder != null, modifier = Modifier.fillMaxWidth()) {
        Text(tr(arabic, "تحليل قبل التثبيت", "Analyze before installing"))
    }
    report?.let {
        RiskCard(it, arabic)
        val options = installCategoryOptions(it)
        if (options.size > 1) {
            Text(tr(arabic, "مجموعة الملفات المراد تثبيتها", "File group to install"), fontWeight = FontWeight.Bold)
            Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                options.forEach { option ->
                    val selected = installCategory == option
                    if (selected) Button(onClick = { onCategory(option) }, modifier = Modifier.padding(end = 6.dp)) {
                        Text(installCategoryLabel(option, arabic))
                    } else OutlinedButton(onClick = { onCategory(option) }, modifier = Modifier.padding(end = 6.dp)) {
                        Text(installCategoryLabel(option, arabic))
                    }
                }
            }
        } else Text("${tr(arabic, "طريقة التثبيت المكتشفة", "Detected install method")}: ${installMethodLabel(it.installMethod, arabic)}")
    }
    OutlinedTextField(
        value = renameRules,
        onValueChange = onRenameRules,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(tr(arabic, "قواعد إعادة تسمية اختيارية", "Optional rename rules")) },
        supportingText = {
            Text(tr(arabic, "سطر لكل قاعدة: المسار/القديم.dff -> المسار/الجديد.dff. اتركه فارغًا للمسارات الأصلية.",
                "One mapping per line: old/path.dff -> new/path.dff. Leave blank to keep original paths."))
        },
        minLines = 2,
        maxLines = 4,
    )
    val selectedCategory = report?.let { installCategoryOptions(it).firstOrNull { option -> option == installCategory } }
    if (report != null && selectedCategory == null) {
        Text(tr(arabic, "اختر مجموعة ملفات قبل المتابعة؛ لا تخلط طرق تثبيت مختلفة تلقائيًا.",
            "Choose a file group before continuing; different install methods are not combined automatically."),
            color = MaterialTheme.colorScheme.error)
    }
    if (selectedCategory == FileInstallKind.OBB_ASSET.name) {
        Button(onClick = onOpenObb, enabled = report != null, modifier = Modifier.fillMaxWidth()) {
            Text(tr(arabic, "متابعة إلى مدير OBB", "Continue in OBB Manager"))
        }
    } else {
        Button(onClick = onInstall, enabled = report != null && selectedCategory != null && target != null, modifier = Modifier.fillMaxWidth()) {
            Text(tr(arabic, "تثبيت مع نسخة احتياطية", "Install with backup"))
        }
    }
    NoteCard(arabic, tr(arabic,
        "يصنّف التطبيق CLEO وAML وMod Loader وأصول OBB من أسماء الملفات والمجلدات. اختر الوجهة المناسبة يدويًا. لا تُرسل سكربتات CLEO إلى OBB.",
        "Detection uses file extensions and folder names to separate CLEO, AML, Mod Loader, and OBB assets. Choose the matching destination manually; CLEO scripts should not be put into an OBB."))
}

@Composable
private fun ScannerPage(
    arabic: Boolean, file: Uri?, folder: Uri?, report: CompatibilityReport?,
    onPickFile: () -> Unit, onPickFolder: () -> Unit, onAnalyze: () -> Unit,
) {
    Text(tr(arabic, "يفحص الامتدادات والمسارات المكررة وسلامة ZIP وبعض إشارات المتطلبات. لا يمكن لتحليل الملفات التنبؤ بكل أعطال وقت التشغيل.",
        "Checks extensions, duplicate paths, ZIP integrity, and some dependency hints. Static file checks cannot predict every runtime crash."))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onPickFolder, modifier = Modifier.weight(1f)) { Text(tr(arabic, "مجلد", "Folder")) }
        OutlinedButton(onClick = onPickFile, modifier = Modifier.weight(1f)) { Text(tr(arabic, "ZIP", "ZIP")) }
    }
    Button(onClick = onAnalyze, enabled = file != null || folder != null, modifier = Modifier.fillMaxWidth()) {
        Text(tr(arabic, "تحليل تقدير التوافق", "Analyze estimated compatibility"))
    }
    report?.let { RiskCard(it, arabic) }
}

@Composable
private fun RiskCard(report: CompatibilityReport, arabic: Boolean) {
    val color = when (report.risk) {
        RiskLevel.GREEN -> Color(0xFF218838)
        RiskLevel.YELLOW -> Color(0xFFD49A00)
        RiskLevel.RED -> Color(0xFFC62828)
    }
    Card(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(tr(arabic, "التوافق التقديري", "Estimated Compatibility"),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("${report.risk.name} — ${when (report.risk) {
                RiskLevel.GREEN -> tr(arabic, "مخاطر منخفضة", "Low Risk")
                RiskLevel.YELLOW -> tr(arabic, "احتمال وجود مشاكل", "Possible Issues")
                RiskLevel.RED -> tr(arabic, "مخاطر مرتفعة", "High Risk")
            }}", color = color, fontWeight = FontWeight.Bold)
            Text("${report.files.size} ${tr(arabic, "ملفًا", "files")} · ${formatBytes(report.totalBytes)}")
            Text("${tr(arabic, "طريقة التثبيت المقترحة", "Detected install method")}: ${installMethodLabel(report.installMethod, arabic)}")
            report.architectureEvidence.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            report.detectedMethods.forEach { (method, count) -> Text("• $method ($count)") }
            if (report.findings.isEmpty()) Text(tr(arabic,
                "لم تُكتشف مشاكل ضمن الفحوص المتاحة. هذا لا يضمن التوافق أو يمنع الأعطال.",
                "No issues were found by available checks. This does not guarantee compatibility or prevent crashes."))
            report.findings.forEach { finding ->
                val prefix = when (finding.level) {
                    FindingLevel.CONFIRMED -> tr(arabic, "مؤكد", "Confirmed")
                    FindingLevel.POTENTIAL -> tr(arabic, "محتمل", "Potential")
                    FindingLevel.UNKNOWN -> tr(arabic, "غير معروف", "Unknown")
                }
                Text("• $prefix: ${finding.message}", style = MaterialTheme.typography.bodySmall)
            }
            report.files.take(30).forEach { file ->
                val extension = file.path.substringAfterLast('.', "")
                val handler = ModHandlerRegistry.handler(extension)
                Text("${file.path} — ${handler?.label ?: "Unknown file type"}",
                    style = MaterialTheme.typography.labelSmall)
                handler?.let { Text(it.note, style = MaterialTheme.typography.bodySmall) }
            }
            if (report.files.size > 30) Text("+ ${report.files.size - 30} ${tr(arabic, "ملفات أخرى", "more files")}")
        }
    }
}

@Composable
private fun InstalledPage(
    arabic: Boolean, mods: List<InstalledMod>,
    onToggle: (InstalledMod, Boolean) -> Unit, onUninstall: (InstalledMod) -> Unit,
) {
    if (mods.isEmpty()) Text(tr(arabic, "لا توجد مودات مسجلة. ثبّت المودات من قسم التثبيت لتتبع ملكية ملفاتها.",
        "No tracked mods. Install from the Install section to record file ownership."))
    mods.forEach { mod ->
        Card(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(mod.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("${mod.files.size} ${tr(arabic, "ملف", "files")} · ${DateFormat.getDateTimeInstance().format(Date(mod.installedAt))}",
                    style = MaterialTheme.typography.bodySmall)
                Text(mod.files.take(4).joinToString("\n") { "• ${it.path}" }, style = MaterialTheme.typography.bodySmall)
                if (mod.files.size > 4) Text("+ ${mod.files.size - 4}", style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr(arabic, "مفعّل", "Enabled"))
                    Switch(checked = mod.enabled, onCheckedChange = { onToggle(mod, it) })
                    Spacer(Modifier.width(8.dp))
                    TextButton(onClick = { onUninstall(mod) }) { Text(tr(arabic, "إزالة", "Uninstall")) }
                }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun ObbPage(
    arabic: Boolean, main: Uri?, patch: Uri?, modFile: Uri?, modTree: Uri?, output: Uri?,
    newFilesTarget: String, preview: ArchivePreview?, renameRules: String, textureVariant: String,
    onRenameRules: (String) -> Unit, onTextureVariant: (String) -> Unit,
    onMain: () -> Unit, onPatch: () -> Unit, onModFile: () -> Unit, onModFolder: () -> Unit,
    onOutput: () -> Unit, onTarget: (String) -> Unit, onPreview: () -> Unit, onMerge: () -> Unit,
) {
    val previewRequester = remember { BringIntoViewRequester() }
    LaunchedEffect(preview) {
        if (preview != null) previewRequester.bringIntoView()
    }
    Text(tr(arabic, "ينشئ أرشيفات جديدة ويتحقق من سلامة ZIP والمسارات المكررة. لا يلمس ملفات OBB الأصلية. إعادة الضغط قد لا تكون متوافقة مع تنسيق اللعبة.",
        "Creates new archives and verifies ZIP integrity and duplicate paths. Source OBBs are untouched. Recompression may not match the game's expected archive format."))
    SelectionButton(arabic, "1. main.obb", main, onMain)
    SelectionButton(arabic, "2. patch.obb", patch, onPatch)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onModFolder, modifier = Modifier.weight(1f)) { Text(tr(arabic, "مجلد المود", "Mod folder")) }
        OutlinedButton(onClick = onModFile, modifier = Modifier.weight(1f)) { Text(tr(arabic, "ZIP المود", "Mod ZIP")) }
    }
    Text(selectionLabel(arabic, modTree ?: modFile), style = MaterialTheme.typography.bodySmall)
    SelectionButton(arabic, tr(arabic, "مجلد الإخراج", "Output folder"), output, onOutput)
    Text(tr(arabic, "إضافة المسارات الجديدة إلى", "Put new paths in"))
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { onTarget("patch") }) { Text("${if (newFilesTarget == "patch") "✓ " else ""}patch.obb") }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(onClick = { onTarget("main") }) { Text("${if (newFilesTarget == "main") "✓ " else ""}main.obb") }
    }
    Text(tr(arabic, "صيغة اسم ملف نسيج بديلة", "Optional texture filename variant"),
        style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        listOf("" to "None", "ETC" to "ETC", "PVR" to "PVR", "DXT" to "DXT").forEach { (value, label) ->
            if (textureVariant == value) Button(onClick = { onTextureVariant(value) }) { Text(label) }
            else OutlinedButton(onClick = { onTextureVariant(value) }) { Text(label) }
        }
    }
    Text(
        tr(arabic,
            "يغيّر هذا الخيار الاسم فقط: filename.rename.dat ← filename.etc.dat / filename.pvr.dat / filename.dxt.dat. لا يحوّل بيانات النسيج ولا يكتشف دعم CPU/GPU؛ اختره فقط إذا كانت بيانات المود مشفّرة مسبقًا للصيغة المستهدفة.",
            "This changes the filename only: filename.rename.dat → filename.etc.dat / filename.pvr.dat / filename.dxt.dat. It does not convert texture data or detect CPU/GPU support; use only when the mod already contains data encoded for that target format."),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
    )
    OutlinedTextField(
        value = renameRules,
        onValueChange = onRenameRules,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(tr(arabic, "إعادة تسمية المسارات (اختياري)", "Optional path renames")) },
        supportingText = {
            Text(tr(arabic, "سطر لكل قاعدة: المسار/القديم.dat -> المسار/الجديد.dat. مثال: texdb/file.rename.dat -> texdb/file.pvr.dat.",
                "One mapping per line: path/old.dat -> path/new.dat. Example: texdb/file.rename.dat -> texdb/file.pvr.dat."))
        },
        minLines = 2,
        maxLines = 4,
    )
    Button(onClick = onPreview, modifier = Modifier.fillMaxWidth()) { Text(tr(arabic, "فحص ومعاينة التغييرات", "Analyze and preview changes")) }
    preview?.let { value ->
        var visibleChanges by remember(value.changes.size) { mutableStateOf(40) }
        Card(
            Modifier.fillMaxWidth().padding(vertical = 8.dp)
                .bringIntoViewRequester(previewRequester),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(tr(arabic, "معاينة OBB", "OBB preview"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("main: ${value.mainEntries} · patch: ${value.patchEntries} · mod: ${value.modFiles}")
                Text("${tr(arabic, "استبدالات main", "main replacements")}: ${value.replaceMain}")
                Text("${tr(arabic, "استبدالات patch", "patch replacements")}: ${value.replacePatch}")
                Text("${tr(arabic, "إضافات", "Additions")}: ${value.additions} → $newFilesTarget.obb")
                Text(
                    "${tr(arabic, "مجلد إخراج الملفات الجديدة", "Output folder for generated files")}: " +
                        selectionLabel(arabic, output),
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(onClick = onMerge, enabled = output != null, modifier = Modifier.fillMaxWidth()) {
                    Text(tr(arabic, "متابعة وإنشاء ملفات OBB", "Continue and build OBB files"))
                }
                if (output == null) {
                    Text(
                        tr(arabic, "اختر مجلد الإخراج أعلاه للمتابعة.", "Select an output folder above to continue."),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (value.excludedFiles.isNotEmpty()) {
                    Text(tr(arabic, "لن تدخل هذه الملفات إلى OBB (مسار تثبيت مختلف):", "Excluded from OBB (use their detected install route):"),
                        fontWeight = FontWeight.Bold)
                    value.excludedFiles.take(30).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                    if (value.excludedFiles.size > 30) Text("+ ${value.excludedFiles.size - 30}")
                }
                value.changes.take(visibleChanges).forEach { change ->
                    val action = when {
                        change.additionTarget != null -> tr(arabic, "إضافة إلى ${change.additionTarget}", "Add to ${change.additionTarget}")
                        change.replaceMain && change.replacePatch -> tr(arabic, "استبدال في main وpatch", "Replace in main and patch")
                        change.replaceMain -> tr(arabic, "استبدال في main", "Replace in main")
                        else -> tr(arabic, "استبدال في patch", "Replace in patch")
                    }

                    Text("• $action: ${change.path}", style = MaterialTheme.typography.bodySmall)
                }
                if (visibleChanges < value.changes.size) {
                    TextButton(onClick = { visibleChanges = (visibleChanges + 40).coerceAtMost(value.changes.size) }) {
                        Text(tr(arabic, "عرض المزيد (${value.changes.size - visibleChanges})", "Show more (${value.changes.size - visibleChanges})"))
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectionButton(arabic: Boolean, label: String, uri: Uri?, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Text("$label: ${selectionLabel(arabic, uri)}", maxLines = 1)
    }
}

@Composable
private fun BackupsPage(arabic: Boolean, mods: List<InstalledMod>, bytes: Long, logs: List<String>, onRestore: (InstalledMod) -> Unit) {
    Text("${tr(arabic, "مساحة النسخ الاحتياطية المحفوظة", "Retained backup storage")}: ${formatBytes(bytes)}")
    Text(tr(arabic, "تُحفظ النسخ داخل مساحة التطبيق الخاصة ولا تُحذف تلقائيًا. لا تُنسخ تلقائيًا إلى مجلد مشترك.",
        "Backups are kept in private app storage and are not deleted automatically. They are not automatically exported to shared storage."),
        style = MaterialTheme.typography.bodySmall)
    mods.filter { mod -> mod.files.any { it.backup != null } }.forEach { mod ->
        Card(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
            Column(Modifier.padding(14.dp)) {
                Text(mod.name, fontWeight = FontWeight.Bold)
                Text("${mod.files.count { it.backup != null }} ${tr(arabic, "ملفًا محفوظًا", "backed-up files")}")
                if (!mod.installed) TextButton(onClick = { onRestore(mod) }) {
                    Text(tr(arabic, "استعادة الملفات الأصلية", "Restore original files"))
                } else Text(tr(arabic, "أزل المود أولًا قبل الاستعادة.", "Uninstall the mod before restoring these files."),
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    Text(tr(arabic, "سجل العمليات", "Operation history"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    logs.take(30).forEach { Text("• ${it.substringAfter('|')}", style = MaterialTheme.typography.bodySmall) }
    if (logs.isEmpty()) Text(tr(arabic, "لا يوجد سجل بعد.", "No history yet."))
}

@Composable
private fun SettingsPage(arabic: Boolean, dark: Boolean, onDarkChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
        Text(tr(arabic, "المظهر الداكن", "Dark theme"))
        Switch(checked = dark, onCheckedChange = onDarkChange)
    }
    Text(tr(arabic, "اللغة", "Language"), fontWeight = FontWeight.Bold)
    Text(tr(arabic, "العربية (يُغيّر زر اللغة أعلى الشاشة بين العربية والإنجليزية).",
        "English (use the language switch in the top bar to change between English and Arabic)."))
    Spacer(Modifier.height(12.dp))
    NoteCard(arabic,
        tr(arabic, "التطبيق يعمل عبر منتقي الملفات الرسمي ولا يطلب صلاحية تخزين شاملة. المجلدات التي تستطيع اختيارها تعتمد على إصدار Android ومزوّد الملفات.",
            "The app uses Android's Storage Access Framework and requests no broad storage permission. Accessible folders depend on Android and the document provider."))
}

@Composable
private fun NoteCard(arabic: Boolean, text: String) {
    Card(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(text, Modifier.padding(14.dp), style = MaterialTheme.typography.bodySmall)
    }
}

private fun selectionLabel(arabic: Boolean, uri: Uri?): String =
    uri?.lastPathSegment?.substringAfterLast('/') ?: tr(arabic, "غير محدد", "Not selected")
