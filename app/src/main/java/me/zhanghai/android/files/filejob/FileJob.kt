/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import me.zhanghai.android.files.util.showToast
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Random
import java.util.concurrent.atomic.AtomicInteger

abstract class FileJob {
    val id = Random().nextInt()
    private val state = AtomicInteger(0)

    internal lateinit var service: FileJobService
        private set

    fun runOn(service: FileJobService) {
        if (!state.compareAndSet(0, 1)) return
        this.service = service
        try {
            run()
            // TODO: Toast
        } catch (e: InterruptedIOException) {
            // TODO
            e.printStackTrace()
        } catch (e: Exception) {
            e.printStackTrace()
            service.showToast(e.toString())
        } finally {
            state.set(2)
            ArchiveJobProgressLiveData.remove(id)
            service.notificationManager.cancel(id)
        }
    }

    internal fun cancelBeforeRun() {
        if (state.compareAndSet(0, 2)) onCancelledBeforeRun()
    }

    protected open fun onCancelledBeforeRun() {}

    @Throws(IOException::class)
    protected abstract fun run()
}
