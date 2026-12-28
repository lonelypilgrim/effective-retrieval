package io.effective.retrieval.cli;

import static io.effective.retrieval.cli.ServiceChangeTest.*;
import static io.effective.retrieval.cli.TestInvocationRoleCliTest.route;
import static org.assertj.core.api.Assertions.assertThat;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class DispatchEvidenceCliTest {
    @Test void serviceFlagAcrossTransports(@TempDir Path root) throws Exception {
        Files.writeString(root.resolve("pom.xml"),"<project/>");
        var fixture=new ServiceChangeTest();
        fixture.write(root,".","Alpha","interface Alpha { void save(); }");
        fixture.write(root,".","Beta","interface Beta { void save(); }");
        fixture.write(root,".","Store","class Store implements Alpha, Beta { public void save() {} }");
        fixture.write(root,".","Copy","class Copy implements Beta { public void save() {} }");
        fixture.write(root,".","WebController","""
                class WebController {
                    Alpha left;
                    Beta right;
                    void submit() {
                        left.save();
                        right.save();
                    }
                }
                """);
        fixture.write(root,".","StoreTest","class StoreTest { Store store; void check(){ store.save(); } }");
        var runtime=RetrievalRuntimeFactory.localDefault().create(root);
        try {
            assertThat(runtime.indexProject(root).freshness()).isEqualTo("FRESH");
        } finally { runtime.release(); }
        try(var paths=Files.walk(root)) {
            for(Path file:paths.toList()) Files.setPosixFilePermissions(file,
                    PosixFilePermissions.fromString(Files.isDirectory(file)?"rwx------":"rw-------"));
        }
        var child=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "-cp",System.getProperty("java.class.path"),DispatchEvidenceCliTest.class.getName(),
                GenerationPublication.inspect(root).generation());
        child.environment().put("EFFECTIVE_RETRIEVAL_ROOT",root.toString());
        child.environment().put("ER_MCP_TOOLS","find_callers");
        var run=child.inheritIO().start();
        try {
            assertThat(run.waitFor(60,TimeUnit.SECONDS)).isTrue();
            assertThat(run.exitValue()).isZero();
        } finally { run.destroyForcibly(); }
    }

    public static void main(String[] argv) throws Exception {
        var args=new HashMap<String,Object>(Map.of("name","save","id",STORE,"generation",argv[0],
                "verification","sites","evidenceRole","both","serviceChange",true));
        String input=JSON.writeValueAsString(args);
        var legacy=parity(args,0);
        assertThat(legacy.findValuesAsText("callee")).containsExactly(A,STORE);
        String flag="--explain-dispatch";
        var page=route(0,flag,input);
        assertThat(page.findValuesAsText("callee")).containsExactly(A,STORE,B);
        assertThat(page.findValuesAsText("provenance")).containsExactly("override","direct_signature");
        assertThat(page.at("/contracts/1/alternatives/0/id").asText()).isEqualTo("java.method:p.Copy#save()");
        assertThat(route(0,input,flag)).isEqualTo(page);
        args.put("explainDispatch",true);
        assertThat(parity(args,0)).isEqualTo(page);
        route(2,flag,JSON.writeValueAsString(args));
        route(2,flag,flag,input);
        args.put("testRoles",true);
        var combined=parity(args,0);
        assertThat(combined.findValuesAsText("testRole")).containsExactly("fixture");
        assertThat(route(0,flag,input,"--test-roles")).isEqualTo(combined);
        assertThat(route(0,"--test-roles",flag,input)).isEqualTo(combined);
        assertThat(route(0,input)).isEqualTo(legacy);
        args.remove("testRoles");
        args.put("explainDispatch",false);
        assertThat(parity(args,1).get("error").asText()).isEqualTo("invalid_request");
        args.remove("explainDispatch");
        args.remove("serviceChange");
        assertThat(route(1,flag,JSON.writeValueAsString(args)).get("error").asText()).isEqualTo("invalid_request");
    }
}
