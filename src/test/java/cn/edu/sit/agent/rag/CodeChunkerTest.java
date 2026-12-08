package cn.edu.sit.agent.rag;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CodeChunkerTest {
    private final CodeChunker chunker = new CodeChunker();

    @Test
    void parsesJava17AndPreservesExactMethodRangeWithCrLfAndTabs() {
        String source = String.join("\r\n", "record Agent(String name) {", "\tvoid run() {", "\t\tloop();",
                "\t}", "\tvoid loop() {}", "\tvoid one() {} void two() {}", "\tString value() { return name; }", "}");
        var ast = JavaSourceParser.parse(source);
        assertTrue(ast.isPresent());
        var chunks = chunker.chunk("Agent.java", source, ast);
        var type = chunks.get(0);
        assertEquals("class", type.chunkType());
        assertEquals(1, type.startLine());
        assertEquals(6, type.endLine());
        assertFalse(type.content().contains("String value()"));
        var run = chunks.stream().filter(chunk -> chunk.name().equals("Agent.run()")).findFirst().orElseThrow();
        assertEquals(2, run.startLine());
        assertEquals(4, run.endLine());
        assertEquals("void run() {\r\n\t\tloop();\r\n\t}", run.content());
        assertTrue(run.toEmbeddingText().startsWith("[method:Agent.run()]\n"));
        var two = chunks.stream().filter(chunk -> chunk.name().equals("Agent.two()")).findFirst().orElseThrow();
        assertEquals("void two() {}", two.content());
    }

    @Test
    void brokenJavaAndNonJavaUseBoundedTextChunksWithoutLosingSource() {
        String broken = "class Broken {\n" + "a".repeat(1999) + "😀".repeat(4) + "\nlast line";
        assertTrue(JavaSourceParser.parse(broken).isEmpty());
        var chunks = chunker.chunk("Broken.java", broken, JavaSourceParser.parse(broken));
        assertTrue(chunks.size() > 2);
        assertTrue(chunks.stream().allMatch(chunk -> chunk.chunkType().equals("file") && chunk.content().length() <= 2000));
        assertEquals(broken, String.join("", chunks.stream().map(CodeChunk::content).toList()));
        assertEquals(3, chunks.get(chunks.size() - 1).endLine());
        assertTrue(chunks.stream().noneMatch(chunk -> Character.isHighSurrogate(
                chunk.content().charAt(chunk.content().length() - 1))));
        assertEquals("中文\n", chunker.chunk("notes.md", "中文\n", Optional.empty()).get(0).content());
    }
}
