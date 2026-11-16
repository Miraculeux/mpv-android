package `is`.xyz.mpv

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.RemoteException
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

internal class MediaDirectory(private val context: Context) {
    data class Location(val path: String? = null, val tree: Uri? = null, val document: Uri? = null,
                        val initialDocument: Uri? = null) {
        fun configurePicker(intent: Intent) {
            initialDocument?.let { intent.putExtra("initial_document_uri", it.toString()) }
            if (path != null) {
                intent.putExtra("skip", FilePickerActivity.FILE_PICKER)
                intent.putExtra("default_path", path)
            } else if (tree != null && document != null) {
                intent.putExtra("skip", FilePickerActivity.DOC_PICKER)
                intent.putExtra("root", tree.toString())
                intent.putExtra("default_path", document.toString())
            }
        }
    }

    data class Listing(val location: Location?, val videos: List<String>, val current: String)

    private val origins = context.getSharedPreferences("media_origins", Context.MODE_PRIVATE)

    fun remember(path: String, uri: Uri) {
        origins.edit().putString(path, uri.toString()).apply()
    }

    fun original(path: String): String = origins.getString(path, path) ?: path

    fun list(path: String, cancellation: CancellationSignal? = null): Listing {
        cancellation?.throwIfCanceled()
        val source = original(path)
        try {
            val uri = Uri.parse(source)
            val local = when {
                source.startsWith('/') -> File(source)
                uri.scheme == "file" -> uri.path?.let(::File)
                else -> null
            }
            if (local != null) return listFiles(local, source, cancellation)
            if (uri.scheme != "content") return Listing(null, emptyList(), source)

            if (DocumentsContract.isDocumentUri(context, uri)) {
                val location = documentParent(uri)
                if (location != null) return listDocuments(location, uri, cancellation)
            }
            if (uri.authority == MediaStore.AUTHORITY) {
                return listMediaStore(uri, cancellation)
            }
            Log.w("mpv", "No accessible parent directory for $source")
        } catch (e: SecurityException) {
            Log.w("mpv", "Directory permission is unavailable for $source", e)
        } catch (e: IOException) {
            Log.w("mpv", "Cannot read directory for $source", e)
        } catch (e: IllegalArgumentException) {
            Log.w("mpv", "Provider cannot resolve directory for $source", e)
        } catch (e: UnsupportedOperationException) {
            Log.w("mpv", "Provider does not support directory access for $source", e)
        } catch (e: RemoteException) {
            Log.w("mpv", "Document provider failed for $source", e)
        }
        return Listing(null, emptyList(), source)
    }

    private fun listFiles(file: File, source: String, cancellation: CancellationSignal?): Listing {
        val parent = file.parentFile ?: return Listing(null, emptyList(), source)
        val children = parent.listFiles() ?: throw IOException("Cannot list $parent")
        val files = children.mapNotNull {
            cancellation?.throwIfCanceled()
            if (isVideo(it.name, "") && it.isFile) it.name to it.absolutePath else null
        }
        return Listing(fileLocation(parent), PlaybackRules.sortedVideos(files), file.path)
    }

