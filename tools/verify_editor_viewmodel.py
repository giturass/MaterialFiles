#!/usr/bin/env python3
"""Compile the actual editor model and exercise it on Android without a full application build.

Uses real Sora, retrofile, lifecycle and coroutine classes. The harness injects the
write callback; generated declarations replace only the application service/cache
boundary. Path reads use real retrofile Files with the existing test provider. Missing runtime artifacts are fetched
from Maven Central or Google's Maven repository into the verification work directory.
"""

import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import urllib.request
import zipfile

from verify_sora_editor import cached_artifact


def run(command, work, name, env=None, timeout=120):
    result = subprocess.run(list(map(str, command)), stdout=subprocess.PIPE,
                            stderr=subprocess.STDOUT, text=True, env=env, timeout=timeout)
    (work / (name + ".log")).write_text(result.stdout, encoding="utf-8")
    if result.returncode:
        print(result.stdout, end="")
        raise RuntimeError(f"{name} failed ({result.returncode}); see {work}")
    return result.stdout


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--android-jar", type=Path, required=True)
    parser.add_argument("--d8-jar", type=Path)
    parser.add_argument("--gradle-home", type=Path, default=Path.home() / ".gradle")
    parser.add_argument("--compiler-version", help="Defaults to the newest cached Kotlin compiler")
    parser.add_argument("--work-dir", type=Path,
                        default=Path.home() / "tmp/materialfiles-editor-viewmodel-check")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    work = args.work_dir.resolve()
    work.mkdir(parents=True, exist_ok=True)
    java, javac = shutil.which("java"), shutil.which("javac")
    if not java or not javac or not args.android_jar.is_file():
        parser.error("A JDK and an Android SDK android.jar are required")
    compiler = cached_artifact(args.gradle_home, "org.jetbrains.kotlin",
                               "kotlin-compiler-embeddable", args.compiler_version)
    version = re.fullmatch(r"kotlin-compiler-embeddable-(.+)\.jar", compiler.name)[1]
    kotlin = cached_artifact(args.gradle_home, "org.jetbrains.kotlin", "kotlin-stdlib", version)
    compiler_jars = [compiler, kotlin]
    compiler_jars += [cached_artifact(args.gradle_home, "org.jetbrains.kotlin", name, version)
                      for name in ["kotlin-build-tools-api", "kotlin-script-runtime",
                                   "kotlin-daemon-embeddable"]]
    compiler_jars += [cached_artifact(args.gradle_home, "org.jetbrains.kotlin", "kotlin-reflect", "1.6.10"),
                      cached_artifact(args.gradle_home, "org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.8.0"),
                      cached_artifact(args.gradle_home, "org.jetbrains", "annotations")]

    def dependency(group, artifact, artifact_version, extension="jar", google=False):
        try:
            path = cached_artifact(args.gradle_home, group, artifact, artifact_version, extension)
        except RuntimeError:
            filename = f"{artifact}-{artifact_version}.{extension}"
            path = work / filename
            if not path.is_file():
                base = "https://dl.google.com/dl/android/maven2" if google else "https://repo.maven.apache.org/maven2"
                urllib.request.urlretrieve(
                    f"{base}/{group.replace('.', '/')}/{artifact}/{artifact_version}/{filename}", path)
        if extension == "aar":
            jar = work / (artifact + "-classes.jar")
            with zipfile.ZipFile(path) as archive:
                jar.write_bytes(archive.read("classes.jar"))
            return jar
        return path

    dependencies = [kotlin,
                    dependency("io.github.rosemoe", "editor", "0.24.6", "aar"),
                    dependency("me.zhanghai.android.retrofile", "library", "1.2.0", "aar"),
                    dependency("androidx.lifecycle", "lifecycle-viewmodel-android", "2.11.0", "aar", True),
                    dependency("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.11.0"),
                    dependency("org.jetbrains.kotlinx", "kotlinx-coroutines-android", "1.11.0"),
                    cached_artifact(args.gradle_home, "androidx.collection", "collection-jvm"),
                    cached_artifact(args.gradle_home, "org.jetbrains", "annotations")]
    classes = work / "classes"
    if classes.exists():
        shutil.rmtree(classes)
    classes.mkdir()
    package = root / "app/src/main/java/me/zhanghai/android/files/viewer/text"
    run([javac, "--release", "17", "-encoding", "UTF-8", "-d", classes,
         package / "SoraEditorEncoding.java", package / "SoraEditorDraftStore.java"], work, "javac")
    stubs = work / "boundaries"
    stubs.mkdir(exist_ok=True)
    (stubs / "FileJobs.kt").write_text("""package me.zhanghai.android.files.filejob
import android.content.Context
import java8.nio.file.Path
object OpenCacheManager { fun isCachePath(path: Path) = false }
object FileJobService {
    fun write(path: Path, bytes: ByteArray, context: Context, listener: (Boolean) -> Unit) {
        error("The harness must inject the write boundary")
    }
}
""", encoding="utf-8")
    (stubs / "PathReads.kt").write_text("""package me.zhanghai.android.files.provider.common
import java8.nio.file.Path
import java8.nio.file.Files
fun Path.size() = Files.size(this)
fun Path.readAllBytes() = Files.newInputStream(this).use { it.readBytes() }
""", encoding="utf-8")
    classpath = os.pathsep.join(map(str, [classes, args.android_jar, *dependencies]))
    sources = [package / "SoraEditorDocument.kt", package / "SoraEditorViewModel.kt",
               root / "app/src/main/java/me/zhanghai/android/files/util/ActionState.kt",
               root / "app/src/main/java/me/zhanghai/android/files/util/DataState.kt",
               root / "app/src/test/java/me/zhanghai/android/files/httpserver/HttpServerTestFileSystem.kt",
               root / "tests/SoraEditorViewModelTest.kt", *stubs.glob("*.kt")]
    run([java, "-cp", os.pathsep.join(map(str, compiler_jars)),
         "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
         "-jvm-target", "17", "-classpath", classpath, "-d", classes, *sources], work, "kotlin")
    runner = work / "EditorDocumentRunner.java"
    runner.write_text("""public final class EditorDocumentRunner {
    public static void main(String[] args) {
        try { SoraEditorDocumentTest.main(args); }
        catch (Throwable error) { error.printStackTrace(System.err); System.exit(1); }
    }
}
""", encoding="utf-8")
    run([javac, "--release", "17", "-encoding", "UTF-8", "-cp", classpath, "-d", classes,
         root / "tests/SoraEditorDocumentTest.java", runner], work, "document-javac")
    input_jar = work / "model-input.jar"
    with zipfile.ZipFile(input_jar, "w") as archive:
        for path in sorted(classes.rglob("*.class")):
            archive.write(path, path.relative_to(classes).as_posix())
    d8 = args.d8_jar
    if d8 is None:
        candidates = sorted((args.android_jar.resolve().parents[2] / "build-tools").glob("*/lib/d8.jar"))
        if not candidates:
            parser.error("SDK D8 was not found; pass --d8-jar")
        d8 = candidates[-1]
    dex = work / "model-test.jar"
    if dex.exists():
        dex.chmod(0o600)
    run([java, "-Xmx512m", "-cp", d8, "com.android.tools.r8.D8", "--min-api", "30",
         "--lib", args.android_jar, "--output", dex, input_jar, *dependencies], work, "d8")
    with zipfile.ZipFile(dex, "a") as output:
        copied = set(output.namelist())
        for dependency_jar in dependencies:
            with zipfile.ZipFile(dependency_jar) as archive:
                for entry in archive.infolist():
                    if (entry.is_dir() or entry.filename.endswith(".class") or
                            entry.filename == "META-INF/MANIFEST.MF" or entry.filename in copied):
                        continue
                    output.writestr(entry.filename, archive.read(entry))
                    copied.add(entry.filename)
    dex.chmod(0o400)
    env = os.environ.copy()
    env["CLASSPATH"] = str(dex)
    env["TMPDIR"] = str(work)
    env.pop("LD_LIBRARY_PATH", None)
    env.pop("LD_PRELOAD", None)
    print(run(["/system/bin/app_process", "/system/bin", "SoraEditorViewModelTest", work],
              work, "results", env, 60), end="")
    print(run(["/system/bin/app_process", "/system/bin", "EditorDocumentRunner"],
              work, "document-results", env, 60), end="")
    print("Verification logs:", work)


if __name__ == "__main__":
    main()
