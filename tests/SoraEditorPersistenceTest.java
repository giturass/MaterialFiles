/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;

import me.zhanghai.android.files.viewer.text.SoraEditorDraftStore;
import me.zhanghai.android.files.viewer.text.SoraEditorEncoding;

public final class SoraEditorPersistenceTest {
    private static int checks;

    public static void main(String[] arguments) throws Exception {
        encoding();
        File directory = Files.createTempDirectory("sora-persistence-").toFile();
        try {
            drafts(directory);
        } finally {
            for (File file : directory.listFiles()) Files.delete(file.toPath());
            Files.delete(directory.toPath());
        }
        System.out.println("PASS: " + checks + " editor encoding and draft checks");
    }

    private static void encoding() throws Exception {
        String text = "\uFEFF中文 🐈\r\n第二行\r末行\n";
        for (Charset charset : Arrays.asList(StandardCharsets.UTF_8,
                StandardCharsets.UTF_16LE, StandardCharsets.UTF_16BE)) {
            byte[] bytes = SoraEditorEncoding.encode(text, charset);
            equal(text, SoraEditorEncoding.decode(bytes, charset), "Unicode round trip");
        }
        Charset gbk = Charset.forName("GBK");
        byte[] bytes = SoraEditorEncoding.encode("中文", gbk);
        equal("中文", SoraEditorEncoding.decode(bytes, gbk), "GBK recovery");
        fails(() -> SoraEditorEncoding.decode(bytes, StandardCharsets.UTF_8),
                "GBK input must not be silently replaced as UTF-8");
        fails(() -> SoraEditorEncoding.decode(new byte[] {(byte) 0xF0, (byte) 0x9F},
                StandardCharsets.UTF_8), "Truncated UTF-8 input");
        fails(() -> SoraEditorEncoding.encode("中文", StandardCharsets.US_ASCII),
                "Unmappable output must not become question marks");
        fails(() -> SoraEditorEncoding.encode("\uD83D", StandardCharsets.UTF_8),
                "Unfinished surrogate must not silently change");
        equal("already ? and \uFFFD", SoraEditorEncoding.decode(
                SoraEditorEncoding.encode("already ? and \uFFFD", StandardCharsets.UTF_8),
                StandardCharsets.UTF_8), "Actual replacement characters remain valid text");
    }

    private static void drafts(File directory) throws Exception {
        SoraEditorDraftStore store = new SoraEditorDraftStore(directory);
        String source = "content://provider/document/original.txt";
        byte[] original = "original\r\n".getBytes(StandardCharsets.UTF_8);
        String unsaved = "中文 🐈\r\nunfinished \uD83D";
        store.save("first", source, original, StandardCharsets.UTF_8, unsaved);
        SoraEditorDraftStore.Draft draft = store.load("first", source, original);
        require(draft != null, "Draft is available after a new store is created");
        draft = new SoraEditorDraftStore(directory).load("first", source, original);
        equal(unsaved, draft.text, "Draft preserves Unicode, line endings and unfinished input");
        equal(StandardCharsets.UTF_8, draft.encoding, "Draft encoding survives recovery");

        store.save("second", source, original, StandardCharsets.UTF_16LE, "other window");
        store.delete("first");
        require(store.load("first", source, original) == null, "Explicit discard removes draft");
        equal("other window", store.load("second", source, original).text,
                "Discard cannot remove another editor window's draft");

        require(store.load("second", source, "new saved bytes".getBytes(StandardCharsets.UTF_8)) == null,
                "External changes or a completed save prevent stale recovery");
        require(store.load("second", source, original) == null, "Rejected stale draft is removed");

        store.save("first", source, original, StandardCharsets.UTF_8, "old edited text");
        require(store.load("first", "content://provider/document/new.txt", original) == null,
                "Save-as target cannot inherit an unrelated source's draft");

        store.save("first", source, original, StandardCharsets.UTF_8, "valid checkpoint");
        File record = directory.listFiles((dir, name) -> name.endsWith(".draft"))[0];
        Files.write(record.toPath(), new byte[] {0, 0, 0, 1, 0, 0, 0, 9});
        require(store.load("first", source, original) == null, "Truncated record cannot be recovered");

        store.save("first", source, original, StandardCharsets.UTF_8, "previous checkpoint");
        fails(() -> store.save("first", source, original, StandardCharsets.UTF_8,
                new String(new char[8 * 1024 * 1024 + 1])), "Oversized draft fails safely");
        equal("previous checkpoint", store.load("first", source, original).text,
                "Failed checkpoint write preserves the preceding draft");
        require(directory.listFiles((dir, name) -> name.endsWith(".tmp")).length == 0,
                "Failed checkpoint leaves no temporary file");
        store.delete("first");
        require(directory.listFiles().length == 0, "Discard leaves no session files");
    }

    private static void fails(ThrowingRunnable action, String message) throws Exception {
        try {
            action.run();
            throw new AssertionError(message);
        } catch (IOException exception) {
            ++checks;
        }
    }

    private static void equal(Object expected, Object actual, String message) {
        require(expected.equals(actual), message);
    }

    private static void require(boolean condition, String message) {
        ++checks;
        if (!condition) throw new AssertionError(message);
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
