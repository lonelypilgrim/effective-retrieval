package io.effective.retrieval.plugin.scheduling;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T019 (US1, TQ-005 items 2+3, SC-001) — {@code fixedRate}/{@code fixedDelay}+{@code initialDelay} verbatim,
 * the correct {@code scheduleKind}, empty cron, EXACT schedule confidence.
 */
class ScheduledMethodRateTest {

    private List<Artifact> extract() {
        return new ScheduledMethodArtifactExtractor().extract(SchedulingFixtures.root("scheduled-spring"));
    }

    private Artifact byId(List<Artifact> artifacts, String id) {
        return artifacts.stream().filter(a -> a.id().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void fixedRateMethodHasFixedRateKindAndEmptyCron() {
        Artifact polling = byId(extract(), "scheduling.scheduled_method:com.acme.Jobs#polling()");
        assertThat(polling.fields())
                .containsEntry("scheduleKind", "fixedRate")
                .containsEntry("fixedRate", "5000")
                .containsEntry("cronExpression", "")
                .containsEntry("scheduleConfidence", "EXACT");
    }

    @Test
    void fixedDelayMethodKeepsDelayAndInitialDelayVerbatim() {
        Artifact delayed = byId(extract(), "scheduling.scheduled_method:com.acme.Jobs#delayed()");
        assertThat(delayed.fields())
                .containsEntry("scheduleKind", "fixedDelay")
                .containsEntry("fixedDelay", "3000")
                .containsEntry("initialDelay", "1000")
                .containsEntry("cronExpression", "")
                .containsEntry("scheduleConfidence", "EXACT");
    }
}
