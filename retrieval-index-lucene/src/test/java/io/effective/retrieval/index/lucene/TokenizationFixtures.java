package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 351 (T004): the fixture corpus SC-002 needs, and the two rules that make it an oracle
 * rather than a demonstration.
 *
 * <p><b>Rule 1 — every probe word must be reachable ONLY through the analyzed body.</b> Feature 066's
 * affix/domain-core PROBE path splits an artifact's {@code name} with
 * {@code CamelCaseTokenExpander.constituents} and never touches an analyzer, so an artifact literally
 * named {@code ContainerSearchService} answers {@code "container"} at PROBE under BOTH modes. A corpus
 * built from such names would pass with this whole feature reverted. So every artifact here is named
 * for an unrelated domain noun and carries the identifier under test inside its flattened searchable
 * text — where only the analyzer can reach it.
 *
 * <p><b>Rule 2 — nothing may split to {@code ranking}.</b> {@code ranking} is the declared no-lift
 * control: it measured 0 hits in both columns on ER's own names, which is what shows the probe set is
 * not constructed to flatter the conclusion. If any fixture name or body yielded the token
 * {@code ranking}, the control would silently start passing for the wrong reason and the whole probe
 * table would lose its calibration. {@code MemberQueryRanker} below yields {@code ranker}, never
 * {@code ranking}, and is deliberately included to show the near-miss is handled.
 */
final class TokenizationFixtures {

    /**
     * The eight words that return ZERO results on ER's own corpus today, each paired with the
     * identifier whose decomposition should make it reachable. Order is the analysis document's.
     */
    static final Map<String, String> ZERO_HIT_PROBE_WORDS = new java.util.LinkedHashMap<>(Map.of());

    static {
        ZERO_HIT_PROBE_WORDS.put("search", "LuceneArtifactSearch");
        ZERO_HIT_PROBE_WORDS.put("cluster", "ClusterProfileBuilder");
        ZERO_HIT_PROBE_WORDS.put("snapshot", "SnapshotStore");
        ZERO_HIT_PROBE_WORDS.put("graph", "GraphExpansionReranker");
        ZERO_HIT_PROBE_WORDS.put("evidence", "EvidencePolicy");
        ZERO_HIT_PROBE_WORDS.put("seed", "SeedWindowResolver");
        ZERO_HIT_PROBE_WORDS.put("traverse", "TraverseCommand");
        ZERO_HIT_PROBE_WORDS.put("suppression", "SuppressionPolicyGate");
    }

    /** The declared no-lift control. No fixture may produce this token under either analyzer. */
    static final String NO_LIFT_CONTROL_WORD = "ranking";

    /**
     * SC-002's remaining five words: those that already return results under legacy, and which
     * identifier-aware mode must therefore leave <b>non-decreasing</b> rather than lift from zero.
     *
     * <p>Each needs TWO carriers, and the pair is the whole point:
     * <ul>
     *   <li>the <b>bare</b> carrier holds the word as its own token ({@code com.acme.Index}), so it
     *       matches under BOTH modes — this is why the word is non-zero under legacy at all, exactly
     *       as the source analysis found ("words that work today do so only because a class or method
     *       name happens to equal that lowercase word");</li>
     *   <li>the <b>compound</b> carrier holds it inside a larger identifier
     *       ({@code IndexWriterConfig}), reachable only once the body is split.</li>
     * </ul>
     *
     * <p>With only the compound carrier the legacy count would be zero and the assertion would
     * degenerate into the zero-hit case it is meant to complement; with only the bare carrier both
     * counts would be 1 and the assertion could not distinguish non-decreasing from unchanged. The
     * pair makes legacy non-zero AND identifier-aware strictly greater, so a regression in either
     * direction is visible.
     */
    static final Map<String, List<String>> NON_DECREASING_PROBE_WORDS =
            new java.util.LinkedHashMap<>(Map.of());

    static {
        // Every compound below is checked against the OTHER probe words in this file: a compound that
        // happens to contain one of them (ArtifactSearchDocument holds "search"; ResolveCandidateRanker
        // holds "ranker") silently widens another oracle's exact row set and breaks it. That is not a
        // hypothetical -- both of those were the first choices here and both turned
        // aProbeWordReachesEveryFixtureWhoseIdentifierDecomposesToIt and
        // theAdjacentWordRankerIsReachableWhileRankingIsNot red. The exact-set oracles were RIGHT; the
        // fixture words were careless. Keep these disjoint from ZERO_HIT_PROBE_WORDS, from "ranking"/
        // "ranker", and from "container"/"service".
        NON_DECREASING_PROBE_WORDS.put("index", List.of("Index", "IndexWriterConfig"));
        NON_DECREASING_PROBE_WORDS.put("artifact", List.of("Artifact", "ArtifactCatalogEntry"));
        NON_DECREASING_PROBE_WORDS.put("resolve", List.of("Resolve", "ResolveCandidateFilter"));
        NON_DECREASING_PROBE_WORDS.put("coverage", List.of("Coverage", "CoverageVerdictEvaluator"));
        NON_DECREASING_PROBE_WORDS.put("expand", List.of("Expand", "ExpandBudgetClamp"));
    }

