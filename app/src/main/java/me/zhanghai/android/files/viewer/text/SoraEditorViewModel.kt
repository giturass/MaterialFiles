/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.rosemoe.sora.text.Content
import java8.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.zhanghai.android.files.filejob.FileJobService
import me.zhanghai.android.files.filejob.OpenCacheManager
import me.zhanghai.android.files.provider.common.readAllBytes
import me.zhanghai.android.files.provider.common.size
import me.zhanghai.android.files.util.ActionState
import me.zhanghai.android.files.util.DataState
import me.zhanghai.android.files.util.isFinished
import me.zhanghai.android.files.util.isReady
import me.zhanghai.android.files.util.toError
import me.zhanghai.android.files.util.toLoading
import java.io.IOException
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.charset.Charset

class SoraEditorViewModel(
    file: Path,
    context: Context,
    private val draftId: String,
    private val writer: (Path, ByteArray, Context, (Boolean) -> Unit) -> Unit =
        { path, bytes, writeContext, listener -> FileJobService.write(path, bytes, writeContext, listener) }
) : ViewModel() {
    private val _file = MutableStateFlow(file)
    val file = _file.asStateFlow()
    private val draftStore = SoraEditorDraftStore(File(context.filesDir, "editor_drafts"))
    private val draftMutex = Mutex()
    private var draftJob: Job? = null
    private var draftsActive = true
    private var draftInitialized = false
    var isTemporaryFile = OpenCacheManager.isCachePath(file)
        private set

    private val _bytesState = MutableStateFlow<DataState<ByteArray>>(DataState.Loading())

    private var loadJob: Job? = null
    private var reloadJob: Job? = null

    init {
        viewModelScope.launch {
            _file.collectLatest {
                loadJob?.cancel()?.also { loadJob = null }
                reloadJob?.cancel()?.also { reloadJob = null }
                loadJob = launch {
                    mapFileToBytesState(it)
                    if (isActive) {
                        loadJob = null
                    }
                }
            }
        }
    }

    fun reload() {
        _textState.value = _textState.value.toLoading()
        viewModelScope.launch {
            try {
                discardDraft()
                isTextChanged.value = false
                draftsActive = true
                loadJob?.cancel()?.also { loadJob = null }
                reloadJob?.cancel()?.also { reloadJob = null }
                reloadJob = launch {
                    mapFileToBytesState(_file.value)
                    if (isActive) {
                        reloadJob = null
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _textState.value = _textState.value.toError(e)
            }
        }
    }

    private suspend fun mapFileToBytesState(file: Path) {
        _bytesState.value = _bytesState.value.toLoading()
        try {
            val bytes = runInterruptible(Dispatchers.IO) {
                val size = file.size()
                if (size > MAX_FILE_SIZE) {
                    throw IOException("File size $size is too large")
                }
                file.readAllBytes()
            }
            currentCoroutineContext().ensureActive()
            _bytesState.value = DataState.Success(bytes)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _bytesState.value = _bytesState.value.toError(e)
        }
    }

    val encoding = MutableStateFlow(StandardCharsets.UTF_8)

    private val document = SoraEditorDocument()
    private var decodedEncoding: Charset? = null

    private val _textState = MutableStateFlow<DataState<Content>>(DataState.Loading())
    val textState = _textState.asStateFlow()

    init {
        viewModelScope.launch {
            _bytesState.combine(encoding) { bytesState, encoding -> bytesState to encoding }
                .collectLatest { (bytesState, encoding) ->
                    when (bytesState) {
                        is DataState.Loading -> _textState.value = _textState.value.toLoading()
                        is DataState.Success -> {
                            // Reloads already emit Loading. Saving in the same encoding must keep
                            // the editor and IME visible while the new saved snapshot is decoded.
                            if (encoding != decodedEncoding) {
                                _textState.value = _textState.value.toLoading()
                            }
                            try {
                                val draft = if (!draftInitialized) {
                                    withContext(Dispatchers.IO) {
                                        draftStore.load(draftId, _file.value.toUri().toString(), bytesState.data)
                                    }.also { draftInitialized = true }
                                } else null
                                val sourceEncoding = draft?.encoding ?: encoding
                                val text = withContext(Dispatchers.Default) {
                                    SoraEditorEncoding.decode(bytesState.data, sourceEncoding)
                                }
                                currentCoroutineContext().ensureActive()
                                document.load(text, isTextChanged.value)
                                if (draft != null) document.restoreDraft(draft.text)
                                decodedEncoding = sourceEncoding
                                this@SoraEditorViewModel.encoding.value = sourceEncoding
                                _textState.value = DataState.Success(document.content)
                                onTextChanged()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                _textState.value = _textState.value.toError(e)
                            }
                        }
                        is DataState.Error ->
                            _textState.value = _textState.value.toError(bytesState.throwable)
                    }
                }
        }
    }

    val isTextChanged = MutableStateFlow(false)

    fun onTextChanged() {
        isTextChanged.value = document.isChanged
        scheduleDraft()
    }

    fun flushDraft() {
        scheduleDraft(immediate = true)
    }

    private fun scheduleDraft(immediate: Boolean = false) {
        if (!draftsActive || !draftInitialized || _bytesState.value !is DataState.Success
            || _textState.value !is DataState.Success) return
        draftJob?.cancel()
        draftJob = viewModelScope.launch {
            if (!immediate) delay(750)
            try {
                persistDraft()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                e.printStackTrace()
            }
        }
    }

    private suspend fun persistDraft() {
        if (!draftsActive || _textState.value !is DataState.Success) return
        val bytes = (_bytesState.value as? DataState.Success)?.data ?: return
        val source = _file.value.toUri().toString()
        val text = if (isTextChanged.value) document.content.toString() else null
        val charset = decodedEncoding ?: encoding.value
        withContext(Dispatchers.IO) {
            draftMutex.withLock {
                currentCoroutineContext().ensureActive()
                if (text != null) draftStore.save(draftId, source, bytes, charset, text)
                else draftStore.delete(draftId)
            }
        }
    }

    suspend fun discardDraft() {
        draftsActive = false
        draftJob?.cancelAndJoin()
        draftJob = null
        try {
            withContext(Dispatchers.IO) {
                draftMutex.withLock { draftStore.delete(draftId) }
            }
        } catch (e: Exception) {
            draftsActive = true
            scheduleDraft()
            throw e
        }
    }

    private val _writeFileState =
        MutableStateFlow<ActionState<Pair<Path, String>, Unit>>(ActionState.Ready())
    val writeFileState = _writeFileState.asStateFlow()

    fun writeFile(path: Path, text: String, context: Context) {
        require(!OpenCacheManager.isCachePath(path)) { "Save temporary previews outside the cache" }
        viewModelScope.launch {
            check(_writeFileState.value.isReady)
            val argument = path to text
            _writeFileState.value = ActionState.Running(argument)
            val encoding = encoding.value
            try {
                val bytes = withContext(Dispatchers.Default) {
                    SoraEditorEncoding.encode(text, encoding)
                }
                writer(path, bytes, context) { successful ->
                    if (successful) {
                        loadJob?.cancel()?.also { loadJob = null }
                        reloadJob?.cancel()?.also { reloadJob = null }
                        document.markSaved(text)
                        _bytesState.value = DataState.Success(bytes)
                        if (isTemporaryFile) isReadOnly = false
                        isTemporaryFile = false
                        _file.value = path
                        onTextChanged()
                        draftJob?.cancel()
                        viewModelScope.launch {
                            try {
                                persistDraft()
                            } catch (e: IOException) {
                                e.printStackTrace()
                            } finally {
                                _writeFileState.value = ActionState.Success(argument, Unit)
                            }
                        }
                    } else {
                        // The service already reports the failure.
                        _writeFileState.value = ActionState.Error(argument, WriteFailureAlreadyReported())
                    }
                }
            } catch (e: CancellationException) {
                _writeFileState.value = ActionState.Ready()
                throw e
            } catch (e: Exception) {
                _writeFileState.value = ActionState.Error(argument, e)
            }
        }
    }

    fun finishWritingFile() {
        viewModelScope.launch {
            check(_writeFileState.value.isFinished)
            _writeFileState.value = ActionState.Ready()
        }
    }

    var editorViewState: EditorViewState? = null

    var languageId = "auto"
    var isReadOnly = isTemporaryFile
    var searchVisible = false
    var searchQuery = ""
    var replacementText = ""
    var searchMatchCase = false
    var searchWholeWord = false
    var searchRegex = false

    data class EditorViewState(
        val content: Content,
        val scrollX: Int,
        val scrollY: Int,
        val textSizePx: Float
    )

    internal class WriteFailureAlreadyReported : Throwable()

    companion object {
        private const val MAX_FILE_SIZE = 1024 * 1024.toLong()
    }
}
