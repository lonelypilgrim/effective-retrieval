package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 347 (T026, FR-016) — transient run state is released BEFORE role assignment copies the
 * run's artifacts and links.
 *
 * <p><b>Why "before" is the whole requirement.</b> Releasing at the end of the run would be trivially
 * correct and worth nothing: the peak this feature targets is the moment role assignment holds the
 * original artifact and link lists, their re-assigned copies, AND the parse cache at once. A test
 * that only checked "the cache is empty afterwards" would pass against a release placed anywhere,
 * including after the copy — so the ordering itself is observed, by having the classifier (which runs
 * during the copy) report what the run state held when it was called.
 */
class RoleAssignmentTransientReleaseTest {

    private static final ProjectProfile PROFILE =
            new ProjectProfile("test", Path.of("."), List.of(), List.of(), Map.of(), List.of(), Map.of(), "gen");

    @Test
    void transientStateIsAlreadyReleasedWhileTheCopyIsRunning() {
        ParseRunState runState = ParseRunState.create();
        Map<String, String> parseCache =
                runState.computeIfAbsentTransient("java-parse.parse-cache", LinkedHashMap::new);
        parseCache.put("Foo.java", "a-parsed-unit");

        List<Integer> cacheSizeDuringCopy = new ArrayList<>();
        RetrievalPlugin plugin = observingPlugin(() -> cacheSizeDuringCopy.add(parseCache.size()));

        new RoleAssignmentService().assign(PROFILE, "gen", List.of(plugin),
                List.of(RoleAssignmentServiceTest.artifact("java.class:A", "java.class", "obs")),
                List.of(), runState);

        assertThat(cacheSizeDuringCopy)
                .as("the classifier runs during the copy, so this records what the parse cache held "
                        + "at the moment of peak retention")
                .isNotEmpty();
        assertThat(cacheSizeDuringCopy)
                .as("parse cache size observed DURING the copy — non-zero here means the release "
                        + "happened after the copy and the peak was never reduced")
                .containsOnly(0);
        assertThat(runState.<Map<String, String>>get("java-parse.parse-cache")).isNull();
    }

    @Test
    void aNullRunStateIsSimplyNothingToRelease() {
        assertThatCode(() -> new RoleAssignmentService().assign(PROFILE, "gen", List.of(),
                List.of(RoleAssignmentServiceTest.artifact("java.class:A", "java.class", "p")),
                List.of(), null))
                .doesNotThrowAnyException();
    }

    @Test
    void aSecondAssignOnTheSameRunStateIsANoOp() {
        ParseRunState runState = ParseRunState.create();
        runState.computeIfAbsentTransient("java-parse.parse-cache", LinkedHashMap::new);
        RoleAssignmentService service = new RoleAssignmentService();
        List<Artifact> artifacts = List.of(RoleAssignmentServiceTest.artifact("java.class:A", "java.class", "p"));

        service.assign(PROFILE, "gen", List.of(), artifacts, List.of(), runState);
        assertThatCode(() -> service.assign(PROFILE, "gen", List.of(), artifacts, List.of(), runState))
                .doesNotThrowAnyException();
    }

    @Test
    void theLegacyOverloadStillWorksAndReleasesNothing() {
        // 291 of 293 call sites use the 5-arg form; it must keep working unchanged.
        RoleAssignmentService.Result result = new RoleAssignmentService().assign(PROFILE, "gen", List.of(),
                List.of(RoleAssignmentServiceTest.artifact("java.class:A", "java.class", "p")), List.of());
        assertThat(result.artifacts()).hasSize(1);
    }

    private static RetrievalPlugin observingPlugin(Runnable observer) {
        RoleClassifier classifier = RoleAssignmentServiceTest.classifier("obs-classifier",
                List.of("role.service"), context -> {
                    observer.run();
                    return RoleClassificationResult.noRole("obs-classifier");
                });
        return RoleAssignmentServiceTest.plugin("obs", classifier);
    }
}