    fun fileLocation(directory: File): Location {
        val parent = directory.canonicalFile
        var initial: Uri? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val volume = Utils.getStorageVolumes(context).filter { parent.startsWith(it.path) }
                .maxByOrNull { it.path.path.length }
            if (volume != null) {
                val root = if (volume.path == Environment.getExternalStorageDirectory()) "primary"
                    else volume.path.name
                val relative = parent.relativeTo(volume.path).path
                initial = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents",
                    "$root:$relative")
            }
        }
        return Location(path = parent.path, initialDocument = initial)
    }

    private fun documentParent(uri: Uri): Location? {
        val id = DocumentsContract.getDocumentId(uri)
        val trees = buildList {
            if (isTree(uri)) add(uri)
            addAll(context.contentResolver.persistedUriPermissions.filter { it.isReadPermission }
                .map { it.uri }.filter { isTree(it) })
        }.filter { it.authority == uri.authority }.distinct()
        for (tree in trees) {
            val treeId = DocumentsContract.getTreeDocumentId(tree)
            val doc = DocumentsContract.buildDocumentUriUsingTree(tree, id)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    val ids = DocumentsContract.findDocumentPath(context.contentResolver, doc)?.path
                    if (ids != null && ids.size > 1)
                        return Location(tree = tree, document =
                            DocumentsContract.buildDocumentUriUsingTree(tree, ids[ids.lastIndex - 1]))
                } catch (e: UnsupportedOperationException) {
                    Log.d("mpv", "Provider has no document-path support", e)
                } catch (e: SecurityException) {
                    Log.d("mpv", "Document is outside this tree grant", e)
                } catch (e: FileNotFoundException) {
                    Log.d("mpv", "Document was not found in this tree grant", e)
                }
            }
            // ExternalStorageProvider uses hierarchical IDs; opaque provider IDs must not be split.
            if (uri.authority == "com.android.externalstorage.documents" && ':' in id) {
                val parent = id.substringBeforeLast('/', id.substringBefore(':') + ":")
                if (parent == treeId || parent.startsWith("$treeId/") ||
                    (treeId.endsWith(':') && parent.startsWith(treeId))) {
                    return Location(tree = tree, document =
                        DocumentsContract.buildDocumentUriUsingTree(tree, parent))
                }
            }
        }
        return null
    }

    private fun listDocuments(location: Location, current: Uri, cancellation: CancellationSignal?): Listing {
        val tree = requireNotNull(location.tree)
        val parent = requireNotNull(location.document)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree,
            DocumentsContract.getDocumentId(parent))
        val files = mutableListOf<Pair<String, String>>()
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        val cursor = context.contentResolver.query(children, columns, null, null, null, cancellation)
            ?: throw IOException("Provider did not list $parent")
        cursor.use {
            while (it.moveToNext()) {
                cancellation?.throwIfCanceled()
                val name = it.getString(1) ?: ""
                if (isVideo(name, it.getString(2) ?: "")) {
                    files.add(name to DocumentsContract.buildDocumentUriUsingTree(tree,
                        it.getString(0)).toString())
                }
            }
        }
        val canonicalCurrent = DocumentsContract.buildDocumentUriUsingTree(tree,
            DocumentsContract.getDocumentId(current)).toString()
        return Listing(location, PlaybackRules.sortedVideos(files), canonicalCurrent)
    }

    @Suppress("DEPRECATION")
    private fun listMediaStore(uri: Uri, cancellation: CancellationSignal?): Listing {
        val resolver = context.contentResolver
        val columns = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.VOLUME_NAME)
        else arrayOf(MediaStore.MediaColumns.DATA)
        val cursor = resolver.query(uri, columns, null, null, null, cancellation)
            ?: throw IOException("MediaStore did not resolve $uri")
        cursor.use {
            if (!it.moveToFirst()) throw IOException("MediaStore entry no longer exists")
            val filename = it.getString(0)
            if (filename != null && File(filename).parentFile?.canRead() == true)
                return listFiles(File(filename), uri.toString(), cancellation)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val relative = it.getString(1) ?: return Listing(null, emptyList(), uri.toString())
                val volume = it.getString(2) ?: return Listing(null, emptyList(), uri.toString())
                val collection = MediaStore.Video.Media.getContentUri(volume)
                val files = mutableListOf<Pair<String, String>>()
                resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME),
                    "${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf(relative), null,
                    cancellation)?.use { rows ->
                    while (rows.moveToNext()) {
                        cancellation?.throwIfCanceled()
                        files.add(rows.getString(1) to
                            ContentUris.withAppendedId(collection, rows.getLong(0)).toString())
                    }
                } ?: throw IOException("MediaStore did not list $relative")
                val current = ContentUris.withAppendedId(collection, ContentUris.parseId(uri)).toString()
                return Listing(null, PlaybackRules.sortedVideos(files), current)
            }
        }
        Log.w("mpv", "MediaStore parent is unavailable for $uri")
        return Listing(null, emptyList(), uri.toString())
    }

    companion object {
        private fun isTree(uri: Uri): Boolean = uri.pathSegments.firstOrNull() == "tree"

        val VIDEO_EXTENSIONS = setOf("3g2", "3gp", "asf", "avi", "divx", "f4v",
            "flv", "m2ts", "m4v", "mkv", "mov", "mp4", "mpeg", "mpg", "mts", "ogm",
            "ogv", "rm", "rmvb", "ts", "vob", "webm", "wmv", "m2t", "m2v", "mpeg2",
            "mpeg4", "mpv", "mxf", "nut", "trp", "vro", "h264", "h265", "hevc", "av1")

        private fun isVideo(name: String, mime: String): Boolean =
            mime.startsWith("video/") || name.substringAfterLast('.', "")
                .lowercase(java.util.Locale.ROOT) in VIDEO_EXTENSIONS
    }
}