    /**
     * Domain nouns used as artifact NAMES. None contains any probe word, so no PROBE path can carry a
     * probe-word query and every hit must come from the analyzed body.
     */
    private static final List<String> CARRIER_NAMES = List.of(
            "Widget", "Ledger", "Parcel", "Beacon", "Anvil", "Kettle", "Marble", "Pylon",
            "Quarry", "Tundra", "Vellum", "Zephyr",
            // Feature 351 diff gate: ten more carriers for SC-002's five NON-DECREASING words, which
            // need two fixtures each (see NON_DECREASING_PROBE_WORDS).
            "Harbor", "Ingot", "Jetty", "Kiln", "Lantern", "Mortar", "Nimbus", "Obelisk",
            "Prism", "Quill");

    private TokenizationFixtures() {
    }

    /**
     * The corpus. One artifact per zero-hit probe word carrying its identifier in the body, plus the
     * near-miss {@code MemberQueryRanker}, plus the shape fixtures the other oracles need.
     */
    static List<Artifact> corpus() {
        List<Artifact> artifacts = new ArrayList<>();
        int carrier = 0;
        for (Map.Entry<String, String> entry : ZERO_HIT_PROBE_WORDS.entrySet()) {
            artifacts.add(bodyCarrying(CARRIER_NAMES.get(carrier++), entry.getValue()));
        }
        // The near miss: `ranker`, never `ranking`. Included so the control is shown to survive an
        // adjacent word rather than merely to survive an empty corpus.
        artifacts.add(bodyCarrying(CARRIER_NAMES.get(carrier++), "MemberQueryRanker"));
        // The whole-identifier assertion (SC-002's second half).
        artifacts.add(bodyCarrying(CARRIER_NAMES.get(carrier++), "ContainerSearchService"));
        // FR-029 class 3 and class 4, on their own fixtures so one failure does not blur two classes.
        artifacts.add(bodyCarrying(CARRIER_NAMES.get(carrier++), "transfer.execution.enabled"));
        artifacts.add(bodyCarrying(CARRIER_NAMES.get(carrier++), "TRANSFER_EXECUTE"));
        // SC-002's five non-decreasing words: bare carrier (matches under both modes) + compound
        // carrier (reachable only when the body splits).
        for (List<String> pair : NON_DECREASING_PROBE_WORDS.values()) {
            for (String identifier : pair) {
                artifacts.add(bodyCarrying(CARRIER_NAMES.get(carrier++), identifier));
            }
        }
        return List.copyOf(artifacts);
    }

    /**
     * An artifact named {@code name} whose flattened searchable text carries {@code identifier}. The
     * body mirrors the shape {@code SearchableText.flatten} produces — id, kind, name, qualifiedName,
     * then field values — so the tokens under test sit where they really sit.
     */
    /** The artifact id whose body carries the identifier that decomposes to {@code probeWord}. */
    static String carrierIdFor(String probeWord) {
        int index = new ArrayList<>(ZERO_HIT_PROBE_WORDS.keySet()).indexOf(probeWord);
        if (index < 0) {
            throw new IllegalArgumentException("not a declared zero-hit probe word: " + probeWord);
        }
        return "java.class:com.acme." + CARRIER_NAMES.get(index);
    }

    static Artifact bodyCarrying(String name, String identifier) {
        String id = "java.class:com.acme." + name;
        String body = id + " java.class " + name + " com.acme." + name + " " + identifier;
        return artifact(id, "java.class", "core", name, "com.acme." + name, body,
                "src/main/java/com/acme/" + name + ".java");
    }

    static ProjectProfile profileWith(TokenizationMode mode) {
        Map<String, Object> search = new HashMap<>();
        search.put("tokenization", mode.wireValue());
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                Map.of("search", search), List.of(), Map.of(), null);
    }

    /** A searcher over {@link #corpus()} configured for {@code mode}. */
    static LuceneArtifactSearch searcherFor(TokenizationMode mode) {
        return searcherFor(mode, corpus());
    }

    static LuceneArtifactSearch searcherFor(TokenizationMode mode, List<Artifact> artifacts) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.configure(profileWith(mode), d -> { });
        search.index(artifacts, "gen-351");
        return search;
    }
}
