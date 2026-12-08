package cn.edu.sit.agent.rag;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CodeAnalyzerTest {
    @Test
    void extractsFiveEdgeTypesAndAttributesNestedCallsToTheirOwner() {
        String source = """
                import java.util.List;
                class Outer extends Base implements Task {
                    void run(String name) { start(); start(); }
                    void run(int id) { stop(); }
                    class Inner { void run() { helper(); } }
                }
                """;
        var relations = new CodeAnalyzer().analyze("Outer.java", JavaSourceParser.parse(source));
        assertTrue(relations.contains(new CodeRelation("Outer.java", "file", null, "java.util.List", "imports")));
        assertTrue(relations.contains(new CodeRelation("Outer.java", "Outer", null, "Base", "extends")));
        assertTrue(relations.contains(new CodeRelation("Outer.java", "Outer", null, "Task", "implements")));
        assertTrue(relations.contains(new CodeRelation("Outer.java", "Outer", "Outer.java", "Outer.run(String)", "contains")));
        assertTrue(relations.contains(new CodeRelation("Outer.java", "Outer.Inner.run()", null, "helper", "calls")));
        assertFalse(relations.stream().anyMatch(edge -> edge.fromName().equals("Outer.run(String)") && edge.toName().equals("helper")));
        assertEquals(1L, relations.stream().filter(edge -> edge.toName().equals("start")).count());
        assertTrue(new CodeAnalyzer().analyze("Broken.java", JavaSourceParser.parse("class {")).isEmpty());
    }
}
