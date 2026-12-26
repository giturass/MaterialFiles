/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import java8.nio.file.Files
import java8.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import me.zhanghai.android.files.util.ActionState
import me.zhanghai.android.files.util.DataState
import me.zhanghai.android.files.viewer.text.SoraEditorDraftStore
import me.zhanghai.android.files.viewer.text.SoraEditorViewModel
import me.zhanghai.android.files.httpserver.HttpServerTestFileSystem
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.net.URI
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import kotlin.system.exitProcess

/** Real ViewModel, Sora and Android lifecycle; only writes are controlled at the service boundary. */
object SoraEditorViewModelTest {
    private var checks = 0

    @JvmStatic
    fun main(args: Array<String>) {
        Thread.setDefaultUncaughtExceptionHandler { _, error ->
            error.printStackTrace(System.err)
            exitProcess(1)
        }
        Looper.prepareMainLooper()
        val directory = java.nio.file.Files.createTempDirectory(File(args.single()).toPath(),
            "sora-viewmodel-").toFile()
        val context = object : ContextWrapper(null) {
            override fun getFilesDir() = directory
        }
        CoroutineScope(Dispatchers.Main).launch {
            try {
                withTimeout(20000) {
                    println("Checking rejected input")
                    rejectedInput(context, directory)
                    println("Checking save completion")
                    saving(context, directory)
                    println("Checking draft recovery")
                    drafts(context, directory)
                    println("Checking encoding cancellation")
                    cancellation(context, directory)
                }
                println("PASS: $checks real editor ViewModel checks on Android")
                directory.deleteRecursively()
                exitProcess(0)
            } catch (error: Throwable) {
                error.printStackTrace(System.err)
                directory.deleteRecursively()
                exitProcess(1)
            }
        }
        Looper.loop()
    }

    private suspend fun rejectedInput(context: Context, directory: File) {
        val path = path(HttpServerTestFileSystem(), "/gbk.txt")
        val original = "中文".toByteArray(Charset.forName("GBK"))
        Files.write(path, original)
        val model = SoraEditorViewModel(path, context, "gbk") { _, _, _, _ ->
            error("Invalid decoding must never start a write")
        }
        val store = ViewModelStore().apply { put("editor", model) }
        check(model.textState.first { it is DataState.Error }.data == null,
            "Invalid UTF-8 must not expose replacement text")
        check(read(path).contentEquals(original), "Rejected decoding changed source bytes")
        model.encoding.value = Charset.forName("GBK")
        check(model.textState.first { it is DataState.Success }.data.toString() == "中文",
            "Selecting the correct charset must recover the source")
        store.clear()
    }

    private suspend fun saving(context: Context, directory: File) {
        val path = path(HttpServerTestFileSystem(), "/save.txt")
        Files.write(path, "original".toByteArray())
        var writes = 0
        var complete: ((Boolean) -> Unit)? = null
        var pendingBytes = byteArrayOf()
        val model = SoraEditorViewModel(path, context, "save") { _, bytes, _, callback ->
            ++writes
            pendingBytes = bytes
            complete = callback
        }
        val store = ViewModelStore().apply { put("editor", model) }
        model.textState.first { it is DataState.Success }
        model.encoding.value = StandardCharsets.US_ASCII
        delay(50)
        model.textState.first { it is DataState.Success }
        model.writeFile(path, "中文", context)
        val rejected = model.writeFileState.first { it is ActionState.Error } as ActionState.Error
        check(rejected.throwable is IOException, "Unmappable output must report a real error")
        check(writes == 0 && read(path).decodeToString() == "original",
            "Rejected encoding must not start or truncate a file write")
        model.finishWritingFile()
        model.writeFileState.first { it is ActionState.Ready }

        model.encoding.value = StandardCharsets.UTF_8
        model.writeFile(path, "valid", context)
        while (complete == null) delay(10)
        check(model.writeFileState.value is ActionState.Running, "Submitted write must be running")
        complete!!(false)
        val cancelled = model.writeFileState.first { it is ActionState.Error } as ActionState.Error
        check(cancelled.throwable is SoraEditorViewModel.WriteFailureAlreadyReported,
            "Service-reported failure must not produce a duplicate editor error")
        model.finishWritingFile()
        check(model.writeFileState.first { it is ActionState.Ready } is ActionState.Ready,
            "Service cancellation must allow the next save")

        model.textState.first { it is DataState.Success }.data!!.replace(0, 8, "saved")
        model.onTextChanged()
        complete = null
        model.writeFile(path, "saved", context)
        while (complete == null) delay(10)
        Files.write(path, pendingBytes)
        complete!!(true)
        model.writeFileState.first { it is ActionState.Success }
        check(!model.isTextChanged.value, "Successful write must update the saved baseline")
        model.finishWritingFile()
        model.writeFileState.first { it is ActionState.Ready }
        check(writes == 2, "Encoding failure must not consume a service write")
        store.clear()
    }

