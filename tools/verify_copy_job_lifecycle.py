#!/usr/bin/env python3
"""Run production Linux copy/move and file-job lifecycle regressions on a JVM.

Android syscall methods are replaced by an explicit in-memory boundary with IO
failure injection. ByteString/StructTimespec keep their production code with only
Parcelable imports, interfaces and annotations removed. CopyOptions is unchanged;
ProgressCopyOption is a value-only stub. This does not validate JNI, POSIX atomicity
or Android service/notification behavior.

FileJob is compiled unchanged. WriteFileJob is extracted unchanged from FileJobs;
the file write operation, service notifications and main executor are explicit
test boundaries. The tests verify callback counts/cancellation, not storage writes
or the complete Android FileJobService.
"""

import argparse
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile

from verify_ftpserver import JAVA, ROOT, TEST, cached_jar


def without_parcelable(source):
    source = re.sub(r"^import (?:android\.os\.Parcelable|kotlinx\.parcelize\.(?:Parcelize|IgnoredOnParcel))\n",
                    "", source, flags=re.M)
    source = re.sub(r"^\s*@(Parcelize|IgnoredOnParcel)\s*\n", "", source, flags=re.M)
    return source.replace(", Parcelable", "").replace(") : Parcelable", ")")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", type=Path, default=Path.home() / ".cache/materialfiles-ftp-tests")
    parser.add_argument("--gradle-cache", type=Path,
                        default=Path.home() / ".gradle/caches/modules-2/files-2.1")
    args = parser.parse_args()
    jar = lambda group, name, version: cached_jar(args.gradle_cache, group, name, version)
    kotlin = "2.4.21"
    compiler = [jar("org.jetbrains.kotlin", name, kotlin) for name in (
        "kotlin-compiler-embeddable", "kotlin-stdlib", "kotlin-script-runtime", "kotlin-build-tools-api"
    )] + [jar("org.jetbrains.kotlin", "kotlin-reflect", "1.6.10"),
          jar("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.8.0"),
          jar("org.jetbrains", "annotations", "13.0")]
    classpath = [jar("org.jetbrains.kotlin", "kotlin-stdlib", kotlin),
                 jar("junit", "junit", "4.13.2"), jar("org.hamcrest", "hamcrest-core", "1.3")]
    with tempfile.TemporaryDirectory(prefix="materialfiles-copy-jobs-") as temporary:
        work = Path(temporary)
        with zipfile.ZipFile(args.cache / "retrofile.aar") as archive:
            (work / "retrofile.jar").write_bytes(archive.read("classes.jar"))
        classpath.append(work / "retrofile.jar")
        for filename in ("provider/common/ByteString.kt", "provider/linux/syscall/StructTimespec.kt"):
            (work / Path(filename).name).write_text(without_parcelable((JAVA / filename).read_text()))
        (work / "OsConstants.kt").write_text("""package android.system
object OsConstants {
    const val ENOENT = 2; const val EEXIST = 17
    const val O_RDONLY = 0; const val O_WRONLY = 1
    const val O_CREAT = 64; const val O_EXCL = 128; const val O_TRUNC = 512; const val O_DSYNC = 4096
    fun S_ISREG(mode: Int) = mode and 0xf000 == 0x8000
    fun S_ISDIR(mode: Int) = mode and 0xf000 == 0x4000
    fun S_ISLNK(mode: Int) = mode and 0xf000 == 0xa000
}
""")
        (work / "ProgressCopyOption.kt").write_text("""package me.zhanghai.android.files.provider.common
import java8.nio.file.CopyOption
class ProgressCopyOption(val intervalMillis: Long, val listener: (Long) -> Unit) : CopyOption
""")
        source = (JAVA / "filejob/FileJobs.kt").read_text()
        start = source.index("class WriteFileJob(")
        end = source.index("\n@Throws(IOException::class)\nprivate fun FileJob.write", start)
        (work / "WriteFileJob.kt").write_text("""package me.zhanghai.android.files.filejob
import java8.nio.file.Path
import java.io.IOException
import java.util.concurrent.Executor
private val mainExecutor = Executor { it.run() }
object WriteBoundary { var operation: () -> Boolean = { true } }
private fun FileJob.write(file: Path, content: ByteArray): Boolean = WriteBoundary.operation()
""" + source[start:end])
        (work / "FileJobService.kt").write_text("""package me.zhanghai.android.files.filejob
class FileJobService { val notificationManager = NotificationManager() }
class NotificationManager { val cancelled = mutableListOf<Int>(); fun cancel(id: Int) { cancelled.add(id) } }
object ArchiveJobProgressLiveData { fun remove(id: Int) {} }
""")
        (work / "Toast.kt").write_text("""package me.zhanghai.android.files.util
import me.zhanghai.android.files.filejob.FileJobService
fun FileJobService.showToast(text: String) {}
""")
        sources = [
            JAVA / "provider/linux/LinuxCopyMove.kt", JAVA / "provider/common/CopyOptions.kt",
            JAVA / "provider/linux/syscall/StructStat.kt", JAVA / "provider/linux/syscall/Constants.kt",
            JAVA / "filejob/FileJob.kt", TEST / "httpserver/HttpServerTestFileSystem.kt",
            ROOT / "tests/LinuxCopyMoveJvmSupport.kt", ROOT / "tests/LinuxCopyMoveJvmTest.kt",
            ROOT / "tests/FileJobLifecycleJvmTest.kt", *work.glob("*.kt"),
        ]
        subprocess.run([
            "java", "-Xmx768m", "-cp", ":".join(map(str, compiler)),
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
            "-classpath", ":".join(map(str, classpath)), "-d", str(work / "classes"),
            *map(str, sources),
        ], check=True)
        subprocess.run([
            "java", "-cp", ":".join(map(str, [work / "classes", *classpath])),
            "org.junit.runner.JUnitCore", "me.zhanghai.android.files.provider.linux.LinuxCopyMoveJvmTest",
            "me.zhanghai.android.files.filejob.FileJobLifecycleJvmTest",
        ], check=True)


if __name__ == "__main__":
    main()
