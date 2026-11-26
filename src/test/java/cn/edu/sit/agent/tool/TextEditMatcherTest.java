package cn.edu.sit.agent.tool;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TextEditMatcherTest {
    @Test
    void exactEditPreservesUntouchedTextAndReportsLine() {
        var result = TextEditMatcher.apply("a\n  value = 1;\nend\n", "value = 1", "value = 2", false);
        assertEquals("a\n  value = 2;\nend\n", result.content());
        assertEquals("exact", result.mode());
        assertEquals(2, result.firstLine());
    }

    @Test
    void ambiguityIncludesOverlappingMatchesAndLeavesCallerSourceUnchanged() {
        assertThrows(TextEditMatcher.EditException.class, () -> TextEditMatcher.apply("aaa", "aa", "b", false));
        var error = assertThrows(TextEditMatcher.EditException.class,
                () -> TextEditMatcher.apply("same\nx\nsame\n", "same", "new", false));
        assertTrue(error.getMessage().contains("2 处"));
        assertTrue(error.getMessage().contains("[1, 3]"));
    }

    @Test
    void replaceAllIsLiteralNonOverlappingAndNeverFuzzy() {
        var result = TextEditMatcher.apply("aa aa", "aa", "$1\\", true);
        assertEquals("$1\\ $1\\", result.content());
        assertEquals(2, result.replacements());
        assertThrows(TextEditMatcher.EditException.class, () -> TextEditMatcher.apply("ＡＢ", "AB", "x", true));
    }

    @Test
    void preservesCrlfForExactAndNormalizedEdits() {
        assertEquals("a\r\nx\r\ny\r\n", TextEditMatcher.apply("a\r\nb\r\nc\r\n", "b\nc", "x\ny", false).content());
        assertEquals("x\r\n", TextEditMatcher.apply("“a”\r\n", "\"a\"", "x", false).content());
    }

    @Test
    void normalizedMatchingMapsToOriginalOffsetsWithoutNormalizingOtherLines() {
        var result = TextEditMatcher.apply("untouched Ｚ\nname = ＡＢＣ;   \nnext();\t\n", "name = ABC;", "name = ok;", false);
        assertEquals("untouched Ｚ\nname = ok;   \nnext();\t\n", result.content());
        assertEquals("normalized", result.mode());
        assertEquals("x\n", TextEditMatcher.apply("msg = “hello — world”;\n", "msg = \"hello - world\";", "x", false).content());
    }

    @Test
    void rejectsFuzzyDuplicatesAndPartialExpandedCharacters() {
        assertThrows(TextEditMatcher.EditException.class, () -> TextEditMatcher.apply("“x”\n“x”", "\"x\"", "y", false));
        assertThrows(TextEditMatcher.EditException.class, () -> TextEditMatcher.apply("ﬁx", "ix", "y", false));
        assertEquals("ok", TextEditMatcher.apply("ﬁx", "fix", "ok", false).content());
    }

    @Test
    void stripsLinePrefixesOnlyAfterExactMatchingFails() {
        var result = TextEditMatcher.apply("a\n  int x = 1;\n", "  2 |   int x = 1;", "  2 |   int x = 2;", false);
        assertEquals("a\n  int x = 2;\n", result.content());
        assertTrue(result.mode().startsWith("line-numbers"));
        assertEquals("1 | done\n", TextEditMatcher.apply("1 | edit\n", "1 | edit", "1 | done", false).content());
        assertNull(TextEditMatcher.stripLineNumbers("1 | a\nplain"));
    }

    @Test
    void rejectsEmptyAndMissingOldTextAndKeepsBom() {
        assertThrows(TextEditMatcher.EditException.class, () -> TextEditMatcher.apply("abc", "", "x", false));
        assertThrows(TextEditMatcher.EditException.class, () -> TextEditMatcher.apply("abc", "missing", "x", false));
        assertEquals("\uFEFFxyz\n", TextEditMatcher.apply("\uFEFFabc\n", "abc", "xyz", false).content());
    }
}
