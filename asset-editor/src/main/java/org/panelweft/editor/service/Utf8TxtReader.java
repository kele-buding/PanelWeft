package org.panelweft.editor.service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import org.panelweft.api.Code;
import org.panelweft.api.JobControl;
import org.panelweft.api.Progress;
import org.panelweft.api.Result;
import org.panelweft.editor.model.TextReadLimits;

/**
 * Strict controlled UTF-8 reader for novel sources (F05-A1).
 * <ul>
 *   <li>Decoding uses {@link CodingErrorAction#REPORT}; malformed or GBK input fails.</li>
 *   <li>Only the first U+FEFF is dropped; line endings and all other characters stay byte-exact.</li>
 *   <li>Configured byte/char limits fail explicitly; the text is never truncated.</li>
 *   <li>Cancellation is checked between chunks and reported as FAILED/CANCELLED.</li>
 * </ul>
 * Pure Java, no JavaFX dependency, safe to run on a background thread or in unit tests.
 */
public final class Utf8TxtReader {
    public static final int BUFFER_CHARS = 8192;

    private Utf8TxtReader() { }

    /** Reads an authorized regular file. Safe error messages never contain the file path or content. */
    public static Result<String> read(Path path, JobControl control, TextReadLimits limits) {
        if (path == null) return localFailure("缺少文件路径");
        TextReadLimits effective = limits == null ? TextReadLimits.DEFAULT : limits;
        try {
            if (!Files.isRegularFile(path) || !Files.isReadable(path)) {
                return failure(Code.INVALID_ARGUMENT, "文件不存在或不可读", "file");
            }
            long size = Files.size(path);
            if (size == 0) return failure(Code.INVALID_ARGUMENT, "原文为空", "file");
            if (size > effective.maxSourceBytes()) {
                return failure(Code.INVALID_ARGUMENT, "原文超过读取限额", "file");
            }
            try (InputStream in = Files.newInputStream(path)) {
                return read(in, size, control, effective);
            }
        } catch (IOException | SecurityException unreadable) {
            return failure(Code.INVALID_ARGUMENT, "读取原文失败", "file");
        }
    }

    /**
     * Decodes one stream to the complete string. {@code totalBytes} is only a progress hint
     * (null shows indeterminate progress); limits are always enforced while reading.
     */
    public static Result<String> read(InputStream input, Long totalBytes, JobControl control,
                                      TextReadLimits limits) {
        Objects.requireNonNull(input, "input");
        TextReadLimits effective = limits == null ? TextReadLimits.DEFAULT : limits;
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        ByteBuffer bytes = ByteBuffer.allocate(BUFFER_CHARS);
        CharBuffer chars = CharBuffer.allocate(BUFFER_CHARS);
        StringBuilder out = new StringBuilder();
        long bytesRead = 0;
        long charsRead = 0;
        boolean endOfInput = false;
        try {
            while (!endOfInput) {
                if (cancelled(control)) return failure(Code.CANCELLED, "已取消读取", null);
                int read = input.read(bytes.array(), bytes.position(), bytes.remaining());
                if (read < 0) {
                    endOfInput = true;
                } else if (read > 0) {
                    bytesRead += read;
                    if (bytesRead > effective.maxSourceBytes()) {
                        return failure(Code.INVALID_ARGUMENT, "原文超过读取限额", "file");
                    }
                    bytes.position(bytes.position() + read);
                }
                bytes.flip();
                for (;;) {
                    CoderResult result = decoder.decode(bytes, chars, endOfInput);
                    chars.flip();
                    int produced = chars.remaining();
                    if (produced > 0) {
                        charsRead += produced;
                        if (charsRead > effective.maxSourceChars()) {
                            return failure(Code.INVALID_ARGUMENT, "原文超过读取限额", "file");
                        }
                        out.append(chars);
                    }
                    chars.clear();
                    if (result.isUnderflow()) break;
                    if (result.isOverflow()) continue;
                    return failure(Code.INVALID_ARGUMENT, "非 UTF-8 编码，请转换后重选", "file");
                }
                bytes.compact();
                if (endOfInput) {
                    for (;;) {
                        CoderResult result = decoder.flush(chars);
                        chars.flip();
                        int produced = chars.remaining();
                        if (produced > 0) {
                            charsRead += produced;
                            if (charsRead > effective.maxSourceChars()) {
                                return failure(Code.INVALID_ARGUMENT, "原文超过读取限额", "file");
                            }
                            out.append(chars);
                        }
                        chars.clear();
                        if (!result.isOverflow()) break;
                    }
                } else if (control != null) {
                    control.report(new Progress("读取原文", bytesRead, totalBytes));
                }
            }
        } catch (CharacterCodingException malformed) {
            return failure(Code.INVALID_ARGUMENT, "非 UTF-8 编码，请转换后重选", "file");
        } catch (IOException io) {
            return localFailure("读取原文失败");
        }
        String source = out.toString();
        if (!source.isEmpty() && source.charAt(0) == '\uFEFF') source = source.substring(1);
        if (source.isBlank()) return failure(Code.INVALID_ARGUMENT, "原文为空", "file");
        return EditorResults.ok(source);
    }

    private static boolean cancelled(JobControl control) {
        return control != null && control.cancellationRequested();
    }

    private static <T> Result<T> failure(Code code, String message, String location) {
        return EditorResults.failed(code, message, location);
    }

    private static <T> Result<T> localFailure(String message) {
        return EditorResults.failed(Code.INVALID_ARGUMENT, message, "file");
    }
}
