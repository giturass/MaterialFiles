#!/usr/bin/env python3
"""Run the production SFTP host-key policy and verifier on a host JVM.

Checks SSH wire-key fingerprints, explicit approval, rejection, key changes,
stale confirmations, persistence failures and user-action exception propagation.
Android SharedPreferences, dialog lifecycle and real SSH sockets are outside this
host test. Requires a compile-time Android SDK JAR and the Kotlin 2.4.21/JUnit dependencies in the Gradle cache;
the pinned SSHJ library is downloaded from Maven Central only when missing.
"""

import argparse
import hashlib
from pathlib import Path
import subprocess
import tempfile
from urllib.request import urlopen
import zipfile


ROOT = Path(__file__).resolve().parents[1]
SSHJ_SHA256 = "a6a5533f6580e0418dfcacbb5396680186698585c325fa950c788e749f24d1e2"
ARTIFACTS = {
    "sshj.jar": ("com/hierynomus/sshj/0.40.0/sshj-0.40.0.jar", SSHJ_SHA256),
    "retrofile.aar": (
        "me/zhanghai/android/retrofile/library/1.2.0/library-1.2.0.aar",
        "67568b207d730af45a2d31b2e9118f0c18b67861190986246bf71aa3ca4b6529",
    ),
}


def cached_jar(cache, group, artifact, version):
    jars = sorted((cache / group / artifact / version).glob("**/*.jar"))
    if not jars:
        raise RuntimeError(f"Missing Gradle dependency: {group}:{artifact}:{version}")
    return jars[0]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", type=Path, default=Path.home() / "tmp/materialfiles-sftp-tests")
    parser.add_argument("--gradle-cache", type=Path,
                        default=Path.home() / ".gradle/caches/modules-2/files-2.1")
    platforms = sorted((Path.home() / "android-sdk/platforms").glob("*/android.jar"))
    parser.add_argument("--android-jar", type=Path, default=platforms[-1] if platforms else None)
    args = parser.parse_args()
    args.cache.mkdir(parents=True, exist_ok=True)
    if args.android_jar is None or not args.android_jar.is_file():
        raise RuntimeError("Pass --android-jar for the SDK's compile-time Context/Intent types")
    for name, (artifact, checksum) in ARTIFACTS.items():
        target = args.cache / name
        if not target.is_file():
            with urlopen("https://repo.maven.apache.org/maven2/" + artifact, timeout=30) as response:
                data = response.read()
            if hashlib.sha256(data).hexdigest() != checksum:
                raise RuntimeError(f"Unexpected artifact checksum: {name}")
            target.write_bytes(data)
        if hashlib.sha256(target.read_bytes()).hexdigest() != checksum:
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
    classpath = [
        args.cache / "sshj.jar", args.android_jar,
        jar("org.jetbrains.kotlin", "kotlin-stdlib", kotlin),
        jar("org.jetbrains", "annotations", "13.0"),
        jar("org.slf4j", "slf4j-api", "1.7.30"),
        jar("junit", "junit", "4.13.2"), jar("org.hamcrest", "hamcrest-core", "1.3"),
    ]
    package = "me/zhanghai/android/files/provider/sftp/client"
    sources = [
        ROOT / "app/src/main/java" / package / "SftpHostKeyTrust.kt",
        ROOT / "app/src/main/java" / package / "ClientException.kt",
        ROOT / "app/src/test/java" / package / "SftpHostKeyTrustTest.kt",
    ]
    common = ROOT / "app/src/main/java/me/zhanghai/android/files/provider/common"
    sources.extend(common / name for name in (
        "UserActionRequiredException.kt", "InvalidFileNameException.kt",
        "IsDirectoryException.kt", "ReadOnlyFileSystemException.kt",
    ))
    with tempfile.TemporaryDirectory(prefix="host-key-tests-", dir=args.cache) as temporary:
        retrofile = Path(temporary) / "retrofile.jar"
        with zipfile.ZipFile(args.cache / "retrofile.aar") as archive:
            retrofile.write_bytes(archive.read("classes.jar"))
        classpath.append(retrofile)
        classes = Path(temporary) / "classes"
        subprocess.run([
            "java", "-Djansi.mode=strip", "-Xmx768m", "-cp", ":".join(map(str, compiler)),
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
            "-jvm-target", "17", "-classpath", ":".join(map(str, classpath)), "-d", str(classes),
            *map(str, sources),
        ], check=True)
        subprocess.run([
            "java", "-cp", ":".join(map(str, [classes, *classpath])),
            "org.junit.runner.JUnitCore",
            "me.zhanghai.android.files.provider.sftp.client.SftpHostKeyTrustTest",
        ], check=True)


if __name__ == "__main__":
    main()
