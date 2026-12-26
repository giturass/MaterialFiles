import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import me.zhanghai.android.files.provider.common.RecoverableFileWrite;

public final class RecoverableFileWriteTest {
    private static int checks;

    public static void main(String[] arguments) throws Exception {
        File root = Files.createTempDirectory("recoverable-writes-").toFile();
        try {
            run(root, "successful write removes backup", target -> {
                write(target, output -> output.write(bytes("new content")));
                require(content(target).equals("new content"), "New content missing");
                require(target.backups.list().length == 0, "Successful write retained a backup");
            });
            run(root, "partial write restores original", target -> {
                expectFailure(() -> write(target, output -> {
                    output.write(bytes("partial"));
                    throw new IOException("disk full");
                }));
                requireOriginal(target);
                require(target.backups.list().length == 0, "Restored backup was not removed");
            });
            run(root, "close failure restores original", target -> {
                target.failFirstClose = true;
                expectFailure(() -> write(target, output -> output.write(bytes("new"))));
                requireOriginal(target);
            });
            run(root, "open failure preserves original", target -> {
                target.failFirstOpen = true;
                expectFailure(() -> write(target, output -> output.write(bytes("new"))));
                requireOriginal(target);
            });
            run(root, "interrupted write restores before restoring interrupt flag", target -> {
                target.rejectInterruptedOpen = true;
                try {
                    expectFailure(() -> write(target, output -> {
                        output.write(bytes("partial"));
                        Thread.currentThread().interrupt();
                        throw new InterruptedIOException("Canceled");
                    }));
                    require(Thread.currentThread().isInterrupted(), "Lost interrupt flag");
                    requireOriginal(target);
                } finally {
                    Thread.interrupted();
                }
            });
            run(root, "cancellation before write preserves original", target -> {
                try {
                    Thread.currentThread().interrupt();
                    expectFailure(() -> write(target, output -> output.write(bytes("new"))));
                    require(target.opens == 0, "Opened target after cancellation");
                    requireOriginal(target);
                } finally {
                    Thread.interrupted();
                }
            });
            run(root, "failed backup does not open output", target -> {
                target.failInput = true;
                expectFailure(() -> write(target, output -> output.write(bytes("new"))));
                require(target.opens == 0, "Truncated original before backup");
                requireOriginal(target);
                require(target.backups.list().length == 0, "Incomplete backup retained");
            });
            run(root, "failed restoration retains original and target metadata", target -> {
                target.failRestore = true;
                IOException error = expectFailure(() -> write(target, output -> {
                    output.write(bytes("partial"));
                    throw new IOException("connection lost");
                }));
                File[] backups = target.backups.listFiles(file -> file.getName().endsWith(".bak"));
                require(backups.length == 1, "Missing recoverable original");
                require(Files.readString(backups[0].toPath()).equals("original content"),
                        "Backup does not contain original");
                require(Files.readString(new File(backups[0] + ".target").toPath())
                        .equals(target.file.toURI().toString()), "Missing target identity");
                require(error.getSuppressed().length == 1, "Missing restore failure");
                require(error instanceof RecoverableFileWrite.RecoveryException
                        && error.getMessage().contains(backups[0].getPath()),
                        "Recovery error does not identify the original backup");
            });
            run(root, "new target needs no original backup", target -> {
                Files.delete(target.file.toPath());
                RecoverableFileWrite.write(target, false, target.file.toURI().toString(),
                        target.backups, output -> output.write(bytes("new file")));
                require(content(target).equals("new file"), "New target failed");
                require(!target.backups.exists(), "Unnecessary backup for new target");
            });
            System.out.println("Recoverable file writes: " + checks + " checks passed");
        } finally {
            try (var paths = Files.walk(root.toPath())) {
                for (var path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private static void run(File root, String name, Check check) throws Exception {
        File directory = new File(root, "case-" + checks);
        require(directory.mkdir(), "Cannot create test directory");
        Target target = new Target(new File(directory, "target.txt"), new File(directory, "backups"));
        Files.writeString(target.file.toPath(), "original content");
        check.run(target);
        ++checks;
        System.out.println("PASS " + name);
    }

    private static void write(Target target, RecoverableFileWrite.Writer writer) throws IOException {
        RecoverableFileWrite.write(target, true, target.file.toURI().toString(), target.backups, writer);
    }

    private static String content(Target target) throws IOException {
        return Files.readString(target.file.toPath());
    }

    private static void requireOriginal(Target target) throws IOException {
        require(content(target).equals("original content"), "Original content was not preserved");
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static IOException expectFailure(Action action) throws Exception {
        try {
            action.run();
        } catch (IOException e) {
            return e;
        }
        throw new AssertionError("Expected write failure");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private interface Check { void run(Target target) throws Exception; }
    private interface Action { void run() throws Exception; }

    private static final class Target implements RecoverableFileWrite.Target {
        final File file;
        final File backups;
        int opens;
        boolean failInput;
        boolean failFirstOpen;
        boolean failFirstClose;
        boolean failRestore;
        boolean rejectInterruptedOpen;

        Target(File file, File backups) { this.file = file; this.backups = backups; }

        @Override public InputStream openInput() throws IOException {
            if (failInput) throw new IOException("Cannot read original");
            return new FileInputStream(file);
        }

        @Override public OutputStream openOutput() throws IOException {
            ++opens;
            if ((opens == 1 && failFirstOpen) || (opens > 1 && failRestore)) {
                throw new IOException("Cannot open output");
            }
            if (rejectInterruptedOpen && Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("Still interrupted");
            }
            OutputStream output = new FileOutputStream(file);
            if (opens != 1 || !failFirstClose) return output;
            return new FilterOutputStream(output) {
                @Override public void close() throws IOException {
                    super.close();
                    throw new IOException("Close failed");
                }
            };
        }
    }
}
