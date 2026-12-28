package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static java.nio.charset.StandardCharsets.UTF_8;
import static io.effective.retrieval.mcp.AgentCallerCatalogTest.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class DispatchEvidenceInjectionTest {
    final DispatchEvidenceGraphTest graph=new DispatchEvidenceGraphTest();
    static final String WIRING="""
            import org.springframework.beans.factory.annotation.Autowired;
            import org.springframework.beans.factory.annotation.Qualifier;
            class PayController {
                @Autowired
                @Qualifier("a.b-1_test")
                private Alpha
                    port;
                Alpha plain;
                @Autowired @Qualifier("class")
                Api direct;
                @Autowired @Qualifier("second")
                Zed zed;
                void submit(){
                    port.pay();
                    plain.pay();
                    direct.pay();
                    zed.pay();
                }
            }
            """;

    @BeforeEach void setup(@TempDir Path root) throws Exception {
        graph.root=root;
        graph.setup();
        graph.args.put("explainDispatch",true);
    }

    void index(String caller) throws Exception {
        graph.write("Pay",caller);
        graph.index();
        graph.args.put("evidenceRole","controller");
    }

    @Test void onlyMatchedInterfacePositionsReceiveHints() throws Exception {
        index(WIRING);
        var page=graph.explain();
        var sites=page.get("sites");
        assertThat(sites.findValuesAsText("callee")).containsExactly(TARGET,graph.SECOND,graph.SECOND,graph.FIRST);
        assertThat(sites.get(0).has("injection")).isFalse();
        assertThat(sites.get(1).get("injection")).isEqualTo(graph.t.mapper.valueToTree(Map.of(
                "field","port","line",8,"qualifier","a.b-1_test")));
        assertThat(sites.get(1).get("line").asInt()).isEqualTo(15);
        assertThat(sites.get(1).get("column").asInt()).isEqualTo(14);
        assertThat(sites.get(2).has("injection")).isFalse();
        assertThat(sites.get(3).get("injection")).isEqualTo(graph.t.mapper.valueToTree(Map.of(
                "field","zed","line",13,"qualifier","second")));
        assertThat(page.get("dispatch").asText()).isEqualTo("unknown");
        assertThat(page.get("execution").asText()).isEqualTo("unknown");
        assertThat(page.get("contracts").findValuesAsText("id")).contains(graph.FIRST,graph.SECOND,
                "java.method:p.Other#pay()","java.method:p.Alt#pay()");
        assertThat(page.toString()).doesNotContain("winner","selectedBean");
        graph.args.remove("explainDispatch");
        var legacy=graph.call();
        assertThat(legacy.findValues("injection")).isEmpty();
        assertThat(legacy.findValuesAsText("callee")).containsExactly(TARGET,graph.FIRST);
        assertThat(graph.explain()).isEqualTo(page);
        Files.writeString(graph.root.resolve(SRC),WIRING.replace("a.b-1_test","changed"));
        graph.t.error(graph.call(),"evidence_unavailable");
    }

    @Test void qualifiedTestSiteKeepsRoleAndByteBudget() throws Exception {
        Files.writeString(graph.root.resolve(TEST),"package p;\n"+WIRING.replace("PayController","PayTest")
                .replace("direct.pay();","").replace("plain.pay();",""));
        index(WIRING);
        graph.args.put("evidenceRole","test");
        graph.args.put("testRoles",true);
        graph.args.put("limit",1);
        var page=graph.explain();
        assertThat(page.path("roleCount").asInt()).isEqualTo(2);
        assertThat(page.at("/sites/0/injection/qualifier").asText()).isEqualTo("a.b-1_test");
        assertThat(page.at("/sites/0/testRole").asText()).isEqualTo("fixture");
        assertThat(page.at("/sites/0/testReason").asText()).isEqualTo("helper");
        assertThat(page.path("omittedCount").asInt()).isOne();
        int bytes=page.toString().getBytes(UTF_8).length;
        graph.args.remove("limit");
        graph.args.put("maxBytes",bytes);
        assertThat(graph.call()).isEqualTo(page);
        graph.args.put("maxBytes",bytes-1);
        graph.t.error(graph.call(),"response_limit");
    }

    @ParameterizedTest @ValueSource(strings={"import other.Qualifier;","import other.Autowired;",
            "import other.*;","import static other.Keys.Qualifier;"})
    void competingImportsDoNotProveWiring(String extra) throws Exception {
        index(extra+"\n"+WIRING);
        var page=graph.explain();
        assertThat(page.get("sites").size()).isEqualTo(4);
        assertThat(page.findValues("injection")).isEmpty();
        assertThat(page.get("skippedImplementationCount").asInt()).isZero();
    }

    @ParameterizedTest @ValueSource(strings={"@Autowired","@Qualifier(\"test\")","@Autowired @Qualifier(NAME)",
            "@Autowired @Qualifier(\"a\"+\"b\")","@Autowired @Qualifier(\"x\") @Qualifier(\"y\")",
            "@Autowired @Qualifier(\"x\") @Resource","@other.Autowired @Qualifier(\"x\")",
            "@Autowired @other.Qualifier(\"x\")","@Autowired @Qualifier(\"bad space\")"})
    void absentOrConflictingMarkersLeaveOtherFieldIntact(String markers) throws Exception {
        index(WIRING.replace("@Autowired\n    @Qualifier(\"a.b-1_test\")",markers));
        var page=graph.explain();
        assertThat(page.findValuesAsText("qualifier")).containsExactly("second");
        assertThat(page.at("/sites/1/callee").asText()).isEqualTo(graph.SECOND);
        assertThat(page.at("/sites/1").has("injection")).isFalse();
    }

    @Test void localShadowCannotBorrowFieldAnnotation() throws Exception {
        index(WIRING.replace("port.pay();","Alpha port = plain; port.pay();"));
        var page=graph.explain();
        assertThat(page.findValuesAsText("qualifier")).containsExactly("second");
        assertThat(page.findValuesAsText("callee")).contains(graph.SECOND);
        assertThat(page.get("contracts").size()).isEqualTo(2);
    }
}
