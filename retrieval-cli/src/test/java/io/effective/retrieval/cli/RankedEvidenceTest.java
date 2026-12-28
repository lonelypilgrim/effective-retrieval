package io.effective.retrieval.cli;

import static io.effective.retrieval.cli.ServiceChangeTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class RankedEvidenceTest {
    @Test void exchangeCursorAcrossFreshProcessesAndTransports(@TempDir Path root) throws Exception {
        runFixture(root,RankedEvidenceTest.class);
    }

    static void runFixture(Path root,Class<?> entry) throws Exception {
        Files.writeString(root.resolve("pom.xml"),"<project/>");
        var fixture=new ServiceChangeTest();
        fixture.write(root,".","Alpha","public interface Alpha {\n void save();\n}");
        fixture.write(root,".","Store","public class Store implements Alpha {\n @Override public void save() {}\n}");
        fixture.write(root,".","WebController","class WebController {\n Alpha api;\n void post() {\n api.save();\n api.save();\n }\n}");
        fixture.write(root,".","StoreTest","class StoreTest {\n Store store;\n void verify() {\n store.save();\n }\n}");
        var runtime=RetrievalRuntimeFactory.localDefault().create(root);
        try {
            assertThat(runtime.indexProject(root).freshness()).isEqualTo("FRESH");
        } finally { runtime.release(); }
        try(var paths=Files.walk(root)) {
            for(Path file:paths.toList()) Files.setPosixFilePermissions(file,
                    PosixFilePermissions.fromString(Files.isDirectory(file)?"rwx------":"rw-------"));
        }
        var builder=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "-cp",System.getProperty("java.class.path"),entry.getName(),GenerationPublication.inspect(root).generation());
        builder.environment().put("EFFECTIVE_RETRIEVAL_ROOT",root.toString());
        builder.environment().put("ER_MCP_TOOLS","find_callers");
        var child=builder.inheritIO().start();
        try {
            assertThat(child.waitFor(60,TimeUnit.SECONDS)).isTrue();
            assertThat(child.exitValue()).isZero();
        } finally { child.destroyForcibly(); }
    }

    public static void main(String[] argv) throws Exception {
        var args=new HashMap<String,Object>(Map.of("name","save","id",STORE,"generation",argv[0],
                "verification","sites","evidenceRole","both","serviceChange",true,"ranked",true,
                "testRoles",true,"explainDispatch",true,"limit",1));
        var first=parity(args,0);
        assertThat(first.at("/contracts/0/id").asText()).isEqualTo(A);
        assertThat(first.at("/contracts/0/provenance").asText()).isEqualTo("override");
        assertThat(first.at("/sites/0/callee").asText()).isEqualTo(A);
        assertThat(first.at("/sites/0/kind").asText()).isEqualTo("controller");
        assertThat(first.get("omittedCount").intValue()).isEqualTo(2);
        assertThat(first.toString()).doesNotContain("snippet","testReason","sourceRef");
        args.put("cursor",first.get("cursor").textValue());
        var second=parity(args,0);
        assertThat(second.at("/sites/0/callee").asText()).isEqualTo(STORE);
        assertThat(second.at("/sites/0/kind").asText()).isEqualTo("test_source");
        assertThat(second.at("/sites/0/testRole").asText()).isNotBlank();
        assertThat(second.at("/sites/0/testReason").asText()).isNotBlank();
        assertThat(second.get("offset").intValue()).isOne();
        assertThat(parity(args,0)).isEqualTo(second);
        args.put("cursor",second.get("cursor").textValue());
        var last=parity(args,0);
        assertThat(last.get("offset").intValue()).isEqualTo(2);
        assertThat(last.at("/sites/0/proof")).isEqualTo(first.at("/sites/0/proof"));
        assertThat(last.at("/sites/0/line").intValue()).isGreaterThan(first.at("/sites/0/line").intValue());
        assertThat(last.has("cursor")).isFalse();
        args.remove("testRoles");
        assertThat(parity(args,1).get("error").asText()).isEqualTo("invalid_cursor");
        args.remove("ranked");
        assertThat(parity(args,1).get("error").asText()).isEqualTo("invalid_request");
        args.remove("cursor");
        args.put("ranked",false);
        assertThat(parity(args,1).get("error").asText()).isEqualTo("invalid_request");
    }
}
