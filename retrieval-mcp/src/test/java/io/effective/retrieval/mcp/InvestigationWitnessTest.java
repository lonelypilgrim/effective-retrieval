package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.AgentCallerCatalogTest.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
@org.junit.jupiter.api.parallel.Isolated("Keep per-module witness counts attributable in parallel Surefire XML")
class InvestigationWitnessTest {
    final AgentCallerCatalogTest t=new AgentCallerCatalogTest();
    final Map<String,Object> args=new HashMap<>();
    final String line="        Api.pay(); // 東🌿  \t";

    @BeforeEach void setup(@TempDir Path root) throws Exception {
        t.temp=root;
        t.setup();
        Files.writeString(root.resolve(SRC),"package p; class PayController {\r\n void post() {\r\n"
                +line+"\r\n        Api.pay();\r\n }\r\n}");
        t.index();
        args.putAll(Map.of("name","pay","id",TARGET,"verification","sites","generation",generation(),
                "evidenceRole","both","serviceChange",true,"ranked",true,"testRoles",true,"explainDispatch",true));
    }

    String generation() {
        return t.request("id",TARGET,"verification","sites").get("generation").textValue();
    }

    ObjectNode read() {
        var page=t.call(CALL,args);
        t.status(page,"checked_sites");
        assertThat(page.toString()).doesNotContain("snippet","sourceRef","fileRef","東");
        assertThat(page.path("roleCount").asInt()).isEqualTo(3);
        return (ObjectNode)page;
    }

    @Test void independentUtf8DigestAndProjectionParity() throws Exception {
        var compact=read();
        assertThat(compact.toString()).doesNotContain("witness","proofCount","lineHash");
        args.put("witness",true);
        var projected=read();
        assertThat(projected.remove("witness").booleanValue()).isTrue();
        var digest=MessageDigest.getInstance("SHA-256");
        for(var site:projected.get("sites")) {
            var row=(ObjectNode)site;
            var lines=Files.readAllLines(t.root.resolve(row.get("path").asText()));
            String source=lines.get(row.get("line").intValue()-1);
            if(row.get("line").intValue()==3) assertThat(source).isEqualTo(line);
            assertThat(row.remove("lineHash").textValue()).isEqualTo(HexFormat.of().formatHex(digest.digest(source.getBytes(UTF_8))));
            assertThat(row.remove("proofCount").intValue()).isEqualTo(row.get("test").booleanValue()?1:2);
        }
        assertThat(projected).isEqualTo(compact);
    }

    @Test void byteRollbackKeepsEntireGroupCountOnBothSides() {
        args.putAll(Map.of("witness",true,"limit",1));
        var first=read();
        int size=first.toString().getBytes(UTF_8).length;
        assertThat(size).isGreaterThan(1024);
        args.put("maxBytes",size-1);
        t.error(t.call(CALL,args),"response_limit");
        args.remove("limit");
        args.put("maxBytes",size);
        assertThat(read().get("sites")).isEqualTo(first.get("sites"));
        args.remove("maxBytes");
        var full=read();
        args.put("maxBytes",full.toString().getBytes(UTF_8).length-1);
        var prefix=read();
        assertThat(prefix.path("omittedCount").intValue()).isOne();
        assertThat(prefix.at("/sites/0/proofCount").intValue()).isEqualTo(2);
        args.put("cursor",prefix.get("cursor").textValue());
        var end=read();
        assertThat(end.path("offset").asInt()).isEqualTo(2);
        assertThat(end.at("/sites/0")).isEqualTo(full.at("/sites/2"));
        assertThat(end.at("/sites/0/proofCount").intValue()).isEqualTo(2);
        assertThat(end.has("cursor")).isFalse();
    }

    @Test void restartAfterEditRequiresFreshGenerationAndCursor() throws Exception {
        args.putAll(Map.of("witness",true,"limit",1));
        var first=read();
        args.put("cursor",first.get("cursor").textValue());
        var file=t.root.resolve(SRC);
        Files.writeString(file,Files.readString(file).replace("東","西"));
        t.error(t.call(CALL,args),"evidence_unavailable");
        t.index();
        t.g=t.start(NAMES);
        t.error(t.call(CALL,args),"evidence_unavailable");
        String fresh=generation();
        assertThat(fresh).isNotEqualTo(args.put("generation",fresh));
        t.error(t.call(CALL,args),"invalid_cursor");
        args.remove("cursor");
        var replacement=read();
        assertThat(replacement.get("generation").textValue()).isEqualTo(fresh);
        assertThat(replacement.at("/sites/0/lineHash")).isNotEqualTo(first.at("/sites/0/lineHash"));
        assertThat(replacement.at("/sites/0/proofCount").intValue()).isEqualTo(2);
    }
}
