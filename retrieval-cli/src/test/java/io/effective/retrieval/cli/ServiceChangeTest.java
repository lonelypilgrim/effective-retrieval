package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static java.nio.charset.StandardCharsets.UTF_8;
import com.fasterxml.jackson.databind.*;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.mcp.McpServerMain;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class ServiceChangeTest {
    static final ObjectMapper JSON=new ObjectMapper();
    static final String STORE="java.method:p.Store#save()";
    static final String A="java.method:p.Alpha#save()";
    static final String B="java.method:p.Beta#save()";
    static final String MAPPING="org.springframework.web.bind.annotation.PostMapping";

    void write(Path root,String module,String type,String code) throws IOException {
        var dir=Files.createDirectories(root.resolve(module+"/src/"+(type.endsWith("Test")?"test":"main")+"/java/p"));
        Files.writeString(dir.resolve(type+".java"),"package p;\n"+code);
    }

    @ParameterizedTest @ValueSource(strings={"Alpha, Beta","Beta, Alpha"})
    void multiModulePublication(String interfaces,@TempDir Path root) throws Exception {
        Files.writeString(root.resolve("pom.xml"),"""
                <project><modules><module>api</module><module>impl</module><module>web</module></modules></project>
                """);
        for(String module:List.of("api","impl","web")) {
            Files.createDirectories(root.resolve(module));
            Files.writeString(root.resolve(module+"/pom.xml"),"<project><artifactId>"+module+"</artifactId></project>");
        }
        write(root,"api","Alpha","public interface Alpha {\n void save();\n void save(int n);\n}");
        write(root,"api","Beta","public interface Beta {\n void save();\n}");
        write(root,"impl","Store","""
                public class Store implements %s {
                    @Override
                    public void save() {}
                    @Override
                    public void save(int n) {}
                }
                """.formatted(interfaces));
        write(root,"web","OrderController","""
                class OrderController {
                    Store store;
                    Alpha alpha;
                    void submit() {
                        store.save();
                        alpha.save(1);
                        store.save(1);
                    }
                }
                """);
        write(root,"web","OrderControllerV2","""
                import org.springframework.web.bind.annotation.RestController;
                import org.springframework.web.bind.annotation.PostMapping;
                @RestController
                public class OrderControllerV2 {
                    Alpha alpha;
                    Beta beta;
                    @PostMapping("/orders")
                    public void submit() {
                        beta.save();
                        alpha.save();
                        alpha.save();
                    }
                    void helper() {
                        alpha.save();
                    }
                }
                """);
        write(root,"web","Decoy","""
                import other.PostMapping;
                class Decoy {
                    Alpha alpha;
                    @PostMapping("/wrong")
                    void submit() {
                        alpha.save();
                    }
                }
                """);
        write(root,"impl","StoreTest","""
                import org.junit.jupiter.api.Test;
                class StoreTest {
                    Store store;
                    Beta beta;
                    @Test
                    void verify() {
                        store.save();
                    }
                    void helper() {
                        beta.save();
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
                "-cp",System.getProperty("java.class.path"),ServiceChangeTest.class.getName(),
                GenerationPublication.inspect(root).generation(),interfaces);
        child.environment().put("EFFECTIVE_RETRIEVAL_ROOT",root.toString());
        child.environment().put("ER_MCP_TOOLS","find_callers");
        var run=child.inheritIO().start();
        try {
            assertThat(run.waitFor(60,TimeUnit.SECONDS)).isTrue();
            assertThat(run.exitValue()).isZero();
        } finally { run.destroyForcibly(); }
    }

    static JsonNode parity(Map<String,Object> args,int expected) throws Exception {
        var out=new ByteArrayOutputStream();
        var facade=RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        String input=JSON.writeValueAsString(args);
        int code=OwnedCliInvocation.execute(new String[]{"agent-route",input},facade,new PrintStream(out,true,UTF_8),System.err);
        String cli=out.toString(UTF_8);
        assertThat(code).as(cli).isEqualTo(expected);
        String rpc=JSON.writeValueAsString(Map.of("jsonrpc","2.0","id",1,"method","tools/call",
                "params",Map.of("name","find_callers","arguments",args)))+"\n";
        out.reset();
        var stream=new ByteArrayInputStream(rpc.getBytes(UTF_8));
        assertThat(McpServerMain.serve(stream,out,System.err,McpServerMain.defaultGateway())).isZero();
        var frame=JSON.readTree(out.toByteArray());
        assertThat(frame.path("id").asInt()).isOne();
        assertThat(frame.has("error")).as(frame.toString()).isFalse();
        String payload=frame.at("/result/content/0/text").textValue();
        assertThat(cli.getBytes(UTF_8)).isEqualTo((payload+"\n").getBytes(UTF_8));
        return JSON.readTree(payload);
    }

    public static void main(String[] argv) throws Exception {
        var args=new HashMap<String,Object>(Map.of("name","save","id",STORE,"generation",argv[0],
                "verification","sites","evidenceRole","both","serviceChange",true));
        var page=parity(args,0);
        assertThat(page.path("status").asText()).as(page.toString()).isEqualTo("checked_sites");
        assertThat(page.path("generation").textValue()).isEqualTo(argv[0]);
        assertThat(page.get("target")).isEqualTo(JSON.valueToTree(Map.of("id",STORE,"name","save",
                "path","impl/src/main/java/p/Store.java","signature","save()","line",4)));
        var contracts=page.path("contracts");
        // JavaInheritanceLinkExtractor publishes only the nearest match in declaration order.
        boolean alpha=argv[1].startsWith("Alpha");
        String selected=alpha?A:B;
        assertThat(contracts.size()).as(page.toString()).isOne();
        var item=contracts.get(0);
        assertThat(item.get("id").textValue()).isEqualTo(selected);
        assertThat(item.get("path").textValue()).isEqualTo("api/src/main/java/p/"+(alpha?"Alpha":"Beta")+".java");
        assertThat(item.get("signature").textValue()).isEqualTo("save()");
        assertThat(item.get("name").textValue()).isEqualTo("save");
        assertThat(item.get("line").intValue()).isEqualTo(3);
        assertThat(item.get("override").textValue()).isEqualTo(STORE+":overrides:"+selected);
        var rows=page.get("sites");
        assertThat(rows.size()).as(page.toString()).isEqualTo(4);
        // This module has no JUnit identity provider. Even @Test must remain test_source.
        assertThat(rows.findValuesAsText("kind")).containsExactly("controller","test_source","controller",alpha?"controller":"test_source");
        assertThat(rows.findValuesAsText("callee")).containsExactly(STORE,STORE,selected,selected);
        assertThat(rows.findValuesAsText("line")).containsExactly("6","8",alpha?"11":"10",alpha?"12":"11");
        assertThat(rows.findValuesAsText("junitId")).isEmpty();
        assertThat(rows.get(0).get("caller").textValue()).isEqualTo("java.method:p.OrderController#submit()");
        assertThat(rows.get(1).get("caller").textValue()).isEqualTo("java.method:p.StoreTest#verify()");
        if (!alpha) assertThat(rows.get(3).get("caller").textValue()).isEqualTo("java.method:p.StoreTest#helper()");
        for(int i:alpha?List.of(0,1):List.of(0,1,3)) {
            assertThat(rows.get(i).has("operation")).isFalse();
            assertThat(rows.get(i).has("mapping")).isFalse();
        }
        for(int i:alpha?List.of(2,3):List.of(2)) {
            var site=rows.get(i);
            assertThat(site.get("caller").textValue()).isEqualTo("java.method:p.OrderControllerV2#submit()");
            assertThat(site.get("mapping").textValue()).isEqualTo(MAPPING);
            assertThat(site.get("operation")).isEqualTo(JSON.valueToTree(Map.of("id","spring.endpoint:p.OrderControllerV2#submit()",
                    "methods",List.of("POST"),"patterns",List.of("/orders"))));
            assertThat(site.get("column").intValue()).isEqualTo(alpha?15:14);
        }
        args.put("limit",1);
        var first=parity(args,0);
        assertThat(first.path("sites").size()).isOne();
        assertThat(first.at("/sites/0")).isEqualTo(rows.get(0));
        assertThat(first.get("omittedCount").intValue()).isEqualTo(3);
        args.put("id",A);
        assertThat(parity(args,1).get("error").textValue()).isEqualTo("invalid_request");
        args.put("id",STORE);
        args.put("generation","old");
        assertThat(parity(args,1).get("error").textValue()).isEqualTo("evidence_unavailable");
        args.remove("evidenceRole");
        assertThat(parity(args,1).get("error").textValue()).isEqualTo("invalid_request");
    }
}
