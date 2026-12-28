package app.blinkengraphs.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.net.toUri
import app.blinkengraphs.AppModel

fun Context.copy(text: String) {
    // One Binder call holds about 1 MB, and a copy shares it. https://developer.android.com/reference/android/os/TransactionTooLargeException
    getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("blinkengraphs", text.take(200_000)))
}

fun Context.browse(url: String) = open(Intent(Intent.ACTION_VIEW, url.toUri()))

/** This app's own page in Android's settings, where a permission refused twice can still be turned on. */
fun Context.appSettings() = open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

fun Context.share(text: String, title: String) = open(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, text.take(AppModel.MOST_REPORT)), null))

private fun Context.open(intent: Intent) { try { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: ActivityNotFoundException) {} }
