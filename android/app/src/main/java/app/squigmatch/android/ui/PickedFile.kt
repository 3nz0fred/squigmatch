package app.squigmatch.android.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns

/** The display name and the text of a file picked with ACTION_OPEN_DOCUMENT. Blocking: call it off the main thread. */
fun readPickedFile(context: Context, uri: Uri): Pair<String, String> {
    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        ?: uri.lastPathSegment.orEmpty()
    val text = context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
    return name to text
}

/** A file name without its extension ("IEM left.txt" -> "IEM left"). */
fun fileStem(name: String): String = name.substringBeforeLast('.', name).ifBlank { name }
