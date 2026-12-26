#!/usr/bin/env python3
"""Compile safe-write/cross-provider production code and test remote publication.

Compiles unchanged SafeFileWrite/FileReplacement/ForeignCopyMove plus their actual
Java recovery helper and needed PathExtensions declarations. Android application
filesDir, isLinuxPath and parcelled ProgressCopyOption are explicit signature
boundaries. Tests exercise the remote branch using the HTTP in-memory provider;
they do not validate native atomic rename, actual remote transports, process death
or local SafeFileWrite metadata preservation.
"""

import argparse
from pathlib import Path
import subprocess
import tempfile
import zipfile

from verify_ftpserver import JAVA, ROOT, TEST, cached_jar, path_extensions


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
    with tempfile.TemporaryDirectory(prefix="materialfiles-publication-") as temporary:
        work = Path(temporary)
        with zipfile.ZipFile(args.cache / "retrofile.aar") as archive:
            (work / "retrofile.jar").write_bytes(archive.read("classes.jar"))
        classpath.append(work / "retrofile.jar")
        classpath.append(work / "java-classes")
        subprocess.run([
            "javac", "--release", "17", "-d", str(work / "java-classes"),
            str(JAVA / "provider/common/RecoverableFileWrite.java"),
        ], check=True)
        (work / "PathExtensions.kt").write_text(path_extensions({
            "copyTo", "createDirectory", "createSymbolicLink", "delete", "deleteIfExists",
            "exists", "getFileAttributeView", "moveTo", "newInputStream", "newOutputStream",
            "readAttributes", "readSymbolicLink", "provider",
        }, foreign_stub=False))
        (work / "LinuxPath.kt").write_text("""package me.zhanghai.android.files.provider.linux
import java8.nio.file.Path
val Path.isLinuxPath: Boolean get() = false
""")
        (work / "Application.kt").write_text("""package me.zhanghai.android.files.app
import java.io.File
class ApplicationBoundary(val filesDir: File)
val application = ApplicationBoundary(File(System.getProperty("java.io.tmpdir")))
""")
        (work / "ProgressCopyOption.kt").write_text("""package me.zhanghai.android.files.provider.common
import java8.nio.file.CopyOption
class ProgressCopyOption(val intervalMillis: Long, val listener: (Long) -> Unit) : CopyOption
""")
        sources = [
            JAVA / "filejob/SafeFileWrite.kt", JAVA / "provider/common/FileReplacement.kt",
            JAVA / "provider/common/ForeignCopyMove.kt", JAVA / "provider/common/CopyOptions.kt",
            JAVA / "provider/common/DelegateInputStream.kt", JAVA / "provider/common/DelegateOutputStream.kt",
            JAVA / "provider/common/ChannelExtensions.kt", JAVA / "provider/common/InputStreamExtensions.kt",
            JAVA / "provider/common/FileTimeExtensions.kt", TEST / "httpserver/HttpServerTestFileSystem.kt",
            ROOT / "tests/FileReplacementJvmTest.kt", *work.glob("*.kt"),
        ]
        subprocess.run([
            "java", "-Xmx768m", "-cp", ":".join(map(str, compiler)),
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
            "-classpath", ":".join(map(str, classpath)), "-d", str(work / "classes"),
            *map(str, sources),
        ], check=True)
        subprocess.run([
            "java", "-cp", ":".join(map(str, [work / "classes", *classpath])),
            "org.junit.runner.JUnitCore", "me.zhanghai.android.files.provider.common.FileReplacementJvmTest",
        ], check=True)


if __name__ == "__main__":
    main()
