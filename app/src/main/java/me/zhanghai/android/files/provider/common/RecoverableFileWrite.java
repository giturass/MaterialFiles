package me.zhanghai.android.files.provider.common;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** Providers without atomic replacement keep a durable original until the write has closed. */
public final class RecoverableFileWrite {
    private RecoverableFileWrite() {}

    public interface Target {
        InputStream openInput() throws IOException;
        OutputStream openOutput() throws IOException;
    }

    public interface Writer {
        void write(OutputStream output) throws IOException;
    }

    public static final class RecoveryException extends IOException {
        public final File backup;

        private RecoveryException(File backup, Exception writeError, Exception restoreError) {
            super("写入及恢复失败，原文件备份：" + backup, writeError);
            this.backup = backup;
            addSuppressed(restoreError);
        }
    }

    public static void write(Target target, boolean existing, String name, File backupDirectory,
                             Writer writer) throws IOException {
        File backup = null;
        File metadata = null;
        boolean removeBackup = false;
        try {
            if (existing) {
                if (!backupDirectory.isDirectory() && !backupDirectory.mkdirs()) {
                    throw new IOException("Cannot create write backup directory: " + backupDirectory);
                }
                backup = File.createTempFile("original-", ".bak", backupDirectory);
                try (InputStream input = target.openInput();
                     FileOutputStream output = new FileOutputStream(backup)) {
                    copy(input, output, true);
                    output.getFD().sync();
                } catch (IOException | RuntimeException e) {
                    removeBackup = true;
                    throw e;
                }
                metadata = new File(backup.getPath() + ".target");
                try (FileOutputStream output = new FileOutputStream(metadata)) {
                    output.write(name.getBytes(StandardCharsets.UTF_8));
                    output.getFD().sync();
                } catch (IOException | RuntimeException e) {
                    removeBackup = true;
                    throw e;
                }
            }
            try {
                checkInterrupted();
                try (OutputStream output = target.openOutput()) {
                    writer.write(output);
                }
                checkInterrupted();
                removeBackup = true;
            } catch (IOException | RuntimeException e) {
                if (backup != null) {
                    // A cancelled worker must be allowed to finish restoring its original.
                    boolean interrupted = Thread.interrupted();
                    try (InputStream input = new FileInputStream(backup);
                         OutputStream output = target.openOutput()) {
                        copy(input, output, false);
                        removeBackup = true;
                    } catch (IOException | RuntimeException restoreError) {
                        removeBackup = false;
                        throw new RecoveryException(backup, e, restoreError);
                    } finally {
                        if (interrupted) Thread.currentThread().interrupt();
                    }
                }
                throw e;
            }
        } finally {
            if (removeBackup) {
                if (backup != null) backup.delete();
                if (metadata != null) metadata.delete();
            }
        }
    }

    private static void copy(InputStream input, OutputStream output, boolean interruptible)
            throws IOException {
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (interruptible) checkInterrupted();
            output.write(buffer, 0, count);
        }
    }

    private static void checkInterrupted() throws java.io.InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new java.io.InterruptedIOException("Canceled");
        }
    }
}
