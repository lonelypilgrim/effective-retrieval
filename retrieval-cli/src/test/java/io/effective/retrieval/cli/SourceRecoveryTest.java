package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static io.effective.retrieval.cli.ServiceChangeTest.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
class SourceRecoveryTest {
    static final String ACTION="java.method:p.SaveController#submit()";
    static final String VERIFY="java.method:p.SaveTest#check(Port)";
    static final String PORT="java.method:p.Port#save()";
    static final String REPEATED="  port.save(); port.save();";

    @Test void linuxAgentRouteAndStdioUseSameCheckedPublication(@TempDir Path root) throws Exception {
        Files.writeString(root.resolve("pom.xml"),"<project/>");
        var fixture=new ServiceChangeTest();
        fixture.write(root,".","Port","public interface Port { public void save(); }");
        fixture.write(root,".","Store","public class Store implements Port { @Override public void save() {} }");
        fixture.write(root,".","SaveController","class SaveController {\n Port port;\n void submit() {\n"+REPEATED+"\n }\n}");
        fixture.write(root,".","SaveTest","class SaveTest {\n void check(Port port) {\n"+REPEATED+"\n }\n}");
        var runtime=RetrievalRuntimeFactory.localDefault().create(root);
        try {
            assertThat(runtime.indexProject(root).freshness()).isEqualTo("FRESH");
        } finally { runtime.release(); }
        try(var paths=Files.walk(root)) {
            for(Path file:paths.toList()) Files.setPosixFilePermissions(file,
                    PosixFilePermissions.fromString(Files.isDirectory(file)?"rwx------":"rw-------"));
        }
        var child=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "-cp",System.getProperty("java.class.path"),SourceRecoveryTest.class.getName(),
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
        var legacy=parity(args,0);
        assertThat(legacy.has("recovery")).isFalse();
        assertThat(legacy.get("sites").size()).isZero();
        args.put("recoverFrom",List.of(VERIFY,ACTION));
        args.put("testRoles",true);
        args.put("explainDispatch",true);
        var page=parity(args,0);
        assertThat(page.get("generation")).isEqualTo(legacy.get("generation"));
        assertThat(page.get("unresolvedCount")).isEqualTo(legacy.get("unresolvedCount"));
        assertThat(page.get("sites")).isEqualTo(legacy.get("sites"));
        assertThat(page.at("/recovery/nominated").intValue()).isEqualTo(2);
        assertThat(page.at("/recovery/unsupported").intValue()).isZero();
        assertThat(page.at("/recovery/total").intValue()).isEqualTo(4);
        assertThat(page.at("/recovery/omitted").intValue()).isZero();
        var rows=page.at("/recovery/sites");
        assertThat(rows.findValuesAsText("caller")).containsExactly(ACTION,ACTION,VERIFY,VERIFY);
        assertThat(rows.findValuesAsText("callee")).containsExactly(PORT,PORT,PORT,PORT);
        assertThat(rows.findValuesAsText("kind")).containsExactly("controller","controller","test_source","test_source");
        assertThat(rows.findValuesAsText("column")).containsExactly("8","21","8","21");
        assertThat(rows.findValuesAsText("line")).containsExactly("5","5","4","4");
        assertThat(rows.findValuesAsText("snippet")).containsOnly(REPEATED);
        assertThat(rows.findValuesAsText("testRole")).containsExactly("fixture","fixture");
        assertThat(rows.findValuesAsText("testReason")).containsExactly("helper","helper");
        assertThat(rows.toString()).doesNotContain("proof","evidenceIndex","confidence","junitId","injection");
        args.put("limit",1);
        var first=parity(args,0);
        assertThat(first.at("/recovery/sites/0")).isEqualTo(rows.get(0));
        assertThat(first.at("/recovery/omitted").intValue()).isEqualTo(3);
        assertThat(first.get("truncated").booleanValue()).isFalse();
        args.put("recoverFrom",List.of(ACTION,ACTION));
        assertThat(parity(args,1).path("error").asText()).isEqualTo("invalid_request");
        args.put("recoverFrom",List.of(ACTION,"java.method:p.Unknown#run()"));
        assertThat(parity(args,1).path("error").asText()).isEqualTo("evidence_unavailable");
        args.put("recoverFrom",List.of(ACTION));
        args.put("evidenceRole","test");
        assertThat(parity(args,1).path("error").asText()).isEqualTo("evidence_unavailable");
        args.put("evidenceRole","both");
        args.remove("serviceChange");
        assertThat(parity(args,1).path("error").asText()).isEqualTo("invalid_request");
        args.put("serviceChange",true);
        args.put("generation","old");
        assertThat(parity(args,1).path("error").asText()).isEqualTo("evidence_unavailable");
        args.put("generation",argv[0]);
        Path file=Path.of(System.getenv("EFFECTIVE_RETRIEVAL_ROOT"),"src/main/java/p/SaveController.java");
        Files.delete(file);
        assertThat(parity(args,1).path("error").asText()).isEqualTo("evidence_unavailable");
    }
}
