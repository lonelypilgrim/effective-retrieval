package io.effective.retrieval.plugin.scheduling;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T037 (US2, TQ-005 items 7+8, SC-002) — the Quartz recognizer over {@code quartz-jobs/}: a class
 * {@code implements org.quartz.Job} and a class {@code extends QuartzJobBean} each become exactly one
 * {@code scheduling.quartz_job} {@code role.entry} artifact with {@code jobClass}=FQCN,
 * {@code executeMethod="execute"}, {@code scheduleKind="unknown"} (HONEST — no cron resolved in v1), class
 * evidence, and NO cron/rate/{@code schedules} fields claimed.
 */
class QuartzJobArtifactTest {

    private List<Artifact> extract() {
        return new ScheduledMethodArtifactExtractor().extract(SchedulingFixtures.root("quartz-jobs"));
    }

    private Artifact byId(List<Artifact> artifacts, String id) {
        return artifacts.stream().filter(a -> a.id().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void implementsJobBecomesOneQuartzJobArtifact() {
        List<Artifact> quartz = extract().stream()
                .filter(a -> a.kind().equals("scheduling.quartz_job")
                        && a.id().equals("scheduling.quartz_job:com.acme.ReindexJob"))
                .toList();
        assertThat(quartz).hasSize(1);
        Artifact artifact = quartz.get(0);

        assertThat(artifact.fields())
                .containsEntry("jobClass", "com.acme.ReindexJob")
                .containsEntry("executeMethod", "execute")
                .containsEntry("scheduleKind", "unknown")
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.ENTRY);
        assertThat(artifact.fields()).doesNotContainKeys(
                "cronExpression", "fixedRate", "fixedDelay", "initialDelay", "schedules");

        assertThat(artifact.evidence()).hasSize(1);
        Evidence evidence = artifact.evidence().get(0);
        assertThat(evidence.producer()).isEqualTo("scheduling");
        assertThat(evidence.sourcePath()).isEqualTo("src/main/java/com/acme/ReindexJob.java");
        assertThat(evidence.lineStart()).isEqualTo(6);
    }

    @Test
    void extendsQuartzJobBeanRecognizedIdentically() {
        List<Artifact> all = extract();
        List<Artifact> spring = all.stream()
                .filter(a -> a.id().equals("scheduling.quartz_job:com.acme.SpringJob"))
                .toList();
        assertThat(spring).hasSize(1);
        assertThat(spring.get(0).fields())
                .containsEntry("jobClass", "com.acme.SpringJob")
                .containsEntry("executeMethod", "execute")
                .containsEntry("scheduleKind", "unknown");
    }

    @Test
    void exactlyTwoConcreteQuartzJobsAndTheStubsAreNotJobs() {
        List<String> quartzIds = extract().stream()
                .filter(a -> a.kind().equals("scheduling.quartz_job"))
                .map(Artifact::id)
                .sorted()
                .toList();
        assertThat(quartzIds).containsExactly(
                "scheduling.quartz_job:com.acme.ReindexJob",
                "scheduling.quartz_job:com.acme.SpringJob");
    }
}
