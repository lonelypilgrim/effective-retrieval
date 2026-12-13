package io.effective.retrieval.plugin.scheduling;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T038 (US2, TQ-005 item 13, FR-003, research D2) — the concrete-only filter over {@code quartz-abstract/}:
 * an abstract {@code BaseJob extends QuartzJobBean} and an {@code interface MarkerJob extends org.quartz.Job}
 * match the literal {@code implements}/{@code extends} simple-name but MUST be filtered out via
 * {@code isAbstract()}/{@code isInterface()} — ZERO {@code scheduling.quartz_job} artifacts for them (the
 * filtering is the behavior under test) — while the CONCRETE {@code ConcreteJob} IS emitted (positive
 * control). No crash.
 */
class QuartzAbstractFilterTest {

    private List<Artifact> extract() {
        return new ScheduledMethodArtifactExtractor().extract(SchedulingFixtures.root("quartz-abstract"));
    }

    @Test
    void abstractAndInterfaceBasesAreFilteredToZero() {
        List<Artifact> quartz = extract().stream()
                .filter(a -> a.kind().equals("scheduling.quartz_job"))
                .toList();

        // BaseJob (abstract) and MarkerJob (interface) → ZERO artifacts.
        assertThat(quartz.stream().map(Artifact::id))
                .doesNotContain(
                        "scheduling.quartz_job:com.acme.BaseJob",
                        "scheduling.quartz_job:com.acme.MarkerJob");
        assertThat(quartz.stream()
                .filter(a -> a.id().equals("scheduling.quartz_job:com.acme.BaseJob"))
                .count()).isEqualTo(0);
        assertThat(quartz.stream()
                .filter(a -> a.id().equals("scheduling.quartz_job:com.acme.MarkerJob"))
                .count()).isEqualTo(0);
    }

    @Test
    void concreteSiblingIsEmittedAsTheOnlyQuartzJob() {
        List<String> quartzIds = extract().stream()
                .filter(a -> a.kind().equals("scheduling.quartz_job"))
                .map(Artifact::id)
                .toList();
        // Exactly the one concrete job — the positive control — and nothing else.
        assertThat(quartzIds).containsExactly("scheduling.quartz_job:com.acme.ConcreteJob");
    }
}
