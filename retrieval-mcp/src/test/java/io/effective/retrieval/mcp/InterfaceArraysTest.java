package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.AgentServicePathsTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class InterfaceArraysTest {
    final AgentServicePathsTest t=new AgentServicePathsTest();
    static final String ARGS="int[] ids, Value[][] data";
    @BeforeEach void init(@TempDir Path root) throws Exception {
        t.temp=root;
        t.setup();
        t.write("web","Web",DelegatedPathsTest.SINGLE.replace("port.run();",
                "this.port\n            .run(null,\n                null);"));
    }
    void setup(String left,String right,String params) throws Exception {
        t.write("api","Port",left+"\npublic interface Port {\n void run("+ARGS+");\n}");
        t.write("impl","First",right+"\n"+IMPL.replace("run()","run("+params+")"));
        t.index();
    }
    @Test void matchingTypesAcrossMultipleLines() throws Exception {
        setup("import data.Value;","import data.Value;",ARGS);
        for(var args:List.of(FULL,COMPACT)) {
            var page=t.call(args);
            t.status(page,"candidates");
            assertThat(t.call(args)).isEqualTo(page);
            assertThat(page.path("candidates").size()).isOne();
            var branch=page.at("/candidates/0");
            assertThat(branch.at("/call/line").asInt()).isEqualTo(10);
            assertThat(branch.at("/call/column").asInt()).isEqualTo(14);
            assertThat(branch.at("/service/line").asInt()).isEqualTo(4);
            assertThat(branch.at("/implementation/line").asInt()).isEqualTo(9);
            assertThat(branch.at("/implementation/name").asText()).isEqualTo("run");
            assertThat(branch.at("/service/name").asText()).isEqualTo("run");
            assertThat(branch.at("/dispatch").asText()).isEqualTo("unknown");
            assertThat(branch.has("direct")).isFalse();
            assertThat(branch.at("/paths/0/table/id").asText()).endsWith(";table=u:LOGS");
            if (args==FULL) assertThat(branch.at("/override/confidence").asText()).isEqualTo("EXACT");
        }
        Files.writeString(t.file("web","Web"),"\n",StandardOpenOption.APPEND);
        t.refused(t.call(FULL),"evidence_unavailable");
    }
    private void rejected(String left,String right,String params) throws Exception {
        setup(left,right,params);
        var page=t.call(FULL);
        t.status(page,"no_candidates");
        assertThat(page.path("candidates").size()).isZero();
        assertThat(page.toString()).doesNotContain("First.java","LOGS");
    }
    @Test void conflictingImports() throws Exception {rejected("import a.Value;","import b.Value;",ARGS);}
    @Test void bothUnknown() throws Exception {rejected("","",ARGS);}
    @Test void lostDimension() throws Exception {rejected("import a.Value;","import a.Value;",ARGS.replace("[][]","[]"));}
    @Test void differentPrimitive() throws Exception {rejected("import a.Value;","import a.Value;",ARGS.replace("int","long"));}
    @Test void differentOrder() throws Exception {rejected("import a.Value;","import a.Value;","Value[][] data, int[] ids");}
    @Test void differentReference() throws Exception {
        rejected("import a.Value;","import a.Other;",ARGS.replace("Value","Other"));
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"import a.Value;","import b.Value;"})
    void duplicateImports(String implementationImport) throws Exception {
        rejected("import a.Value;\nimport b.Value;",implementationImport,ARGS);
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"Value...","Value @Note []","Value<String>[]","a.Value[]"})
    void unsupportedOnBothSides(String leaf) throws Exception {
        String args="int[] ids, "+leaf+" data";
        t.write("api","Port","import a.Value;\npublic interface Port {\n void run("+args+");\n}");
        t.write("impl","First","import a.Value;\n"+IMPL.replace("run()","run("+args+")"));
        t.index();
        t.status(t.call(FULL),"no_candidates");
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints={255,256})
    void rankBoundary(int rank) throws Exception {
        String args="int[] ids, int"+"[]".repeat(rank)+" data";
        t.write("api","Port","public interface Port {\n void run("+args+");\n}");
        t.write("impl","First",IMPL.replace("run()","run("+args+")"));
        t.index();
        t.status(t.call(COMPACT),rank==255?"candidates":"no_candidates");
    }
}
