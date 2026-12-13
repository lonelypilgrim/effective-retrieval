package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchWeightedFields;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 366, Phase 5 (T053-T066) - <b>T-C, the reproduction, and the only site where M2 is
 * satisfiable.</b>
 *
 * <p><b>Why this class lives in {@code retrieval-core-runtime}.</b> The oracle is
 * {@code pageInfo.total} - {@code ranked.size()} at {@code AgentSearchReadModel.java:1029} - which is
 * <em>post</em>-{@code Bm25SuppressionPolicy}. Both of those classes live here, and this module
 * depends on {@code retrieval-index-lucene} and is never depended on by it, so a test in
 * {@code retrieval-index-lucene} cannot reach S3 or S4 at any visibility (FR-030/FR-031, research
 * D11). The T-B probes stay there for the mirror-image reason: {@code issuedBm25Tokens} and
 * {@code buildBm25FieldQuery} are package-private in that module (FR-038).
 *
 * <h2>The calibration rule, and how this fixture provably obeys it</h2>
 *
 * <p>The identifier under test is the manufactured compound {@code zephyrQuill}. It appears in
 * <b>no</b> artifact {@code name}, in <b>no</b> {@code qualifiedName}, and in <b>no</b>
 * {@code searchableText} - only in the analyzed weighted body, published through
 * {@link SearchWeightedFields#BODY} (which {@code ArtifactSearchDocument.weightedBody} prefers over
 * {@code searchableText}). Three separate bypasses are closed by that placement, and each is
 * additionally <em>asserted</em> rather than argued:
 *
 * <ul>
 *   <li><b>Feature 066's affix/domain-core PROBE path</b> splits an artifact {@code name} with
 *       {@code CamelCaseTokenExpander.constituents} and never touches an analyzer, so a corpus that
 *       reaches the identifier through a name answers identically under BOTH modes and would satisfy
 *       FR-011's "byte-identical inputs" while measuring feature 066 (research D5).
 *   <li><b>{@code searchableText}</b> is deliberately outside the identifier chain
 *       ({@code IdentifierAnalyzers.java:65-68}, RC-001) and is the field feature 314's probe
 *       pushdown reads ({@code LuceneArtifactSearch.java:2035-2076}) - an identifier reaching the
 *       query through it also answers under both modes and voids the mode axis (FR-043(b)).
 *   <li><b>The multi-token probe short-circuit</b> ({@code LuceneArtifactSearch.java:1051-1062}, S11
 *       of the Phase-3 walk) returns before {@code bm25Matches} is ever called when the query has two
 *       or more whitespace tokens and the probe is non-empty. The query here is a <b>single</b>
 *       whitespace token, so {@code queryTokens.size() >= 2} is false and that branch is unreachable
 *       by construction, not by luck.
 * </ul>
 *
 * <p><b>Every cell asserts {@code MatchPhase.BM25} on every row of both lists.</b> That single
 * assertion closes all three bypasses empirically: an EXACT, PROBE or CONTENT row appearing in either
 * list fails the cell immediately. It is also load-bearing for the suppression axis - a set carrying
 * an identity anchor takes {@code Bm25SuppressionPolicy}'s trust-and-untouch branch
 * ({@code Bm25SuppressionPolicy.java:137-153}) and the drop branch under test never runs.
 *
 * <p>Suppression support is carried by the <b>declaring type</b> of {@code qualifiedName}
 * ({@code QuillRegistry}), exactly as {@code mergePatients} draws {@code patient} from
 * {@code PatientServiceImpl} in the committed observation - not by the artifact name. The 351 corpus
 * is not edited and nothing here is derived from it.
 *
 * <h2>One searcher, one {@code RetrievalControls} (FR-039)</h2>
 *
 * <p>Every cell issues BOTH {@code RetrievalService.searchArtifactsForAgent(...)} ({@code L3}) and
 * {@code LuceneArtifactSearch.searchCandidates(...)} ({@code L2}) against the same
 * {@link LuceneArtifactSearch} instance - same stamp, same generation - passing the <b>same
 * {@code RetrievalControls} object reference</b> to both. The served surfaces swallow the cap
 * ({@code SearchArtifactsTool.java:127} passes {@code defaults.bm25MaxCandidates()}), so an {@code L3}
 * on defaults beside an injected-cap {@code L2} is the default outcome of a loosely written cell;
 * here the identity is asserted, not assumed.
 *
 * <h2>The expectations are MEASUREMENTS pinned as a regression</h2>
 *
 * <p>The totals and id sets below are what this HEAD's production path actually emitted for these
 * corpora. What is <b>not</b> post-hoc is the criterion: the 2x2 shape, the mode axis, the
 * suppression pair and FR-018's shape check were pre-registered in {@code spec.md} before any of this
 * ran.
 */
class SavePatientContractionReproductionTest {

    /**
     * The identifier under test. One whitespace token, so the S11 multi-token short-circuit
     * ({@code LuceneArtifactSearch.java:1051-1062}) is unreachable. Both modes issue the same BM25
     * token set for it - {@code {zephyrquill, zephyr, quill}} - for the same reason A2 HOLDS for
     * {@code savePatient callers}: the legacy path unions the stock analyzer token with
     * {@code CamelCaseTokenExpander.expandQuery}'s expansion.
     */
    private static final String QUERY = "zephyrQuill";

    private static final String GENERATION = "gen-366c";
    private static final String LEGACY = "legacy";
    private static final String IDENTIFIER_AWARE = "identifier-aware";

    /** The pinned oracle string every cell must carry (contract D2, {@code oracle-mismatch}). */
    private static final String TOTAL_SOURCE = "pageInfo.total (AgentSearchReadModel.java:1029)";

    private static final int SHIPPED_CAP = 200;
    private static final int UNBINDING_CAP = 100_000;
    private static final double SHIPPED_MIN_SCORE = 0.25;
    private static final double NEUTRALISED_MIN_SCORE = 0.0;

    @TempDir
    Path projectRoot;

    // ------------------------------------------------------------------
    // Fixtures - three corpora, each 366-owned and built here
    // ------------------------------------------------------------------

