package contract;

import io.effective.retrieval.mcp.HonestNegativeDelta;
import io.effective.retrieval.tests.output.BaselineFallout;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 386 (T001 capture / T013 control, FR-006, SC-004): a response inside the IDENTITY BOUNDARY
 * must be byte-identical to the pre-feature build.
 *
 * <h2>The boundary is the aggregate, not a query length and not a per-carrier check</h2>
 *
 * <p>Measured on this fixture, the two carriers sum to 724 bytes at 200 query characters and 1,135
 * at 400. So a 400-character query is clipped BY DESIGN and is outside the identity set — even
 * though each carrier is individually under the 1,024 budget there (455 and 680). A reader who
 * checked the carriers separately would conclude 400 belongs in this file. It does not.
 *
 * <p>The baseline is <em>captured</em>, never hand-written, and only ever from the PRE-feature tree.
 * A hand-written expectation cannot distinguish "unchanged" from "changed in the same way the
 * expectation was written", and one regenerated from the post-change build proves only that the
 * build equals itself.
 */
class EnvelopeEchoByteIdentityTest {

    @TempDir
    Path projectRoot;

    private static final Path BASELINE_DIR =
            Path.of("retrieval-tests", "src", "test", "resources", "386", "baseline");
    private static final boolean CAPTURE = Boolean.getBoolean("er.386.capture");
    /**
     * Feature 407 (FR-014): fixtures whose query the subject-seed resolver resolves, so the served page
     * withholds retrieval.bm25_false_positive_risk. Measured, not assumed (evidence/golden-fallout.md).
     */
    private static final java.util.Set<String> ADVISORY_WITHHELD = java.util.Set.of();

    @Test
    void everyIdentityPoleIsByteIdenticalToThePreFeatureBaselineOnBothSurfaces() throws IOException {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        Map<String, String> failures = new LinkedHashMap<>();

        for (Map.Entry<String, String> pole : EnvelopeEchoBaselineFixture.identityQueries().entrySet()) {
            // Both query MODES. Note what this loop does and does not vary: an earlier comment here
            // claimed it covered "both surfaces", but both arms go through the same
            // searchArtifactsForAgent + toPayload path, and the two captured files per pole are in
            // fact byte-identical. The CLI claim is pinned separately, by
            // cliAndMcpProduceTheSameBytes below, which drives RetrievalCliFacade for real.
            for (String mode : new String[] {"auto", "verbatim"}) {
                String json = payloadJson(service, pole.getValue(), mode);
                Path file = resolve(pole.getKey() + "-" + mode);
                if (CAPTURE) {
                    Files.createDirectories(file.getParent());
                    Files.writeString(file, json, StandardCharsets.UTF_8);
                    continue;
                }
                // Feature 407 (T030, plan D7): compared through BaselineFallout, never re-captured.
                String frozen = Files.readString(file, StandardCharsets.UTF_8);
                json = HonestNegativeDelta.strip(json); // Feature 507 (T013): validated, then stripped
                boolean withheld = ADVISORY_WITHHELD.contains(pole.getKey() + "-" + mode);
                String advisory = BaselineFallout.advisoryProblem(frozen, json, withheld);
                if (advisory != null) {
                    failures.put(pole.getKey() + "-" + mode, advisory);
                    continue;
                }
                String expected = BaselineFallout.expectedServedBytes(frozen, withheld);
                if (!expected.equals(json)) {
                    failures.put(pole.getKey() + "-" + mode, diff(expected, json));
                }
            }
        }

        if (CAPTURE) {
            // Capture re-writes the oracle, so it must not be reachable from an ordinary build. The
            // guard deliberately keys on a SECOND, independent token: feature 384 learned that
            // re-asserting the same property inside `if (CAPTURE)` is vacuous -- that property is the
            // condition that got you there, so a stray -Der.*.capture=true in a CI profile sails
            // through and silently re-blesses the baselines.
            assertThat(System.getProperty("er.386.captureConfirm"))
                    .as("capture re-writes the oracle: pass -Der.386.captureConfirm=i-am-rebaselining "
                            + "as well, deliberately, on a PRE-feature tree")
                    .isEqualTo("i-am-rebaselining");
            return;
        }
        assertThat(failures).as("payloads that changed against the pre-feature baseline").isEmpty();
    }

    @Test
    void cliAndMcpProduceTheSameBytesForEveryIdentityPole() {
        // SC-004 says "on both MCP and CLI". `er search --format json` has no mapper of its own -- it
        // calls SearchArtifactsTool.toPayload directly (JavaRetrievalCli:483) -- so the two cannot
        // drift today. That is exactly why it is worth pinning: this test is what would go red if
        // someone gave the CLI its own mapper, which is the only way SC-004 could break.
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        io.effective.retrieval.cli.RetrievalCliFacade cli =
                new io.effective.retrieval.cli.RetrievalCliFacade(service);

        for (Map.Entry<String, String> pole : EnvelopeEchoBaselineFixture.identityQueries().entrySet()) {
            AgentNavigationResponse<RankedResult> viaCli = cli.searchForAgent(
                    pole.getValue(), null, null, EnvelopeEchoBaselineFixture.controls("verbatim"));
            String cliJson = ResponseJson.toJson(
                    SearchArtifactsTool.toPayload(viaCli, DetailLevel.STANDARD));
            assertThat(cliJson)
                    .as("pole '%s' must serialize identically through the CLI facade", pole.getKey())
                    .isEqualTo(payloadJson(service, pole.getValue(), "verbatim"));
        }
    }

    /**
     * Every pole must actually be INSIDE the identity boundary, asserted rather than assumed.
     *
     * <p>Without this, a pole could drift over the echo budget as the fixture evolved and the
     * identity test above would then be pinning the bytes of a CLIPPED response — passing while
     * asserting the opposite of what FR-006 says.
     */
    @Test
    void everyIdentityPoleIsActuallyInsideTheEchoBudget() {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        for (Map.Entry<String, String> pole : EnvelopeEchoBaselineFixture.identityQueries().entrySet()) {
            Map<String, Object> payload =
                    EnvelopeEchoBaselineFixture.payload(service, pole.getValue(), "verbatim");
            assertThat(EnvelopeEchoBaselineFixture.aggregateEchoBytes(payload))
                    .as("pole '%s' must be inside the identity boundary to belong in this file",
                            pole.getKey())
                    .isLessThanOrEqualTo(1024);
        }
    }

    private static String payloadJson(RetrievalService service, String query, String queryMode) {
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                query, null, null, EnvelopeEchoBaselineFixture.controls(queryMode));
        return ResponseJson.toJson(SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));
    }

    private static Path resolve(String name) {
        Path direct = BASELINE_DIR.resolve(name + ".json");
        if (Files.exists(direct) || Files.exists(direct.getParent())) {
            return direct;
        }
        return Path.of("src", "test", "resources", "386", "baseline", name + ".json");
    }

    /** First differing offset plus a window, so a failure names the change instead of dumping 40 KB. */
    private static String diff(String expected, String actual) {
        int i = 0;
        int max = Math.min(expected.length(), actual.length());
        while (i < max && expected.charAt(i) == actual.charAt(i)) {
            i++;
        }
        int from = Math.max(0, i - 60);
        return "first difference at offset " + i
                + "\n  expected: ..." + window(expected, from, i)
                + "\n  actual:   ..." + window(actual, from, i);
    }

    private static String window(String s, int from, int at) {
        return s.substring(from, Math.min(s.length(), at + 60));
    }
}
