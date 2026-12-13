package io.effective.retrieval.tests.context;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.RelatedGenerationFixture;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import io.effective.retrieval.tests.eval.ScorecardFixtureLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 498 (FR-005, plan D5) — a key leaves the served schema's {@code required} ONLY because a real reply
 * was observed omitting it, and a can-carry-content key that leaves is also observed POPULATED. The edited
 * {@code required} lists are therefore derived, not hand-picked: they must equal the pre-498 lists minus the
 * observed-absent keys (and {@code rankFeature.value}, which no longer exists).
 *
 * <p>Population: the ten 335 baseline cases over the scorecard corpus, each served five ways (as captured,
 * rank explanation off, source snippets on, default arity, and {@code maxEvidencePerArtifact: 0}, the legal
 * input that leaves every row without evidence refs), plus feature 433's MCP fixture in all 36 of its
 * state × detail × snippets × refused combinations, through the real gateway. The OpenMRS census (T025) re-checks the rule on a
 * larger population and fails if it observes a still-required key absent.
 */
class RelatedPacketObservedAbsentTest {

    /** The pre-498 {@code required} lists of {@code assemble_related_context.schema.json} at 741142174. */
    static final Map<String, List<String>> PRE_498_REQUIRED = Map.of(
            "directPacket", List.of("prompt", "interpretedIntent", "intentConfidence", "intentEvidence",
                    "generationId", "snapshotId", "freshness", "summary", "rankedResources", "relationshipPaths",
                    "evidencePacket", "uncertainty", "followUpHints", "omitted", "diagnostics"),
            "summary", List.of("deterministic", "llm", "llmDiagnostics"),
            "rankedResource", List.of("rank", "artifactId", "kind", "name", "qualifiedName", "module", "producer",
                    "score", "scoreBand", "role", "whyRelated", "evidenceRefs", "followUpHandles"),
            "rankFeature", List.of("feature", "value", "contribution"),
            "relationshipPath", List.of("sourceId", "targetId", "path", "reason", "pathLength", "confidenceMix"),
            "pathHop", List.of("sourceId", "linkType", "targetId", "confidence", "evidenceRefs"),
            "evidenceRecord", List.of("id", "artifactId", "sourcePath", "lineStart", "lineEnd", "reason",
                    "confidence", "producer"),
            "followUpHint", List.of("rank", "tool", "arguments", "reason", "expectedValue"),
            "omittedAccount", List.of("resources", "links", "evidence", "paths"));

    /**
     * Never produced by any code path (data-model "always-absent"): leave with an absence witness only. Each
     * carries its code citation: {@code Summary.ofDeterministic} is the only constructor any producer calls
     * ({@code llm} null, {@code llmDiagnostics} empty), and the only production {@code new RankedResource} —
     * {@code RelatedContextAssembler.toResource} (line 409) — passes {@code List.of()} for
     * {@code followUpHandles}; {@code withRank} copies it.
     */
    static final Set<String> ALWAYS_ABSENT = Set.of("summary.llm", "summary.llmDiagnostics",
            "rankedResource.followUpHandles");

