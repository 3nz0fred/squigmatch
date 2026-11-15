"""Getting an export file off the phone: Android's own Save, Share and clipboard; simple stand-ins on a PC.

On Android, Toga runs on Chaquopy, which exposes the Android API to Python (`from android.content import
Intent`). Those imports only exist there, so they live inside the functions.
"""
from __future__ import annotations

import asyncio
from pathlib import Path

import toga


def on_android() -> bool:
    return toga.platform.current_platform == "android"


async def save_text(app, filename: str, text: str) -> str | None:
    """Ask where to save, then write the file. Returns where it went, or None if the user cancelled."""
    if on_android():
        return await _android_save(app, filename, text)
    path = await app.main_window.dialog(toga.SaveFileDialog("Save EQ file", suggested_filename=filename,
                                                            file_types=["txt"]))
    if path is None:
        return None
    Path(path).write_text(text, encoding="utf-8")
    return str(path)


async def _android_save(app, filename: str, text: str):
    # Android's "Save as" screen (Storage Access Framework): the user picks Downloads, Drive, etc.
    from android.app import Activity
    from android.content import Intent

    intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
    intent.addCategory(Intent.CATEGORY_OPENABLE)
    intent.setType("text/plain")
    intent.putExtra(Intent.EXTRA_TITLE, filename)
    future = asyncio.get_running_loop().create_future()

    def done(code, data):
        if not future.done():
            future.get_loop().call_soon_threadsafe(future.set_result, (code, data))

    app._impl.start_activity(intent, on_complete=done)
    code, data = await future
    if code != Activity.RESULT_OK or data is None or data.getData() is None:
        return None
    stream = app._impl.native.getContentResolver().openOutputStream(data.getData(), "wt")
    try:
        stream.write(text.encode("utf-8"))
    finally:
        stream.close()
    return filename


def share_text(app, filename: str, text: str) -> bool:
    """Open Android's share sheet with the file's text. False where there is no share sheet (a PC)."""
    if not on_android():
        return False
    from android.content import Intent

    intent = Intent(Intent.ACTION_SEND)
    intent.setType("text/plain")
    intent.putExtra(Intent.EXTRA_SUBJECT, filename)
    intent.putExtra(Intent.EXTRA_TEXT, text)
    app._impl.native.startActivity(Intent.createChooser(intent, "Share EQ"))
    return True


def copy_text(app, label: str, text: str) -> bool:
    """Put the text on the clipboard. False where that isn't available."""
    if not on_android():
        return False
    from android.content import ClipData, ClipboardManager, Context
    from java import cast

    manager = cast(ClipboardManager, app._impl.native.getSystemService(Context.CLIPBOARD_SERVICE))
    manager.setPrimaryClip(ClipData.newPlainText(label, text))
    return True


def hide_keyboard(app) -> None:
    """Put the on-screen keyboard away (it reappears for the search box after a list closes)."""
    if not on_android():
        return
    from android.content import Context
    from android.view.inputmethod import InputMethodManager
    from java import cast

    activity = app._impl.native
    view = activity.getCurrentFocus()
    if view is not None:
        manager = cast(InputMethodManager, activity.getSystemService(Context.INPUT_METHOD_SERVICE))
        manager.hideSoftInputFromWindow(view.getWindowToken(), 0)
        view.clearFocus()