    /** Head rows: the compound lives in the analyzed body, and only there. */
    private static List<Artifact> heads(int count) {
        List<Artifact> out = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            out.add(row("H" + pad(i), "QuillRegistry", "zephyrQuill alpha beta gamma delta epsilon"));
        }
        return out;
    }

    /** Plain-word tail rows: {@code quill} is already a whole word, so the two modes see it alike. */
    private static List<Artifact> tails(int count) {
        List<Artifact> out = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            out.add(row("T" + pad(i), "QuillRegistry", "quill alpha beta gamma delta epsilon"));
        }
        return out;
    }

    /**
     * Tail rows with NO suppression support: the declaring type carries neither {@code quill} nor
     * {@code zephyr}, so {@code hasQueryTokenSupport} is false and the drop branch removes them at
     * {@code includeFuzzyMatches=false}. They exist so the suppression on/off pair is LIVE rather
     * than inert - an on/off pair that moves nothing attributes nothing (FR-031).
     */
    private static List<Artifact> unsupportedTails(int count) {
        List<Artifact> out = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            out.add(row("U" + pad(i), "LedgerRegistry", "quill alpha beta gamma delta epsilon"));
        }
        return out;
    }

    /**
     * Rows whose body locks {@code quill} inside a compound. Under {@code legacy} the whole
     * {@code quillholder} is the only term, so they match nothing; under {@code identifier-aware} the
     * chain emits {@code quill} too. This is A1's superset relation expressed as a corpus.
     */
    private static List<Artifact> camelTails(int count) {
        List<Artifact> out = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            out.add(row("C" + pad(i), "QuillRegistry", "quillHolder alpha beta gamma delta epsilon"));
        }
        return out;
    }

    /** Corpus A - the H1 contraction corpus. 3 head, 8 supported tail, 4 unsupported tail, 10 camel. */
    private static List<Artifact> corpusA() {
        List<Artifact> out = new ArrayList<>();
        out.addAll(heads(3));
        out.addAll(tails(8));
        out.addAll(unsupportedTails(4));
        out.addAll(camelTails(10));
        return List.copyOf(out);
    }

    /**
     * Corpus B - the H2 cap corpus. Identical in shape to A but with 210 camel rows, so the
     * identifier-aware match set is 225 documents and the shipped 200-candidate cap genuinely BINDS.
     * A cap that never bound would make "the contraction survives an unbinding cap" vacuous.
     */
    private static List<Artifact> corpusB() {
        List<Artifact> out = new ArrayList<>();
        out.addAll(heads(3));
        out.addAll(tails(8));
        out.addAll(unsupportedTails(4));
        out.addAll(camelTails(210));
        return List.copyOf(out);
    }

    /**
     * Corpus C - FR-012's negative control: the SAME index change producing an EXPANSION. No head row,
     * so no document's score is lifted by the added terms; the camel rows simply become reachable.
     */
    private static List<Artifact> corpusC() {
        List<Artifact> out = new ArrayList<>();
        out.addAll(tails(2));
        out.addAll(camelTails(12));
        return List.copyOf(out);
    }

    private static String pad(int i) {
        return String.format("%03d", i);
    }

    /**
     * One fixture row. The identifier under test appears ONLY in {@code searchBody}. {@code name} is a
     * neutral node label, {@code qualifiedName}'s declaring type carries the suppression support (or
     * not), and {@code searchableText} carries filler that shares no token with the query.
     */
    private static Artifact row(String node, String declaringType, String body) {
        String qualifiedName = "com.acme.q." + declaringType + "#node" + node + "()";
        String id = "java.method:" + qualifiedName;
        String source = "src/main/java/com/acme/q/" + declaringType + ".java";
        return new Artifact(id, "java.method", "acme-core", "node" + node, qualifiedName,
                "fixture row " + node, "generic filler text for the stored searchable field",
                source, Map.of(SearchWeightedFields.BODY, body), "test-366", GENERATION,
                List.of(new Evidence("test-366", source, 1, 1, "", "fixture", Confidence.EXACT)));
    }

    private static List<String> idsOf(List<Artifact> corpus, String group) {
        List<String> out = new ArrayList<>();
        for (Artifact a : corpus) {
            if (a.name().startsWith("node" + group)) {
                out.add(a.id());
            }
        }
        out.sort(String::compareTo);
        return out;
    }

    @SafeVarargs
    private static List<String> union(List<String>... parts) {
        List<String> out = new ArrayList<>();
        for (List<String> p : parts) {
            out.addAll(p);
        }
        out.sort(String::compareTo);
        return out;
    }

    /** A digest of the exact corpus bytes. Identical across every cell of a set (FR-011). */
    private static String fingerprint(List<Artifact> corpus) {
        StringBuilder sb = new StringBuilder();
        for (Artifact a : corpus) {
            sb.append(a.id()).append('|').append(a.name()).append('|')
                    .append(a.qualifiedName()).append('|').append(a.searchableText())
                    .append('|').append(a.fields().get(SearchWeightedFields.BODY)).append('\n');
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(sb.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    // ------------------------------------------------------------------
    // The rig: one searcher per (mode, corpus), stamped and asserted
    // ------------------------------------------------------------------

    private record Rig(LuceneArtifactSearch lucene, RetrievalService service, String stamp) {
    }

    private static ProjectProfile profileWith(String mode) {
        return new ProjectProfile("366", Path.of("."), List.of(), List.of(),
                Map.of("search", Map.of("tokenization", mode)), List.of(), Map.of(), "hash-366");
    }

    private int rigCounter;

    private Rig rig(String mode, List<Artifact> corpus) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        // configure BEFORE index: an empty directory has no stamp to disagree with, and index() then
        // writes the stamp from the mode configure installed (LuceneArtifactSearch.java:363-371).
        lucene.configure(profileWith(mode), diagnostic -> { });
        lucene.index(corpus, GENERATION);

        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        Path root = projectRoot.resolve("rig-" + (rigCounter++));
        try {
            Files.createDirectories(root);
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
        graphStore.save(IndexingCoordinator.graphSnapshotPath(root),
                graphStore.build(GENERATION, GENERATION, corpus, List.of()));
        manifestStore.save(IndexingCoordinator.manifestPath(root),
                new IndexingManifest(GENERATION, corpus.size(), Map.of(), List.of(), List.of(),
                        "2026-09-01T00:00:00Z"));
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(),
                graphStore, manifestStore, root);

        // T055: the STAMP is the assertion, not the profile that was asked for.
        String stamp = lucene.servedTokenizationMode();
        assertThat(stamp)
                .as("the index stamp must be the mode the profile asked for; a disagreement is refused "
                        + "at open (LuceneArtifactSearch.java:363-371) and reading the profile instead "
                        + "of the stamp would report a mode that was never in effect")
                .isEqualTo(mode);
        return new Rig(lucene, service, stamp);
    }

    private static RetrievalControls controls(double minScore, int cap, boolean includeFuzzyMatches) {
        // Exactly RetrievalControls.defaults() (RetrievalControls.java:815-823) except for the three
        // varied components and maxResults, which is raised so `bounded` holds the whole `ranked` list
        // and the served id set is observable in full. maxResults is CONSTANT across every cell, so it
        // is not an axis; it does not reach searchCandidates at all.
        return new RetrievalControls(minScore, 1000, 1 << 24, 8, 8, cap, true, Set.of(), Set.of(),
                DetailLevel.STANDARD, QueryFilters.empty(), includeFuzzyMatches, false);
    }

    // ------------------------------------------------------------------
    // One cell
    // ------------------------------------------------------------------

    record Cell(String hypothesis, String mode, String knobName, Object knobValue,
            String fingerprint, String stamp, boolean fuzzy, int candidatesTotal,
            List<String> candidateIds, int servedTotal, List<String> servedIds, int pageInfoTotal,
            double minScore, int cap, int maxResults, String expectation,
            String controlsAtL2, String controlsAtL3) {
    }

    private Cell runCell(String hypothesis, String mode, List<Artifact> corpus, String knobName,
            Object knobValue, double minScore, int cap, boolean fuzzy, String expectation) {
        Rig rig = rig(mode, corpus);
        RetrievalControls one = controls(minScore, cap, fuzzy);

        // FR-039: ONE searcher, ONE RetrievalControls reference, both calls. The two `controls`
        // strings the record publishes are serialised HERE, from the instance each call actually
        // received, and never re-printed from the knob literals `controls(..)` was called with: a
        // record written from literals describes the arguments the author BELIEVES were sent, and
        // would go on agreeing with itself after a change to `controls(..)` desynchronised it.
        List<RankedResult> l2 = rig.lucene().searchCandidates(QUERY, null, null, one);
        String controlsAtL2 = controlsJson(one);
        AgentNavigationResponse<RankedResult> l3 = rig.service()
                .searchArtifactsForAgent(QUERY, null, null, one);
        String controlsAtL3 = controlsJson(one);

        String label = hypothesis + "/" + mode + "/" + knobName + "=" + knobValue + "/fuzzy=" + fuzzy;

        assertThat(controlsAtL3).as("%s - FR-039: both calls must have received the SAME "
                        + "RetrievalControls, and the record must SHOW that rather than assert it", label)
                .isEqualTo(controlsAtL2);

        // The calibration rule, asserted rather than argued: BM25 and nothing else, in BOTH lists.
        assertThat(l2).as("%s - every L2 row must be MatchPhase.BM25; an EXACT/PROBE/CONTENT row means "
                        + "the identifier reached the query through a name or searchableText and the "
                        + "mode axis is void (T054)", label)
                .allSatisfy(r -> assertThat(r.matchPhase()).isEqualTo(MatchPhase.BM25));
        assertThat(l3.data()).as("%s - every L3 row must be MatchPhase.BM25 (T054)", label)
                .allSatisfy(r -> assertThat(r.matchPhase()).isEqualTo(MatchPhase.BM25));

        // TQ-016: the oracle is measured, not assumed.
        assertThat(l3.pageInfo().total())
                .as("%s - pageInfo.total is ranked.size() (AgentSearchReadModel.java:1029) and the whole "
                        + "ranked list must fit one page for the served id set to be observable", label)
                .isEqualTo(l3.data().size());
        assertThat(l3.tokenizationMode())
                .as("%s - the served response must report the same stamp the searcher does", label)
                .isEqualTo(rig.stamp());
        assertThat(l3.generationId()).as("%s - one generation for both calls", label)
                .isEqualTo(GENERATION);

        List<String> candidateIds = new ArrayList<>(l2.stream().map(RankedResult::artifactId).toList());
        List<String> servedIds = new ArrayList<>(l3.data().stream().map(RankedResult::artifactId).toList());
        assertThat(candidateIds).as("%s - L2 must carry distinct artifact ids (post-dedup, :2133)", label)
                .doesNotHaveDuplicates();
        assertThat(candidateIds).as("%s - L3 is the suppression output over L2, so L2 contains L3", label)
                .containsAll(servedIds);
        candidateIds.sort(String::compareTo);
        servedIds.sort(String::compareTo);

        return new Cell(hypothesis, mode, knobName, knobValue, fingerprint(corpus), rig.stamp(), fuzzy,
                candidateIds.size(), List.copyOf(candidateIds), l3.pageInfo().total(),
                List.copyOf(servedIds), l3.pageInfo().total(), minScore, cap, 1000, expectation,
                controlsAtL2, controlsAtL3);
    }

    // ------------------------------------------------------------------
    // The measured expectations. Every one is an exact total AND an exact id set (TQ-004).
    // ------------------------------------------------------------------

    private static final List<Artifact> A = corpusA();
    private static final List<Artifact> B = corpusB();
    private static final List<Artifact> C = corpusC();

    private static final List<String> A_HEAD = idsOf(A, "H");
    private static final List<String> A_TAIL = idsOf(A, "T");
    private static final List<String> A_UNSUPPORTED = idsOf(A, "U");
    private static final List<String> A_CAMEL = idsOf(A, "C");
    private static final List<String> A_LEGACY_MATCHED = union(A_HEAD, A_TAIL, A_UNSUPPORTED);
    private static final List<String> A_LEGACY_SUPPORTED = union(A_HEAD, A_TAIL);
    private static final List<String> A_ALL = union(A_HEAD, A_TAIL, A_UNSUPPORTED, A_CAMEL);
    private static final List<String> A_ALL_SUPPORTED = union(A_HEAD, A_TAIL, A_CAMEL);

    private static final List<String> B_HEAD = idsOf(B, "H");
    private static final List<String> B_TAIL = idsOf(B, "T");
    private static final List<String> B_UNSUPPORTED = idsOf(B, "U");
    private static final List<String> B_LEGACY_MATCHED = union(B_HEAD, B_TAIL, B_UNSUPPORTED);
    private static final List<String> B_LEGACY_SUPPORTED = union(B_HEAD, B_TAIL);

    private static final List<String> C_TAIL = idsOf(C, "T");
    private static final List<String> C_CAMEL = idsOf(C, "C");
    private static final List<String> C_ALL = union(C_TAIL, C_CAMEL);

    private final List<Map<String, Object>> renderedSets = new ArrayList<>();

    private void assertCell(Cell cell, int candidatesTotal, List<String> candidateIds,
            int servedTotal, List<String> servedIds) {
        String label = cell.hypothesis() + "/" + cell.mode() + "/" + cell.knobName() + "="
                + cell.knobValue() + "/fuzzy=" + cell.fuzzy();
        assertThat(cell.candidatesTotal()).as("%s - |L2|", label).isEqualTo(candidatesTotal);
        assertThat(cell.candidateIds()).as("%s - L2 id set", label)
                .containsExactlyInAnyOrderElementsOf(candidateIds);
        assertThat(cell.servedTotal()).as("%s - pageInfo.total", label).isEqualTo(servedTotal);
        assertThat(cell.servedIds()).as("%s - L3 id set", label)
                .containsExactlyInAnyOrderElementsOf(servedIds);
    }

    // ------------------------------------------------------------------
    // TQ-009 / T056 - H1's 2x2: mode x minScore, with the FR-031 suppression pair on both
    // ------------------------------------------------------------------

    @Test
    void h1TwoByTwoContractsAtTheShippedCutoffAndStopsContractingWhenItIsNeutralised() {
        Cell legacyShippedDefault = runCell("H1", LEGACY, A, "minScore", SHIPPED_MIN_SCORE,
                SHIPPED_MIN_SCORE, SHIPPED_CAP, false, "contract");
        Cell legacyShippedFuzzy = runCell("H1", LEGACY, A, "minScore", SHIPPED_MIN_SCORE,
                SHIPPED_MIN_SCORE, SHIPPED_CAP, true, "contract");
        Cell legacyNeutralDefault = runCell("H1", LEGACY, A, "minScore", NEUTRALISED_MIN_SCORE,
                NEUTRALISED_MIN_SCORE, SHIPPED_CAP, false, "contract");
        Cell legacyNeutralFuzzy = runCell("H1", LEGACY, A, "minScore", NEUTRALISED_MIN_SCORE,
                NEUTRALISED_MIN_SCORE, SHIPPED_CAP, true, "contract");
        Cell awareShippedDefault = runCell("H1", IDENTIFIER_AWARE, A, "minScore", SHIPPED_MIN_SCORE,
                SHIPPED_MIN_SCORE, SHIPPED_CAP, false, "contract");
        Cell awareShippedFuzzy = runCell("H1", IDENTIFIER_AWARE, A, "minScore", SHIPPED_MIN_SCORE,
                SHIPPED_MIN_SCORE, SHIPPED_CAP, true, "contract");
        Cell awareNeutralDefault = runCell("H1", IDENTIFIER_AWARE, A, "minScore",
                NEUTRALISED_MIN_SCORE, NEUTRALISED_MIN_SCORE, SHIPPED_CAP, false, "contract");
        Cell awareNeutralFuzzy = runCell("H1", IDENTIFIER_AWARE, A, "minScore", NEUTRALISED_MIN_SCORE,
                NEUTRALISED_MIN_SCORE, SHIPPED_CAP, true, "contract");

        // Legacy is INSENSITIVE to the cutoff on this corpus: every legacy candidate already sits at or
        // above 0.25 relative, so the knob moves nothing on that side. The whole effect is on the other.
        assertCell(legacyShippedDefault, 15, A_LEGACY_MATCHED, 11, A_LEGACY_SUPPORTED);
        assertCell(legacyShippedFuzzy, 15, A_LEGACY_MATCHED, 15, A_LEGACY_MATCHED);
        assertCell(legacyNeutralDefault, 15, A_LEGACY_MATCHED, 11, A_LEGACY_SUPPORTED);
        assertCell(legacyNeutralFuzzy, 15, A_LEGACY_MATCHED, 15, A_LEGACY_MATCHED);

        // Identifier-aware at the SHIPPED cutoff: only the three head rows survive S1b at all, so
        // suppression has nothing left to drop and the two suppression cells agree exactly.
        assertCell(awareShippedDefault, 3, A_HEAD, 3, A_HEAD);
        assertCell(awareShippedFuzzy, 3, A_HEAD, 3, A_HEAD);

        // Identifier-aware with the cutoff NEUTRALISED: the whole 25-document corpus matches.
        assertCell(awareNeutralDefault, 25, A_ALL, 21, A_ALL_SUPPORTED);
        assertCell(awareNeutralFuzzy, 25, A_ALL, 25, A_ALL);

        // M2, BOTH directions, on the oracle (FR-011). The contraction APPEARS at the shipped cutoff
        // and DISAPPEARS - inverting into an expansion - when the cutoff alone is neutralised, with the
        // mode axis varied in both halves (FR-026).
        assertThat(legacyShippedDefault.servedTotal())
                .as("shipped cutoff: legacy 11 > identifier-aware 3 - the contraction is present")
                .isGreaterThan(awareShippedDefault.servedTotal());
        assertThat(legacyNeutralDefault.servedTotal())
                .as("cutoff neutralised: legacy 11 < identifier-aware 21 - the contraction is GONE, "
                        + "which is R1b NOT firing and H1 holding its M2 sufficiency leg")
                .isLessThan(awareNeutralDefault.servedTotal());
        assertThat(legacyShippedFuzzy.servedTotal())
                .as("the same both-directions result with the drop branch short-circuited, so H1 is "
                        + "never credited with a drop S3 made (FR-031)")
                .isGreaterThan(awareShippedFuzzy.servedTotal());
        assertThat(legacyNeutralFuzzy.servedTotal()).isLessThan(awareNeutralFuzzy.servedTotal());

        // T058 / TQ-016: L2 minus L3 is EXACTLY what suppression dropped, per cell.
        assertThat(difference(legacyShippedDefault)).containsExactlyInAnyOrderElementsOf(A_UNSUPPORTED);
        assertThat(difference(legacyShippedFuzzy)).isEmpty();
        assertThat(difference(awareShippedDefault)).isEmpty();
        assertThat(difference(awareNeutralDefault)).containsExactlyInAnyOrderElementsOf(A_UNSUPPORTED);
        assertThat(difference(awareNeutralFuzzy)).isEmpty();

        renderedSets.add(cellSet("H1", "H1-contract", "minScore", "contract",
                List.of(legacyShippedDefault, legacyShippedFuzzy, legacyNeutralDefault,
                        legacyNeutralFuzzy, awareShippedDefault, awareShippedFuzzy,
                        awareNeutralDefault, awareNeutralFuzzy),
                shapeVerdict("contract", legacyShippedDefault, awareShippedDefault)));
    }

    // ------------------------------------------------------------------
    // TQ-010 / T057 - H2's 2x2: mode x bm25MaxCandidates, plus R2's outright leg
    // ------------------------------------------------------------------

    @Test
    void h2TwoByTwoContractionSurvivesAnUnbindingCapSoR2Refutes() {
        Cell legacyCapDefault = runCell("H2", LEGACY, B, "bm25MaxCandidates", SHIPPED_CAP,
                SHIPPED_MIN_SCORE, SHIPPED_CAP, false, "contract");
        Cell legacyCapFuzzy = runCell("H2", LEGACY, B, "bm25MaxCandidates", SHIPPED_CAP,
                SHIPPED_MIN_SCORE, SHIPPED_CAP, true, "contract");
        Cell legacyUnboundDefault = runCell("H2", LEGACY, B, "bm25MaxCandidates", UNBINDING_CAP,
                SHIPPED_MIN_SCORE, UNBINDING_CAP, false, "contract");
        Cell legacyUnboundFuzzy = runCell("H2", LEGACY, B, "bm25MaxCandidates", UNBINDING_CAP,
                SHIPPED_MIN_SCORE, UNBINDING_CAP, true, "contract");
        Cell awareCapDefault = runCell("H2", IDENTIFIER_AWARE, B, "bm25MaxCandidates", SHIPPED_CAP,
                SHIPPED_MIN_SCORE, SHIPPED_CAP, false, "contract");
        Cell awareCapFuzzy = runCell("H2", IDENTIFIER_AWARE, B, "bm25MaxCandidates", SHIPPED_CAP,
                SHIPPED_MIN_SCORE, SHIPPED_CAP, true, "contract");
        Cell awareUnboundDefault = runCell("H2", IDENTIFIER_AWARE, B, "bm25MaxCandidates",
                UNBINDING_CAP, SHIPPED_MIN_SCORE, UNBINDING_CAP, false, "contract");
        Cell awareUnboundFuzzy = runCell("H2", IDENTIFIER_AWARE, B, "bm25MaxCandidates", UNBINDING_CAP,
                SHIPPED_MIN_SCORE, UNBINDING_CAP, true, "contract");

        assertCell(legacyCapDefault, 15, B_LEGACY_MATCHED, 11, B_LEGACY_SUPPORTED);
        assertCell(legacyCapFuzzy, 15, B_LEGACY_MATCHED, 15, B_LEGACY_MATCHED);
        assertCell(legacyUnboundDefault, 15, B_LEGACY_MATCHED, 11, B_LEGACY_SUPPORTED);
        assertCell(legacyUnboundFuzzy, 15, B_LEGACY_MATCHED, 15, B_LEGACY_MATCHED);
        assertCell(awareCapDefault, 3, B_HEAD, 3, B_HEAD);
        assertCell(awareCapFuzzy, 3, B_HEAD, 3, B_HEAD);
        assertCell(awareUnboundDefault, 3, B_HEAD, 3, B_HEAD);
        assertCell(awareUnboundFuzzy, 3, B_HEAD, 3, B_HEAD);

        // R2, as pre-registered: raise the cap so it cannot bind and re-run. The contraction is
        // BYTE-IDENTICAL on both sides of the cap axis, so it SURVIVES an unbinding cap and H2 is
        // refuted. The cap did bind at 200 on this corpus - see theCapIsActuallyReadAtTheInjectionPoint.
        assertThat(awareUnboundDefault.servedIds()).as("R2: unbinding the cap moves NOTHING")
                .isEqualTo(awareCapDefault.servedIds());
        assertThat(legacyUnboundDefault.servedIds()).isEqualTo(legacyCapDefault.servedIds());
        assertThat(legacyUnboundDefault.servedTotal())
                .as("R2: the contraction is still present with the cap unbound")
                .isGreaterThan(awareUnboundDefault.servedTotal());

        renderedSets.add(cellSet("H2", "H2-contract", "bm25MaxCandidates", "contract",
                List.of(legacyCapDefault, legacyCapFuzzy, legacyUnboundDefault, legacyUnboundFuzzy,
                        awareCapDefault, awareCapFuzzy, awareUnboundDefault, awareUnboundFuzzy),
                shapeVerdict("contract", legacyCapDefault, awareCapDefault)));
    }

    /**
     * FR-036's injection point, demonstrated rather than assumed. Without this, "the contraction
     * survives an unbinding cap" could equally mean "the cap argument was never read": every H2 cell
     * above is dominated by the relative cutoff, so the cap axis leaves no trace in those numbers.
     * Here the cutoff is neutralised so the pool size itself is observable, and the injected
     * {@code bm25MaxCandidates} moves {@code |L2|} from 200 to 225.
     *
     * <p><b>Why the SERVED list is asserted here and not in H2's 2×2 (final-review fold).</b> R2's
     * main leg - "raise the cap so it cannot bind and re-run; if the contraction survives, H2 is
     * refuted" - could not have come out any other way on corpus B, and that is a property of the
     * arithmetic rather than of the cap. {@code maxScore} at {@code LuceneArtifactSearch.java:1991-1994}
     * is the maximum over the RETURNED set, and a top-N-by-score truncation always returns the global
     * maximum, so the relative cutoff at {@code :2135} is the same number capped or uncapped;
     * truncating to the top 200 can then only discard documents ranked below every survivor.
     * Whenever fewer than 200 documents clear the cutoff - which is every H2 2×2 cell, where
     * identifier-aware {@code |L2| = |L3| = 3} - unbinding the cap PROVABLY cannot move the served
     * list. So the 2×2's "neither list moves" is not evidence about the cap.
     *
     * <p>This control is where the cap is observable at all, and it is therefore where the served
     * list has to be read back: with the cutoff neutralised, 225 documents clear it, the cap binds,
     * and {@code pageInfo.total} moves 200 → 225 together with {@code |L2|}. Asserting only
     * {@code candidatesTotal} would have left the production read model - the path that produces the
     * pinned oracle - unobserved wherever the cap actually bites.
     */
    @Test
    void theCapIsActuallyReadAtTheInjectionPointAndTheFixtureMatchSetExceeds200() {
        Cell bound = runCell("H2", IDENTIFIER_AWARE, B, "bm25MaxCandidates", SHIPPED_CAP,
                NEUTRALISED_MIN_SCORE, SHIPPED_CAP, true, "contract");
        Cell unbound = runCell("H2", IDENTIFIER_AWARE, B, "bm25MaxCandidates", UNBINDING_CAP,
                NEUTRALISED_MIN_SCORE, UNBINDING_CAP, true, "contract");

        assertThat(bound.candidatesTotal())
                .as("the shipped 200-candidate cap truncates the pool at LuceneArtifactSearch.java:1990, "
                        + "reached through the existing RetrievalControls argument at :1064 - nothing "
                        + "widened, no cap re-implemented (FR-036)")
                .isEqualTo(200);
        assertThat(unbound.candidatesTotal())
                .as("R2's outright leg, measured on THIS FIXTURE and on nothing else: the "
                        + "identifier-aware match set is 225 documents, ABOVE 200, so the cap genuinely "
                        + "bound in the cells above. This is a count in a corpus feature 366 built; it "
                        + "is not moat-09's count and may never be recorded as A7's verdict (FR-035).")
                .isEqualTo(225);
        assertThat(unbound.candidatesTotal()).isGreaterThan(SHIPPED_CAP);

        // The SERVED list, on the pinned oracle, where the cap binds. `pageInfo.total` moves with
        // `|L2|` - so `RetrievalService.searchArtifactsForAgent` carries `bm25MaxCandidates` all the
        // way through to the response, and a read-model path that swallowed it would fail HERE.
        assertThat(bound.servedTotal())
                .as("pageInfo.total (AgentSearchReadModel.java:1029) under the BOUND cap: the "
                        + "suppression drop branch is short-circuited at includeFuzzyMatches=true, so "
                        + "L3 == L2 and the served total is the truncated pool")
                .isEqualTo(200);
        assertThat(unbound.servedTotal())
                .as("pageInfo.total under the UNBOUND cap: the whole 225-document match set is served, "
                        + "so the cap moves the SERVED list and not merely the candidate pool")
                .isEqualTo(225);
        assertThat(bound.servedTotal()).isEqualTo(bound.candidatesTotal());
        assertThat(unbound.servedTotal()).isEqualTo(unbound.candidatesTotal());
        assertThat(unbound.servedIds())
                .as("the bound list is a SUBSET of the unbound one - the cap removes rows, it never "
                        + "substitutes them")
                .containsAll(bound.servedIds());
        assertThat(servedOnlyWhenUnbound(bound, unbound))
                .as("exactly the 25 documents the 200-cap truncated away")
                .hasSize(25);
    }

    /** The served ids present only once the cap is unbound. Published in `capInjectionControl`. */
    private static List<String> servedOnlyWhenUnbound(Cell bound, Cell unbound) {
        List<String> out = new ArrayList<>(unbound.servedIds());
        out.removeAll(bound.servedIds());
        return List.copyOf(out);
    }

    // ------------------------------------------------------------------
    // T060 / FR-012 - the negative control: the SAME index change, an EXPANSION
    // ------------------------------------------------------------------

    @Test
    void theNegativeControlExpandsUnderTheSameIndexChange() {
        Cell legacyShippedDefault = runCell("H1", LEGACY, C, "minScore", SHIPPED_MIN_SCORE,
                SHIPPED_MIN_SCORE, SHIPPED_CAP, false, "expand");
        Cell legacyShippedFuzzy = runCell("H1", LEGACY, C, "minScore", SHIPPED_MIN_SCORE,
                SHIPPED_MIN_SCORE, SHIPPED_CAP, true, "expand");
        Cell legacyNeutralDefault = runCell("H1", LEGACY, C, "minScore", NEUTRALISED_MIN_SCORE,
                NEUTRALISED_MIN_SCORE, SHIPPED_CAP, false, "expand");
        Cell legacyNeutralFuzzy = runCell("H1", LEGACY, C, "minScore", NEUTRALISED_MIN_SCORE,
                NEUTRALISED_MIN_SCORE, SHIPPED_CAP, true, "expand");
        Cell awareShippedDefault = runCell("H1", IDENTIFIER_AWARE, C, "minScore", SHIPPED_MIN_SCORE,
                SHIPPED_MIN_SCORE, SHIPPED_CAP, false, "expand");
        Cell awareShippedFuzzy = runCell("H1", IDENTIFIER_AWARE, C, "minScore", SHIPPED_MIN_SCORE,
                SHIPPED_MIN_SCORE, SHIPPED_CAP, true, "expand");
        Cell awareNeutralDefault = runCell("H1", IDENTIFIER_AWARE, C, "minScore",
                NEUTRALISED_MIN_SCORE, NEUTRALISED_MIN_SCORE, SHIPPED_CAP, false, "expand");
        Cell awareNeutralFuzzy = runCell("H1", IDENTIFIER_AWARE, C, "minScore", NEUTRALISED_MIN_SCORE,
                NEUTRALISED_MIN_SCORE, SHIPPED_CAP, true, "expand");

        assertCell(legacyShippedDefault, 2, C_TAIL, 2, C_TAIL);
        assertCell(legacyShippedFuzzy, 2, C_TAIL, 2, C_TAIL);
        assertCell(legacyNeutralDefault, 2, C_TAIL, 2, C_TAIL);
        assertCell(legacyNeutralFuzzy, 2, C_TAIL, 2, C_TAIL);
        assertCell(awareShippedDefault, 14, C_ALL, 14, C_ALL);
        assertCell(awareShippedFuzzy, 14, C_ALL, 14, C_ALL);
        assertCell(awareNeutralDefault, 14, C_ALL, 14, C_ALL);
        assertCell(awareNeutralFuzzy, 14, C_ALL, 14, C_ALL);

        assertThat(awareShippedDefault.servedTotal())
                .as("FR-012: the same index change, at the same shipped cutoff, EXPANDS 2 -> 14. M4's "
                        + "discriminating power is exercised here rather than asserted.")
                .isGreaterThan(legacyShippedDefault.servedTotal());

        // FR-040: a set carrying expectation "expand" records N/A and is never refused
        // shape-check-failed. Applying the contraction shape here would score M4's only exercise a
        // failure and delete the criterion.
        assertThat(shapeVerdict("expand", legacyShippedDefault, awareShippedDefault)).isEqualTo("N/A");

        renderedSets.add(cellSet("H1", "H1-negative-control-expand", "minScore", "expand",
                List.of(legacyShippedDefault, legacyShippedFuzzy, legacyNeutralDefault,
                        legacyNeutralFuzzy, awareShippedDefault, awareShippedFuzzy,
                        awareNeutralDefault, awareNeutralFuzzy),
                shapeVerdict("expand", legacyShippedDefault, awareShippedDefault)));
    }

    // ------------------------------------------------------------------
    // T061 - FR-018's shape check, exercised in BOTH directions on a contraction set
    // ------------------------------------------------------------------

    @Test
    void theShapeCheckPassesOnTheMeasuredContractionAndFailsWhenTheShapeIsInverted() {
        Cell legacy = runCell("H1", LEGACY, A, "minScore", SHIPPED_MIN_SCORE, SHIPPED_MIN_SCORE,
                SHIPPED_CAP, false, "contract");
        Cell aware = runCell("H1", IDENTIFIER_AWARE, A, "minScore", SHIPPED_MIN_SCORE,
                SHIPPED_MIN_SCORE, SHIPPED_CAP, false, "contract");

        assertThat(shapeVerdict("contract", legacy, aware))
                .as("the measured baseline reproduces the committed shape: legacy 11 > "
                        + "identifier-aware 3")
                .isEqualTo("PASS");
        // The same predicate, fed the SAME two measured cells with the arms swapped. A shape check that
        // cannot be made to say FAIL against real cells is a shape check that proves nothing (SC-008).
        assertThat(shapeVerdict("contract", aware, legacy))
                .as("inverted arms: identifier-aware 3 is NOT greater than legacy 11, so the shape "
                        + "check FAILS - and a FAIL on a contraction set is a hard NOT_EVALUABLE for "
                        + "that hypothesis, never a diagnosis of a different measurement (FR-018)")
                .isEqualTo("FAIL");
        assertThat(shapeVerdict("expand", aware, legacy))
                .as("the SAME inverted pair on an expand set records N/A, not FAIL (FR-040)")
                .isEqualTo("N/A");
    }

    // ------------------------------------------------------------------
    // T063 - A8: the only mode sensitivity on the path is THROUGH THE INPUT LIST
    // ------------------------------------------------------------------

    /**
     * A8's distinction, measured rather than argued. {@code Bm25SuppressionPolicy} is mode-independent
     * as a predicate ({@code Bm25SuppressionPolicy.java:35-46}, {@code :344-357}: it reads a row's
     * {@code name}/{@code qualifiedName} and the query's distinctive tokens, and no analyzer, mode or
     * index state reaches it) but not as a function of its input list, which the mode does change. The
     * falsifiable form: for every artifact id that reaches S3 in BOTH modes at the same controls, the
     * keep/drop decision must be IDENTICAL. A single id kept in one mode and dropped in the other would
     * refute A8 on the spot.
     */
    @Test
    void a8TheStagesAreModeSensitiveOnlyThroughTheirInputList() {
        Cell legacy = runCell("A8", LEGACY, A, "minScore", NEUTRALISED_MIN_SCORE,
                NEUTRALISED_MIN_SCORE, SHIPPED_CAP, false, "contract");
        Cell aware = runCell("A8", IDENTIFIER_AWARE, A, "minScore", NEUTRALISED_MIN_SCORE,
                NEUTRALISED_MIN_SCORE, SHIPPED_CAP, false, "contract");

        List<String> reachedBoth = new ArrayList<>(legacy.candidateIds());
        reachedBoth.retainAll(aware.candidateIds());
        assertThat(reachedBoth)
                .as("the two modes' pre-suppression lists overlap in the 15 legacy-matched rows, so the "
                        + "comparison below is non-vacuous")
                .hasSize(15)
                .containsExactlyInAnyOrderElementsOf(A_LEGACY_MATCHED);

        for (String id : reachedBoth) {
            assertThat(aware.servedIds().contains(id))
                    .as("A8: %s reaches S3 in both modes and must be kept-or-dropped identically", id)
                    .isEqualTo(legacy.servedIds().contains(id));
        }
        // And the difference between the two modes' outputs is EXACTLY the rows only one mode's input
        // carried - never a row the predicate judged differently.
        List<String> onlyAware = new ArrayList<>(aware.servedIds());
        onlyAware.removeAll(legacy.candidateIds());
        assertThat(onlyAware)
                .as("every identifier-aware-only survivor is a row legacy never put in front of S3")
                .containsExactlyInAnyOrderElementsOf(A_CAMEL);
    }

    // ------------------------------------------------------------------
    // The published record - rendered here, gated by the build
    // ------------------------------------------------------------------

    @Test
    void theCommittedReproductionRecordIsByteIdenticalToTheProductionDerivation() throws IOException {
        h1TwoByTwoContractsAtTheShippedCutoffAndStopsContractingWhenItIsNeutralised();
        h2TwoByTwoContractionSurvivesAnUnbindingCapSoR2Refutes();
        theNegativeControlExpandsUnderTheSameIndexChange();
        Cell boundPool = runCell("H2", IDENTIFIER_AWARE, B, "bm25MaxCandidates", SHIPPED_CAP,
                NEUTRALISED_MIN_SCORE, SHIPPED_CAP, true, "contract");
        Cell unboundPool = runCell("H2", IDENTIFIER_AWARE, B, "bm25MaxCandidates", UNBINDING_CAP,
                NEUTRALISED_MIN_SCORE, UNBINDING_CAP, true, "contract");

        String json = render(boundPool, unboundPool);
        Path out = Path.of("target", "366-reproduction.json");
        Files.createDirectories(out.getParent());
        Files.writeString(out, json);

        try (InputStream committed = getClass().getResourceAsStream("/fixtures/contraction-reproduction.json")) {
            assertThat(committed).as("the recorded reproduction fixture must exist on the test classpath").isNotNull();
            assertThat(committed.readAllBytes())
                    .as("the recorded reproduction must be byte-identical to the production derivation; "
                            + "inspect %s when intentionally updating it", out.toAbsolutePath())
                    .isEqualTo(json.getBytes(StandardCharsets.UTF_8));
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static List<String> difference(Cell cell) {
        List<String> out = new ArrayList<>(cell.candidateIds());
        out.removeAll(cell.servedIds());
        return out;
    }

    /**
     * FR-018 / FR-040. The shape check is a property of the CELL SET, computed from the two cells at
     * the SHIPPED knob value under the arms' recorded suppression posture, and stamped on every cell of
     * the set - which is the only reading under which M2's "disappears without it" is expressible at
     * all, and is how {@code docs/tests/test_366_rule.py} already encodes it.
     */
    private static String shapeVerdict(String expectation, Cell legacyBaseline, Cell awareBaseline) {
        if (!"contract".equals(expectation)) {
            return "N/A";
        }
        return legacyBaseline.servedTotal() > awareBaseline.servedTotal() ? "PASS" : "FAIL";
    }

    private Map<String, Object> cellSet(String hypothesis, String setId, String knob,
            String expectation, List<Cell> cells, String shape) {
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("hypothesis", hypothesis);
        set.put("setId", setId);
        set.put("expectation", expectation);
        set.put("axesVaried", List.of("mode", knob, "includeFuzzyMatches"));
        set.put("corpusFingerprint", cells.get(0).fingerprint());
        set.put("cells", cells);
        set.put("shapeCheck", shape);
        return set;
    }

    private static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String idArray(List<String> ids, String indent) {
        if (ids.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder("[\n");
        for (int i = 0; i < ids.size(); i++) {
            sb.append(indent).append("  ").append(quote(ids.get(i)));
            sb.append(i == ids.size() - 1 ? "\n" : ",\n");
        }
        sb.append(indent).append("]");
        return sb.toString();
    }

    private static String knobValueJson(Object value) {
        if (value instanceof Double d) {
            return String.valueOf(d);
        }
        return String.valueOf(value);
    }

    /**
     * The controls a call actually received, read off the {@link RetrievalControls} instance through
     * its own accessors. Deliberately NOT re-printed from the arguments {@code controls(..)} was
     * called with: those literals agree with themselves by construction, so a change to
     * {@code controls(..)} - or to a back-compat constructor's defaulting chain - would desynchronise
     * the published record from the object without any assertion noticing.
     */
    private static String controlsJson(RetrievalControls controls) {
        List<String> phases = controls.phaseFilter().stream().map(Enum::name).sorted().toList();
        return "{\"minScore\": " + controls.minScore()
                + ", \"maxResults\": " + controls.maxResults()
                + ", \"bm25MaxCandidates\": " + controls.bm25MaxCandidates()
                + ", \"includeFuzzyMatches\": " + controls.includeFuzzyMatches()
                + ", \"graphExpand\": " + controls.graphExpand()
                + ", \"implExpand\": " + controls.implExpand()
                + ", \"collapseMembers\": " + controls.collapseMembers()
                + ", \"recallFloor\": " + controls.recallFloor()
                + ", \"roleDemote\": " + controls.roleDemote()
                + ", \"phaseFilter\": " + idArray(phases, "")
                + ", \"minConfidence\": "
                + (controls.minConfidence() == null ? "null" : quote(controls.minConfidence().name()))
                + ", \"detailLevel\": " + quote(controls.detailLevel().name()) + "}";
    }

    private static String cellJson(Cell cell, String setExpectation, String setShape, String indent) {
        StringBuilder sb = new StringBuilder();
        String i2 = indent + "  ";
        sb.append(indent).append("{\n");
        sb.append(i2).append("\"hypothesis\": ").append(quote(cell.hypothesis())).append(",\n");
        sb.append(i2).append("\"mode\": ")
                .append(quote(LEGACY.equals(cell.mode()) ? "LEGACY" : "IDENTIFIER_AWARE")).append(",\n");
        sb.append(i2).append("\"knob\": {\"name\": ").append(quote(cell.knobName()))
                .append(", \"value\": ").append(knobValueJson(cell.knobValue())).append("},\n");
        sb.append(i2).append("\"corpusFingerprint\": ").append(quote(cell.fingerprint())).append(",\n");
        sb.append(i2).append("\"indexStamp\": {\"L2\": ").append(quote(cell.stamp()))
                .append(", \"L3\": ").append(quote(cell.stamp())).append("},\n");
        sb.append(i2).append("\"generation\": {\"L2\": ").append(quote(GENERATION))
                .append(", \"L3\": ").append(quote(GENERATION)).append("},\n");
        sb.append(i2).append("\"controls\": {\"L2\": ").append(cell.controlsAtL2())
                .append(", \"L3\": ").append(cell.controlsAtL3()).append("},\n");
        sb.append(i2).append("\"expectation\": ").append(quote(setExpectation)).append(",\n");
        sb.append(i2).append("\"axesVaried\": [\"mode\", ").append(quote(cell.knobName()))
                .append(", \"includeFuzzyMatches\"],\n");
        sb.append(i2).append("\"candidatesTotal\": ").append(cell.candidatesTotal()).append(",\n");
        sb.append(i2).append("\"candidateIds\": ").append(idArray(cell.candidateIds(), i2)).append(",\n");
        sb.append(i2).append("\"servedTotal\": ").append(cell.servedTotal()).append(",\n");
        sb.append(i2).append("\"servedIds\": ").append(idArray(cell.servedIds(), i2)).append(",\n");
        sb.append(i2).append("\"pageInfoTotal\": ").append(cell.pageInfoTotal()).append(",\n");
        sb.append(i2).append("\"totalSource\": ").append(quote(TOTAL_SOURCE)).append(",\n");
        sb.append(i2).append("\"suppression\": {\"includeFuzzyMatches\": ").append(cell.fuzzy())
                .append("},\n");
        sb.append(i2).append("\"shapeCheck\": ").append(quote(setShape)).append("\n");
        sb.append(indent).append("}");
        return sb.toString();
    }

    private String render(Cell boundPool, Cell unboundPool) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"schema\": \"er.366-reproduction/1\",\n");
        sb.append("  \"note\": \"T-C, feature 366 Phase 5. Rendered by "
                + "SavePatientContractionReproductionTest and asserted byte-identical to this file by "
                + "the build. Every number here is the production path's output at the pinned HEAD: L3 "
                + "is pageInfo.total from RetrievalService.searchArtifactsForAgent, L2 is the return of "
                + "LuceneArtifactSearch.searchCandidates, both from ONE searcher under ONE "
                + "RetrievalControls reference (FR-039). The corpora are 366-owned synthetic fixtures; "
                + "no number here is a measurement of moat-09 or of any 353/362 arm.\",\n");
        sb.append("  \"query\": ").append(quote(QUERY)).append(",\n");
        sb.append("  \"calibration\": \"The identifier under test appears in NO artifact name, NO "
                + "qualifiedName and NO searchableText - only in the analyzed weighted body "
                + "(SearchWeightedFields.BODY). The query is a SINGLE whitespace token, so the S11 "
                + "multi-token short-circuit (LuceneArtifactSearch.java:1051-1062) is unreachable. "
                + "Every cell asserts MatchPhase.BM25 on every row of both lists, so feature 066's "
                + "PROBE path and feature 314's searchableText pushdown are excluded by measurement "
                + "and not by argument (T054, FR-043(b)).\",\n");
        sb.append("  \"corpora\": {\n");
        sb.append("    \"A\": {\"fingerprint\": ").append(quote(fingerprint(A)))
                .append(", \"size\": ").append(A.size())
                .append(", \"composition\": \"3 head (body carries the compound), 8 supported tail, "
                        + "4 unsupported tail, 10 camel tail\", \"usedBy\": [\"H1-contract\"]},\n");
        sb.append("    \"B\": {\"fingerprint\": ").append(quote(fingerprint(B)))
                .append(", \"size\": ").append(B.size())
                .append(", \"composition\": \"3 head, 8 supported tail, 4 unsupported tail, 210 camel "
                        + "tail - sized so the identifier-aware match set exceeds the shipped 200 cap\","
                        + " \"usedBy\": [\"H2-contract\"]},\n");
        sb.append("    \"C\": {\"fingerprint\": ").append(quote(fingerprint(C)))
                .append(", \"size\": ").append(C.size())
                .append(", \"composition\": \"2 supported tail, 12 camel tail - no head row, so the "
                        + "added terms lift nobody and the same index change EXPANDS\", \"usedBy\": "
                        + "[\"H1-negative-control-expand\"]}\n");
        sb.append("  },\n");
        sb.append("  \"capInjectionControl\": {\n");
        sb.append("    \"purpose\": \"FR-036. Every H2 cell is dominated by the relative cutoff, so the "
                + "cap axis leaves no trace in those totals; without this control 'the contraction "
                + "survives an unbinding cap' would be indistinguishable from 'the cap argument was "
                + "never read'. Measured on corpus B, identifier-aware, minScore neutralised.\",\n");
        sb.append("    \"boundPoolSize\": ").append(boundPool.candidatesTotal()).append(",\n");
        sb.append("    \"unboundPoolSize\": ").append(unboundPool.candidatesTotal()).append(",\n");
        sb.append("    \"boundServedTotal\": ").append(boundPool.servedTotal()).append(",\n");
        sb.append("    \"unboundServedTotal\": ").append(unboundPool.servedTotal()).append(",\n");
        sb.append("    \"servedTotalSource\": ").append(quote(TOTAL_SOURCE)).append(",\n");
        sb.append("    \"servedIdsBoundSubsetOfUnbound\": ")
                .append(unboundPool.servedIds().containsAll(boundPool.servedIds())).append(",\n");
        sb.append("    \"servedOnlyWhenUnbound\": ")
                .append(idArray(servedOnlyWhenUnbound(boundPool, unboundPool), "    ")).append(",\n");
        sb.append("    \"whyTheServedListIsReadBackHere\": \"Final-review fold. R2's main leg could "
                + "not have fired on corpus B: maxScore (LuceneArtifactSearch.java:1991-1994) is the "
                + "max over the RETURNED set and a top-N truncation always returns the global maximum, "
                + "so the relative cutoff at :2135 is the same number capped or uncapped and "
                + "truncation can only discard documents ranked below every survivor. In every H2 2x2 "
                + "cell fewer than 200 documents clear the cutoff (identifier-aware |L2| = |L3| = 3), "
                + "so 'neither list moves' there is arithmetic, not evidence about the cap. THIS "
                + "control is the one place the cap is observable, so it is where pageInfo.total is "
                + "read back: 200 bound vs 225 unbound on the SERVED list, not only on the pool.\",\n");
        sb.append("    \"r2LegId\": \"R2b\",\n");
        sb.append("    \"r2LegStatement\": \"The identifier-aware match set for this FIXTURE is 225 "
                + "documents, above the shipped 200, so the cap bound in every H2 cell above. R2's "
                + "outright leg - an identifier-aware match count measured BELOW 200 - therefore does "
                + "NOT fire here.\",\n");
        sb.append("    \"whatThisIsNot\": \"This is a match count in a corpus feature 366 built. It is "
                + "not moat-09's count in either arm, and recording it as A7's verdict is refused "
                + "assumption-proxied:A7 (FR-035). A7 stays UNSETTLED.\"\n");
        sb.append("  },\n");
        sb.append("  \"cellSets\": [\n");
        for (int s = 0; s < renderedSets.size(); s++) {
            Map<String, Object> set = renderedSets.get(s);
            @SuppressWarnings("unchecked")
            List<Cell> cells = (List<Cell>) set.get("cells");
            String expectation = (String) set.get("expectation");
            String shape = (String) set.get("shapeCheck");
            sb.append("    {\n");
            sb.append("      \"hypothesis\": ").append(quote((String) set.get("hypothesis"))).append(",\n");
            sb.append("      \"setId\": ").append(quote((String) set.get("setId"))).append(",\n");
            sb.append("      \"expectation\": ").append(quote(expectation)).append(",\n");
            sb.append("      \"axesVaried\": [\"mode\", ")
                    .append(quote(cells.get(0).knobName())).append(", \"includeFuzzyMatches\"],\n");
            sb.append("      \"corpusFingerprint\": ").append(quote(cells.get(0).fingerprint()))
                    .append(",\n");
            sb.append("      \"shapeCheck\": ").append(quote(shape)).append(",\n");
            sb.append("      \"cells\": [\n");
            for (int i = 0; i < cells.size(); i++) {
                sb.append(cellJson(cells.get(i), expectation, shape, "        "));
                sb.append(i == cells.size() - 1 ? "\n" : ",\n");
            }
            sb.append("      ]\n");
            sb.append("    }");
            sb.append(s == renderedSets.size() - 1 ? "\n" : ",\n");
        }
        sb.append("  ]\n");
        sb.append("}\n");
        return sb.toString();
    }
}
