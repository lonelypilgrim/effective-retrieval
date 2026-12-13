package io.effective.retrieval.mcp.trace;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.McpToolGateway;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T032 / guard <strong>C1</strong> / SC-001 — count fidelity, SCOPED.
 *
 * <p>In one traced session against a bound index whose {@code initialize} instructions report a
 * countable value, the census's {@code artifactCount} <strong>equals that count</strong>. The two
 * numbers are produced independently in the same run — one by {@code AgentInstructions}'s prose, one
 * by {@code TraceCensus} — and compared. Reading one of them twice would prove nothing.
 *
 * <p><strong>The scope is part of the criterion, not a caveat on it.</strong> For a bound session
 * whose status carries no validation summary the census records {@code artifactCount: null} and C1
 * is <em>inapplicable</em>, not satisfied by writing {@code 0}. Widening it over that case would
 * force a {@code 0} in and re-create the {@code AgentInstructions.artifactCount} sentinel this
 * feature exists to remove. That case is guard C1b's, and it is asserted here too — as
 * inapplicability, from the same end-to-end path.
 */
class CensusCountFidelityTest {

    private static final String INITIALIZE =
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}";

    /** The count as {@code initialize}'s own instructions report it, or empty when it reports none. */
    private static final Pattern REPORTED = Pattern.compile("(\\d+) artifacts");

    private static RetrievalStatus ready(String generationId, IndexingValidationSummary summary) {
        return RetrievalStatus.async("SUCCEEDED", "/tmp/project", "job-1", generationId, generationId,
                "FRESH", Instant.parse("2026-09-04T00:00:00Z"), Instant.parse("2026-09-04T00:00:01Z"),
                Instant.parse("2026-09-04T00:00:02Z"), 0, 5L, List.of(), summary);
    }

    private static McpToolGateway gatewayReporting(RetrievalStatus status) {
        McpToolGateway gateway = TraceServerFixture.gateway();
        gateway.installStatusSupplier(() -> status);
        return gateway;
    }

    private static Optional<Integer> countReportedByInitialize(TraceServerFixture.Run run)
            throws IOException {
        for (String line : run.stdoutText().split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            JsonNode frame = ResponseJson.mapper().readTree(line);
            JsonNode instructions = frame.path("result").path("instructions");
            if (instructions.isMissingNode() || !instructions.isTextual()) {
                continue;
            }
            Matcher matcher = REPORTED.matcher(instructions.asText());
            return matcher.find() ? Optional.of(Integer.parseInt(matcher.group(1))) : Optional.empty();
        }
        throw new AssertionError("the session produced no initialize result to read a count from");
    }

    private static JsonNode census(TraceServerFixture.Run run) throws IOException {
        List<String> lines = run.recordLines();
        for (int i = 1; i < lines.size(); i++) {
            JsonNode node = ResponseJson.mapper().readTree(lines.get(i));
            if (TraceCensusLine.KIND.equals(node.path("kind").asText())) {
                return node;
            }
        }
        throw new AssertionError("the session recorded no census line");
    }

    @Test
    void theCensusCountEqualsTheCountInitializeReportedInTheSameSession(@TempDir Path dir)
            throws Exception {
        IndexingValidationSummary summary =
                CensusFixtures.summary("generation-a", 41032, 128773, 128773);
        TraceServerFixture.Run run = TraceServerFixture.run(dir,
                new TraceServerFixture.SteppingClock(1L, 1L),
                gatewayReporting(ready("generation-a", summary)), INITIALIZE);

        int reported = countReportedByInitialize(run)
                .orElseThrow(() -> new AssertionError(
                        "initialize reported no countable value, so C1's scope is not met and this "
                                + "fixture cannot substantiate the comparison"));
        JsonNode census = census(run);

        assertThat(census.path("state").asText()).isEqualTo(TraceCensusLine.STATE_BOUND);
        assertThat(census.path("artifactCount").asInt())
                .as("two numbers produced independently in ONE run must agree")
                .isEqualTo(reported);
        assertThat(reported).as("a zero here would make the comparison vacuous").isPositive();
        assertThat(census.path("generationId").asText()).isEqualTo("generation-a");
    }

    @Test
    void aBoundSessionWithNoValidationSummaryRecordsNullAndC1IsInapplicable(@TempDir Path dir)
            throws Exception {
        // C1b end to end. `initialize` reports no countable value here -- its COUNT_UNKNOWN class
        // fires -- so C1's premise is absent, and the census must say so with a null rather than
        // manufacture a 0 to keep a comparison alive.
        TraceServerFixture.Run run = TraceServerFixture.run(dir,
                new TraceServerFixture.SteppingClock(1L, 1L),
                gatewayReporting(ready("generation-a", null)), INITIALIZE);

        assertThat(countReportedByInitialize(run))
                .as("this is the case C1 is scoped AWAY from")
                .isEmpty();
        JsonNode census = census(run);
        assertThat(census.path("state").asText()).isEqualTo(TraceCensusLine.STATE_BOUND);
        assertThat(census.path("generationId").asText()).isEqualTo("generation-a");
        assertThat(census.path("artifactCount").isNull()).isTrue();
    }

    @Test
    void aBoundEmptyIndexAgreesWithInitializeThatTheCountIsZero(@TempDir Path dir) throws Exception {
        // H1's own fixture, end to end: `0` travels as a MEASUREMENT through both instruments.
        //
        // The first version of this test asserted only that the census line CONTAINED 0 -- it never
        // read `initialize`'s number, so SC-001 was compared at 41032 and merely asserted at 0. The
        // diff gate caught it. It is a real comparison now: `AgentInstructions` renders the empty
        // index through its ZERO_ARTIFACTS class, which prints its own count, and the two numbers
        // must agree at the value where agreement is easiest to fake.
        IndexingValidationSummary summary = CensusFixtures.summary("generation-a", 0, 0, 0);
        TraceServerFixture.Run run = TraceServerFixture.run(dir,
                new TraceServerFixture.SteppingClock(1L, 1L),
                gatewayReporting(ready("generation-a", summary)), INITIALIZE);

        int reported = countReportedByInitialize(run)
                .orElseThrow(() -> new AssertionError(
                        "initialize reported no countable value for an empty bound index, so this "
                                + "comparison cannot be substantiated"));
        JsonNode census = census(run);
        assertThat(census.path("artifactCount").isNull())
                .as("a measured zero is not an absence")
                .isFalse();
        assertThat(census.path("artifactCount").asInt())
                .as("two numbers produced independently in ONE run must agree, at 0 as at 41032")
                .isEqualTo(reported);
        assertThat(reported).isZero();
        assertThat(census.path("linkCount").asInt()).isZero();
    }
}
