package com.javimetallab.storyteller.ui

import android.content.ClipData
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.javimetallab.storyteller.AppViewModel
import com.javimetallab.storyteller.R
import com.javimetallab.storyteller.data.Format
import com.javimetallab.storyteller.data.Package

/** Where the system's share sheet finds what is shared: the app's cache, through its FileProvider. */
private const val PROVIDER_SUFFIX = ".files"

/**
 * Sharing a book by message and opening one that arrives, on any screen: what to share and how big, the bar while
 * it is written or opened (with Cancel), the question when the book is already in the library, and the share sheet.
 */
@Composable
fun ShareHost(vm: AppViewModel) {
    val ask by vm.shareAsk.collectAsStateWithLifecycle()
    val copy by vm.copyAsk.collectAsStateWithLifecycle()
    val transfer by vm.transfer.collectAsStateWithLifecycle()
    val ready by vm.shareReady.collectAsStateWithLifecycle()
    val ctx = LocalContext.current

    ask?.let { a -> ShareDialog(vm, a) }
    copy?.let { c ->
        ConfirmDialog(
            stringResource(R.string.open_copy, c.title, c.copy), stringResource(R.string.open_copy_yes),
            { vm.answerCopy(true) }, { vm.answerCopy(false) },
        )
    }
    transfer?.let { t ->
        AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            containerColor = Panel,
            text = {
                Column {
                    Text(
                        stringResource(if (t.opening) R.string.opening else R.string.share_preparing, t.title),
                        color = Ink,
                    )
                    if (t.pct >= 0) {
                        LinearProgressIndicator(
                            progress = { t.pct / 100f }, color = Accent, trackColor = Line,
                            modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
                        )
                    } else {
                        LinearProgressIndicator(color = Accent, trackColor = Line, modifier = Modifier.fillMaxWidth().padding(top = 14.dp))
                    }
                }
            },
            confirmButton = { TextButton(onClick = vm::cancelTransfer) { Text(stringResource(R.string.cancel)) } },
        )
    }
    LaunchedEffect(ready) {
        val r = ready ?: return@LaunchedEffect
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + PROVIDER_SUFFIX, r.file)
        val send = Intent(Intent.ACTION_SEND)
            .setType(r.mime)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_TITLE, r.file.name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(r.file.name, uri)
        vm.shareLaunched()
        ctx.startActivity(Intent.createChooser(send, ctx.getString(R.string.share_via)))
    }
}

@Composable
private fun ShareDialog(vm: AppViewModel, a: AppViewModel.ShareAsk) {
    AlertDialog(
        onDismissRequest = vm::dismissShare,
        containerColor = Panel,
        title = { Text(stringResource(R.string.share_title, a.book.title), color = Ink, fontSize = 18.sp) },
        text = {
            Column {
                Text(stringResource(R.string.share_help), color = Muted, fontSize = 13.sp)
                when (Package.sizeWarning(a.pkg ?: a.epub)) {
                    "messenger" -> Text(stringResource(R.string.share_too_big), color = Danger, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                    "mail" -> Text(stringResource(R.string.share_mail), color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                }
                a.pkg?.let { size ->
                    TextButton(onClick = { vm.share(a.book, asPackage = true) }, modifier = Modifier.padding(top = 8.dp)) {
                        Text(stringResource(R.string.share_package, Format.size(size)))
                    }
                }
                a.epub?.let { size ->
                    TextButton(onClick = { vm.share(a.book, asPackage = false) }) {
                        Text(stringResource(R.string.share_epub, Format.size(size)))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = vm::dismissShare) { Text(stringResource(R.string.cancel)) } },
    )
}
