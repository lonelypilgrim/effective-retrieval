package io.effective.retrieval.cli;

import static io.effective.retrieval.cli.ServiceChangeTest.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class TestInvocationRoleCliTest {
    @Test void privateProjectWithoutIdentityPlugin(@TempDir Path root) throws Exception {
        Files.writeString(root.resolve("pom.xml"),"<project/>");
        var fixture=new ServiceChangeTest();
        fixture.write(root,".","Store","class Store { void save() {} }");
        fixture.write(root,".","WebController","""
                class WebController {
                    Store store;
                    void submit() { store.save(); }
                }
                """);
        fixture.write(root,".","StoreTest","""
                import org.junit.jupiter.api.Test;
                import org.mockito.Mock;
                class StoreTest {
                    @Mock Store fake;
                    @Test
                    void check() {
                        Store actual = new Store();
                        fake.save(); actual.save();
                    }
                }
                """);
        var runtime=RetrievalRuntimeFactory.localDefault().create(root);
        try {
            assertThat(runtime.indexProject(root).freshness()).isEqualTo("FRESH");
        } finally { runtime.release(); }
        try(var paths=Files.walk(root)) {
            for(Path file:paths.toList()) Files.setPosixFilePermissions(file,
                    PosixFilePermissions.fromString(Files.isDirectory(file)?"rwx------":"rw-------"));
        }
        var child=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "-cp",System.getProperty("java.class.path"),TestInvocationRoleCliTest.class.getName(),
                GenerationPublication.inspect(root).generation());
        child.environment().put("EFFECTIVE_RETRIEVAL_ROOT",root.toString());
        child.environment().put("ER_MCP_TOOLS","find_callers");
        var run=child.inheritIO().start();
        try {
            assertThat(run.waitFor(60,TimeUnit.SECONDS)).isTrue();
            assertThat(run.exitValue()).isZero();
        } finally { run.destroyForcibly(); }
    }

    static JsonNode route(int expected,String... rest) throws Exception {
        var command=new ArrayList<>(List.of("agent-route"));
        command.addAll(List.of(rest));
        var out=new ByteArrayOutputStream();
        var err=new ByteArrayOutputStream();
        var facade=RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        int status=OwnedCliInvocation.execute(command.toArray(String[]::new),facade,
                new PrintStream(out,true,UTF_8),new PrintStream(err,true,UTF_8));
        assertThat(status).as(err.toString(UTF_8)+out.toString(UTF_8)).isEqualTo(expected);
        if(expected==2) {
            assertThat(out.size()).isZero();
            assertThat(err.toString(UTF_8)).isNotBlank();
            return null;
        }
        assertThat(err.size()).isZero();
        return JSON.readTree(out.toByteArray());
    }

    public static void main(String[] argv) throws Exception {
        var args=new HashMap<String,Object>(Map.of("name","save","id",STORE,"generation",argv[0],
                "verification","sites","evidenceRole","both","serviceChange",true));
        String json=JSON.writeValueAsString(args);
        var legacy=parity(args,0);
        assertThat(legacy.findValues("testReason")).isEmpty();
        assertThat(legacy.findValues("testRole")).isEmpty();
        var both=route(0,"--test-roles",json);
        assertThat(both.has("testRoles")).isFalse();
        assertThat(both.at("/sites/0")).isEqualTo(legacy.at("/sites/0"));
        assertThat(both.at("/sites/0/kind").asText()).isEqualTo("controller");
        assertThat(both.findValuesAsText("kind")).containsExactly("controller","test_source","test_source");
        assertThat(both.findValuesAsText("testRole")).containsExactly("mock","unknown");
        assertThat(both.findValuesAsText("testReason")).containsExactly("mock_annotation","uncertain");
        assertThat(both.findValues("junitId")).isEmpty();
        assertThat(both.at("/sites/1/column").asInt()).isEqualTo(14);
        assertThat(both.at("/sites/2/column").asInt()).isEqualTo(29);
        assertThat(both.path("execution").asText()).isEqualTo("unknown");
        assertThat(route(0,json,"--test-roles")).isEqualTo(both);
        args.put("testRoles",true);
        assertThat(parity(args,0)).isEqualTo(both);
        route(2,"--test-roles",JSON.writeValueAsString(args));
        route(2,"--test-roles","--test-roles",json);
        route(2,"--test-roles");
        route(2,"--test-roles=false",json);
        route(2,"--testRoles",json);
        route(2,"--TEST-ROLES",json);
        route(2,"--test-roles","false",json);
        for(Object bad:Arrays.asList(false,"true",null,1)) {
            args.put("testRoles",bad);
            assertThat(route(1,JSON.writeValueAsString(args)).path("error").asText()).isEqualTo("invalid_request");
        }
        args.remove("testRoles");
        args.put("evidenceRole","test");
        var tests=route(0,"--test-roles",JSON.writeValueAsString(args));
        assertThat(tests.get("sites").size()).isEqualTo(2);
        assertThat(tests.at("/sites/0")).isEqualTo(both.at("/sites/1"));
        assertThat(tests.at("/sites/1")).isEqualTo(both.at("/sites/2"));
        args.put("evidenceRole","controller");
        assertThat(route(1,"--test-roles",JSON.writeValueAsString(args)).path("error").asText()).isEqualTo("invalid_request");
        args.remove("serviceChange");
        args.put("evidenceRole","test");
        assertThat(route(1,JSON.writeValueAsString(args),"--test-roles").path("error").asText()).isEqualTo("invalid_request");
    }
}
