package `in`.pranavakshit.easyssh.remote

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Stages a user-selected SAF folder (`ACTION_OPEN_DOCUMENT_TREE`) into app-private
 * storage so FreeRDP's `rdpdr` drive-redirection channel can expose it without broad
 * `MANAGE_EXTERNAL_STORAGE` permissions. Also handles MediaStore PNG screenshots.
 */
object SafFolderSyncHelper {
    private const val TAG = "SafFolderSyncHelper"
    private const val MAX_FILE_BYTES = 64L * 1024L * 1024L // 64 MB per staged file guard
    private const val MAX_FILES = 200

    fun stagingDir(context: Context): File =
        File(context.filesDir, "rdp-share").apply { mkdirs() }

    suspend fun pullFromSaf(context: Context, treeUri: Uri): Int = withContext(Dispatchers.IO) {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return@withContext 0
        val destRoot = stagingDir(context)
        destRoot.listFiles()?.forEach { it.deleteRecursively() }
        var copied = 0
        fun walk(doc: DocumentFile, destDir: File) {
            if (copied >= MAX_FILES) return
            doc.listFiles().forEach { child ->
                if (copied >= MAX_FILES) return
                val safeName = child.name?.replace(Regex("[\\\\/]"), "_") ?: return@forEach
                if (safeName == "." || safeName == "..") return@forEach
                if (child.isDirectory) {
                    val sub = File(destDir, safeName).apply { mkdirs() }
                    walk(child, sub)
                } else if (child.isFile && child.length() in 0..MAX_FILE_BYTES) {
                    runCatching {
                        context.contentResolver.openInputStream(child.uri)?.use { input ->
                            File(destDir, safeName).outputStream().use { output -> input.copyTo(output) }
                        }
                        copied++
                    }.onFailure { Log.w(TAG, "pull skipped $safeName: ${it.message}") }
                }
            }
        }
        walk(root, destRoot)
        copied
    }

    suspend fun pushToSaf(context: Context, treeUri: Uri): Int = withContext(Dispatchers.IO) {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return@withContext 0
        val srcRoot = stagingDir(context)
        if (!srcRoot.exists()) return@withContext 0
        var written = 0
        fun walk(srcDir: File, docDir: DocumentFile) {
            if (written >= MAX_FILES) return
            srcDir.listFiles()?.forEach { f ->
                if (written >= MAX_FILES) return
                if (f.isDirectory) {
                    val existing = docDir.findFile(f.name) ?: docDir.createDirectory(f.name) ?: return@forEach
                    if (existing.isDirectory) walk(f, existing)
                } else if (f.isFile && f.length() in 0..MAX_FILE_BYTES) {
                    runCatching {
                        val existing = docDir.findFile(f.name)
                        val target = existing ?: docDir.createFile("application/octet-stream", f.name) ?: return@forEach
                        context.contentResolver.openOutputStream(target.uri, "wt")?.use { out ->
                            f.inputStream().use { inp -> inp.copyTo(out) }
                        }
                        written++
                    }.onFailure { Log.w(TAG, "push skipped ${f.name}: ${it.message}") }
                }
            }
        }
        walk(srcRoot, root)
        written
    }

    suspend fun saveScreenshot(context: Context, bitmap: Bitmap, label: String): Uri? =
        withContext(Dispatchers.IO) {
            runCatching {
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                val safe = label.replace(Regex("[^A-Za-z0-9_-]"), "_").take(32).ifBlank { "remote" }
                val name = "easyssh-$safe-$stamp.png"
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/EasySSH")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return@runCatching null
                resolver.openOutputStream(uri)?.use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                }
                uri
            }.onFailure { Log.w(TAG, "saveScreenshot failed: ${it.message}") }.getOrNull()
        }
}
