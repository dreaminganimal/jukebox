package pl.ekim.fm1_flasher

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.LruCache
import androidx.documentfile.provider.DocumentFile
import org.json.JSONObject

internal data class LibraryChild(
    val name: String,
    val file: DocumentFile,
    val directory: Boolean,
    val modified: Long,
    val size: Long,
)

internal fun libraryChildren(context: Context, directory: DocumentFile): List<LibraryChild> {
    val uri = directory.uri
    if (DocumentsContract.isTreeUri(uri)) {
        val children = runCatching {
            val query = DocumentsContract.buildChildDocumentsUriUsingTree(uri, DocumentsContract.getDocumentId(uri))
            val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
                Document.COLUMN_MIME_TYPE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_SIZE)
            context.contentResolver.query(query, columns, null, null, null)?.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        val name = requireNotNull(cursor.getString(1))
                        val document = DocumentsContract.buildDocumentUriUsingTree(uri, cursor.getString(0))
                        val isDirectory = cursor.getString(2) == Document.MIME_TYPE_DIR
                        val file = if (isDirectory) DocumentFile.fromTreeUri(context, document)
                            else DocumentFile.fromSingleUri(context, document)
                        check(file?.uri == document)
                        add(LibraryChild(name, requireNotNull(file), isDirectory, cursor.getLong(3),
                            if (cursor.isNull(4)) -1 else cursor.getLong(4)))
                    }
                }
            }
        }.getOrNull()
        if (children != null) return children
    }
    return directory.listFiles().mapNotNull { file ->
        file.name?.let { LibraryChild(it, file, file.isDirectory, file.lastModified(), file.length()) }
    }
}

/** A display-only cache. Restore and transfer code reads the actual backup files. */
internal class RecordMetadataCache {
    private data class Entry(val modified: Long, val size: Long, val json: JSONObject)
    private val entries = LruCache<Uri, Entry>(2048)

    fun invalidate(uri: Uri) {
        entries.remove(uri)
    }

    fun read(store: Shelf, child: LibraryChild): JSONObject {
        if (child.modified <= 0 || child.size <= 0) return store.json(child.file)
        val uri = child.file.uri
        val saved = entries.get(uri)
        if (saved != null && saved.modified == child.modified && saved.size == child.size) return saved.json
        return store.json(child.file).also { entries.put(uri, Entry(child.modified, child.size, it)) }
    }
}

internal class RecordLibraryScan(private val store: Shelf, private val cache: RecordMetadataCache) {
    private val folders = mutableMapOf<Uri, List<LibraryChild>>()
    private val histories = mutableMapOf<Uri, List<Save>>()
    private val names = mutableMapOf<Uri, String>()

    fun children(directory: DocumentFile) = folders.getOrPut(directory.uri) {
        libraryChildren(store.ctx, directory).also { children ->
            children.filter { it.directory }.forEach { names[it.file.uri] = it.name }
        }
    }

    fun name(record: Record) = names[record.dir.uri] ?: record.dir.name.orEmpty()
    fun json(child: LibraryChild) = cache.read(store, child)
    fun history(record: Record, read: () -> List<Save>) = histories.getOrPut(record.dir.uri, read)
}
