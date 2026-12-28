package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.AgentCallerCatalogTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class NestedIdentityTest {
    @Test void directPathsAndCheckedRolesAgreeAcrossOwners(@TempDir Path root) throws Exception {
        var t = new AgentCallerCatalogTest();
        t.temp = root;
        t.setup();
        t.g = t.start(NAMES + ",find_change_tests,navigate_java");
        Files.writeString(root.resolve(TEST), """
                package p;
                import org.junit.jupiter.api.Test;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.params.ParameterizedTest;
                class PayTest {
                    @Test void run() { Api.pay(); }
                    @Nested class Left {
                        @Test void run() { Api.pay(); }
                        @Nested class Deep {
                            @ParameterizedTest void run(int n) { Api.pay(); }
                        }
                    }
                    @Nested class Right { @Test void run() { Api.pay(); } }
                    static class Unsupported { @Test void run() { Api.pay(); } }
                    class Unrelated { @interface Test {} }
                }
                """);
        t.index();
        var generation = t.request("id", TARGET, "verification", "sites").get("generation").textValue();
        var request = Map.<String,Object>of("name", "pay", "id", TARGET, "verification", "sites",
                "generation", generation, "serviceChange", true, "evidenceRole", "test");
        var page = t.call(CALL, request);
        t.status(page, "checked_sites");
        var sites = page.get("sites");
        assertThat(sites.size()).isEqualTo(5);
        var change = Map.<String,Object>of("name", "pay", "id", TARGET, "maxBytes", 16384);
        var paths = t.call("find_change_tests", change).path("paths");
        assertThat(paths.size()).as(paths.toString()).isEqualTo(4);
        for (var suffix : List.of("", ".Left", ".Right", ".Left.Deep")) {
            var name = "p.PayTest" + suffix + "#run";
            var junit = "test.junit.method:" + name;
            var caller = "java.method:" + name + (suffix.endsWith("Deep") ? "(int)" : "()");
            assertThat(sites).filteredOn(s -> caller.equals(s.path("caller").asText())).singleElement()
                    .satisfies(s -> {
                        assertThat(s.path("kind").asText()).isEqualTo("junit");
                        assertThat(s.path("junitId").asText()).isEqualTo(junit);
                    });
            assertThat(paths).filteredOn(p -> junit.equals(p.at("/test/id").asText())).singleElement()
                    .satisfies(p -> {
                        assertThat(p.path("kind").asText()).isEqualTo("direct");
                        assertThat(p.at("/calls/0/caller").asText()).isEqualTo(caller);
                        assertThat(p.at("/calls/0/id").asText()).isEqualTo(TARGET);
                    });
            t.status(t.call("navigate_java", Map.of("test", junit)), "verified");
        }
        assertThat(sites.get(4).path("kind").asText()).isEqualTo("test_source");
        assertThat(sites.get(4).has("junitId")).isFalse();
        assertThat(t.call(CALL, request)).isEqualTo(page);
        var runtime = io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory.localDefault().create(root);
        try {
            var recommendations = runtime.recommendTests(List.of(TARGET), false, 10).directEvidenceTests();
            assertThat(recommendations).hasSize(4).allSatisfy(test -> {
                assertThat(test.testClass()).isEqualTo("p.PayTest");
                assertThat(test.selector()).isEqualTo("PayTest#run");
            });
        } finally {
            runtime.release();
        }
        Files.writeString(root.resolve(TEST), "class Changed {}");
        t.error(t.call(CALL, request), "evidence_unavailable");
        t.error(t.call("find_change_tests", change), "evidence_unavailable");
    }
}
