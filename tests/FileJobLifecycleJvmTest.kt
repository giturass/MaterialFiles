package me.zhanghai.android.files.filejob

import me.zhanghai.android.files.httpserver.HttpServerTestFileSystem
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class FileJobLifecycleJvmTest {
    private val file = HttpServerTestFileSystem().getPath("/file")
    @Before fun reset() { WriteBoundary.operation = { true } }

    @Test fun cancellingBeforeRunCompletesExactlyOnceWithoutRunning() {
        val results = mutableListOf<Boolean>()
        val job = WriteFileJob(file, byteArrayOf()) { results.add(it) }
        WriteBoundary.operation = { error("Cancelled job must not write") }
        repeat(3) { job.cancelBeforeRun() }
        job.runOn(FileJobService())
        assertEquals(listOf(false), results)
    }

    @Test fun normalAndFailedWritesCompleteExactlyOnce() {
        for (outcome in listOf(true, false)) {
            WriteBoundary.operation = { outcome }
            val results = mutableListOf<Boolean>()
            val job = WriteFileJob(file, byteArrayOf()) { results.add(it) }
            val service = FileJobService()
            job.runOn(service)
            job.runOn(service)
            job.cancelBeforeRun()
            assertEquals(listOf(outcome), results)
            assertEquals(listOf(job.id), service.notificationManager.cancelled)
        }
    }

    @Test fun throwingAndInterruptedWritesReportFailureOnce() {
        for (failure in listOf(IOException("failed"), InterruptedIOException("cancelled"))) {
            WriteBoundary.operation = { throw failure }
            val results = mutableListOf<Boolean>()
            val job = WriteFileJob(file, byteArrayOf()) { results.add(it) }
            job.runOn(FileJobService())
            job.cancelBeforeRun()
            assertEquals(listOf(false), results)
        }
    }

    @Test fun cancellingAnAlreadyRunningJobWaitsForItsOwnCompletion() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val callbacks = AtomicInteger()
        WriteBoundary.operation = {
            started.countDown()
            assertTrue(release.await(5, TimeUnit.SECONDS))
            true
        }
        val job = WriteFileJob(file, byteArrayOf()) { assertTrue(it); callbacks.incrementAndGet() }
        val executor = Executors.newSingleThreadExecutor()
        try {
            val task = executor.submit { job.runOn(FileJobService()) }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            job.cancelBeforeRun()
            assertEquals(0, callbacks.get())
            release.countDown()
            task.get(5, TimeUnit.SECONDS)
            assertEquals(1, callbacks.get())
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    @Test fun racingRunAndCancelHasOneTerminalCallback() {
        val executor = Executors.newFixedThreadPool(2)
        try {
            repeat(100) {
                val callbacks = AtomicInteger()
                val job = WriteFileJob(file, byteArrayOf()) { callbacks.incrementAndGet() }
                val start = CountDownLatch(1)
                val run = executor.submit { start.await(); job.runOn(FileJobService()) }
                val cancel = executor.submit { start.await(); job.cancelBeforeRun() }
                start.countDown()
                run.get(5, TimeUnit.SECONDS); cancel.get(5, TimeUnit.SECONDS)
                assertEquals(1, callbacks.get())
            }
        } finally {
            executor.shutdownNow()
        }
    }
}
