package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

@org.junit.jupiter.api.parallel.Isolated("Keep per-module witness counts attributable in parallel Surefire XML")
class InvestigationWitnessTest {
    final ServiceChangeTest t=new ServiceChangeTest();
    Map<String,Object> args;

    @BeforeEach void setup(@TempDir Path root) throws Exception {
        t.root=root;
        t.setup();
        args=t.f.args;
        args.putAll(Map.of("ranked",true,"witness",true));
    }

    @Test void countsOnlyEligibleDistinctPositionsWithoutGrants() throws Exception {
        var web=t.caller("WebController",false);
        t.calls("direct",web,t.implementation);
        t.calls("interface",web,t.contract("Port"));
        t.calls("unresolved",t.caller("Spec",true),t.implementation);
        t.publish();
        var page=t.page();
        assertThat(page).containsEntry("witness",true).containsEntry("roleCount",2)
                .containsEntry("unresolvedCount",2).containsEntry("coverage","open");
        assertThat(t.values(page,"sites","proof")).containsExactlyInAnyOrder("direct","interface");
        assertThat(t.values(page,"sites","proofCount")).containsExactly(1,1);
        assertThat(t.values(page,"sites","lineHash")).containsOnly(
                "471e5e288a4bee0768cb414b666ed4bbb0ad50eea27d3e9cc86ddce4d324be67");
        assertThat(page.toString()).doesNotContain("snippet","A.save();","Ref");
        args.put("evidenceRole","test");
        assertThat(t.page()).containsEntry("witness",true).containsEntry("status","no_sites")
                .containsEntry("sites",List.of()).containsEntry("unresolvedCount",2);
    }

    @Test void refusesGenerationMismatchAndMalformedPreviouslyReturnedSource() throws Exception {
        t.calls("web",t.caller("WebController",false),t.implementation);
        t.calls("spec",t.caller("Spec",true),t.implementation);
        t.publish();
        args.put("limit",1);
        var first=t.agent.callers(args);
        assertThat(first).containsEntry("witness",true).containsKey("cursor");
        args.put("cursor",first.get("cursor"));
        args.put("generation","another");
        t.refuses("evidence_unavailable");
        args.put("generation",t.generation);
        assertThat(t.page()).containsEntry("offset",1);
        Files.write(t.root.resolve("WebController.java"),new byte[]{(byte)0xc3,0x28});
        t.refuses("evidence_unavailable");
        args.remove("cursor");
        t.refuses("evidence_unavailable");
    }

    @Test void flagsAreStrictEvenWithNoResults() throws Exception {
        t.publish();
        for(Object value:Arrays.asList(false,"true",null,1,List.of(true))) {
            args.put("witness",value);
            t.refuses("invalid_request");
        }
        args.put("witness",true);
        for(String key:List.of("serviceChange","verification","ranked","generation","evidenceRole")) {
            var previous=args.remove(key);
            t.refuses("invalid_request");
            args.put(key,previous);
        }
        assertThat(t.page()).containsEntry("witness",true).containsEntry("roleCount",0);
    }
}
