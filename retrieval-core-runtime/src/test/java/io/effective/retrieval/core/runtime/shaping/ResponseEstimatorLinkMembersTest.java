package io.effective.retrieval.core.runtime.shaping;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ImpactHop;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 492 (research R5): the impact estimate charges {@code linkMembers} only on rows that carry it. */
class ResponseEstimatorLinkMembersTest {

    private static ImpactHop hop(List<String> members) {
        return new ImpactHop("java.class:p.S", "java.class", "S", 1, "references_type", null, Confidence.EXACT, null,
                List.of("field"), members);
    }

    @Test
    void membersAreChargedOnlyWhenPresent() {
        // ,"linkMembers":[] counted like 490's linkSites (16 = the key, colon, brackets; each id adds its quotes
        // and comma).
        assertThat(ResponseEstimator.impactBytes(List.of(hop(List.of("ab", "cde"))))
                - ResponseEstimator.impactBytes(List.of(hop(null))))
                .isEqualTo(16 + 2 + 3 + 3 + 3);
        assertThat(ResponseEstimator.impactBytes(List.of(hop(List.of()))))
                .isEqualTo(ResponseEstimator.impactBytes(List.of(hop(null))));
    }
}
