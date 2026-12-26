package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.AgentServicePathsTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.*;
import java.util.List;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class InterfaceRepositoryTest {
    final AgentServicePathsTest t=new AgentServicePathsTest();
    static final String BASE="""
        import d.Item;
        import org.springframework.data.keyvalue.repository.KeyValueRepository;
        import org.springframework.stereotype.Repository;
        @Repository
        public interface Store
            extends KeyValueRepository<Item, Long>, Extra {}
        """;
    static final String METHOD="this.store.findById(1L);";
    static final String SPLIT="this.store.search(1L,\n            2L);";
    @BeforeEach void init(@TempDir Path root) throws Exception {
        t.temp=root;
        t.setup();
        t.write("web","Web",DelegatedPathsTest.SINGLE);
        t.write("data","Store",BASE);
        t.write("data","Extra","public interface Extra {\n String search(Long a, Long b);\n}");
        Files.writeString(t.file("data","Item"),"package d;\n"+DATA);
    }
    void index(String call) throws Exception {
        t.write("impl","First",IMPL.replace("store.fetch();",call).replace("clock.tick();",""));
        t.index();
    }
    private JsonNode branch(java.util.Map<String,Object> args) throws Exception {
        var page=t.call(args);
        t.status(page,"candidates");
        assertThat(t.call(args)).isEqualTo(page);
        assertThat(page.get("candidates").size()).isOne();
        return page.at("/candidates/0");
    }
    private void missing(String call) throws Exception {
        index(call);
        var b=branch(FULL);
        assertThat(b.get("paths").size()).isZero();
        assertThat(b.toString()).doesNotContain("declared_domain_only","LOGS");
        assertThat(branch(COMPACT).get("paths").size()).isZero();
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={true,false})
    void declaredDomainIsNotOperationResolution(boolean split) throws Exception {
        index(split?SPLIT:METHOD);
        for (var args:List.of(COMPACT,FULL,BASIC)) {
            var b=branch(args);
            assertThat(b.has("direct")).isFalse();
            assertThat(b.path("dispatch").asText()).isEqualTo("unknown");
            assertThat(b.get("paths").size()).isOne();
            var path=b.at("/paths/0");
            assertThat(path.at("/repository/binding").asText()).isEqualTo("declared_domain_only");
            assertThat(path.at("/repository/sql").asText()).isEqualTo("unknown");
            assertThat(path.at("/repository/backingStore").asText()).isEqualTo("unknown");
            assertThat(path.at("/repository/line").asInt()).isEqualTo(6);
            assertThat(path.at("/repository/path").asText()).endsWith("/Store.java");
            assertThat(path.at("/operation/name").asText()).isEqualTo(split?"search":"findById");
            assertThat(path.at("/operation/line").asInt()).isEqualTo(9);
            assertThat(path.at("/operation/kind").asText()).isEqualTo("source_observation");
            assertThat(path.at("/operation/methodResolution").asText()).isEqualTo("unresolved");
            assertThat(path.at("/operation/hint").asText()).isEqualTo("HEURISTIC");
            assertThat(path.at("/operation").has("target")).isFalse();
            assertThat(path.at("/entity/line").asInt()).isEqualTo(6);
            assertThat(path.at("/table/line").asInt()).isEqualTo(5);
            assertThat(path.at("/table/id").asText()).endsWith(";table=u:LOGS");
            assertThat(path.at("/execution").asText()).isEqualTo("unknown");
            assertThat(path.at("/dispatch").asText()).isEqualTo("unknown");
            if (args==COMPACT) {
                assertThat(b.at("/interfaceProof/confidence").asText()).isEqualTo("EXACT");
                assertThat(b.at("/interfaceProof/path")).isEqualTo(b.at("/implementation/path"));
                assertThat(b.at("/interfaceProof/line").asInt()).isEqualTo(7);
            } else {
                assertThat(path.at("/repository/id").asText()).isEqualTo("java.interface:p.Store");
                assertThat(path.toString()).doesNotContain("springdata.repository:");
            }
        }
        var page=t.call(COMPACT);
        assertThat(page.at("/methodChains/0/binding").asText()).isEqualTo("declared_domain_only");
        assertThat(t.mapper.writeValueAsBytes(page).length).isLessThanOrEqualTo(6144);
        Files.writeString(t.file("data","Store"),"\n",StandardOpenOption.APPEND);
        t.refused(t.call(COMPACT),"evidence_unavailable");
    }
    @Test void keepStoredPrecedence() throws Exception {
        t.write("data","Store",STORE);
        t.write("data","Item",DATA);
        index("this.store.fetch();");
        var b=branch(FULL);
        assertThat(b.at("/paths/0/operation/kind").asText()).isEqualTo("stored_call");
        assertThat(b.at("/paths/0/operation/methodResolution").asText()).isEqualTo("must");
        assertThat(b.at("/paths/0/repository").has("binding")).isFalse();
        assertThat(branch(COMPACT).has("interfaceProof")).isFalse();
    }
    @Test void hintForAnotherUseCannotDowngradeStoredCall() throws Exception {
        t.write("data","Store",STORE);
        t.write("data","Item",DATA);
        index("this.store.fetch();\n        "+METHOD);
        var b=branch(FULL);
        assertThat(b.get("paths").size()).isEqualTo(2);
        assertThat(b.at("/paths/0/operation/name").asText()).isEqualTo("fetch");
        assertThat(b.at("/paths/0/operation/kind").asText()).isEqualTo("stored_call");
        assertThat(b.at("/paths/0/operation/methodResolution").asText()).isEqualTo("must");
        assertThat(b.at("/paths/1/operation/name").asText()).isEqualTo("findById");
        assertThat(b.at("/paths/1/operation/kind").asText()).isEqualTo("source_observation");
        assertThat(b.at("/paths/1/operation/methodResolution").asText()).isEqualTo("unresolved");
        assertThat(b.at("/paths/1/operation").has("target")).isFalse();
        assertThat(b.toString()).doesNotContain("declared_domain_only");
    }
    @Test void observedAgainstExistingArtifact() throws Exception {
        t.write("data","Store",STORE);
        t.write("data","Item",DATA);
        index("this.store.findById(\n            1L);");
        var b=branch(FULL);
        assertThat(b.at("/paths/0/operation/name").asText()).isEqualTo("findById");
        assertThat(b.at("/paths/0/operation/kind").asText()).isEqualTo("source_observation");
        assertThat(b.at("/paths/0/repository/id").asText()).isEqualTo("springdata.repository:p.Store");
    }
    @Test void noMapping() throws Exception {
        Files.writeString(t.file("data","Item"),"package d;\n"+DATA.replace("@Table(name = \"logs\")",""));
        missing(METHOD);
    }
    @Test void noEntity() throws Exception {
        Files.writeString(t.file("data","Item"),"package d;\npublic class Item {}");
        missing(METHOD);
    }
    @Test void wrongPackage() throws Exception {
        t.write("data","Store",BASE.replace("d.Item","unknown.Item"));
        missing(METHOD);
    }
    @Test void wrongAnnotation() throws Exception {
        t.write("data","Store",BASE.replace("org.springframework.stereotype.Repository","other.Repository"));
        missing(METHOD);
    }
    @Test void sameNameCannotLendItsBinding() throws Exception {
        t.write("data","Store",BASE.replace("@Repository",""));
        t.write("decoy","Store",BASE);
        Files.writeString(t.file("decoy","Store"),"package other;\n"+BASE);
        missing(METHOD);
    }
    @Test void conflictingMarker() throws Exception {
        t.write("data","Store",BASE.replace("org.springframework.data.keyvalue","other"));
        missing(METHOD);
    }
    @Test void withoutMarker() throws Exception {
        t.write("data","Store",BASE.replace("KeyValueRepository<Item, Long>, ",""));
        missing(METHOD);
    }
    @Test void entityDrift() throws Exception {
        index(SPLIT);
        assertThat(branch(COMPACT).get("paths").size()).isOne();
        Files.writeString(t.file("data","Item"),"// changed",StandardOpenOption.APPEND);
        t.refused(t.call(FULL),"evidence_unavailable");
    }
    @Test void sameLineStoredAndHeuristicAreAmbiguous() throws Exception {
        t.write("data","Store",STORE);
        t.write("data","Item",DATA);
        missing("this.store.fetch(); "+METHOD);
        for (var args:List.of(FULL,COMPACT)) {
            var b=branch(args);
            assertThat(b.get("paths").size()).isZero();
            assertThat(b.toString()).doesNotContain("java.method:p.Store#fetch()");
            if (args==FULL) {
                assertThat(b.at("/stops/0/name").asText()).isEqualTo("fetch");
                assertThat(b.at("/stops/1/name").asText()).isEqualTo("findById");
                assertThat(b.at("/stops/1/reason").asText()).isEqualTo("unverified_operation");
            }
        }
    }
    @Test void shadow() throws Exception {missing("Store store = this.store; store.findById(1L);");}
    @Test void overlap() throws Exception {missing("this.store.search(this.store.findById(1L),2L);");}
    @Test void mergedHint() throws Exception {missing(METHOD+"\n        "+METHOD);}
    @Test void localLambda() throws Exception {missing("Runnable r=()->"+METHOD);}
    @Test void noObservationFromBareName() throws Exception {missing("store.findById(1L);");}
}
