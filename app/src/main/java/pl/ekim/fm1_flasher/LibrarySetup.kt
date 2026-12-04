package pl.ekim.fm1_flasher

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore

internal const val LIBRARY_PATH = "Downloads/jukebox"
internal const val JUKEBOX_GITHUB = "https://github.com/dreaminganimal/jukebox"
private const val STORAGE_PROVIDER = "com.android.externalstorage.documents"
private val libraryDocumentId = "primary:${Environment.DIRECTORY_DOWNLOADS}/jukebox"

internal val libraryStartUri: Uri
    get() = DocumentsContract.buildDocumentUri(STORAGE_PROVIDER, libraryDocumentId)

internal fun isDefaultLibrary(uri: Uri) =
    uri.authority == STORAGE_PROVIDER && DocumentsContract.getTreeDocumentId(uri) == libraryDocumentId

internal fun libraryLocation(uri: Uri): String {
    if (uri.authority != STORAGE_PROVIDER) return DocumentsContract.getTreeDocumentId(uri)
    val id = DocumentsContract.getTreeDocumentId(uri)
    val path = id.substringAfter(':').replaceFirst(Regex("^Download(?=/|$)"), "Downloads")
    return if (id.startsWith("primary:")) path else id.substringBefore(':') + "/" + path
}

internal fun prepareLibrary(resolver: ContentResolver): Uri {
    val downloads = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "jukebox.txt")
        put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/jukebox/")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = checkNotNull(resolver.insert(downloads, values)) { "Couldn't create $LIBRARY_PATH." }
    try {
        checkNotNull(resolver.openOutputStream(uri, "w")).bufferedWriter(Charsets.UTF_8).use {
            it.write(libraryGuide(BuildConfig.VERSION_NAME))
        }
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        check(resolver.update(uri, values, null, null) == 1) { "Couldn't publish jukebox.txt." }
        return uri
    } catch (e: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        throw e
    }
}

internal fun libraryGuide(version: String) = """
    jukebox v$version

    jukebox is an Android app for quickly and easily switching between firmware on the M-VAVE FM-1 over USB. It creates "records" of your most recent firmware state that are always saved before flashing another firmware. When you switch back, your previous record automatically reloads all your presets, songs, and projects from earlier.

    $JUKEBOX_GITHUB

    YOUR JUKEBOX LIBRARY

    jukebox/
      firmware/
      records/
        <device name>/
          <record name>/

    firmware/ holds offline firmware installers shared by all your FM-1 devices.
    You can also copy .fwsc installers here to make them available in jukebox.

    records/ holds full flash backups. Each device profile has its own folder,
    and each record has a folder inside it. Backup filenames include the firmware
    name and the date and time the backup was taken.

    To keep a separate copy of your library, copy the entire jukebox folder.
    You can also copy an individual .bin backup for use with a compatible
    FM-1 restore tool.
""".trimIndent() + "\n"


internal fun isLibraryGuide(text: String) =
    text.lineSequence().firstOrNull()?.startsWith("jukebox v") == true &&
        JUKEBOX_GITHUB in text && "YOUR JUKEBOX LIBRARY" in text
