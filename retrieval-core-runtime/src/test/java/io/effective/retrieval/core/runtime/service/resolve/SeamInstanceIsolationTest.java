package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.runtime.service.ResolveTestSeams;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 357 (FR-007a) — the seams are INSTANCE state, and two of them coexist without interfering.
 *
 * <p>This is the assertion the feature actually rests on, and until now nothing pinned it. Moving a
 * {@code static} onto an instance only removes the race if two concurrent users hold two independent
 * instances; if they shared one, the race would simply have moved somewhere harder to see. The
 * original failure cannot be re-expressed as a test — there is no process-global left to poison — so
 * the property is asserted forwards instead: two services, two different caps, each observing its own.
 *
 * <p>Both cases are deliberately built to FAIL if the field were static again: the second service
 * would inherit the first's cap and return the truncated count.
 */
class SeamInstanceIsolationTest {

    @TempDir
    Path projectRootA;

    @TempDir
    Path projectRootB;

    private static List<Artifact> manyOverloads(int count) {
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            artifacts.add(ResolveSymbolTestFixtures.javaMethod(
                    "java.method:n" + i + "#m", "m", "n" + i + "#m", "n" + i));
        }
        return artifacts;
    }

    @Test
    void twoServicesHoldTwoIndependentCandidateScanCaps() {
        List<Artifact> artifacts = manyOverloads(40);

        RetrievalService capped = ResolveTestSeams.withCandidateScanCap(
                ResolveSymbolTestFixtures.service(projectRootA, artifacts), 5);
        RetrievalService uncapped = ResolveSymbolTestFixtures.service(projectRootB, artifacts);

        var cappedOutcome = capped.resolveSymbol(new ResolveSymbolRequest("m", null, 50));
        var uncappedOutcome = uncapped.resolveSymbol(new ResolveSymbolRequest("m", null, 50));

        // Exact sizes, not "> 0": the whole point is that one instance is bounded and the other is not.
        assertThat(cappedOutcome.candidates()).hasSize(5);
        assertThat(uncappedOutcome.candidates()).hasSize(40);
    }

    @Test
    void twoLuceneInstancesHoldTwoIndependentCollectorCaps() {
        List<Artifact> artifacts = manyOverloads(12);

        RetrievalService capped =
                ResolveSymbolTestFixtures.serviceWithCollectorCap(projectRootA, artifacts, 5);
        RetrievalService uncapped = ResolveSymbolTestFixtures.service(projectRootB, artifacts);

        var cappedOutcome = capped.resolveSymbol(new ResolveSymbolRequest("m", null, 50));
        var uncappedOutcome = uncapped.resolveSymbol(new ResolveSymbolRequest("m", null, 50));

        assertThat(cappedOutcome.diagnostics()).extracting(d -> d.code())
                .contains(ResolveDiagnosticCodes.CANDIDATE_SCAN_TRUNCATED);
        assertThat(uncappedOutcome.diagnostics()).extracting(d -> d.code())
                .doesNotContain(ResolveDiagnosticCodes.CANDIDATE_SCAN_TRUNCATED);
    }
}
