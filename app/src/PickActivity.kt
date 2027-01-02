// SPDX-License-Identifier: GPL-3.0-only
package dev.kuu.hostimage

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import android.view.WindowManager
import android.widget.Toast
import kotlin.concurrent.thread

@Suppress("DEPRECATION")
class PickActivity : ComponentActivity() {
    private var token: IBinder? = null
    private var source: ParcelFileDescriptor? = null
    private var optical = false
    private var resumedForShare = false
    private var selectedSize: Long? = null
    private var inspecting = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        enableEdgeToEdge()
        window.setHideOverlayWindows(true)
        window.decorView.filterTouchesWhenObscured = true
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        token = intent.extras?.getBinder("callback")
        optical = intent.getStringExtra("mode") == "cdrom"
        if (state != null || token == null) return finish()
        try {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                setPackage("com.android.documentsui")
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, 1)
        } catch (_: RuntimeException) {
            finish()
        }
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        val uri = data?.data
        if (request != 1 || result != RESULT_OK || uri == null) return finish()
        // Keep document IDs opaque, including Downloads' raw: and msf: IDs.
        // Only the system picker can supply a temporary read grant.
        if (uri.scheme != "content" || (uri.authority != "com.android.externalstorage.documents"
                && uri.authority != "com.android.providers.downloads.documents")
                || DocumentsContract.isTreeUri(uri)
                || !DocumentsContract.isDocumentUri(this, uri)) return invalid()
        inspecting = true
        thread(name = "HostImageInspect") {
            var fd: ParcelFileDescriptor? = null
            try {
                val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME),
                    null, null, null)?.use {
                    require(it.moveToFirst())
                    // Never silently change or truncate the name shown for confirmation.
                    it.getString(0).also { label ->
                        require(label.length <= 255 && label.none { c ->
                            c.isISOControl() || Character.getType(c) == Character.FORMAT.toInt()
                        })
                    }
                } ?: error("name")
                require(name.isNotBlank())
                val opened = requireNotNull(contentResolver.openFileDescriptor(uri, "r"))
                fd = opened
                val stat = Os.fstat(opened.fileDescriptor)
                val size = stat.st_size
                require(OsConstants.S_ISREG(stat.st_mode))
                require(if (optical) size in 614400L..2359293952L && size % 2048 == 0L
                    else size in 1L..8589934592L && size % 512 == 0L)
                runOnUiThread {
                    if (isFinishing || isDestroyed) runCatching { opened.close() }
                    else {
                        source = opened
                        if (intent.getBooleanExtra("shareOnSelection", false)) {
                            selectedSize = size
                            shareWhenReady()
                        } else {
                            confirm(name, size)
                        }
                    }
                }
            } catch (_: Exception) {
                runCatching { fd?.close() }
                runOnUiThread { if (!isDestroyed && !isFinishing) invalid() }
            }
        }
    }

    // The picker result can arrive before our window regains focus.
    override fun onPostResume() {
        super.onPostResume()
        resumedForShare = true
        shareWhenReady()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) shareWhenReady()
    }

    override fun onPause() {
        resumedForShare = false
        // Never start sharing a previous selection after leaving the activity.
        if (inspecting && token != null && intent.getBooleanExtra("shareOnSelection", false)) {
            finish()
        }
        super.onPause()
    }

    private fun shareWhenReady() {
        val size = selectedSize ?: return
        if (!resumedForShare || !hasWindowFocus() || isFinishing || isDestroyed) return
        selectedSize = null
        share(size)
    }

    private fun invalid() {
        Toast.makeText(this, R.string.invalid, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun confirm(name: String, size: Long) {
        setContent {
            ConfirmImage(name, size, optical, accept = { share(size) }, cancel = { finish() })
        }
    }

    private fun share(size: Long) {
        if (!hasWindowFocus() || isFinishing || isDestroyed) return
        val binder = token ?: return finish()
        val file = source ?: return finish()
        token = null
        source = null
        thread(name = "HostImageStream") {
            var writer: ParcelFileDescriptor? = null
            try {
                ParcelFileDescriptor.AutoCloseInputStream(file).use { input ->
                    val pipe = respond(binder, size) ?: error("expired")
                    writer = pipe
                    val out = ParcelFileDescriptor.AutoCloseOutputStream(pipe)
                    val buffer = ByteArray(128 * 1024)
                    var remaining = size
                    while (remaining > 0L) {
                        val n = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                        require(n > 0)
                        out.write(buffer, 0, n)
                        remaining -= n
                    }
                    require(input.read() == -1)
                    out.close()
                }
            } catch (_: Exception) {
                runCatching { writer?.closeWithError("COPY_FAILED") }
                runOnUiThread {
                    Toast.makeText(applicationContext, R.string.expired, Toast.LENGTH_LONG).show()
                }
            }
        }
        if (intent.getBooleanExtra("shareOnSelection", false)) {
            // Reveal the existing activity in its panel, preserving the split.
            finish()
        } else {
            // Only the external picker has a disposable task of its own.
            startActivity(Intent(this, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finishAndRemoveTask()
        }
    }

    override fun onDestroy() {
        runCatching { source?.close() }
        token?.let { binder ->
            thread { runCatching { respond(binder, -1)?.close() } }
        }
        super.onDestroy()
    }
}

internal fun android.content.Context.respond(binder: IBinder, size: Long): ParcelFileDescriptor? {
    val request = Parcel.obtain()
    val response = Parcel.obtain()
    try {
        request.writeInterfaceToken(packageName)
        request.writeLong(size)
        if (!binder.transact(IBinder.FIRST_CALL_TRANSACTION, request, response, 0)) return null
        response.readException()
        return response.readTypedObject(ParcelFileDescriptor.CREATOR)
    } finally {
        request.recycle()
        response.recycle()
    }
}