    /**
     * The served population: the ten 335 cases x 5 variants over the scorecard corpus (50), then feature 433's
     * fixture through the real gateway in all 36 combinations. Shared with {@code ServedRelatedReplyConformanceTest}.
     */
    static List<JsonNode> population(Path tmp) {
        ScorecardFixtureLoader.Loaded loaded = ScorecardFixtureLoader.loadInto(tmp);
        List<JsonNode> out = new ArrayList<>();
        for (RelatedContextArityBaseline.Case c : RelatedContextArityBaseline.cases()) {
            RelatedContextRequest r = c.request().apply(loaded);
            for (RelatedContextRequest v : variants(r)) {
                out.add(parse(ResponseJson.toJson(loaded.service().assembleRelatedContext(v))));
            }
        }
        assertThat(out).hasSize(50);
        for (RelatedGenerationFixture.State state : RelatedGenerationFixture.State.values()) {
            for (RelatedGenerationFixture.Detail detail : RelatedGenerationFixture.Detail.values()) {
                for (boolean snippets : List.of(false, true)) {
                    for (boolean refused : List.of(false, true)) {
                        Path root = tmp.resolve("g-" + state + "-" + detail + "-" + snippets + "-" + refused);
                        try (var fixture = new RelatedGenerationFixture(root, state, detail)) {
                            out.add(parse(fixture.call(Map.of("prompt", RelatedGenerationFixture.prompt(refused),
                                    "seedArtifactIds", state == RelatedGenerationFixture.State.INDEXED
                                            ? List.of(RelatedGenerationFixture.ID) : List.of(),
                                    "includeSourceSnippets", snippets))));
                        } catch (Exception e) {
                            throw new IllegalStateException(e);
                        }
                    }
                }
            }
        }
        assertThat(out).hasSize(50 + 36);
        return out;
    }

    @Test
    void requiredListsAreThePre498ListsMinusWhatARealReplyOmits(@TempDir Path tmp) {
        Map<String, Set<String>> absent = new TreeMap<>();
        Map<String, Set<String>> present = new TreeMap<>();
        List<JsonNode> served0 = population(tmp);
        served0.forEach(packet -> observe(packet, absent, present));
        int packets = served0.size();

        JsonNode schema = ServedSchemas.served().outputSchema("assemble_related_context");
        Map<String, List<String>> expected = new TreeMap<>();
        Map<String, List<String>> served = new TreeMap<>();
        for (Map.Entry<String, List<String>> e : PRE_498_REQUIRED.entrySet()) {
            String def = e.getKey();
            List<String> keep = new ArrayList<>();
            for (String k : e.getValue()) {
                boolean gone = absent.getOrDefault(def, Set.of()).contains(k) || ("rankFeature".equals(def)
                        && "value".equals(k));
                if (!gone) {
                    keep.add(k);
                    continue;
                }
                if (!"value".equals(k) && !ALWAYS_ABSENT.contains(def + "." + k)) {
                    assertThat(present.getOrDefault(def, Set.of()))
                            .as("populated witness: %s.%s leaves required only if a reply also carries it", def, k)
                            .contains(k);
                }
            }
            expected.put(def, keep);
            served.put(def, required(schema, def));
        }
        assertThat(served).as("served required lists (observed absent: %s)", absent).isEqualTo(expected);
        if (Boolean.getBoolean("observed498.record")) {
            record(packets, absent, present, served);
        }
        assertThat(absent.getOrDefault("summary", Set.of())).containsAll(List.of("llm", "llmDiagnostics"));
    }

