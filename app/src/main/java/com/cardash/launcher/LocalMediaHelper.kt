package com.cardash.launcher

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.File

data class LocalMediaItem(
    val title: String,
    val uri: Uri,
    val isFromUsb: Boolean = false
)

object LocalMediaHelper {

    private val audioExtensions = setOf("mp3", "m4a", "aac", "wav", "flac", "ogg", "opus", "wma")
    private val videoExtensions = setOf("mp4", "mkv", "avi", "mov", "webm", "3gp", "m4v", "ts")

    /**
     * يتحقق تلقائياً هل هناك فلاشة USB أو وحدة تخزين خارجية متصلة بالتابلت الآن
     */
    fun isUsbStorageConnected(context: Context, savedUsbTreeUri: String? = null): Boolean {
        if (!savedUsbTreeUri.isNullOrBlank()) {
            try {
                val uri = Uri.parse(savedUsbTreeUri)
                if (context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }) {
                    val docId = DocumentsContract.getTreeDocumentId(uri)
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(uri, docId)
                    context.contentResolver.query(
                        docUri,
                        arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                        null, null, null
                    )?.use { if (it.moveToFirst()) return true }
                }
            } catch (_: Exception) {
            }
        }

        if (getRemovableStorageDirectories(context).isNotEmpty()) return true

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val volumes = MediaStore.getExternalVolumeNames(context)
                if (volumes.any { it != MediaStore.VOLUME_EXTERNAL_PRIMARY }) return true
            } catch (_: Exception) {
            }
        }
        return false
    }

    fun loadLocalAudio(
        context: Context,
        usbOnly: Boolean = false,
        savedUsbTreeUri: String? = null
    ): List<LocalMediaItem> {
        return loadMedia(context, isVideo = false, usbOnly = usbOnly, savedUsbTreeUri = savedUsbTreeUri)
    }

    fun loadLocalVideo(
        context: Context,
        usbOnly: Boolean = false,
        savedUsbTreeUri: String? = null
    ): List<LocalMediaItem> {
        return loadMedia(context, isVideo = true, usbOnly = usbOnly, savedUsbTreeUri = savedUsbTreeUri)
    }

    private fun loadMedia(
        context: Context,
        isVideo: Boolean,
        usbOnly: Boolean,
        savedUsbTreeUri: String?
    ): List<LocalMediaItem> {
        val result = mutableListOf<LocalMediaItem>()
        val seenKeys = HashSet<String>()

        fun addUnique(item: LocalMediaItem, dedupKey: String) {
            val key = dedupKey.lowercase()
            if (seenKeys.add(key)) {
                result.add(item)
            }
        }

        // 1. أولاً: قراءة الفلاشة عبر Storage Access Framework (إذا قام المستخدم بربطها مسبقاً)
        if (!savedUsbTreeUri.isNullOrBlank()) {
            scanSafTree(context, Uri.parse(savedUsbTreeUri), isVideo).forEach { item ->
                addUnique(item, "usb:${item.title}")
            }
        }

        // 2. ثانياً: قراءة الفلاشة USB مباشرة عبر وحدات التخزين القابلة للإزالة (سريع وفوري بدون انتظار MediaScanner)
        val usbDirs = getRemovableStorageDirectories(context)
        for (dir in usbDirs) {
            scanDirectoryRecursive(dir, isVideo, maxDepth = 5).forEach { file ->
                val title = file.nameWithoutExtension.ifBlank { file.name }
                addUnique(
                    LocalMediaItem(title = title, uri = Uri.fromFile(file), isFromUsb = true),
                    "usb:${file.name}"
                )
            }
        }

        // 3. ثالثاً: قراءة جميع وحدات MediaStore (الذاكرة الداخلية + الفلاشة المفهرسة في النظام)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val volumes = MediaStore.getExternalVolumeNames(context)
                // نضع وحدات USB أولاً لتظهر في مقدمة القائمة تلقائياً
                val sortedVolumes = volumes.sortedBy { it == MediaStore.VOLUME_EXTERNAL_PRIMARY }
                for (vol in sortedVolumes) {
                    val isUsbVol = (vol != MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    if (usbOnly && !isUsbVol) continue
                    val contentUri = if (isVideo) {
                        MediaStore.Video.Media.getContentUri(vol)
                    } else {
                        MediaStore.Audio.Media.getContentUri(vol)
                    }
                    queryMediaStoreVolume(context, contentUri, isVideo, isUsbVol).forEach { (item, nameKey) ->
                        addUnique(item, "${if (item.isFromUsb) "usb" else "int"}:$nameKey")
                    }
                }
            } catch (_: Exception) {
            }
        } else {
            val contentUri = if (isVideo) {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            }
            queryMediaStoreLegacy(context, contentUri, isVideo).forEach { (item, nameKey) ->
                if (!usbOnly || item.isFromUsb) {
                    addUnique(item, "${if (item.isFromUsb) "usb" else "int"}:$nameKey")
                }
            }
        }

        // ترتيب القائمة: ملفات الفلاشة USB في المقدمة دائماً ثم الذاكرة الداخلية
        return result.sortedByDescending { it.isFromUsb }
    }

    private fun queryMediaStoreVolume(
        context: Context,
        contentUri: Uri,
        isVideo: Boolean,
        isUsbVolume: Boolean
    ): List<Pair<LocalMediaItem, String>> {
        val list = mutableListOf<Pair<LocalMediaItem, String>>()
        val idColName = if (isVideo) MediaStore.Video.Media._ID else MediaStore.Audio.Media._ID
        val titleColName = if (isVideo) MediaStore.Video.Media.TITLE else MediaStore.Audio.Media.TITLE
        val displayColName = if (isVideo) MediaStore.Video.Media.DISPLAY_NAME else MediaStore.Audio.Media.DISPLAY_NAME
        val dateColName = if (isVideo) MediaStore.Video.Media.DATE_ADDED else MediaStore.Audio.Media.DATE_ADDED

        val projection = arrayOf(idColName, titleColName, displayColName)
        val selection = if (isVideo) null else "${MediaStore.Audio.Media.IS_MUSIC} != 0"

        try {
            context.contentResolver.query(
                contentUri,
                projection,
                selection,
                null,
                "$dateColName DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(idColName)
                val titleCol = cursor.getColumnIndexOrThrow(titleColName)
                val displayCol = cursor.getColumnIndex(displayColName)
                while (cursor.moveToNext()) {
                    val uri = ContentUris.withAppendedId(contentUri, cursor.getLong(idCol))
                    val title = cursor.getString(titleCol) ?: if (isVideo) "ملف فيديو" else "ملف صوتي"
                    val displayName = if (displayCol >= 0) cursor.getString(displayCol) ?: title else title
                    list.add(Pair(LocalMediaItem(title, uri, isFromUsb = isUsbVolume), displayName))
                }
            }
        } catch (_: Exception) {
        }
        return list
    }

    private fun queryMediaStoreLegacy(
        context: Context,
        contentUri: Uri,
        isVideo: Boolean
    ): List<Pair<LocalMediaItem, String>> {
        val list = mutableListOf<Pair<LocalMediaItem, String>>()
        val idColName = if (isVideo) MediaStore.Video.Media._ID else MediaStore.Audio.Media._ID
        val titleColName = if (isVideo) MediaStore.Video.Media.TITLE else MediaStore.Audio.Media.TITLE
        @Suppress("DEPRECATION")
        val dataColName = if (isVideo) MediaStore.Video.Media.DATA else MediaStore.Audio.Media.DATA
        val dateColName = if (isVideo) MediaStore.Video.Media.DATE_ADDED else MediaStore.Audio.Media.DATE_ADDED

        val projection = arrayOf(idColName, titleColName, dataColName)
        val selection = if (isVideo) null else "${MediaStore.Audio.Media.IS_MUSIC} != 0"

        try {
            context.contentResolver.query(
                contentUri,
                projection,
                selection,
                null,
                "$dateColName DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(idColName)
                val titleCol = cursor.getColumnIndexOrThrow(titleColName)
                val dataCol = cursor.getColumnIndex(dataColName)
                while (cursor.moveToNext()) {
                    val uri = ContentUris.withAppendedId(contentUri, cursor.getLong(idCol))
                    val title = cursor.getString(titleCol) ?: if (isVideo) "ملف فيديو" else "ملف صوتي"
                    val path = if (dataCol >= 0) cursor.getString(dataCol) ?: "" else ""
                    val isUsb = path.isNotEmpty() && !path.startsWith("/storage/emulated")
                    val nameKey = if (path.isNotEmpty()) File(path).name else title
                    list.add(Pair(LocalMediaItem(title, uri, isFromUsb = isUsb), nameKey))
                }
            }
        } catch (_: Exception) {
        }
        return list
    }

    private fun getRemovableStorageDirectories(context: Context): List<File> {
        val dirs = LinkedHashSet<File>()
        try {
            val sm = context.getSystemService(Context.STORAGE_SERVICE) as StorageManager
            for (vol in sm.storageVolumes) {
                if (vol.isRemovable && vol.state == Environment.MEDIA_MOUNTED) {
                    val dir: File? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        vol.directory
                    } else {
                        try {
                            val method = vol.javaClass.getMethod("getPath")
                            val path = method.invoke(vol) as? String
                            if (path != null) File(path) else null
                        } catch (_: Exception) {
                            null
                        }
                    }
                    if (dir != null && dir.exists() && dir.canRead()) {
                        dirs.add(dir)
                    }
                }
            }
        } catch (_: Exception) {
        }

        // فحص إضافي لمسار /storage لبعض أجهزة التابلت التي لا تبلغ StorageManager بالمسار
        try {
            val storageRoot = File("/storage")
            storageRoot.listFiles()?.forEach { child ->
                val name = child.name.lowercase()
                if (child.isDirectory && child.canRead() &&
                    name != "emulated" && name != "self" && name != "sdcard0"
                ) {
                    dirs.add(child)
                }
            }
        } catch (_: Exception) {
        }

        return dirs.toList()
    }

    private fun scanDirectoryRecursive(root: File, isVideo: Boolean, maxDepth: Int): List<File> {
        val found = mutableListOf<File>()
        val allowed = if (isVideo) videoExtensions else audioExtensions

        fun walk(dir: File, depth: Int) {
            if (depth > maxDepth || found.size >= 400) return
            val children = try {
                dir.listFiles()
            } catch (_: Exception) {
                null
            } ?: return

            for (child in children) {
                if (child.name.startsWith(".")) continue
                if (child.isDirectory) {
                    val lower = child.name.lowercase()
                    if (lower != "android" && lower != "lost.dir" && lower != "system volume information") {
                        walk(child, depth + 1)
                    }
                } else {
                    val ext = child.extension.lowercase()
                    if (ext in allowed) {
                        found.add(child)
                    }
                }
            }
        }

        walk(root, 0)
        return found
    }

    private fun scanSafTree(context: Context, treeUri: Uri, isVideo: Boolean): List<LocalMediaItem> {
        val items = mutableListOf<LocalMediaItem>()
        val allowed = if (isVideo) videoExtensions else audioExtensions

        fun walkDocumentTree(parentDocId: String, depth: Int) {
            if (depth > 4 || items.size >= 300) return
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )
            try {
                context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    while (cursor.moveToNext()) {
                        val docId = cursor.getString(idCol)
                        val name = cursor.getString(nameCol) ?: continue
                        val mime = cursor.getString(mimeCol) ?: ""
                        if (name.startsWith(".")) continue

                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            walkDocumentTree(docId, depth + 1)
                        } else {
                            val ext = name.substringAfterLast('.', "").lowercase()
                            val matchesMime = if (isVideo) mime.startsWith("video/") else mime.startsWith("audio/")
                            if (matchesMime || ext in allowed) {
                                val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                                val title = name.substringBeforeLast('.')
                                items.add(LocalMediaItem(title.ifBlank { name }, docUri, isFromUsb = true))
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        try {
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            walkDocumentTree(rootDocId, 0)
        } catch (_: Exception) {
        }
        return items
    }
}
