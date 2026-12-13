package io.effective.retrieval.plugin.scheduling;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T021 (US1, TQ-005 items 11+12, SC-005) — overload distinctness (two {@code @Scheduled run(...)} overloads
 * → two distinct ids) and the two-hat case (a {@code @GetMapping}+{@code @Scheduled} method → exactly ONE
 * {@code scheduling.scheduled_method} with a distinct namespaced id, NO {@code spring.endpoint} emitted by
 * this plugin).
 */
class ScheduledMethodOverloadTest {

    private List<Artifact> extract() {
        return new ScheduledMethodArtifactExtractor().extract(SchedulingFixtures.root("scheduled-overload"));
    }

    @Test
    void overloadedScheduledMethodsYieldTwoDistinctIds() {
        List<String> ids = extract().stream().map(Artifact::id)
                .filter(id -> id.startsWith("scheduling.scheduled_method:com.acme.Overloads#run("))
                .toList();
        assertThat(ids).containsExactlyInAnyOrder(
                "scheduling.scheduled_method:com.acme.Overloads#run()",
                "scheduling.scheduled_method:com.acme.Overloads#run(String)");
    }

    @Test
    void twoHatMethodYieldsOneSchedulingArtifactWithoutEndpointCollision() {
        List<Artifact> artifacts = extract();

        List<Artifact> twoHat = artifacts.stream()
                .filter(a -> a.id().equals("scheduling.scheduled_method:com.acme.Overloads#twoHat()"))
                .toList();
        assertThat(twoHat).hasSize(1);
        assertThat(twoHat.get(0).fields()).containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.ENTRY);

        // The scheduling plugin emits ONLY its own kind — never a spring.endpoint id.
        assertThat(artifacts).extracting(Artifact::kind).containsOnly("scheduling.scheduled_method");
        assertThat(artifacts).noneMatch(a -> a.id().startsWith("spring.endpoint:"));
    }
}
