package cn.edu.sit.agent.rag;

import com.github.javaparser.Range;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.CompactConstructorDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

public final class CodeChunker
{
    private static final int MAX_TEXT_CHARS = 2000;
    private static final int TYPE_PREVIEW_LINES = 6;
    private static final Pattern LINE_END = Pattern.compile("\r\n|\r|\n");

    List<CodeChunk> chunk(String path, String source, Optional<CompilationUnit> unit)
    {
        if (unit.isEmpty()) return textChunks(path, source);
        var chunks = new ArrayList<CodeChunk>();
        int[] offsets = lineOffsets(source);
        for (var type : unit.get().findAll(TypeDeclaration.class))
        {
            type.getRange().ifPresent(range ->
            {
                int start = range.begin.line;
                int end = Math.min(range.end.line, start + TYPE_PREVIEW_LINES - 1);
                int exclusiveEnd = end == range.end.line ? endOffset(range, offsets)
                        : offsets[end];
                chunks.add(new CodeChunk(path, "class", CodeAnalyzer.typeName(type), start, end,
                        source.substring(startOffset(range, offsets), exclusiveEnd).stripTrailing()));
            });
            for (var member : type.getMembers())
            {
                if (member instanceof CallableDeclaration<?> method)
                {
                    method.getRange().ifPresent(range -> chunks.add(methodChunk(path,
                            CodeAnalyzer.callableName(type, method), source, offsets, range)));
                } else if (member instanceof CompactConstructorDeclaration constructor)
                {
                    constructor.getRange().ifPresent(range -> chunks.add(methodChunk(path,
                            CodeAnalyzer.compactName(type), source, offsets, range)));
                }
            }
        }
        return chunks.isEmpty() ? textChunks(path, source) : List.copyOf(chunks);
    }

    private static CodeChunk methodChunk(String path, String name, String source, int[] offsets, Range range)
    {
        return new CodeChunk(path, "method", name, range.begin.line, range.end.line,
                source.substring(startOffset(range, offsets), endOffset(range, offsets)));
    }

    private static int startOffset(Range range, int[] offsets)
    {
        return offsets[range.begin.line - 1] + range.begin.column - 1;
    }

    private static int endOffset(Range range, int[] offsets)
    {
        return offsets[range.end.line - 1] + range.end.column;
    }

    private static int[] lineOffsets(String source)
    {
        var offsets = new ArrayList<Integer>();
        offsets.add(0);
        var endings = LINE_END.matcher(source);
        while (endings.find()) offsets.add(endings.end());
        return offsets.stream().mapToInt(Integer::intValue).toArray();
    }

    private static List<CodeChunk> textChunks(String path, String source)
    {
        var chunks = new ArrayList<CodeChunk>();
        int[] offsets = lineOffsets(source);
        int start = 0;
        int startLine = 1;
        for (int line = 1; line <= offsets.length; line++)
        {
            int lineStart = offsets[line - 1];
            int next = line < offsets.length ? offsets[line] : source.length();
            if (next - start > MAX_TEXT_CHARS && lineStart > start)
            {
                addText(chunks, path, source, start, lineStart, startLine, line - 1);
                start = lineStart;
                startLine = line;
            }
            while (next - start > MAX_TEXT_CHARS)
            {
                int end = start + MAX_TEXT_CHARS;
                if (Character.isHighSurrogate(source.charAt(end - 1))) end--;
                addText(chunks, path, source, start, end, line, line);
                start = end;
            }
        }
        addText(chunks, path, source, start, source.length(), startLine,
                Math.max(startLine, offsets.length - (offsets[offsets.length - 1] == source.length() ? 1 : 0)));
        return List.copyOf(chunks);
    }

    private static void addText(List<CodeChunk> chunks, String path, String source, int start, int end,
                                int startLine, int endLine)
    {
        String content = source.substring(start, end);
        if (!content.isBlank())
        {
            chunks.add(new CodeChunk(path, "file", path, startLine, endLine, content));
        }
    }
}
