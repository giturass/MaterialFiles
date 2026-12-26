/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/** Private checkpoints are scoped to an editor session and the bytes actually loaded from disk. */
public final class SoraEditorDraftStore {
    private static final int VERSION = 1;
    private static final int MAX_TEXT_LENGTH = 8 * 1024 * 1024;
    private final File directory;

    public SoraEditorDraftStore(File directory) {
        this.directory = directory;
    }

    public synchronized Draft load(String sessionId, String source, byte[] original) {
        File file = file(sessionId);
        if (!file.isFile()) return null;
        try (DataInputStream input = new DataInputStream(
                new BufferedInputStream(new FileInputStream(file)))) {
            if (input.readInt() != VERSION || !source.equals(readText(input))) {
                throw new IOException("Draft source changed");
            }
            byte[] digest = new byte[32];
            input.readFully(digest);
            if (!Arrays.equals(digest, digest(original))) {
                throw new IOException("Draft baseline changed");
            }
            Charset encoding = Charset.forName(input.readUTF());
            String text = readText(input);
            if (input.read() != -1) throw new IOException("Trailing draft data");
            return new Draft(text, encoding);
        } catch (IOException | RuntimeException exception) {
            file.delete();
            return null;
        }
    }

    public synchronized void save(String sessionId, String source, byte[] original,
            Charset encoding, String text) throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Cannot create editor draft directory");
        }
        File temporary = File.createTempFile("draft-", ".tmp", directory);
        try {
            try (FileOutputStream stream = new FileOutputStream(temporary);
                    DataOutputStream output = new DataOutputStream(new BufferedOutputStream(stream))) {
                output.writeInt(VERSION);
                writeText(output, source);
                output.write(digest(original));
                output.writeUTF(encoding.name());
                writeText(output, text);
                output.flush();
                stream.getFD().sync();
            }
            try {
                Files.move(temporary.toPath(), file(sessionId).toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary.toPath(), file(sessionId).toPath(),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            temporary.delete();
        }
    }

    public synchronized void delete(String sessionId) throws IOException {
        File file = file(sessionId);
        if (file.exists() && !file.delete()) throw new IOException("Cannot remove editor draft");
    }

    private File file(String sessionId) {
        byte[] digest = digest(sessionId.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        StringBuilder name = new StringBuilder();
        for (byte value : digest) {
            name.append(Character.forDigit((value >> 4) & 0xF, 16));
            name.append(Character.forDigit(value & 0xF, 16));
        }
        return new File(directory, name + ".draft");
    }

    private static byte[] digest(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError(exception);
        }
    }

    private static void writeText(DataOutputStream output, String text) throws IOException {
        if (text.length() > MAX_TEXT_LENGTH) throw new IOException("Editor draft is too large");
        output.writeInt(text.length());
        // Preserve unfinished UTF-16 input as well as complete Unicode text.
        output.writeChars(text);
    }

    private static String readText(DataInputStream input) throws IOException {
        int length = input.readInt();
        if (length < 0 || length > MAX_TEXT_LENGTH) throw new IOException("Invalid editor draft length");
        char[] text = new char[length];
        for (int index = 0; index < length; ++index) text[index] = input.readChar();
        return new String(text);
    }

    public static final class Draft {
        public final String text;
        public final Charset encoding;

        private Draft(String text, Charset encoding) {
            this.text = text;
            this.encoding = encoding;
        }
    }
}
