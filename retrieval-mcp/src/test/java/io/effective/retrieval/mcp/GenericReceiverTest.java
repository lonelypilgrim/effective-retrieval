package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.AgentCallerCatalogTest.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX, architectures={"amd64","x86_64"})
class GenericReceiverTest {
    private static final String BASE = "src/main/java/p/Base.java";
    private static final String DECLARATION = "package p; class Base<E,M> { protected M mapper; }";
    private static final String CONTROLLER = """
            package p;
            class PayController extends Mid<Api> {
                void submit() {
                    mapper.pay(); this.mapper.pay();
                    this.mapper
                        .pay();
                }
            }
            """;
    @TempDir Path root;
    private final AgentCallerCatalogTest gateway = new AgentCallerCatalogTest();

    @BeforeEach void project() throws Exception {
        gateway.temp = root;
        gateway.setup();
        Files.writeString(root.resolve(API), "package p; public class Api { public void pay() {} }");
        Files.writeString(root.resolve(BASE), DECLARATION);
        Files.writeString(root.resolve("src/main/java/p/Mid.java"), """
                package p;
                class Mid<X> extends Base<Row,X> {}
                class Row { void pay() {} }
                class M { void pay() {} }
                """);
        Files.writeString(root.resolve(SRC), CONTROLLER);
        Files.writeString(root.resolve(TEST), """
                package p;
                class PayTest extends Base<Row,Api> {
                    @org.junit.jupiter.api.Test
                    void direct() {
                        this.mapper.pay();
                        mapper.pay();
                    }
                }
                """);
        gateway.index();
    }

    private String generation() {
        var page = gateway.request("id", TARGET, "verification", "sites");
        return page.get("generation").textValue();
    }

    private JsonNode page(String generation, String role) {
        return gateway.request("name", "pay", "id", TARGET, "verification", "sites",
                "generation", generation, "serviceChange", true, "evidenceRole", role);
    }

    @Test void controllerPageVerifiesEachForwardedTokenWithItsCaller() {
        var generation = generation();
        var result = page(generation, "controller");
        gateway.status(result, "checked_sites");
        assertThat(result.path("generation").asText()).isEqualTo(generation);
        assertThat(result.path("serviceChange").booleanValue()).isTrue();
        assertThat(result.path("evidenceRole").asText()).isEqualTo("controller");
        assertThat(result.path("roleCount").intValue()).isEqualTo(3);
        assertThat(result.path("unresolvedCount").intValue()).isZero();
        assertThat(result.path("coverage").textValue()).isEqualTo("open");
        assertThat(result.path("execution").textValue()).isEqualTo("unknown");
        assertThat(result.path("dispatch").textValue()).isEqualTo("unknown");
        assertThat(result.toString()).doesNotContain("sourceRef", "fileRef", TEST);
        var rows = result.get("sites");
        assertThat(rows.size()).isEqualTo(3);
        assertThat(rows.findValuesAsText("line")).containsExactly("4", "4", "6");
        assertThat(rows.findValuesAsText("column")).containsExactly("16", "35", "14");
        assertThat(rows.findValuesAsText("evidenceIndex")).containsExactlyInAnyOrder("0", "1", "2");
        String caller = "java.method:p.PayController#submit()";
        for (var row : rows) {
            assertThat(row.path("caller").asText()).isEqualTo(caller);
            assertThat(row.path("callee").asText()).isEqualTo(TARGET);
            assertThat(row.path("path").asText()).isEqualTo(SRC);
            assertThat(row.path("proof").asText()).isEqualTo(caller + ":calls:" + TARGET + ":L4");
            assertThat(row.has("junitId")).isFalse();
        }
        assertThat(page(generation, "controller")).isEqualTo(result);
    }

    @Test void directTestRoleAndStaleSourceDenialAreGenerationBound() throws Exception {
        var old = generation();
        var result = page(old, "test");
        gateway.status(result, "checked_sites");
        var sites = result.get("sites");
        assertThat(sites.size()).isEqualTo(2);
        assertThat(sites.findValuesAsText("line")).containsExactly("5", "6");
        assertThat(sites.findValuesAsText("column")).containsExactly("21", "16");
        for (var row : sites) {
            assertThat(row.path("path").asText()).isEqualTo(TEST);
            assertThat(row.path("caller").asText()).isEqualTo("java.method:p.PayTest#direct()");
            assertThat(row.path("kind").asText()).isEqualTo("junit");
            assertThat(row.path("junitId").asText()).isEqualTo("test.junit.method:p.PayTest#direct");
        }
        Files.writeString(root.resolve(SRC), CONTROLLER.replace("Mid<Api>", "Mid<Row>"));
        gateway.error(page(old, "controller"), "evidence_unavailable");
        gateway.error(page(old, "both"), "evidence_unavailable");
        assertThat(page(old, "test")).isEqualTo(result);
        gateway.index();
        gateway.error(page(old, "controller"), "evidence_unavailable");
        String next = generation();
        assertThat(next).isNotEqualTo(old);
        gateway.status(page(next, "controller"), "no_sites");
        assertThat(page(next, "test").get("sites")).isEqualTo(sites);
    }

    @Test void missingDeclarationAndHiddenFieldRemoveEvidenceAfterReindex() throws Exception {
        var old = generation();
        assertThat(page(old, "both").path("roleCount").asInt()).isEqualTo(5);
        Files.delete(root.resolve(BASE));
        gateway.index();
        gateway.error(page(old, "both"), "evidence_unavailable");
        gateway.status(page(generation(), "both"), "no_sites");
        Files.writeString(root.resolve(BASE), DECLARATION);
        Files.writeString(root.resolve(SRC), CONTROLLER.replace("void submit", "Missing mapper; void submit"));
        gateway.index();
        String restored = generation();
        gateway.status(page(restored, "controller"), "no_sites");
        assertThat(page(restored, "both").path("roleCount").asInt()).isEqualTo(2);
    }

    @Test void repeatedIdenticalTextDoesNotManufactureAColumn() throws Exception {
        Files.writeString(root.resolve(SRC), CONTROLLER.replace("mapper.pay(); this.mapper.pay();",
                "this.mapper.pay(); this.mapper.pay();"));
        gateway.index();
        var result = page(generation(), "controller");
        gateway.status(result, "checked_sites");
        assertThat(result.path("roleCount").intValue()).isOne();
        assertThat(result.get("sites").findValuesAsText("line")).containsExactly("6");
        assertThat(result.get("sites").findValuesAsText("column")).containsExactly("14");
        assertThat(result.get("sites").findValuesAsText("callee")).containsExactly(TARGET);
    }

    @Test void nonGenericBridgePreservesBothSameLineColumns() throws Exception {
        var mid = root.resolve("src/main/java/p/Mid.java");
        Files.writeString(mid, Files.readString(mid).replace("Mid<X> extends Base<Row,X>", "Mid extends Base<Row,Api>"));
        Files.writeString(root.resolve(SRC), CONTROLLER.replace("Mid<Api>", "Mid"));
        gateway.index();
        controllerPageVerifiesEachForwardedTokenWithItsCaller();
    }
}
