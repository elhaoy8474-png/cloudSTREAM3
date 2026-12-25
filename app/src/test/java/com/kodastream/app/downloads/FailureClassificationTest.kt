package com.kodastream.app.downloads

import java.io.FileNotFoundException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Five things can go wrong and the queue treats them differently: a network drop, a
 * timeout and a busy server are retried; a storage failure is not; a stop is not a
 * failure at all. These pin the signals the classifier reads.
 */
class FailureClassificationTest {

    @Test
    fun aTimeoutIsATimeout() {
        assertTrue(isTimeoutError(SocketTimeoutException("timeout")))
        assertTrue(isTimeoutError(IOException("read timed out")))
        assertFalse(isTimeoutError(IOException("connection reset")))
    }

    @Test
    fun aClosedCallReadsAsACancel() {
        assertTrue(isCancelledError(IOException("Canceled")))
        assertTrue(isCancelledError(IOException("cancelled")))
        assertFalse(isCancelledError(IOException("connection reset")))
    }

    @Test
    fun storageFailuresAreRecognised() {
        assertTrue(isStorageError(FileNotFoundException("no such file")))
        assertTrue(isStorageError(IOException("write failed: ENOSPC (No space left on device)")))
        assertTrue(isStorageError(IOException("open failed: EACCES (Permission denied)")))
        assertFalse(isStorageError(IOException("unexpected end of stream")))
    }

    @Test
    fun aDroppedConnectionIsANetworkErrorAndNotACancel() {
        val dropped = IOException("unexpected end of stream")
        assertTrue(isNetworkError(dropped))
        assertFalse(isCancelledError(dropped))
        assertFalse(isStorageError(dropped))
    }

    @Test
    fun anUnknownHostIsANetworkError() {
        assertTrue(isNetworkError(UnknownHostException("cdn.example")))
    }

    @Test
    fun aWrappedCauseIsStillSeen() {
        val wrapped = IOException("download failed", SocketTimeoutException("timeout"))
        assertTrue(isTimeoutError(wrapped))
    }
}
