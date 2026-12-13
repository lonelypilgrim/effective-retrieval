package io.effective.retrieval.plugin.scheduling;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.javaparse.ParseService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * On the ParseService indexing path, files that cannot contain {@code @Scheduled}/{@code org.quartz}
 * are not sent to JavaParser. Quartz and {@code @Scheduled} files still extract.
 */
class ScheduledNeedleSkipTest {

    private static ProjectProfile profile(Path root) {
        return new ProjectProfile("test", root, List.of(), List.of(), Map.of(), List.of(), Map.of(), "gen-1");
    }

    @Test
    void parseServiceSkipsFilesWithoutNeedlesAndStillExtractsScheduled(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("NoHit.java"), "package p; class NoHit { void m() {} }");
        Files.writeString(dir.resolve("Hit.java"), """
                package p;
                class Hit {
                    @Scheduled(cron = "0 * * * * *")
                    void tick() {}
                }
                """);
        ProjectProfile profile = profile(dir);
        ParseService service = ParseService.forRun(ParseRunState.create(), profile, Optional.of(17), 25, "gen-1");

        List<Artifact> artifacts = new ScheduledMethodArtifactExtractor()
                .extract(dir, profile, path -> true, diagnostic -> { }, service);

        assertThat(artifacts).extracting(Artifact::kind).containsExactly("scheduling.scheduled_method");
        assertThat(service.backendParseInvocations()).isEqualTo(1);
    }

    @Test
    void parseServicePathStillFindsQuartzJobs() {
        Path root = SchedulingFixtures.root("quartz-jobs");
        ProjectProfile profile = profile(root);
        ParseService service = ParseService.forRun(ParseRunState.create(), profile, Optional.of(17), 25, "gen-1");

        List<Artifact> quartz = new ScheduledMethodArtifactExtractor()
                .extract(root, profile, path -> true, diagnostic -> { }, service)
                .stream()
                .filter(artifact -> "scheduling.quartz_job".equals(artifact.kind()))
                .toList();

        assertThat(quartz).extracting(Artifact::id)
                .contains("scheduling.quartz_job:com.acme.ReindexJob",
                        "scheduling.quartz_job:com.acme.SpringJob");
    }
}
