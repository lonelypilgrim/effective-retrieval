package io.effective.retrieval.cli.commands;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 492 (FR-005, research R5): the CLI writes a row's {@code linkMembers} after its sites, only when present. */
class ImpactCommandLinkMembersTest {

    @Test
    void membersFollowSitesOnlyOnRowsThatCarryThem() {
        ImpactHop typed = new ImpactHop("java.class:p.S", "java.class", "S", 1, "references_type", null,
                Confidence.EXACT, null, List.of("field"), List.of("java.field:p.S#a", "java.method:p.S#m()"));
        ImpactHop plain = new ImpactHop("java.class:p.U", "java.class", "U", 1, "references_type", null,
                Confidence.EXACT, null, List.of("field"));
        String text = new ImpactCommand("java.class:p.T", null, null, 2, 0.0, 20, 32768).render(new ImpactResult(
                "java.class:p.T", List.of(typed, plain), GenerationFreshnessState.CURRENT, null, List.of()));

        assertThat(text).contains("java.class:p.S  (references_type, confidence=EXACT, sites=field, "
                + "members=java.field:p.S#a,java.method:p.S#m())");
        assertThat(text).contains("java.class:p.U  (references_type, confidence=EXACT, sites=field)");
        assertThat(text).containsOnlyOnce("members=");
    }
}