    private suspend fun drafts(context: Context, directory: File) {
        val path = path(HttpServerTestFileSystem(), "/draft.txt")
        val original = "saved".toByteArray()
        Files.write(path, original)
        val model = SoraEditorViewModel(path, context, "draft") { _, _, _, _ -> error("No write expected") }
        val store = ViewModelStore().apply { put("editor", model) }
        model.textState.first { it is DataState.Success }.data!!.replace(0, 5, "draft 中文")
        model.onTextChanged()
        model.flushDraft()
        val records = SoraEditorDraftStore(File(directory, "editor_drafts"))
        while (records.load("draft", path.toUri().toString(), original) == null) delay(10)
        store.clear()
        val restored = SoraEditorViewModel(path, context, "draft") { _, _, _, _ -> error("No write expected") }
        val restoredStore = ViewModelStore().apply { put("editor", restored) }
        check(restored.textState.first { it is DataState.Success }.data.toString() == "draft 中文",
            "A recreated editor session must recover the draft")
        check(restored.isTextChanged.value, "Recovered draft must remain unsaved")
        restored.discardDraft()
        check(records.load("draft", path.toUri().toString(), original) == null,
            "Explicit discard must remove the checkpoint")
        restored.reload()
        check(restored.textState.first { it is DataState.Success }.data.toString() == "saved",
            "Reload must display disk text after discarding the draft")
        check(!restored.isTextChanged.value, "Reload must clear the dirty state")
        restoredStore.clear()
    }

    private suspend fun cancellation(context: Context, directory: File) {
        val path = path(HttpServerTestFileSystem(), "/cancel.txt")
        Files.write(path, byteArrayOf())
        var writes = 0
        val model = SoraEditorViewModel(path, context, "cancel") { _, _, _, _ -> ++writes }
        val store = ViewModelStore().apply { put("editor", model) }
        model.textState.first { it is DataState.Success }
        model.writeFile(path, "x".repeat(256 * 1024), context)
        store.clear()
        delay(100)
        check(model.writeFileState.value is ActionState.Ready,
            "Cancelling encoding must reset the pending action")
        check(writes == 0, "Cancelled encoding must not submit a write")
    }

    private fun check(condition: Boolean, message: String) {
        ++checks
        if (!condition) throw AssertionError(message)
    }

    private fun path(fileSystem: HttpServerTestFileSystem, name: String): Path {
        val delegate = fileSystem.getPath(name)
        return Proxy.newProxyInstance(Path::class.java.classLoader, arrayOf(Path::class.java)) {
                _, method, arguments ->
            if (method.name == "toUri") URI("http-test", null, name, null)
            else method.invoke(delegate, *(arguments ?: emptyArray()))
        } as Path
    }

    private fun read(path: Path) = Files.newInputStream(path).use { it.readBytes() }
}