    /** {@code -Dobserved498.record=true}: write {@code evidence/observed-absent.md} from THIS run's observations. */
    private static void record(int packets, Map<String, Set<String>> absent, Map<String, Set<String>> present,
            Map<String, List<String>> served) {
        StringBuilder md = new StringBuilder("# Observed-absent census (498 T016)\n\n")
                .append("Generated by `RelatedPacketObservedAbsentTest` under `-Dobserved498.record=true`. Do not edit by hand.\n\n")
                .append("Population: ").append(packets).append(" served packets (the ten 335 cases over the ")
                .append("scorecard corpus x 5 variants, the fifth with `maxEvidencePerArtifact: 0`, plus feature 433's fixture in all 36 combinations).\n\n")
                .append("A pre-498 `required` key leaves the served schema only when some reply omits it; a key that can ")
                .append("carry content must also be observed populated. Always-absent (code-cited, no populated witness): ")
                .append(new TreeSet<>(ALWAYS_ABSENT)).append(".\n\n")
                .append("| Definition | Pre-498 required | Observed absent | Observed populated (of the absent) | Served required now |\n")
                .append("|---|---|---|---|---|\n");
        for (String def : new TreeSet<>(PRE_498_REQUIRED.keySet())) {
            Set<String> gone = absent.getOrDefault(def, Set.of());
            Set<String> seen = new TreeSet<>(present.getOrDefault(def, Set.of()));
            seen.retainAll(gone);
            md.append("| `").append(def).append("` | ").append(String.join(", ", PRE_498_REQUIRED.get(def)))
                    .append(" | ").append(String.join(", ", gone)).append(" | ").append(String.join(", ", seen))
                    .append(" | ").append(String.join(", ", served.get(def))).append(" |\n");
        }
        md.append("\n`rankFeature.value` is removed outright (ROADMAP #304), not by observation.\n");
        Path out = Path.of("").toAbsolutePath().getParent()
                .resolve("specs/498-response-economy/evidence/observed-absent.md");
        try {
            Files.writeString(out, md.toString(), StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static List<RelatedContextRequest> variants(RelatedContextRequest r) {
        return List.of(r,
                copy(r, r.maxArtifacts(), r.maxEvidencePerArtifact(), r.includeSourceSnippets(), false),
                copy(r, r.maxArtifacts(), r.maxEvidencePerArtifact(), true, r.includeRankExplanation()),
                copy(r, 25, r.maxEvidencePerArtifact(), r.includeSourceSnippets(), r.includeRankExplanation()),
                // 498 final-review fold (Critical): the input schema allows maxEvidencePerArtifact 0, the
                // assembler then interns no evidence, and every row's evidenceRefs is empty and omitted.
                // Without this variant the population never served it, so evidenceRefs stayed required
                // and that legal reply failed its own served schema.
                copy(r, r.maxArtifacts(), 0, r.includeSourceSnippets(), r.includeRankExplanation()));
    }

    private static RelatedContextRequest copy(RelatedContextRequest r, int maxArtifacts, int maxEvidence,
            boolean snippets, boolean rank) {
        return new RelatedContextRequest(r.prompt(), r.seedArtifactIds(), r.intent(), maxArtifacts, r.maxLinks(),
                maxEvidence, r.maxResponseSize(), r.followUpHintLimit(), r.maxRelationshipPaths(),
                snippets, rank, r.detailLevel(), r.allowedKinds(), r.excludedKinds());
    }

    /** Records, per schema definition, which pre-498 required keys each instance omits and which it carries. */
    private static void observe(JsonNode packet, Map<String, Set<String>> absent, Map<String, Set<String>> present) {
        note("directPacket", packet, absent, present);
        note("summary", packet.path("summary"), absent, present);
        note("omittedAccount", packet.path("omitted"), absent, present);
        for (JsonNode r : packet.path("rankedResources")) {
            note("rankedResource", r, absent, present);
            r.path("rankEvidence").forEach(f -> note("rankFeature", f, absent, present));
            r.path("followUpHandles").forEach(h -> note("followUpHint", h, absent, present));
        }
        packet.path("evidencePacket").forEach(e -> note("evidenceRecord", e, absent, present));
        for (JsonNode p : packet.path("relationshipPaths")) {
            note("relationshipPath", p, absent, present);
            p.path("path").forEach(h -> note("pathHop", h, absent, present));
        }
        packet.path("followUpHints").forEach(h -> note("followUpHint", h, absent, present));
    }

    private static void note(String def, JsonNode node, Map<String, Set<String>> absent,
            Map<String, Set<String>> present) {
        if (!node.isObject()) {
            return;
        }
        for (String k : PRE_498_REQUIRED.get(def)) {
            (node.has(k) ? present : absent).computeIfAbsent(def, x -> new TreeSet<>()).add(k);
        }
    }

    private static List<String> required(JsonNode schema, String def) {
        JsonNode node = "summary".equals(def)
                ? schema.at("/$defs/directPacket/properties/summary")
                : schema.at("/$defs/" + def);
        List<String> out = new ArrayList<>();
        node.path("required").forEach(n -> out.add(n.asText()));
        return out;
    }

    private static JsonNode parse(String json) {
        try {
            return ResponseJson.mapper().readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
