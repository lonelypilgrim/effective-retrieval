package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.AgentCallerCatalogTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class NestedReceiverTest {
    @Test void tokenProofAndRoleSurviveWarmReadsButNotFieldEdits(@TempDir Path root) throws Exception {
        var t = new AgentCallerCatalogTest();
        t.temp = root;
        t.setup();
        t.g = t.start(NAMES + ",find_change_tests");
        Files.writeString(root.resolve(API), "package p; public class Api { public void pay() {} }");
        Files.writeString(root.resolve(SRC), "package p; class Other { void pay() {} }");
        var source = """
                package p;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.params.ParameterizedTest;
                class PayTest {
                    private Api api, alt;
                    @Nested class Group {
                        @ParameterizedTest
                        void run(int n) {
                            api.pay(); alt.pay();
                            api
                                .pay();
                        }
                        void helper() { api.pay(); }
                    }
                }
                """;
        Files.writeString(root.resolve(TEST), source);
        t.index();
        var generation = t.request("id", TARGET, "verification", "sites").get("generation").textValue();
        var request = new HashMap<String,Object>(Map.of("name", "pay", "id", TARGET, "verification", "sites",
                "generation", generation, "serviceChange", true, "evidenceRole", "test"));
        var page = t.call(CALL, request);
        t.status(page, "checked_sites");
        var rows = page.get("sites");
        assertThat(rows.size()).isEqualTo(4);
        assertThat(rows.findValuesAsText("kind")).containsExactly("test_source", "junit", "junit", "junit");
        assertThat(rows.get(0).has("junitId")).isFalse();
        assertThat(rows.get(0).get("caller").asText()).isEqualTo("java.method:p.PayTest.Group#helper()");
        String id = "test.junit.method:p.PayTest.Group#run";
        String caller = "java.method:p.PayTest.Group#run(int)";
        int[] lines = {9, 9, 11};
        int[] columns = {17, 28, 18};
        // One folded graph edge retains three independent evidence slots.
        assertThat(rows.findValuesAsText("evidenceIndex").subList(1, 4)).containsExactlyInAnyOrder("0", "1", "2");
        var changes = Map.<String,Object>of("name", "pay", "id", TARGET);
        var paths = t.call("find_change_tests", changes).path("paths");
        assertThat(paths.size()).isEqualTo(3);
        for (int i = 0; i < 3; i++) {
            var token = rows.get(i + 1);
            assertThat(token.path("junitId").asText()).isEqualTo(id);
            assertThat(token.path("caller").asText()).isEqualTo(caller);
            assertThat(token.path("line").asInt()).isEqualTo(lines[i]);
            assertThat(token.path("column").asInt()).isEqualTo(columns[i]);
            assertThat(token.path("path").asText()).isEqualTo(TEST);
            assertThat(token.path("proof").asText()).isEqualTo(caller + ":calls:" + TARGET + ":L10");
            var path = paths.get(i);
            assertThat(path.at("/test/id").asText()).isEqualTo(id);
            var call = path.at("/calls/0");
            assertThat(call.path("id").asText()).isEqualTo(TARGET);
            for (String key : List.of("line", "column", "caller", "path")) {
                assertThat(call.get(key)).as(key).isEqualTo(token.get(key));
            }
        }
        assertThat(t.call(CALL, request)).isEqualTo(page);
        Files.writeString(root.resolve(TEST), source.replace("private Api", "private Other"));
        t.error(t.call(CALL, request), "evidence_unavailable");
        t.error(t.call("find_change_tests", changes), "evidence_unavailable");
        t.index();
        t.error(t.call(CALL, request), "evidence_unavailable");
        var next = t.request("id", TARGET, "verification", "sites").get("generation").textValue();
        assertThat(next).isNotEqualTo(generation);
        request.put("generation", next);
        t.status(t.call(CALL, request), "no_sites");
        t.status(t.call("find_change_tests", changes), "no_sites");
        request.put("id", "java.method:p.Other#pay()");
        var retargeted = t.call(CALL, request);
        t.status(retargeted, "checked_sites");
        assertThat(retargeted.get("sites").findValuesAsText("junitId")).containsExactly(id, id, id);
    }
}
