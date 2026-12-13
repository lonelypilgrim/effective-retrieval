package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.commands.ReviewContextCommand;
import io.effective.retrieval.core.api.contract.GenerationInfo;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.review.DeterministicZone;
import io.effective.retrieval.core.api.model.review.Neighbor;
import io.effective.retrieval.core.api.model.review.NeighborList;
import io.effective.retrieval.core.api.model.review.NeighborhoodSection;
import io.effective.retrieval.core.api.model.review.ReviewBounds;
import io.effective.retrieval.core.api.model.review.ReviewMeta;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.api.model.review.TargetReview;
import io.effective.retrieval.core.runtime.context.EvidenceRecord;
import io.effective.retrieval.core.runtime.explain.ProofHop;
import io.effective.retrieval.core.runtime.explain.ProofPath;
import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.mcp.tools.ExplainRelatedTool;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 338 (FR-013, TQ-007c, tasks T022) — MCP JSON and CLI text expose the same distinction.
 *
 * <p>Principle V is a parity obligation, and parity claims are the kind that rot silently: both
 * surfaces are edited by different hands at different times, and nothing fails when one drifts. This
 * feature added a conditional to each — {@code ExplainRelatedTool} (JSON key) and
 * {@code ReviewContextCommand} (text suffix) — and, until this class, asserted neither. The renderer
 * cell added during the diff-gate fold covers a third surface (markdown text) and does not reach
 * these two.
 *
 * <p>This test lives in {@code retrieval-cli} because that is the only module that can see both
 * production paths: the CLI already depends on {@code retrieval-mcp} for the shared renderer. Putting
 * the pair in one class is the point — two half-tests in two modules are exactly how a parity claim
 * survives its own violation.
 *
 * <p><b>The shared input is the discriminating pair.</b> Both surfaces are handed evidence identical
 * on {@code (sourcePath, lineStart, lineEnd, confidence)} and differing only in the declared member,
 * plus a silent third. Absence must render as absence on both: a producer that said nothing and a
 * producer that claimed file-level locality are different statements, and defaulting either one
 * invents a claim.
 */
class EvidencePrecisionParityTest {

    private static final String PATH = "src/main/java/com/example/Widget.java";

    // ---- MCP JSON -------------------------------------------------------------------------------

    private static EvidenceRecord record(String id, String precision) {
        return new EvidenceRecord(id, "java.class:com.example.Widget", PATH, 1, 1, "declares",
                "EXACT", "java-source", null, precision);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> jsonEvidencePacket(List<EvidenceRecord> records) {
        ProofHop hop = new ProofHop("a:1", "declares", "a:2", "EXACT", null, null, false,
                records.stream().map(EvidenceRecord::id).toList());
        ProofTrace trace = new ProofTrace("a:1", "a:2", "gen-1", "FRESH", "proof",
                List.of(new ProofPath(List.of(hop), 1, "EXACT", Map.of("EXACT", 1), 1.0)), null,
                records, false, List.of());
        Map<String, Object> payload = ExplainRelatedTool.toPayload(trace);
        return (List<Map<String, Object>>) payload.get("evidencePacket");
    }

    @Test
    @DisplayName("MCP JSON: the key carries the exact member when stated, and is absent when not")
    void mcpJsonEmitsTheMemberAndOmitsTheKey() {
        List<Map<String, Object>> packet = jsonEvidencePacket(List.of(
                record("ev-f", "FILE_LEVEL"),
                record("ev-g", "EXACT_RANGE"),
                record("ev-s", null)));

        assertThat(packet).hasSize(3);
        assertThat(packet.get(0))
                .as("a fabricated placeholder and a genuine one-line span carry identical "
                        + "coordinates; only this key separates them")
                .containsEntry("precision", "FILE_LEVEL");
        assertThat(packet.get(1)).containsEntry("precision", "EXACT_RANGE");
        assertThat(packet.get(2))
                .as("absence must be an ABSENT KEY, not a null and not a default member — the "
                        + "serializer strips nulls, so emitting null here would be indistinguishable "
                        + "from omitting and this cell would prove nothing")
                .doesNotContainKey("precision");
    }

    // ---- CLI text -------------------------------------------------------------------------------

    private static Evidence evidence(EvidencePrecision precision) {
        return precision == null
                ? new Evidence("java-source", PATH, 1, 1, "snip", "declares", Confidence.EXACT)
                : new Evidence("java-source", PATH, 1, 1, "snip", "declares", Confidence.EXACT,
                        precision);
    }

    private static String cliText(List<Evidence> first, List<Evidence> second) {
        NeighborList callers = new NeighborList(
                List.of(new Neighbor("java.method:a.A#one()", "java.method", "one", Confidence.EXACT,
                        first)),
                false, 0, "");
        NeighborList callees = new NeighborList(
                List.of(new Neighbor("java.method:b.B#two()", "java.method", "two", Confidence.EXACT,
                        second)),
                false, 0, "");
        TargetReview review = new TargetReview("java.class:io.Foo", null,
                new NeighborhoodSection(callers, callees, List.of()), null, null, null);
        ReviewMeta meta = new ReviewMeta(ReviewMeta.TOOL, "code-reviewer",
                new GenerationInfo("art-1", "graph-1", "CURRENT", "phash", "pshash"),
                GenerationFreshnessState.CURRENT, List.of(), List.of(),
                new ReviewBounds(50, 25, 32768, 100), false, null, Confidence.EXACT, List.of());
        return new ReviewContextCommand().render(
                new ReviewPacket(meta, new DeterministicZone("deterministic", "gen-1",
                        List.of(review), List.of())));
    }

    @Test
    @DisplayName("CLI text: the suffix carries the exact member when stated, and is absent when not")
    void cliTextEmitsTheMemberAndOmitsTheSuffix() {
        String out = cliText(
                List.of(evidence(EvidencePrecision.FILE_LEVEL)),
                List.of(evidence(null)));

        assertThat(out)
                .as("the stated neighbour must name its member in text")
                .contains("java.method:a.A#one() [EXACT] " + PATH + ":1 (FILE_LEVEL)");
        assertThat(out)
                .as("the silent neighbour must render exactly as it did before 338 — the line ends "
                        + "after the coordinates, with no parenthesised token at all")
                .contains("java.method:b.B#two() [EXACT] " + PATH + ":1\n");
    }

    @Test
    @DisplayName("both surfaces separate the SAME pair: identical coordinates, different member")
    void bothSurfacesSeparateTheSameDiscriminatingPair() {
        // The parity assertion proper. Each surface is given the same fabricated/genuine pair and
        // must distinguish it; a surface that rendered both alike would satisfy its own cell above
        // (which only pins one member at a time) while breaking the agreement Principle V requires.
        List<Map<String, Object>> json = jsonEvidencePacket(List.of(
                record("ev-f", "FILE_LEVEL"), record("ev-g", "EXACT_RANGE")));
        assertThat(json.get(0).get("precision"))
                .isNotEqualTo(json.get(1).get("precision"));

        String text = cliText(
                List.of(evidence(EvidencePrecision.FILE_LEVEL)),
                List.of(evidence(EvidencePrecision.EXACT_RANGE)));
        assertThat(text).contains(PATH + ":1 (FILE_LEVEL)");
        assertThat(text).contains(PATH + ":1 (EXACT_RANGE)");
    }
}
