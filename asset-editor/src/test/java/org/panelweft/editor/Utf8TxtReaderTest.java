package org.panelweft.editor;

import java.io.ByteArrayInputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.Code;
import org.panelweft.api.JobControl;
import org.panelweft.api.Progress;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.editor.model.TextReadLimits;
import org.panelweft.editor.service.Utf8TxtReader;

import static org.junit.jupiter.api.Assertions.*;

class Utf8TxtReaderTest {
    @TempDir Path tempDir;

    private static final JobControl LIVE = new JobControl() {
        @Override public boolean cancellationRequested() { return false; }
        @Override public void report(Progress progress) { }
    };

    @Test
    void validUtf8KeepsLineEndingsAndDropsOnlyTheFirstBom() throws Exception {
        Path file = tempDir.resolve("原文 测试.txt");
        byte[] body = "第一段\r\n第二段\n第三段\r尾".getBytes(StandardCharsets.UTF_8);
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] bytes = new byte[bom.length + body.length];
        System.arraycopy(bom, 0, bytes, 0, bom.length);
        System.arraycopy(body, 0, bytes, bom.length, body.length);
        Files.write(file, bytes);

        Result<String> result = Utf8TxtReader.read(file, LIVE, new TextReadLimits(1024, 1024));
        assertEquals(Status.OK, result.status());
        assertEquals("第一段\r\n第二段\n第三段\r尾", result.value());
    }

    @Test
    void rejectsInvalidUtf8GbkAndEmptyOrBlankInput() throws Exception {
        Path invalid = tempDir.resolve("bad.txt");
        Files.write(invalid, new byte[]{0x41, (byte) 0xFF, 0x42});
        Result<String> bad = Utf8TxtReader.read(invalid, LIVE, TextReadLimits.DEFAULT);
        assertEquals(Status.FAILED, bad.status());
        assertEquals(Code.INVALID_ARGUMENT, bad.problem().code());
        assertEquals("file", bad.problem().location());

        Path gbk = tempDir.resolve("gbk.txt");
        Files.write(gbk, "第一章 初遇".getBytes(Charset.forName("GBK")));
        Result<String> wrongEncoding = Utf8TxtReader.read(gbk, LIVE, TextReadLimits.DEFAULT);
        assertEquals(Status.FAILED, wrongEncoding.status());
        assertEquals(Code.INVALID_ARGUMENT, wrongEncoding.problem().code());

        Path empty = tempDir.resolve("empty.txt");
        Files.write(empty, new byte[0]);
        assertEquals(Status.FAILED, Utf8TxtReader.read(empty, LIVE, TextReadLimits.DEFAULT).status());

        Path blank = tempDir.resolve("blank.txt");
        Files.writeString(blank, "\uFEFF \n\t ", StandardCharsets.UTF_8);
        Result<String> blankResult = Utf8TxtReader.read(blank, LIVE, TextReadLimits.DEFAULT);
        assertEquals(Status.FAILED, blankResult.status());
        assertEquals(Code.INVALID_ARGUMENT, blankResult.problem().code());
    }

    @Test
    void byteAndCharLimitsFailExplicitlyWithoutTruncation() throws Exception {
        Path file = tempDir.resolve("long.txt");
        String text = "你好世界";
        Files.writeString(file, text, StandardCharsets.UTF_8);

        Result<String> bytes = Utf8TxtReader.read(file, LIVE, new TextReadLimits(4, 100));
        assertEquals(Status.FAILED, bytes.status());
        assertEquals(Code.INVALID_ARGUMENT, bytes.problem().code());
        assertNull(bytes.value(), "超限不允许返回截断文本");

        Result<String> chars = Utf8TxtReader.read(file, LIVE, new TextReadLimits(1024, 3));
        assertEquals(Status.FAILED, chars.status());
        assertEquals(Code.INVALID_ARGUMENT, chars.problem().code());
        assertNull(chars.value());

        Result<String> ok = Utf8TxtReader.read(file, LIVE, new TextReadLimits(12, 4));
        assertEquals(Status.OK, ok.status());
        assertEquals(text, ok.value());
    }

    @Test
    void cancellationAndProgressAreReported() {
        List<Progress> progress = new ArrayList<>();
        AtomicBoolean cancelled = new AtomicBoolean(false);
        JobControl control = new JobControl() {
            @Override public boolean cancellationRequested() { return cancelled.get(); }
            @Override public void report(Progress update) {
                progress.add(update);
                cancelled.set(true);
            }
        };
        byte[] data = "hello world".getBytes(StandardCharsets.UTF_8);
        Result<String> result = Utf8TxtReader.read(new ByteArrayInputStream(data), (long) data.length,
                control, new TextReadLimits(1024, 1024));
        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.CANCELLED, result.problem().code());
        assertFalse(progress.isEmpty());
        assertEquals("读取原文", progress.getFirst().stage());

        AtomicBoolean alwaysCancelled = new AtomicBoolean(true);
        JobControl alreadyCancelled = new JobControl() {
            @Override public boolean cancellationRequested() { return alwaysCancelled.get(); }
            @Override public void report(Progress progress) { }
        };
        Result<String> stopped = Utf8TxtReader.read(new ByteArrayInputStream(data), (long) data.length,
                alreadyCancelled, TextReadLimits.DEFAULT);
        assertEquals(Code.CANCELLED, stopped.problem().code());
    }
}
