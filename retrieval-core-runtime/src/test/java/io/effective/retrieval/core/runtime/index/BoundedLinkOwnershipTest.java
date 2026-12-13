package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.IncrementalCapabilities;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.ResolutionKeyDeriver;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.skip.SkipCategory;
import io.effective.retrieval.core.runtime.index.receipts.ReceiptSet;
import io.effective.retrieval.core.runtime.index.receipts.ReceiptSummary;
import io.effective.retrieval.core.runtime.index.receipts.SkipReceiptSidecar;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 332 (ROADMAP #151) — bounded link-type ownership must be DECLARED, not inferred from what
 * an extractor happened to emit on one run.
 *
 * <p>The defect these fixtures pin was measured on ofbiz-framework: appending a comment to
 * {@code AccountingException.java} — a file whose bounded closure emits no {@code calls} link — took
 * the incremental path and produced an index with <b>zero</b> call edges, 83,282 gone, permanently,
 * with no diagnostic. Appending the same comment to a file that DOES contain a call left all 83,282
 * intact. Same corpus, same code; only the edited file's content differed.
 *
 * <p><b>Why these are fixtures and not corpus evidence.</b> Feature 331 established by counterexample
 * that a corpus-level oracle is a sample: a real defect passed 8/8 cells on three corpora and only
 * the unit suite caught it. The corpus captures for this feature corroborate; these tests are what
 * gate it.
 *
 * <p>No test here asserts the SHAPE of the fix — not that a method exists, not what a set is called.
 * Each asserts index output a wrong implementation silently changes.
 */
class BoundedLinkOwnershipTest {

    private static final String OWNED = "calls";
    private static final String CALLER = "src/Caller.java";
    private static final String LEAF = "src/Leaf.java";
    private static final String PROBE_CODE = "fixture.context_probe";
    private static final String EXTRA = "writes";

    /** Feature 533: whether {@link #declaring} also emits one pathless skip per pass. */
    private boolean pathlessSkip;

    @TempDir
    Path projectRoot;

    @BeforeEach
    void writeSources() throws IOException {
        Files.createDirectories(projectRoot.resolve("src"));
        Files.writeString(projectRoot.resolve(CALLER), "class Caller { void go() { new Leaf().run(); } }\n");
        Files.writeString(projectRoot.resolve(LEAF), "class Leaf { void run() { } }\n");
    }

    /**
     * TQ-004 + TQ-005(a): the primary regression, corpus-free.
     *
     * <p>A bounded extractor DECLARES the type it owns, then an incremental run bounds it to a
     * closure that emits <b>zero</b> links — the exact degenerate case. The cached link belonging to
     * a file OUTSIDE the closure must survive, and the resulting link set must equal the full
     * rebuild's.
     *
     * <p>Before the fix this fails: with ownership inferred from the run's own output, an empty
     * emission produced an empty ownership set and every cached link was discarded.
     */
    @Test
    void aBoundedRunWhoseClosureEmitsNothingKeepsTheCachedLinksItDeclaredOwnershipOf() throws IOException {
        IndexingCoordinator coordinator = coordinator(declaring(Set.of(OWNED)));

        IndexingManifest full = coordinator.index(projectRoot);
        assertThat(full.linkTypeCounts()).containsEntry(OWNED, 1);

        // Edit the LEAF — it owns no links, so the bounded closure emits nothing.
        Files.writeString(projectRoot.resolve(LEAF), "class Leaf { void run() { } }\n// touched\n");
        IndexingManifest incremental = coordinator.index(projectRoot);

        assertThat(incremental.linkTypeCounts())
                .as("the caller's cached `calls` link must survive an edit to an unrelated leaf file")
                .containsEntry(OWNED, 1);
        assertThat(incremental.linkCount()).isEqualTo(full.linkCount());
        // Negative control: emitting NOTHING is not a declaration violation. A guard that fired here
        // would be reporting the healthy case and would soon be ignored.
        assertThat(codes(incremental)).doesNotContain("index.bounded_relink_link_loss");
    }

    /**
     * SC-005 / FR-004: opting into bounding without declaring anything must not be able to cost
     * links. The extractor is bounded-SAFE but declares nothing, so it must NOT be bounded — it keeps
     * re-link-all, and the core says so under a named code.
     */
    @Test
    void aBoundedSafeExtractorThatDeclaresNothingIsNotBoundedAndSaysSo() throws IOException {
        IndexingCoordinator coordinator = coordinator(declaring(Set.of()));

        IndexingManifest full = coordinator.index(projectRoot);
        Files.writeString(projectRoot.resolve(LEAF), "class Leaf { void run() { } }\n// touched\n");
        IndexingManifest incremental = coordinator.index(projectRoot);

        assertThat(incremental.linkTypeCounts())
                .as("re-link-all is slower and CORRECT; the links must be intact")
                .containsEntry(OWNED, 1);
        assertThat(incremental.linkCount()).isEqualTo(full.linkCount());
        assertThat(codes(incremental))
                .as("the fallback must be announced, not silent")
                .contains("index.bounded_relink_ownership_undeclared");
        // The pre-existing generic diagnostic ASSERTS a cause — "closure-unsafe resolver lane
        // active" — which is not why bounding was skipped here. Publishing both would publish a
        // false statement alongside a true one.
        assertThat(codes(incremental))
                .as("a specific reason was reported, so the cause-asserting generic one must not fire")
                .doesNotContain("index.bounded_relink_disabled");
    }

    /**
     * SC-007 / FR-011: the declared set is the single source of truth. A type left over in the
     * cache's accumulated {@code boundedLinkTypes} header that the extractor no longer declares must
     * not widen the reload and re-emit a link the run already produced.
     */
    @Test
    void aStaleCachedOwnershipTypeCannotProduceDuplicateLinks() throws IOException {
        IndexingCoordinator coordinator = coordinator(declaring(Set.of(OWNED)));

        // Two runs to actually POPULATE the header: nothing is bounded on a full rebuild, so
        // `boundedLinkTypes` is written empty there. Only a bounded incremental accumulates it.
        coordinator.index(projectRoot);
        // Seed via the CALLER: only a bounded run whose closure actually EMITS accumulates the
        // header. Editing the leaf emits nothing — that is the defect, not a seeding mechanism.
        Files.writeString(projectRoot.resolve(CALLER),
                "class Caller { void go() { new Leaf().run(); } }\n// once\n");
        coordinator.index(projectRoot);

        // The setup is asserted, not assumed. Without a genuinely stale entry in the header this
        // test would pass against a filter that DOES consult it, proving nothing — the diff gate
        // caught exactly that in the first version of this test.
        List<String> staleHeader = FileFactCache.load(projectRoot.resolve(".effective-retrieval"))
                .orElseThrow().boundedLinkTypes();
        assertThat(staleHeader)
                .as("the cache header must really carry the type, or this fixture gates nothing")
                .contains(OWNED);

        Files.writeString(projectRoot.resolve(LEAF), "class Leaf { void run() { } }\n// twice\n");
        IndexingManifest incremental = coordinator.index(projectRoot);

        // One link, not two: the declaration is the single source of truth (FR-011), so the header's
        // copy of the same type cannot make the reload double-source what the closure re-emitted.
        assertThat(incremental.linkTypeCounts()).containsEntry(OWNED, 1);
        assertThat(codes(incremental)).doesNotContain("index.bounded_relink_link_loss");
    }

    /**
     * The other half of FR-011: an extractor that declares nothing is unbounded even when the cache
     * header still carries a type from an earlier run — the header cannot rescue an empty
     * declaration into a bounded pass.
     *
     * <p><b>Honest limit, established by a sabotage that did NOT bite.</b> Re-unioning the header
     * into the emptiness check
     * ({@code !(declaredOwnedTypes.isEmpty() && cachedBoundedLinkTypes.isEmpty())}) leaves all six
     * tests in this class GREEN. So this test does <em>not</em> gate that particular regression, and
     * no test here does; the claim was removed rather than left standing. What it does pin is that
     * an empty declaration produces the FR-004 fallback and intact links on a workspace whose header
     * is genuinely non-empty — the seeding is asserted, not assumed.
     */
    @Test
    void aHeaderTypeTheExtractorNoLongerDeclaresIsNotReloadedFromTheHeader() throws IOException {
        IndexingCoordinator seeding = coordinator(declaring(Set.of(OWNED)));
        seeding.index(projectRoot);
        Files.writeString(projectRoot.resolve(CALLER),
                "class Caller { void go() { new Leaf().run(); } }\n// once\n");
        seeding.index(projectRoot);
        assertThat(FileFactCache.load(projectRoot.resolve(".effective-retrieval"))
                .orElseThrow().boundedLinkTypes()).contains(OWNED);

        // Same workspace, an extractor that now declares NOTHING: FR-004 unbounds it, so re-link-all
        // rebuilds every link from source. The header's stale `calls` entry must play no part.
        IndexingCoordinator narrowed = coordinator(declaring(Set.of()));
        Files.writeString(projectRoot.resolve(LEAF), "class Leaf { void run() { } }\n// twice\n");
        IndexingManifest incremental = narrowed.index(projectRoot);

        assertThat(incremental.linkTypeCounts()).containsEntry(OWNED, 1);
        assertThat(codes(incremental)).contains("index.bounded_relink_ownership_undeclared");
    }

    /**
     * TQ-005(b) / FR-005: DECLARATION COVERAGE. An extractor that emits a type it did not declare is
     * an extractor whose non-closure cached links of that type are being dropped. The run must say so
     * at ERROR, abandon bounding, and re-link everything — leaving the links intact.
     *
     * <p>The negative control is in {@link #aBoundedRunWhoseClosureEmitsNothingKeepsTheCachedLinksItDeclaredOwnershipOf}
     * and the other fixtures: emitting only declared types (including emitting nothing at all) must
     * leave this diagnostic ABSENT, which is asserted here too so the guard is shown to discriminate.
     */
    @Test
    void anExtractorEmittingAnUndeclaredTypeIsReportedAndFallsBackToRelinkAll() throws IOException {
        // Declares "declares" but emits "calls" from inside the closure — the declaration is
        // narrower than what the extractor actually produces.
        IndexingCoordinator coordinator = coordinator(declaring(Set.of("declares"), true));

        IndexingManifest full = coordinator.index(projectRoot);
        Files.writeString(projectRoot.resolve(LEAF), "class Leaf { void run() { } }\n// touched\n");
        IndexingManifest incremental = coordinator.index(projectRoot);

        assertThat(codes(incremental)).contains("index.bounded_relink_link_loss");
        Diagnostic loss = incremental.diagnostics().stream()
                .filter(d -> d.code().equals("index.bounded_relink_link_loss")).findFirst().orElseThrow();
        assertThat(loss.severity()).isEqualTo(DiagnosticSeverity.ERROR);
        assertThat(loss.details()).containsEntry("pluginId", "owner");
        assertThat(loss.details()).containsEntry("undeclaredLinkTypes", List.of(OWNED));
        // Both sets, not just the offending one: a reader fixing this needs to see what WAS declared.
        assertThat(loss.details()).containsEntry("declaredLinkTypes", List.of("declares"));
        assertThat(incremental.linkTypeCounts())
                .as("bounding was abandoned, so re-link-all must leave every link intact")
                .containsEntry(OWNED, 2);
        assertThat(codes(incremental))
                .as("FR-005 reported the real reason; the cause-asserting generic one must not fire")
                .doesNotContain("index.bounded_relink_disabled");
        assertThat(incremental.linkCount()).isEqualTo(full.linkCount());
    }

    /**
     * Feature 533, from its final review: the abandoned bounded pass's pathless skip must not be counted on top of
     * the re-run's. Same conjunction as T016's: the remedy must have run, or "counted once" gates nothing.
     */
    @Test
    void theAbandonedPassesPathlessSkipIsNotCountedTwiceInTheReceipts() throws IOException {
        pathlessSkip = true;
        IndexingCoordinator coordinator = coordinator(declaring(Set.of("declares"), true));

        coordinator.index(projectRoot);
        Files.writeString(projectRoot.resolve(LEAF), "class Leaf { void run() { } }\n// touched\n");
        IndexingManifest incremental = coordinator.index(projectRoot);

        assertThat(codes(incremental)).as("the remedy ran").contains("index.bounded_relink_link_loss");
        ReceiptSummary summary = incremental.coverageCensus().receiptSummary();
        ReceiptSet set = SkipReceiptSidecar.read(IndexingCoordinator.workspacePath(projectRoot),
                summary.sidecarSha256()).orElseThrow();
        Map<SkipCategory, Long> once = Map.of(SkipCategory.PARSE_FAILED, 1L);
        assertThat(set.unattributedByPlugin()).isEqualTo(Map.of("owner", once));
        assertThat(set.linkUnattributedByPlugin()).isEqualTo(Map.of("owner", once));
    }

    /**
     * T016 — the remedy re-runs the extractor with a FRESH {@link LinkContext}. Reusing the abandoned
     * bounded one would double-count its diagnostics, summaries and consulted resolution keys.
     *
     * <p><b>The assertion is a CONJUNCTION on purpose.</b> "Nothing is double-counted" is trivially
     * true whenever the remedy never runs, so a bare no-double-count check would have passed before
     * the remedy existed and gated nothing. Requiring the ERROR to have fired first ties it to a state
     * only the remedy can produce.
     */
    @Test
    void theRemedyReRunsWithAFreshContextSoNothingIsCountedTwice() throws IOException {
        IndexingCoordinator coordinator = coordinator(declaring(Set.of("declares"), true));

        coordinator.index(projectRoot);
        Files.writeString(projectRoot.resolve(LEAF), "class Leaf { void run() { } }\n// touched\n");
        IndexingManifest incremental = coordinator.index(projectRoot);

        assertThat(codes(incremental))
                .as("the conjunction's first half: the remedy must actually have run")
                .contains("index.bounded_relink_link_loss");
        assertThat(codes(incremental).stream().filter("index.bounded_relink_link_loss"::equals).count())
                .as("one abandon, one report — not one per extraction pass")
                .isEqualTo(1);
        // THE assertion that actually detects a reused context. The abandoned bounded pass emitted this
        // probe into its own context; a remedy that reuses that context — even one that REPLACES rather
        // than appends the links — carries both copies into the run's diagnostics.
        assertThat(codes(incremental).stream().filter(PROBE_CODE::equals).count())
                .as("the abandoned pass's context-scoped diagnostics must be discarded with its links")
                .isEqualTo(1);
        assertThat(incremental.linkTypeCounts())
                .as("the re-run's links REPLACE the abandoned pass's; appending would double the leaf link")
                .containsEntry(OWNED, 2);
    }

    /**
     * I1, from the final review: a bounded extractor that THROWS must not make the generic
     * `bounded_relink_disabled` diagnostic fire. It asserts a cause — "closure-unsafe resolver lane
     * active" — which is false here, and on master this diagnostic did not fire on this path at all.
     */
    @Test
    void aBoundedExtractorThatThrowsDoesNotPublishAFalseCauseForDisabledBounding() throws IOException {
        IndexingCoordinator coordinator = coordinator(throwingOnSecondRun(Set.of(OWNED)));

        coordinator.index(projectRoot);
        Files.writeString(projectRoot.resolve(LEAF), "class Leaf { void run() { } }\n// touched\n");
        IndexingManifest incremental = coordinator.index(projectRoot);

        assertThat(codes(incremental))
                .as("the extractor failure is reported on its own terms")
                .contains("index.extractor_failed");
        assertThat(codes(incremental))
                .as("but not with a fabricated cause for why bounding did not happen")
                .doesNotContain("index.bounded_relink_disabled");
    }

    /** A bounded-safe extractor declaring {@code declared} that throws on any bounded pass. */
    private LinkExtractor throwingOnSecondRun(Set<String> declared) {
        LinkExtractor delegate = declaring(declared);
        return new LinkExtractor() {
            @Override
            public boolean boundedRelinkSafe(LinkContext context) {
                return true;
            }

            @Override
            public Set<String> boundedOwnedLinkTypes(LinkContext context) {
                return declared;
            }

            @Override
            public List<Link> extract(LinkContext context) {
                if (!context.accepts(CALLER)) {
                    // Only the bounded pass excludes the caller — throw exactly there.
                    throw new IllegalStateException("fixture: bounded pass fails");
                }
                return delegate.extract(context);
            }
        };
    }

    /**
     * Two extractors on one plugin: a bounded one whose declaration SHRANK from {@code {calls,
     * writes}} to {@code {calls}} (leaving {@code writes} stale in the cache header), and an unbounded
     * one that re-emits {@code writes} for every file each run. Pins that the narrowed declaration
     * governs the reload and the run stays at one link per file per type.
     *
     * <p><b>This is the SC-007 gate, and it is sabotage-verified:</b> unioning the header into the
     * reload filter ({@code declaredOwnedTypes ∪ cachedBoundedLinkTypes}) fails this test with
     * {@code writes=4} against the expected 2.
     *
     * <p>It did not bite until the fixture's {@code ArtifactExtractor} was made to respect the file
     * selector. Returning both artifacts unconditionally duplicated the unchanged file's artifact in
     * the pre-dedup union, which inflated its resolution-key count, which marked the key affected on
     * the next run, which pulled every emitter into the closure — leaving no non-closure files for any
     * reload filter to act on. See evidence/sabotage.md S4/S7.
     */
    @Test
    void aHeaderWidenedFilterWouldDuplicateASecondExtractorsLinksAndDoesNot() throws IOException {
        // Seed: the bounded extractor declares BOTH types and emits both, so a bounded run accumulates
        // both into the cache header.
        IndexingCoordinator seeding = coordinator(List.of(
                declaringEmittingFromCaller(Set.of(OWNED, EXTRA), Set.of(OWNED, EXTRA)),
                unboundedEmitter(EXTRA)));
        seeding.index(projectRoot);
        Files.writeString(projectRoot.resolve(CALLER),
                "class Caller { void go() { new Leaf().run(); } }\n// once\n");
        seeding.index(projectRoot);
        assertThat(FileFactCache.load(projectRoot.resolve(".effective-retrieval"))
                .orElseThrow().boundedLinkTypes())
                .as("both types must really be in the header, or the widening has nothing to widen with")
                .contains(OWNED, EXTRA);

        // Narrow: the bounded extractor now declares and emits ONLY `calls`. `writes` is left in the
        // header — stale — while the unbounded extractor keeps emitting it for every file.
        IndexingCoordinator narrowed = coordinator(List.of(
                declaringEmittingFromCaller(Set.of(OWNED), Set.of(OWNED)),
                unboundedEmitter(EXTRA)));
        Files.writeString(projectRoot.resolve(LEAF), "class Leaf { void run() { } }\n// twice\n");
        IndexingManifest incremental = narrowed.index(projectRoot);

        assertThat(incremental.linkTypeCounts())
                .as("two `writes`, one per file, from the unbounded extractor alone — a header-unioned "
                        + "filter would reload the non-closure copy on top and make it three")
                .containsEntry(EXTRA, 2);
        assertThat(incremental.linkTypeCounts()).containsEntry(OWNED, 1);
    }

    /** A bounded-safe extractor declaring {@code declared} and emitting {@code emitted} from CALLER. */
    private LinkExtractor declaringEmittingFromCaller(Set<String> declared, Set<String> emitted) {
        return new LinkExtractor() {
            @Override
            public boolean boundedRelinkSafe(LinkContext context) {
                return true;
            }

            @Override
            public Set<String> boundedOwnedLinkTypes(LinkContext context) {
                return declared;
            }

            @Override
            public List<Link> extract(LinkContext context) {
                List<Link> links = new ArrayList<>();
                if (context.accepts(CALLER)) {
                    context.recordResolutionKeys(CALLER, Set.of("type:Leaf"));
                    for (String type : emitted) {
                        links.add(new Link("Caller:" + type + ":Leaf", "java.class:Caller",
                                "java.class:Leaf", type, Confidence.EXACT, "fixture", Map.of(), "owner",
                                "g", List.of(evidence(CALLER, "Caller"))));
                    }
                }
                if (context.accepts(LEAF)) {
                    context.recordResolutionKeys(LEAF, Set.of("type:Leaf"));
                }
                return links;
            }
        };
    }

    /** A second extractor of the SAME plugin that is never bounded and emits {@code type} per file. */
    private LinkExtractor unboundedEmitter(String type) {
        return context -> {
            List<Link> links = new ArrayList<>();
            for (String file : List.of(CALLER, LEAF)) {
                if (context.accepts(file)) {
                    links.add(new Link(file + ":" + type, "java.class:"
                            + (file.equals(CALLER) ? "Caller" : "Leaf"), "db.table:T", type,
                            Confidence.EXACT, "fixture", Map.of(), "owner", "g",
                            List.of(evidence(file, "x"))));
                }
            }
            return links;
        };
    }

    private static List<String> codes(IndexingManifest manifest) {
        return manifest.diagnostics().stream().map(d -> d.code()).toList();
    }

    /**
     * A bounded-relink-safe extractor declaring {@code declared} as the types it owns.
     *
     * <p>{@code emitFromLeaf} decides whether the extractor emits anything for the file the tests
     * edit. It matters: with it {@code false} a closure over the leaf emits NOTHING, which is the
     * degenerate ownership case; with it {@code true} the closure emits a link, which is what lets a
     * narrow declaration be caught by FR-005. A single extractor cannot exercise both — the
     * declaration-coverage guard needs an emission to inspect.
     */
    private LinkExtractor declaring(Set<String> declared) {
        return declaring(declared, false);
    }

    private LinkExtractor declaring(Set<String> declared, boolean emitFromLeaf) {
        return new LinkExtractor() {
            @Override
            public boolean boundedRelinkSafe(LinkContext context) {
                return true;
            }

            @Override
            public Set<String> boundedOwnedLinkTypes(LinkContext context) {
                return declared;
            }

            @Override
            public List<Link> extract(LinkContext context) {
                // Emitted through the CONTEXT, not straight into the run's global list. This is what
                // makes a reused context observable: the FR-005 ERROR itself goes to globalDiagnostics
                // directly, so its multiplicity is 1 whether the context is fresh or not, and the
                // consulted-key map is a TreeSet union and therefore idempotent. Without a
                // context-scoped diagnostic there is nothing in the run's output that a REPLACE-style
                // context reuse would double.
                context.emit(new Diagnostic(PROBE_CODE, DiagnosticSeverity.INFO, "fixture probe",
                        List.of(), null, List.of(), "none", "g", "fixture", Map.of()));
                if (pathlessSkip) { // Feature 533: a skip with no path, counted as unattributed
                    context.emit(new Diagnostic("fixture.parse_failure", DiagnosticSeverity.WARN, "fixture skip",
                            List.of(), null, List.of(), "none", "g", "fixture", Map.of()));
                }
                List<Link> links = new ArrayList<>();
                // The CALLER owns the link. When the closure excludes it, this emits nothing at all —
                // which is precisely the degenerate case: zero emissions must not mean zero ownership.
                if (context.accepts(CALLER)) {
                    context.recordResolutionKeys(CALLER, Set.of("type:Leaf"));
                    links.add(new Link("Caller:calls:Leaf", "java.class:Caller", "java.class:Leaf",
                            OWNED, Confidence.EXACT, "fixture", Map.of(), "owner", "g",
                            List.of(evidence(CALLER, "Caller"))));
                }
                if (context.accepts(LEAF)) {
                    context.recordResolutionKeys(LEAF, Set.of("type:Leaf"));
                    if (emitFromLeaf) {
                        links.add(new Link("Leaf:calls:Caller", "java.class:Leaf", "java.class:Caller",
                                OWNED, Confidence.EXACT, "fixture", Map.of(), "owner", "g",
                                List.of(evidence(LEAF, "Leaf"))));
                    }
                }
                return links;
            }
        };
    }

    private IndexingCoordinator coordinator(LinkExtractor linkExtractor) {
        return coordinator(List.of(linkExtractor));
    }

    private IndexingCoordinator coordinator(List<LinkExtractor> linkExtractors) {
        // MUST respect the selector. Returning both artifacts unconditionally puts the unchanged
        // file's artifact into the pre-dedup union TWICE on a bounded run (fresh + cache reload);
        // writeFactCache persists both, and the NEXT run then sees priorCount=2 vs freshCount=1 for
        // that file's resolution key, marks it affected, and the closure swallows every emitter of
        // it. With no non-closure files left, no reload filter — widened or not — can change
        // anything, which is exactly why sabotages S4 and S7 did not bite until this was fixed.
        ArtifactExtractor artifacts = (root, context) -> Stream.of(
                        artifact("java.class:Caller", "Caller", CALLER),
                        artifact("java.class:Leaf", "Leaf", LEAF))
                .filter(a -> context.accepts(a.evidence().get(0).sourcePath()))
                .toList();
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(new RetrievalPlugin() {
                    @Override
                    public PluginDescriptor descriptor() {
                        return new PluginDescriptor("owner", "0.1.0", List.of(), List.of(), List.of(),
                                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                                List.of(), List.of(),
                                List.of(IncrementalCapabilities.PER_FILE_SAFE), List.of());
                    }

                    @Override
                    public List<ArtifactExtractor> artifactExtractors() {
                        return List.of(artifacts);
                    }

                    @Override
                    public List<LinkExtractor> linkExtractors() {
                        return linkExtractors;
                    }

                    @Override
                    public Optional<ResolutionKeyDeriver> resolutionKeyDeriver() {
                        return Optional.of(artifact -> Set.of("type:" + artifact.name()));
                    }
                }));
    }

    private static Evidence evidence(String path, String name) {
        return new Evidence("owner", path, 1, 1, name, "fixture", Confidence.EXACT);
    }

    private static Artifact artifact(String id, String name, String path) {
        return new Artifact(id, "java.class", "m", name, name, "summary " + name, "search " + name,
                path + ":L1-L1", Map.of(), "owner", "g", List.of(evidence(path, name)));
    }
}
