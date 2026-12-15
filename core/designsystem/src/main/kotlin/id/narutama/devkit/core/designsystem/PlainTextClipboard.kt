package id.narutama.devkit.core.designsystem

import android.content.ClipData
import android.content.ClipboardManager

fun ClipboardManager.copyPlainText(text: String) {
    setPrimaryClip(ClipData.newPlainText(null, text))
}
