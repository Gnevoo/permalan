// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.host

import dev.permalan.sync.SlowDiskException
import java.io.EOFException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeoutException
import javax.net.ssl.SSLException

/** Turns a failed sync into one plain sentence instead of a bare exception class name (1.3.2). */
object SyncErrors {
    fun describe(e: Throwable): String {
        val cause = unwrap(e)
        val msg = cause.message?.takeIf { it.isNotBlank() }
        return when (cause) {
            is SlowDiskException -> cause.message ?: "The disk is too slow"
            is SocketTimeoutException -> "The cloud did not answer in time (slow or unstable connection)"
            is UnknownHostException -> "No internet connection (the cloud server could not be found)"
            is ConnectException -> "Could not connect to the cloud (no connection?)"
            is SSLException -> "The secure connection to the cloud failed" + (msg?.let { ": $it" } ?: "")
            is EOFException, is SocketException -> "The connection to the cloud dropped" + (msg?.let { ": $it" } ?: "")
            is TimeoutException -> msg ?: "An operation took too long and was cancelled"
            is InterruptedIOException -> msg ?: "The upload was interrupted"
            else -> msg ?: "Unexpected error (${cause.javaClass.simpleName})"
        }
    }

    private fun unwrap(e: Throwable): Throwable {
        var cur = e
        while ((cur is ExecutionException || cur.javaClass == RuntimeException::class.java) && cur.cause != null && cur.cause !== cur) {
            cur = cur.cause!!
        }
        return cur
    }
}
