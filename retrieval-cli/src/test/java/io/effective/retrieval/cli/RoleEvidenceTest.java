package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;
import com.fasterxml.jackson.databind.*;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.AgentCatalog;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class RoleEvidenceTest {
    static final ObjectMapper JSON=new ObjectMapper();

    @Test void samePublicationSameJson(@TempDir Path root) throws Exception {
        Files.writeString(root.resolve("pom.xml"),"<project/>");
        var dir=Files.createDirectories(root.resolve("src/main/java/p"));
        Files.writeString(dir.resolve("Api.java"),"""
                package p;
                class Api {
                    static void run() {}
                }
                class JobController {
                    void invoke() {
                        Api.run();
                        Api.run();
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
                "-cp",System.getProperty("java.class.path"),RoleEvidenceTest.class.getName(),
                GenerationPublication.inspect(root).generation());
        child.environment().put("EFFECTIVE_RETRIEVAL_ROOT",root.toString());
        child.environment().put("ER_MCP_TOOLS","find_callers");
        child.inheritIO();
        var run=child.start();
        try {
            assertThat(run.waitFor(60,TimeUnit.SECONDS)).isTrue();
            assertThat(run.exitValue()).isZero();
        } finally { run.destroyForcibly(); }
    }

    public static void main(String[] argv) throws Exception {
        var gateway=McpServerMain.defaultGateway();
        var request=new HashMap<String,Object>(Map.of("name","run","id","java.method:p.Api#run()",
                "generation",argv[0],"verification","sites","evidenceRole","controller",
                "known",List.of(Map.of("path","src/main/java/p/Api.java","line",7,"column",13))));
        for(String scenario:List.of("remaining","empty","stale","invalid")) {
            if (scenario.equals("empty")) request.put("evidenceRole","test");
            if (scenario.equals("stale")) request.put("generation","wrong");
            if (scenario.equals("invalid")) request.put("inline",true);
            String input=JSON.writeValueAsString(request);
            var out=new ByteArrayOutputStream();
            var facade=RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
            int code=OwnedCliInvocation.execute(new String[]{"agent-route",input},facade,new PrintStream(out),System.err);
            var page=JSON.readTree(out.toByteArray());
            var mcp=gateway.invokeBounded("find_callers",AgentCatalog.arguments(new String[]{input}));
            assertThat(page).as(scenario).isEqualTo(JSON.valueToTree(mcp));
            assertThat(code).isEqualTo(page.has("error")?1:0);
            switch(scenario) {
                case "remaining" -> {
                    assertThat(page.get("status").textValue()).isEqualTo("checked_sites");
                    assertThat(page.get("roleCount").intValue()).isEqualTo(2);
                    assertThat(page.get("excludedCount").intValue()).isOne();
                    assertThat(page.get("sites").size()).isOne();
                    assertThat(page.at("/sites/0/line").intValue()).isEqualTo(8);
                    assertThat(page.at("/sites/0/column").intValue()).isEqualTo(13);
                }
                case "empty" -> {
                    assertThat(page.get("status").textValue()).isEqualTo("no_sites");
                    assertThat(page.get("sites").isArray()).isTrue();
                    assertThat(page.get("sites").size()).isZero();
                }
                case "stale" -> assertThat(page.get("error").textValue()).isEqualTo("evidence_unavailable");
                case "invalid" -> assertThat(page.get("error").textValue()).isEqualTo("invalid_request");
            }
        }
    }
}
