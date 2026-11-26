package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.runtime.CancellationContext;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** UTF-8 line ranges; a separate character bound avoids unbounded single-line results. */
final class TextFileReader {
    private static final int MAX_RETURN_CHARS = 1_000_000;
    private TextFileReader() { }

    static String read(Path file, int offset, int limit) throws IOException {
        StringBuilder result = new StringBuilder();
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            long row = 1;
            int next = reader.read();
            int returned = 0;
            while (next != -1) {
                CancellationContext.throwIfCancelled();
                boolean keep = row >= offset;
                if (keep) { result.append(String.format("%5d | ", row)); }
                int checkedChars = 0;
                while (next != -1 && next != '\r' && next != '\n') {
                    if (keep) {
                        result.append((char) next);
                        if (result.length() >= MAX_RETURN_CHARS) {
                            if (Character.isHighSurrogate(result.charAt(result.length() - 1))) {
                                result.setLength(result.length() - 1);
                            }
                            return result + "\n...(达到单次读取字符上限；后续内容未返回)";
                        }
                    }
                    if (++checkedChars % 4096 == 0) { CancellationContext.throwIfCancelled(); }
                    next = reader.read();
                }
                if (next == '\r') { next = reader.read(); if (next == '\n') { next = reader.read(); } }
                else if (next == '\n') { next = reader.read(); }
                if (keep) {
                    result.append('\n');
                    if (++returned >= limit) {
                        if (next != -1) { result.append("...(已截断，可用 offset=").append(row + 1).append(" 继续读取)"); }
                        break;
                    }
                }
                row++;
            }
        }
        return result.isEmpty() ? "文件为空或 offset 超出范围" : result.toString();
    }
}
