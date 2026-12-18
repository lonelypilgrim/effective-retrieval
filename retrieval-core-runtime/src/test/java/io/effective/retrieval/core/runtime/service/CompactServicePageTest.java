package io.effective.retrieval.core.runtime.service;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;

class CompactServicePageTest {
    private ServicePage fixture(int size) {
        var page=new ServicePage("/x","GET",false,"g");
        var method=page.location("p/Web.java",1,"id","handler","name","list");
        page.data.put("handler",method);
        for(int n=1;n<=2;n++) {
            var impl=page.location("p/"+"x".repeat(size)+".java",n,"name","work","id","i");
            var call=page.location("p/Web.java",n+2,"confidence","EXACT","column",5);
            page.candidates.add(new LinkedHashMap<>(Map.of("call",call,"implementation",impl,
                    "service",method,"dispatch","unknown","paths",List.of())));
        }
        return page;
    }
    @Test void fitCompleteBranchesOnly() {
        var page=fixture(18000);
        var result=page.finish("candidates",Map.of("compact",true));
        assertThat(result).containsEntry("compact",true).containsEntry("status","candidates");
        assertThat(AgentLookup.size(result)).isLessThanOrEqualTo(32768);
        assertThat(page.limits).containsExactly("bytes");
        assertThat(page.candidates).hasSize(1);
        assertThat(page.candidates.getFirst()).containsKeys("service","call","implementation","paths");
        assertThat(page.candidates.getFirst().get("call").toString()).contains("line=3");
    }
    @Test void oversizeSingleCandidateHasNoEvidence() {
        var result=fixture(34000).finish("candidates",Map.of("compact",true));
        assertThat(result).containsEntry("error","response_limit");
        assertThat(result).doesNotContainKeys("candidates","handler","compact");
        assertThat(AgentLookup.size(result)).isLessThanOrEqualTo(32768);
    }
}
