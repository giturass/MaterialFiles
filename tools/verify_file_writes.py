#!/usr/bin/env python3
"""Exercise the production backup/rollback helper on real files with injected IO failures.

This does not exercise Android providers, native rename or process death.
"""

from pathlib import Path
import subprocess
import tempfile


def main():
    root = Path(__file__).resolve().parents[1]
    with tempfile.TemporaryDirectory(prefix="materialfiles-file-writes-") as work:
        subprocess.run([
            "javac", "--release", "17", "-encoding", "UTF-8", "-d", work,
            str(root / "app/src/main/java/me/zhanghai/android/files/provider/common/RecoverableFileWrite.java"),
            str(root / "tests/RecoverableFileWriteTest.java"),
        ], check=True)
        subprocess.run(["java", "-cp", work, "RecoverableFileWriteTest"], check=True)


if __name__ == "__main__":
    main()
