package io.effective.retrieval.cli;

import static io.effective.retrieval.cli.ServiceChangeTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(value=OS.LINUX,architectures={"amd64","x86_64"})
@org.junit.jupiter.api.parallel.Isolated("Keep per-module witness counts attributable in parallel Surefire XML")
class InvestigationWitnessTest {
    @Test void witnessedPagesMatchStdioAcrossFreshSessions(@TempDir Path root) throws Exception {
        RankedEvidenceTest.runFixture(root,InvestigationWitnessTest.class);
    }

    public static void main(String[] argv) throws Exception {
        var args=new HashMap<String,Object>(Map.of("name","save","id",STORE,"generation",argv[0],
                "verification","sites","evidenceRole","both","serviceChange",true,
                "testRoles",true,"explainDispatch",true,"limit",1));
        var legacy=parity(args,0);
        assertThat(legacy.at("/sites/0/snippet").asText()).contains("api.save()");
        assertThat(legacy.toString()).doesNotContain("witness","proofCount","lineHash");
        args.put("ranked",true);
        var compact=parity(args,0);
        assertThat(compact.toString()).doesNotContain("witness","proofCount","lineHash","snippet");
        args.put("witness",true);
        var first=parity(args,0);
        assertThat(first.path("witness").booleanValue()).isTrue();
        assertThat(first.at("/contracts/0/provenance").asText()).isEqualTo("override");
        assertThat(first.at("/sites/0/callee").asText()).isEqualTo(A);
        assertThat(first.at("/sites/0/proofCount").intValue()).isEqualTo(2);
        assertThat(first.get("cursor")).isNotEqualTo(compact.get("cursor"));
        args.put("cursor",compact.get("cursor").textValue());
        assertThat(parity(args,1).path("error").asText()).isEqualTo("invalid_cursor");
        args.put("cursor",first.get("cursor").textValue());
        args.remove("witness");
        assertThat(parity(args,1).path("error").asText()).isEqualTo("invalid_cursor");
        args.put("witness",true);
        var second=parity(args,0);
        assertThat(second.at("/sites/0/testReason").asText()).isNotBlank();
        assertThat(second.at("/sites/0/proofCount").intValue()).isOne();
        assertThat(parity(args,0)).isEqualTo(second);
        args.put("cursor",second.get("cursor").textValue());
        var last=parity(args,0);
        assertThat(last.at("/sites/0/proof")).isEqualTo(first.at("/sites/0/proof"));
        assertThat(last.at("/sites/0/lineHash").asText()).matches("[0-9a-f]{64}")
                .isEqualTo(first.at("/sites/0/lineHash").asText());
        assertThat(last.at("/sites/0/proofCount").intValue()).isEqualTo(2);
        assertThat(last.has("cursor")).isFalse();
        args.remove("cursor");
        args.remove("ranked");
        assertThat(parity(args,1).path("error").asText()).isEqualTo("invalid_request");
        assertThat(parity(Map.of("name","save","witness",true),1).path("error").asText()).isEqualTo("invalid_request");
    }
}
