#!/usr/bin/env python3
"""Run FTP provider regressions on a host JVM without an Android build.

Compiles the production FTP classes, channel helpers and stream delegates. The
needed PathExtensions declarations are copied verbatim, without top-level
@Throws metadata, to avoid unrelated Android provider dependencies. Cross-provider
move and archive detection are explicit stubs and are outside these tests.
Tests use the in-memory provider shared with HTTP tests; they do not exercise
Android syscalls, FTP sockets or concurrent filesystem replacement between checks.

Requires Java and Kotlin compiler 2.4.21/JUnit dependencies in the Gradle cache.
The three pinned runtime artifacts are downloaded from Maven Central as needed.
"""

import argparse
import hashlib
from pathlib import Path
import re
import subprocess
import tempfile
from urllib.request import urlopen
import zipfile


ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app/src/main/java/me/zhanghai/android/files"
TEST = ROOT / "app/src/test/java/me/zhanghai/android/files"
ARTIFACTS = {
    "retrofile.aar": (
        "me/zhanghai/android/retrofile/library/1.2.0/library-1.2.0.aar",
        "67568b207d730af45a2d31b2e9118f0c18b67861190986246bf71aa3ca4b6529",
    ),
    "ftpserver-core.jar": (
        "org/apache/ftpserver/ftpserver-core/1.2.1/ftpserver-core-1.2.1.jar",
        "18279abb21abd74e10bb60d5ac6fa044044cc40f1b34d62418e906f50d4212ec",
    ),
    "ftplet-api.jar": (
        "org/apache/ftpserver/ftplet-api/1.2.1/ftplet-api-1.2.1.jar",
        "36e47834dfa4225448aaaa5460b304f26e99e837c4a80ef5b41d090735be9b07",
    ),
}


def cached_jar(cache, group, artifact, version):
    jars = sorted((cache / group / artifact / version).glob("**/*.jar"))
    if not jars:
        raise RuntimeError(f"Missing Gradle dependency: {group}:{artifact}:{version}")
    return jars[0]


def path_extensions(needed=None, foreign_stub=True):
    source = (JAVA / "provider/common/PathExtensions.kt").read_text()
    declarations = list(re.finditer(r"^(?:private )?(?:fun|val|class)\s[^\n]+", source, re.M))
    needed = needed or {
        "createDirectory", "delete", "exists", "getFileAttributeView", "getLastModifiedTime",
        "getOwner", "isDirectory", "isReadable", "isRegularFile", "isWritable", "moveTo",
        "newByteChannel", "newDirectoryStream", "newInputStream", "newOutputStream",
        "readAttributes", "provider",
    }
    parts = []
    found = set()
    for index, declaration in enumerate(declarations):
        line = declaration.group()
        name = re.search(r"Path\.(\w+)", line)
        wrapper = any(text in line for text in (
            "private class InterruptedIOExceptionInputStream",
            "private class InterruptedIOExceptionOutputStream",
            "private fun ClosedByInterruptException.toInterruptedIOException",
        ))
        if ((name and name.group(1) in needed and "ByteString" not in line) or wrapper):
            end = declarations[index + 1].start() if index + 1 < len(declarations) else len(source)
            parts.append(re.sub(r"^@[^\n]*\n", "", source[declaration.start():end], flags=re.M))
            if name:
                found.add(name.group(1))
    if found != needed:
        raise RuntimeError(f"PathExtensions declarations changed: missing {needed - found}")
    return """package me.zhanghai.android.files.provider.common
import java8.nio.channels.SeekableByteChannel
import java8.nio.file.*
import java8.nio.file.attribute.*
import java8.nio.file.spi.FileSystemProvider
import java.io.*
import java.nio.channels.ClosedByInterruptException
""" + "\n".join(parts) + ("""
private object ForeignCopyMove {
    fun move(source: Path, target: Path, vararg options: CopyOption): Unit =
        error("Cross-provider move is outside this test")
}
""" if foreign_stub else "")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", type=Path, default=Path.home() / ".cache/materialfiles-ftp-tests")
    parser.add_argument("--gradle-cache", type=Path,
                        default=Path.home() / ".gradle/caches/modules-2/files-2.1")
    args = parser.parse_args()
    args.cache.mkdir(parents=True, exist_ok=True)
    for name, (artifact, digest) in ARTIFACTS.items():
        path = args.cache / name
        if not path.exists():
            with urlopen("https://repo.maven.apache.org/maven2/" + artifact, timeout=30) as response:
                data = response.read()
            if hashlib.sha256(data).hexdigest() != digest:
                raise RuntimeError(f"Unexpected artifact checksum: {name}")
            path.write_bytes(data)
        if hashlib.sha256(path.read_bytes()).hexdigest() != digest:
            raise RuntimeError(f"Unexpected cached artifact checksum: {name}")
    jar = lambda group, name, version: cached_jar(args.gradle_cache, group, name, version)
    kotlin = "2.4.21"
    compiler = [
        jar("org.jetbrains.kotlin", "kotlin-compiler-embeddable", kotlin),
        jar("org.jetbrains.kotlin", "kotlin-stdlib", kotlin),
        jar("org.jetbrains.kotlin", "kotlin-script-runtime", kotlin),
        jar("org.jetbrains.kotlin", "kotlin-reflect", "1.6.10"),
        jar("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.8.0"),
        jar("org.jetbrains.kotlin", "kotlin-build-tools-api", kotlin),
        jar("org.jetbrains", "annotations", "13.0"),
    ]
    with tempfile.TemporaryDirectory(prefix="materialfiles-ftp-tests-") as temporary:
        work = Path(temporary)
        with zipfile.ZipFile(args.cache / "retrofile.aar") as archive:
            (work / "retrofile.jar").write_bytes(archive.read("classes.jar"))
        (work / "PathExtensions.kt").write_text(path_extensions())
        (work / "ArchivePath.kt").write_text(
            "package me.zhanghai.android.files.provider.archive\n"
            "import java8.nio.file.Path\nval Path.isArchivePath: Boolean get() = false\n"
        )
        classpath = [
            work / "retrofile.jar", args.cache / "ftpserver-core.jar", args.cache / "ftplet-api.jar",
            jar("org.jetbrains.kotlin", "kotlin-stdlib", kotlin),
            jar("org.jetbrains", "annotations", "13.0"),
            jar("junit", "junit", "4.13.2"), jar("org.hamcrest", "hamcrest-core", "1.3"),
        ]
        sources = [
            JAVA / "ftpserver/ProviderFtpFile.kt", JAVA / "ftpserver/ProviderFileSystemView.kt",
            JAVA / "provider/common/DelegateInputStream.kt",
            JAVA / "provider/common/DelegateOutputStream.kt", JAVA / "provider/common/ChannelExtensions.kt",
            work / "PathExtensions.kt", work / "ArchivePath.kt",
            TEST / "httpserver/HttpServerTestFileSystem.kt", TEST / "ftpserver/ProviderFtpFileTest.kt",
        ]
        subprocess.run([
            "java", "-Djansi.mode=strip", "-Xmx768m", "-cp", ":".join(map(str, compiler)),
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
            "-classpath", ":".join(map(str, classpath)), "-d", str(work / "classes"),
            *map(str, sources),
        ], check=True)
        subprocess.run([
            "java", "-cp", ":".join(map(str, [work / "classes", *classpath])),
            "org.junit.runner.JUnitCore", "me.zhanghai.android.files.ftpserver.ProviderFtpFileTest",
        ], check=True)


if __name__ == "__main__":
    main()
