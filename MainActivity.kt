package com.mido.gtaobbmerger

import android.app.Activity
import android.os.Bundle
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.*
import android.graphics.Typeface
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class MainActivity : Activity() {
    private var mainObb: Uri? = null
    private var patchObb: Uri? = null
    private var modTree: Uri? = null
    private var outputTree: Uri? = null
    private var newFilesTarget = "patch"
    private lateinit var status: TextView
    private val MAIN = 1; private val PATCH = 2; private val MOD = 3; private val OUTPUT = 4
    data class ModFile(val path: String, val uri: Uri)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply { orientation = 1; setPadding(24, 24, 24, 24) }
        layout.addView(TextView(this).apply { text = "GTA OBB Merger v0.2"; textSize = 24f; typeface = Typeface.DEFAULT_BOLD })
        layout.addView(TextView(this).apply { text = "ينشئ نسخ OBB جديدة ولا يغيّر الملفات الأصلية."; textSize = 15f })
        addButton(layout, "1) اختيار main.obb") { pickFile(MAIN) }
        addButton(layout, "2) اختيار patch.obb") { pickFile(PATCH) }
        addButton(layout, "3) اختيار مجلد Proper Fixes") { pickTree(MOD) }
        addButton(layout, "4) اختيار مجلد الإخراج") { pickTree(OUTPUT) }
        layout.addView(TextView(this).apply { text = "الملفات الجديدة غير الموجودة في OBB:"; setPadding(0, 12, 0, 0) })
        val radio = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        radio.addView(RadioButton(this).apply { text = "patch.obb"; isChecked = true; setOnClickListener { newFilesTarget = "patch" } })
        radio.addView(RadioButton(this).apply { text = "main.obb"; setOnClickListener { newFilesTarget = "main" } })
        layout.addView(radio)
        addButton(layout, "5) فحص المسارات ودمج الملفات") { merge() }
        status = TextView(this).apply { text = "اختَر الملفات والمجلدات بالترتيب."; textSize = 14f; setPadding(0, 18, 0, 0) }
        layout.addView(ScrollView(this).apply { addView(status) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(layout)
    }

    private fun addButton(parent: LinearLayout, label: String, action: () -> Unit) {
        parent.addView(Button(this).apply { text = label; isAllCaps = false; setOnClickListener { action() } })
    }
    private fun pickFile(code: Int) {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*" }, code)
    }
    private fun pickTree(code: Int) { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), code) }

    @Deprecated("SAF result callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val flags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        try { contentResolver.takePersistableUriPermission(uri, flags) } catch (_: Exception) {}
        when (requestCode) { MAIN -> mainObb = uri; PATCH -> patchObb = uri; MOD -> modTree = uri; OUTPUT -> outputTree = uri }
        status.text = "تم تحديد العنصر. main=${mainObb != null}, patch=${patchObb != null}, المود=${modTree != null}, الإخراج=${outputTree != null}"
    }

    private fun merge() {
        val main = mainObb; val patch = patchObb; val mod = modTree; val output = outputTree
        if (main == null || patch == null || mod == null || output == null) { status.text = "اختَر الملفات الأربعة أولًا."; return }
        status.text = "جاري فحص الملفات ودمجها... لا تغلق التطبيق."
        Thread {
            val message = try {
                val mods = listModFiles(mod)
                require(mods.isNotEmpty()) { "مجلد المود فارغ." }
                val map = mods.associateBy { it.path }
                require(map.size == mods.size) { "توجد مسارات مكررة في المود." }
                val mainPaths = scan(main)
                val patchPaths = scan(patch)
                val all = mainPaths + patchPaths
                val additions = map.keys - all
                val mainReplaced = map.keys.intersect(mainPaths).size
                val patchReplaced = map.keys.intersect(patchPaths).size
                val mainOut = createOutput(output, "main_merged.obb")
                val patchOut = createOutput(output, "patch_merged.obb")
                try {
                    writeArchive(main, mainOut, map, if (newFilesTarget == "main") additions else emptySet())
                    writeArchive(patch, patchOut, map, if (newFilesTarget == "patch") additions else emptySet())
                } catch (e: Exception) {
                    try { DocumentsContract.deleteDocument(contentResolver, mainOut) } catch (_: Exception) {}
                    try { DocumentsContract.deleteDocument(contentResolver, patchOut) } catch (_: Exception) {}
                    throw e
                }
                "اكتمل إنشاء ملفات OBB جديدة.\nملفات المود: ${mods.size}\nاستبدالات main: $mainReplaced\nاستبدالات patch: $patchReplaced\nملفات جديدة أُضيفت إلى $newFilesTarget.obb: ${additions.size}\n\nالناتج: main_merged.obb و patch_merged.obb\nالأصل لم يتغير. اختبر الناتج مع نسخة احتياطية؛ توافق إعادة بناء ZIP مع اللعبة غير مضمون بعد."
            } catch (e: Exception) { "فشل الدمج: ${e.javaClass.simpleName}: ${e.message}\nلم يتم تعديل ملفات OBB الأصلية." }
            runOnUiThread { status.text = message }
        }.start()
    }

    private fun listModFiles(tree: Uri): List<ModFile> {
        val result = mutableListOf<ModFile>()
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        walk(tree, root, "", result)
        return result
    }
    private fun walk(tree: Uri, folder: Uri, prefix: String, out: MutableList<ModFile>) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(folder))
        contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0); val name = c.getString(1) ?: continue; val mime = c.getString(2)
                if (name.contains("/") || name.contains("\\") || name == "." || name == "..") continue
                val child = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                val path = if (prefix.isEmpty()) name else "$prefix/$name"
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) walk(tree, child, path, out)
                else out.add(ModFile(safePath(path), child))
            }
        } ?: error("تعذرت قراءة مجلد المود")
    }
    private fun safePath(value: String): String {
        val p = value.replace('\\', '/').trimStart('/')
        require(p.isNotBlank() && p.split('/').none { it.isBlank() || it == ".." }) { "مسار غير صالح: $value" }
        return p
    }
    private fun scan(uri: Uri): Set<String> {
        val found = linkedSetOf<String>()
        contentResolver.openInputStream(uri).use { raw ->
            require(raw != null) { "تعذر فتح ملف OBB" }
            ZipInputStream(raw).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    val name = safePath(e.name)
                    if (!e.isDirectory) {
                        require(found.add(name)) { "مسار مكرر داخل OBB: $name" }
                        val b = ByteArray(65536); while (zip.read(b) != -1) { }
                    }
                    zip.closeEntry()
                }
            }
        }
        require(found.isNotEmpty()) { "الملف لا يبدو أرشيف ZIP صالحًا." }
        return found
    }
    private fun createOutput(tree: Uri, name: String): Uri {
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            while (c.moveToNext()) if (c.getString(1) == name) DocumentsContract.deleteDocument(contentResolver, DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)))
        }
        return DocumentsContract.createDocument(contentResolver, parent, "application/octet-stream", name) ?: error("تعذر إنشاء $name")
    }
    private fun writeArchive(source: Uri, destination: Uri, mods: Map<String, ModFile>, additions: Set<String>) {
        val written = hashSetOf<String>()
        contentResolver.openInputStream(source).use { rawIn ->
            require(rawIn != null) { "تعذر قراءة OBB" }
            ZipInputStream(rawIn).use { zin ->
                contentResolver.openOutputStream(destination, "wt").use { rawOut ->
                    require(rawOut != null) { "تعذرت الكتابة في مجلد الإخراج" }
                    ZipOutputStream(rawOut).use { zout ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            val e = zin.nextEntry ?: break
                            val name = safePath(e.name)
                            require(written.add(name)) { "مسار مكرر في الأرشيف: $name" }
                            zout.putNextEntry(ZipEntry(name))
                            val modFile = mods[name]
                            if (modFile != null && !e.isDirectory) {
                                while (zin.read(buffer) != -1) { }
                                contentResolver.openInputStream(modFile.uri).use { mi -> require(mi != null); mi.copyTo(zout, 65536) }
                            } else if (!e.isDirectory) zin.copyTo(zout, 65536)
                            zout.closeEntry(); zin.closeEntry()
                        }
                        for (path in additions.sorted()) {
                            val mf = mods[path] ?: continue
                            require(written.add(path))
                            zout.putNextEntry(ZipEntry(path))
                            contentResolver.openInputStream(mf.uri).use { mi -> require(mi != null); mi.copyTo(zout, 65536) }
                            zout.closeEntry()
                        }
                        zout.finish()
                    }
                }
            }
        }
    }
}
