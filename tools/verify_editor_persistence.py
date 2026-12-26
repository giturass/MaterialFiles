#!/usr/bin/env python3
"""Run actual editor encoding and private draft helpers on a JDK, without an Android build."""

from pathlib import Path
import shutil
import subprocess
import tempfile


def main():
    root = Path(__file__).resolve().parents[1]
    package = root / "app/src/main/java/me/zhanghai/android/files/viewer/text"
    java = shutil.which("java")
    javac = shutil.which("javac")
    if not java or not javac:
        raise SystemExit("A JDK 17 or newer is required")
    with tempfile.TemporaryDirectory(prefix="materialfiles-editor-") as work:
        subprocess.run([javac, "--release", "17", "-encoding", "UTF-8", "-d", work,
                        str(package / "SoraEditorEncoding.java"),
                        str(package / "SoraEditorDraftStore.java"),
                        str(root / "tests/SoraEditorPersistenceTest.java")], check=True)
        subprocess.run([java, "-cp", work, "SoraEditorPersistenceTest"], check=True)


if __name__ == "__main__":
    main()
