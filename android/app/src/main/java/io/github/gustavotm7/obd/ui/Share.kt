package io.github.gustavotm7.obd.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.content.FileProvider
import java.io.File

private fun Context.uriFor(f: File): Uri = FileProvider.getUriForFile(this, "$packageName.files", f)

/** Opens the share sheet for one or more files the app wrote. */
fun shareFiles(context: Context, files: List<File>, mime: String) {
    if (files.isEmpty()) return
    val uris = files.map { context.uriFor(it) }
    val send = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.first())
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    }
    send.setType(mime).putExtra(Intent.EXTRA_SUBJECT, files.first().nameWithoutExtension).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, if (files.size == 1) files.first().name else "${files.size} files"))
}

fun shareCsv(context: Context, vararg files: File) = shareFiles(context, files.toList(), "text/csv")

fun sharePdf(context: Context, file: File) = shareFiles(context, listOf(file), "application/pdf")

/** Opens the share sheet for plain text. */
fun shareText(context: Context, subject: String, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, subject).putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, subject))
}

/** Keeps the screen on while [on], for reading values without touching the phone. */
@Composable
fun KeepScreenOn(on: Boolean = true) {
    val view = LocalView.current
    DisposableEffect(on) {
        view.keepScreenOn = on
        onDispose { view.keepScreenOn = false }
    }
}

/** Starts the app again from scratch (a new vehicle means a new session). */
fun restartApp(context: Context) {
    val i = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
    context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    Runtime.getRuntime().exit(0)
}

/** The system page for this app: permissions, storage. */
fun openAppSettings(context: Context) =
    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
