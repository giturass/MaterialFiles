/*
 * Copyright (c) 2021 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java8.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import me.zhanghai.android.files.provider.common.UserActionRequiredException
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.provider.common.readAllBytes
import me.zhanghai.android.files.provider.common.size
import me.zhanghai.android.files.util.ActionState
import me.zhanghai.android.files.util.isFinished
import me.zhanghai.android.files.util.isReady
import java.io.IOException
import kotlin.coroutines.resumeWithException

class EditSftpServerViewModel : ViewModel() {
    private val _readPrivateKeyFileState =
        MutableStateFlow<ActionState<Path, String>>(ActionState.Ready())
    val readPrivateKeyFileState = _readPrivateKeyFileState.asStateFlow()

    fun readPrivateKeyFile(file: Path) {
        viewModelScope.launch {
            check(_readPrivateKeyFileState.value.isReady)
            _readPrivateKeyFileState.value = ActionState.Running(file)
            _readPrivateKeyFileState.value = try {
                val text = runInterruptible(Dispatchers.IO) {
                    val size = file.size()
                    if (size > MAX_PRIVATE_KEY_FILE_SIZE) {
                        throw IOException("Private key file size $size is too large")
                    }
                    val bytes = file.readAllBytes()
                    String(bytes)
                }
                ActionState.Success(file, text)
            } catch (e: Exception) {
                ActionState.Error(file, e)
            }
        }
    }

    fun finishReadingPrivateKeyFile() {
        viewModelScope.launch {
            check(_readPrivateKeyFileState.value.isFinished)
            _readPrivateKeyFileState.value = ActionState.Ready()
        }
    }

    private val _connectState = MutableStateFlow<ActionState<SftpServer, Unit>>(ActionState.Ready())
    val connectState = _connectState.asStateFlow()

    private val _userAction = MutableStateFlow<UserActionRequiredException?>(null)
    val userAction = _userAction.asStateFlow()
    private var pendingUserAction: PendingUserAction? = null

    fun connect(server: SftpServer) {
        viewModelScope.launch {
            check(_connectState.value.isReady)
            _connectState.value = ActionState.Running(server)
            _connectState.value = try {
                while (true) {
                    try {
                        runInterruptible(Dispatchers.IO) {
                            SftpServerAuthenticator.addTransientServer(server)
                            try {
                                val path = server.path
                                path.fileSystem.use {
                                    path.newDirectoryStream().use { it.toList() }
                                }
                            } finally {
                                SftpServerAuthenticator.removeTransientServer(server)
                            }
                        }
                        break
                    } catch (exception: UserActionRequiredException) {
                        if (!awaitUserAction(exception)) {
                            _connectState.value = ActionState.Ready()
                            return@launch
                        }
                    }
                }
                ActionState.Success(server, Unit)
            } catch (exception: CancellationException) {
                throw exception
            } catch (e: Exception) {
                ActionState.Error(server, e)
            }
        }
    }

    private suspend fun awaitUserAction(exception: UserActionRequiredException): Boolean {
        try {
            return suspendCancellableCoroutine { continuation ->
                pendingUserAction = PendingUserAction(exception, continuation)
                _userAction.value = exception
            }
        } finally {
            pendingUserAction = null
            _userAction.value = null
        }
    }

    fun launchUserAction(
        exception: UserActionRequiredException,
        context: Context,
        launch: (Intent) -> Unit
    ) {
        val request = pendingUserAction ?: return
        if (request.exception !== exception || request.launched || !request.continuation.isActive) return
        request.launched = true
        try {
            launch(exception.getUserAction(request.continuation, context).intent)
        } catch (failure: Exception) {
            request.continuation.resumeWithException(failure)
        }
    }

    private class PendingUserAction(
        val exception: UserActionRequiredException,
        val continuation: CancellableContinuation<Boolean>,
        var launched: Boolean = false
    )

    fun finishConnecting() {
        viewModelScope.launch {
            check(_connectState.value.isFinished)
            _connectState.value = ActionState.Ready()
        }
    }

    companion object {
        private const val MAX_PRIVATE_KEY_FILE_SIZE = 1024 * 1024.toLong()
    }
}
