package com.mido.gtasa.modmanager

import android.content.Intent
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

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
            var busy by remember { mutableStateOf(false) }
            var status by remember { mutableStateOf("") }
            var modFile by rememberSaveable { mutableStateOf<Uri?>(null) }
            var modTree by rememberSaveable { mutableStateOf<Uri?>(null) }
            var installTarget by rememberSaveable { mutableStateOf<Uri?>(null) }
            var report by remember { mutableStateOf<CompatibilityReport?>(null) }
            var obbMain by rememberSaveable { mutableStateOf<Uri?>(null) }
            var obbPatch by rememberSaveable { mutableStateOf<Uri?>(null) }
            var obbModFile by rememberSaveable { mutableStateOf<Uri?>(null) }
            var obbModTree by rememberSaveable { mutableStateOf<Uri?>(null) }
            var obbOutput by rememberSaveable { mutableStateOf<Uri?>(null) }
            var newFilesTarget by remember { mutableStateOf("patch") }
            var obbPreview by remember { mutableStateOf<ArchivePreview?>(null) }
            var installed by remember { mutableStateOf(installManager.all()) }
            var confirmation by remember { mutableStateOf<ConfirmDialog?>(null) }
            val scope = rememberCoroutineScope()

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

            fun <T> runTask(label: String, work: suspend () -> T, success: (T) -> Unit) {
                if (busy) return
                scope.launch {
                    busy = true
                    status = label
                    try {
                        val result = work()
                        success(result)
                    } catch (error: Exception) {
                        status = "${tr(arabic, "فشلت العملية", "Operation failed")}: ${error.message ?: error.javaClass.simpleName}"
                    } finally {
                        busy = false
                    }
                }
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
                            if (busy) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    CircularProgressIndicator(modifier = Modifier.width(22.dp).height(22.dp), strokeWidth = 2.dp)
                                    Text(status.ifBlank { tr(arabic, "جارٍ التنفيذ...", "Working...") })
                                }
                                Spacer(Modifier.height(12.dp))
                            } else if (status.isNotBlank()) {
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
                                        else runTask(tr(arabic, "جارٍ فحص ملفات المود...", "Scanning mod files..."),
                                            { withContext(Dispatchers.IO) { analyze(selected) } }, {
                                                report = it
                                                status = tr(arabic, "اكتمل تقدير التوافق.", "Estimated compatibility analysis complete.")
                                            })
                                    },
                                )
                                Page.INSTALL -> InstallPage(
                                    arabic, modFile, modTree, installTarget, report,
                                    onPickFile = { chooseFile.launch(arrayOf("*/*")) },
                                    onPickFolder = { chooseFolder.launch(null) },
                                    onPickTarget = { chooseInstallTarget.launch(null) },
                                    onAnalyze = {
                                        val selected = source
                                        if (selected == null) status = tr(arabic, "اختر ملف ZIP أو مجلد مود أولًا.", "Choose a ZIP or mod folder first.")
                                        else runTask(tr(arabic, "جارٍ فحص ملفات المود...", "Scanning mod files..."),
                                            { withContext(Dispatchers.IO) { analyze(selected) } }, {
                                                report = it
                                                status = tr(arabic, "اكتمل تقدير التوافق.", "Estimated compatibility analysis complete.")
                                            })
                                    },
                                    onInstall = {
                                        val currentReport = report
                                        val target = installTarget
                                        if (currentReport == null || target == null) status = tr(
                                            arabic, "افحص المود واختر مجلد التثبيت أولًا.", "Analyze the mod and select a destination folder first.",
                                        ) else confirmation = ConfirmDialog(
                                            tr(arabic, "تأكيد التثبيت", "Confirm installation"),
                                            tr(arabic,
                                                "سيُنسخ ${currentReport.files.size} ملفًا إلى المجلد المختار. ستُنسخ الملفات الموجودة احتياطيًا أولًا. تابع فقط بعد مراجعة تقدير التوافق.",
                                                "${currentReport.files.size} files will be copied to the selected folder. Existing files are backed up first. Continue only after reviewing the estimated compatibility.",
                                            ),
                                            tr(arabic, "تثبيت", "Install"),
                                        ) {
                                            runTask(tr(arabic, "جارٍ نسخ الملفات وإنشاء النسخ الاحتياطية...", "Copying files and creating backups..."),
                                                {
                                                    withContext(Dispatchers.IO) {
                                                        installManager.install(currentReport, target) { }
                                                    }
                                                }, {
                                                    installed = installManager.all()
                                                    status = tr(arabic, "اكتمل التثبيت وتم تسجيل ملكية الملفات.", "Installed; file ownership and backups were recorded.")
                                                })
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
                                        else runTask(tr(arabic, "جارٍ فحص بنية الملفات...", "Inspecting file structure..."),
                                            { withContext(Dispatchers.IO) { analyze(selected) } }, {
                                                report = it
                                                status = tr(arabic, "النتيجة تقديرية وليست ضمانًا للتشغيل.", "This estimate is not a guarantee of runtime compatibility.")
                                            })
                                    },
                                )
                                Page.INSTALLED -> InstalledPage(
                                    arabic, installed.filter { it.installed },
                                    onToggle = { mod, enabled ->
                                        runTask(tr(arabic, "جارٍ تحديث حالة المود...", "Updating mod state..."),
                                            { withContext(Dispatchers.IO) { installManager.setEnabled(mod.id, enabled) } }, {
                                                installed = installManager.all()
                                                status = tr(arabic, "تم تحديث الحالة.", "Mod state updated.")
                                            })
                                    },
                                    onUninstall = { mod -> confirmation = ConfirmDialog(
                                        tr(arabic, "إزالة المود", "Uninstall mod"),
                                        tr(arabic,
                                            "ستُستعاد الملفات الأصلية من النسخ الاحتياطية إن وجدت. لن تُحذف النسخ الاحتياطية.",
                                            "Original files will be restored from backups where available. Backup copies are retained.",
                                        ), tr(arabic, "إزالة", "Uninstall"),
                                    ) {
                                        runTask(tr(arabic, "جارٍ استعادة الملفات...", "Restoring files..."),
                                            { withContext(Dispatchers.IO) { installManager.uninstall(mod.id) } }, {
                                                installed = installManager.all()
                                                status = tr(arabic, "تمت الإزالة واستعادة الملفات الأصلية.", "Uninstalled and restored original files.")
                                            })
                                    } },
                                )
                                Page.OBB -> ObbPage(
                                    arabic, obbMain, obbPatch, obbModFile, obbModTree, obbOutput,
                                    newFilesTarget, obbPreview,
                                    onMain = { chooseMain.launch(arrayOf("*/*")) },
                                    onPatch = { choosePatch.launch(arrayOf("*/*")) },
                                    onModFile = { chooseObbModFile.launch(arrayOf("*/*")) },
                                    onModFolder = { chooseObbModTree.launch(null) },
                                    onOutput = { chooseObbOutput.launch(null) },
                                    onTarget = { newFilesTarget = it },
                                    onPreview = {
                                        val inputs = obbInputs(obbMain, obbPatch, obbMod, obbOutput, newFilesTarget)
                                        if (inputs == null) status = tr(arabic, "اختر main.obb وpatch.obb والمود ومجلد الإخراج.", "Select main.obb, patch.obb, a mod, and an output folder.")
                                        else runTask(tr(arabic, "جارٍ تحليل الأرشيفات...", "Analyzing archives..."),
                                            { withContext(Dispatchers.IO) { ObbMerger.preview(this@MainActivity, inputs) } }, {
                                                obbPreview = it
                                                status = tr(arabic, "اكتمل التحليل. راجع المسارات قبل الدمج.", "Analysis complete. Review paths before merging.")
                                            })
                                    },
                                    onMerge = {
                                        val inputs = obbInputs(obbMain, obbPatch, obbMod, obbOutput, newFilesTarget)
                                        if (inputs == null || obbPreview == null) status = tr(arabic, "حلّل التغييرات أولًا ثم راجع المعاينة.", "Analyze and review the changes first.")
                                        else confirmation = ConfirmDialog(
                                            tr(arabic, "إنشاء نسخ OBB", "Create OBB copies"),
                                            tr(arabic,
                                                "سيُنشأ ملفان جديدان في مجلد الإخراج. لن تتغير ملفات المصدر. يعاد ضغط الأرشيفات؛ توافق اللعبة غير مضمون.",
                                                "Two new files will be created in the output folder. Sources remain untouched. Archives are recompressed; in-game compatibility is not guaranteed.",
                                            ), tr(arabic, "إنشاء", "Create"),
                                        ) {
                                            runTask(tr(arabic, "جارٍ إنشاء الأرشيفات والتحقق منها...", "Writing and verifying archives..."),
                                                { withContext(Dispatchers.IO) { ObbMerger.merge(this@MainActivity, inputs) } }, { result ->
                                                    obbPreview = result.preview
                                                        installManager.recordEvent(
                                                            "Created ${result.mainName} and ${result.patchName}; " +
                                                                "${result.preview.replaceMain} main replacements, " +
                                                                "${result.preview.replacePatch} patch replacements, " +
                                                                "${result.preview.additions} additions." +
                                                                if (result.warnings.isEmpty()) "" else " Warnings: ${result.warnings.joinToString()}",
                                                        )
                                                    status = tr(arabic,
                                                        "تم التحقق من الناتج: ${result.mainName} و${result.patchName}.",
                                                        "Verified outputs: ${result.mainName} and ${result.patchName}.",
                                                        ) + if (result.warnings.isEmpty()) "" else " ${result.warnings.joinToString()}"
                                                })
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
                                        runTask(tr(arabic, "جارٍ استعادة النسخة...", "Restoring backup..."),
                                            { withContext(Dispatchers.IO) { installManager.restoreBackup(mod.id) } }, {
                                                status = tr(arabic, "تمت الاستعادة. بقيت النسخة الاحتياطية محفوظة.", "Restored. The backup copy was retained.")
                                            })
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

    private fun analyze(source: ModSource): CompatibilityReport {
        val ownedPaths = installManager.all().filter { it.installed }.flatMap { it.files }.map { it.path }.toSet()
        return ModAnalyzer.analyze(this, source, ownedPaths)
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
private fun InstallPage(
    arabic: Boolean, file: Uri?, folder: Uri?, target: Uri?, report: CompatibilityReport?,
    onPickFile: () -> Unit, onPickFolder: () -> Unit, onPickTarget: () -> Unit,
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
    OutlinedButton(onClick = onPickTarget, modifier = Modifier.fillMaxWidth()) { Text(tr(arabic, "اختيار مجلد التثبيت / Mod Loader", "Choose install / Mod Loader folder")) }
    Text("${tr(arabic, "الوجهة", "Destination")}: ${selectionLabel(arabic, target)}", style = MaterialTheme.typography.bodySmall)
    Button(onClick = onAnalyze, enabled = file != null || folder != null, modifier = Modifier.fillMaxWidth()) {
        Text(tr(arabic, "تحليل قبل التثبيت", "Analyze before installing"))
    }
    report?.let { RiskCard(it, arabic) }
    Button(onClick = onInstall, enabled = report != null && target != null, modifier = Modifier.fillMaxWidth()) {
        Text(tr(arabic, "تثبيت مع نسخة احتياطية", "Install with backup"))
    }
    NoteCard(arabic, tr(arabic,
        "لا تُعدّل الملفات الأصلية المحمية ولا تُفسّر ملفات IMG أو ملفات البيانات داخليًا. استخدم وجهة مناسبة لطريقة المود، مثل مجلد Mod Loader أو AML الذي أعدّه المستخدم.",
        "This copies files and preserves their relative paths; it does not rewrite protected game files or parse IMG/data internals. Choose a destination that matches the mod's method (for example, a user-configured Mod Loader / AML folder)."))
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
private fun ObbPage(
    arabic: Boolean, main: Uri?, patch: Uri?, modFile: Uri?, modTree: Uri?, output: Uri?,
    newFilesTarget: String, preview: ArchivePreview?,
    onMain: () -> Unit, onPatch: () -> Unit, onModFile: () -> Unit, onModFolder: () -> Unit,
    onOutput: () -> Unit, onTarget: (String) -> Unit, onPreview: () -> Unit, onMerge: () -> Unit,
) {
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
    Button(onClick = onPreview, modifier = Modifier.fillMaxWidth()) { Text(tr(arabic, "فحص ومعاينة التغييرات", "Analyze and preview changes")) }
    preview?.let { value ->
        var visibleChanges by remember(value.changes.size) { mutableStateOf(40) }
        Card(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(tr(arabic, "معاينة OBB", "OBB preview"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("main: ${value.mainEntries} · patch: ${value.patchEntries} · mod: ${value.modFiles}")
                Text("${tr(arabic, "استبدالات main", "main replacements")}: ${value.replaceMain}")
                Text("${tr(arabic, "استبدالات patch", "patch replacements")}: ${value.replacePatch}")
                Text("${tr(arabic, "إضافات", "Additions")}: ${value.additions} → $newFilesTarget.obb")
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
        Button(onClick = onMerge, modifier = Modifier.fillMaxWidth()) { Text(tr(arabic, "إنشاء ملفات OBB الجديدة", "Build new OBB files")) }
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

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = units.first()
    for (next in units) {
        value /= 1024.0
        unit = next
        if (value < 1024 || next == units.last()) break
    }
    return "%.1f %s".format(value, unit)
}
