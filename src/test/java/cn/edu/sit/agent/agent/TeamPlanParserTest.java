package cn.edu.sit.agent.agent;

import cn.edu.sit.agent.plan.Task;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class TeamPlanParserTest {
    private final TeamPlanParser parser = new TeamPlanParser();

    @Test
    void preservesIdsAndForwardDependenciesInExecutionOrder() throws Exception {
        var plan = parser.parse("goal", plan(step("dependent", "\"root\""), step("root", "")));
        assertEquals("goal", plan.getGoal());
        assertEquals(List.of("root", "dependent"), plan.getExecutionOrder());
        assertEquals(List.of("root"), plan.getExecutableTasks().stream().map(Task::getId).toList());
        assertEquals(List.of("root"), plan.getTask("dependent").getDependencies());
    }

    @Test
    void acceptsWholeFenceAndRejectsTrailingTextAndDuplicateKeys() throws Exception {
        String fence = String.valueOf((char) 96).repeat(3);
        String valid = plan(step("a", ""));
        assertEquals(1, parser.parse("goal", fence + "json\r\n" + valid + "\r\n" + fence).getAllTasks().size());
        for (String bad : List.of(valid + "\nextra", valid + " " + valid,
                valid.replace("\"id\":\"a\"", "\"id\":\"a\",\"id\":\"b\""),
                valid.replace("\"summary\":\"team\"", "\"summary\":\"team\",\"summary\":\"other\""),
                fence + "text\n" + valid + "\n" + fence)) {
            assertThrows(IOException.class, () -> parser.parse("goal", bad), bad);
        }
    }

    @Test
    void rejectsMalformedNodesAndInvalidGraph() {
        String valid = step("a", "");
        for (String bad : List.of(plan(), plan(valid, valid), plan(step("a", "\"missing\"")),
                plan(step("a", "\"a\"")), plan(step("a", "\"b\""), step("b", "\"a\"")),
                plan(step("a", "\"b\",\"b\""), step("b", "")), plan(valid.replace("WORKER", "REVIEWER")),
                plan(valid.replace("FILE_READ", "UNKNOWN")), plan(valid.replace("[]", "\"missing\"")),
                plan(valid.replace("description", "unrecognized")), plan(step("../other", "")))) {
            assertThrows(IOException.class, () -> parser.parse("goal", bad), bad);
        }
    }

    static String plan(String... steps) {
        return "{\"summary\":\"team\",\"steps\":[" + String.join(",", steps) + "]}";
    }

    static String step(String id, String dependencies) {
        return step(id, "FILE_READ", dependencies);
    }

    static String step(String id, String type, String dependencies) {
        return "{\"id\":\"" + id + "\",\"role\":\"WORKER\",\"type\":\"" + type + "\","
                + "\"description\":\"task " + id + "\",\"dependencies\":[" + dependencies + "]}";
    }
}
