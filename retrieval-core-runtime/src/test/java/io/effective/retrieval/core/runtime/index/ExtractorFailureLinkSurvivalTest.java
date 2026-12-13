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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 333 (ROADMAP #152) — a link extractor that THROWS must not destroy that producer's cached
 * links.
 *
 * <p><b>The defect these fixtures pin was measured before a line of this feature was specified</b>
 * ({@code evidence/premise-measurement.md}). One incremental run whose bounded link extractor threw
 * left the index at {@code linkCount=0} and rewrote every file's cached links empty — and the two
 * following <em>healthy</em> runs stayed at zero, because the bounded lane reloads non-closure links
 * from the cache the failing run had just emptied. Only {@code index --force} recovered. The failure
 * was announced once, at WARN, on the run that caused it; every run after it looked clean.
 *
 * <p><b>Why a new class rather than methods on {@link BoundedLinkOwnershipTest}.</b> That class'
 * helpers are private instance methods, so reuse means editing it — and it is feature 332's
 * sabotage-verified gate. Its scaffolding is copied here deliberately (research D6).
 *
 * <p><b>The one thing copied that is NOT boilerplate:</b> the {@link ArtifactExtractor} below filters
 * on {@code context.accepts(...)}. A fixture that ignores the file selector duplicates the unchanged
 * file's artifact in the pre-dedup union, inflates its resolution-key count, marks the key affected on
 * the next run, and pulls every emitter into the closure — leaving <b>no non-closure files at all</b>,
 * at which point no reinstatement rule is observable and every fixture here would pass for the wrong
 * reason. Two of feature 332's sabotages silently proved nothing until exactly this was fixed.
 *
 * <p>No test asserts the SHAPE of the fix. Each asserts index output, cache contents, or manifest
 * state that a wrong implementation silently changes.
 */
class ExtractorFailureLinkSurvivalTest {

    private static final String OWNED = "calls";
    private static final String OWNED_A = "owned_a";
    private static final String OWNED_B = "owned_b";
    private static final String CALLER = "src/Caller.java";
    private static final String LEAF = "src/Leaf.java";
    private static final String PLUGIN = "owner";
    private static final String FAILED = "index.extractor_failed";
    private static final String WORKSPACE = ".effective-retrieval";

    @TempDir
    Path projectRoot;

    /** Flips the first extractor from healthy to throwing between runs. */
    private final AtomicBoolean failing = new AtomicBoolean();

    @BeforeEach
    void writeSources() throws IOException {
        Files.createDirectories(projectRoot.resolve("src"));
        Files.writeString(projectRoot.resolve(CALLER), "class Caller { void go() { new Leaf().run(); } }\n");
        Files.writeString(projectRoot.resolve(LEAF), "class Leaf { void run() { } }\n");
    }

    /**
     * TQ-007(a) / SC-001 / SC-003 / SC-005 — the primary regression, corpus-free.
     *
     * <p>The measured recipe: healthy full index, then an incremental that edits the file owning NO
     * link (so the bounded closure emits nothing) while the extractor throws, then two further healthy
     * incrementals. Pre-fix all three runs read {@code linkCount=0}, permanently.
     *
     * <p>SC-005's discrimination lives here: the assertion pair is
     * {@code (published linkCount, Caller rawLinks size) = (1, 1)}. A skip-the-cache-write remedy
     * yields {@code (0, 1)} and today's wipe yields {@code (0, 0)}, so neither can pass by accident.
     */
    @Test
    void aThrowingBoundedExtractorKeepsItsCachedLinksInTheIndexAndTheCacheForever() throws IOException {
        IndexingCoordinator coordinator = coordinator(List.of(boundedExtractor(Set.of(OWNED), OWNED)));

        IndexingManifest full = coordinator.index(projectRoot);
        assertThat(full.linkTypeCounts()).containsEntry(OWNED, 1);
        assertThat(full.linkCount()).isEqualTo(1);

        failing.set(true);
        touch(LEAF, "// throwing run");
        IndexingManifest thrown = coordinator.index(projectRoot);

        assertThat(thrown.linkCount())
                .as("the run that threw must publish the last-known-good link, not an empty graph")
                .isEqualTo(full.linkCount());
        assertThat(thrown.linkTypeCounts()).containsEntry(OWNED, 1);
        assertThat(cachedLinkCount(CALLER))
                .as("SC-005: published=1 AND cached=1 — skip-write would leave (0, 1), the wipe (0, 0)")
                .isEqualTo(1);
        assertThat(severities(thrown, FAILED)).containsExactly(DiagnosticSeverity.ERROR);

        Diagnostic failure = diagnostics(thrown, FAILED).getFirst();
        assertThat(failure.details()).containsEntry("pluginId", PLUGIN);
        assertThat(failure.details()).containsEntry("declaredLinkTypes", List.of(OWNED));
        assertThat(failure.details()).containsEntry("reinstatedLinkCount", 1);

        failing.set(false);
        touch(LEAF, "// healthy run one");
        IndexingManifest healthyOne = coordinator.index(projectRoot);
        touch(LEAF, "// healthy run two");
        IndexingManifest healthyTwo = coordinator.index(projectRoot);

        assertThat(healthyOne.linkCount())
                .as("recovery must not require index --force")
                .isEqualTo(full.linkCount());
        assertThat(healthyTwo.linkCount()).isEqualTo(full.linkCount());
        assertThat(healthyOne.linkTypeCounts()).containsEntry(OWNED, 1);
        assertThat(healthyTwo.linkTypeCounts()).containsEntry(OWNED, 1);
        assertThat(codes(healthyOne)).doesNotContain(FAILED);
        assertThat(codes(healthyTwo)).doesNotContain(FAILED);
    }

    /**
     * TQ-007(h) / SC-005a / FR-005 — the all-files gate, and the ONLY one.
     *
     * <p>Every other fixture edits {@link #LEAF}, so the surviving link's source file is always
     * OUTSIDE the closure. An implementation that reinstates only non-closure files — by reusing
     * {@code reloadNonClosureBoundedLinks} or by repeating its closure {@code continue} — passes all of
     * them with FR-005 fully violated. This one edits the file that OWNS the link, putting it inside
     * the closure, so a non-closure-only reinstatement yields zero here.
     *
     * <p>Why FR-005 insists on this rather than accepting the narrower rule: a file edited in run N is
     * normally outside run N+1's closure, so it is never re-parsed, its links are never re-derived, and
     * the loss for that file is permanent. Narrowing the wipe is not closing it.
     */
    @Test
    void aThrowingRunKeepsCachedLinksForTheEditedFileThatOwnsThem() throws IOException {
        IndexingCoordinator coordinator = coordinator(List.of(boundedExtractor(Set.of(OWNED), OWNED)));

        IndexingManifest full = coordinator.index(projectRoot);
        assertThat(full.linkTypeCounts()).containsEntry(OWNED, 1);

        failing.set(true);
        touch(CALLER, "// throwing run edits the OWNER of the link");
        IndexingManifest thrown = coordinator.index(projectRoot);

        assertThat(thrown.linkTypeCounts())
                .as("the edited file's own cached links must survive; it will not be re-parsed again")
                .containsEntry(OWNED, 1);
        assertThat(thrown.linkCount()).isEqualTo(full.linkCount());
        assertThat(cachedLinks(CALLER))
                .as("exact triple, not merely a count")
                .extracting(link -> link.sourceId() + "|" + link.type() + "|" + link.targetId())
                .containsExactly("java.class:Caller|" + OWNED + "|java.class:Leaf");

        failing.set(false);
        touch(LEAF, "// healthy run one");
        assertThat(coordinator.index(projectRoot).linkCount()).isEqualTo(full.linkCount());
        touch(LEAF, "// healthy run two");
        assertThat(coordinator.index(projectRoot).linkCount()).isEqualTo(full.linkCount());
    }

    /**
     * TQ-007(d) / FR-011 — the cache is still WRITTEN on a throwing run, with its other fields intact.
     *
     * <p>This is why "skip the cache write" was rejected rather than merely disliked: the feature-173
     * snapshot-reuse and clustering-reuse signatures would be left describing a snapshot that WAS
     * rewritten. The assertion names fields and compares exact values — a non-null or non-empty check
     * would false-green a partial write (TQ-004).
     *
     * <p><b>The content-hash assertion is the one that actually bites, and it was added because the
     * others did not.</b> A sabotage that skipped {@code writeFactCache} on a throwing run left this
     * test GREEN: the PRIOR run's cache satisfies every field-shaped assertion — the fingerprint keyset
     * and the snapshot signature are identical run to run on this fixture — and once the run's links
     * are repaired, even the SC-005 pair {@code (published linkCount, cached rawLinks) = (1, 1)} holds
     * against a stale cache. The only thing a skipped write cannot fake is state that CHANGED this run:
     * the edited file's content hash. Recorded in {@code evidence/sabotage.md}; the earlier form of
     * this test gated nothing.
     */
    @Test
    void aThrowingRunStillWritesTheRestOfTheFactCache() throws IOException {
        IndexingCoordinator coordinator = coordinator(List.of(boundedExtractor(Set.of(OWNED), OWNED)));

        coordinator.index(projectRoot);
        failing.set(true);
        touch(LEAF, "// throwing run");
        coordinator.index(projectRoot);

        FileFactCache.CacheContents cache = cache();
        assertThat(cache.entries().get(LEAF).contentHash())
                .as("a skipped cache write leaves the edited file's PRIOR hash — the only field on this "
                        + "fixture that a stale cache cannot impersonate")
                .isEqualTo(FileFactCache.contentHash(projectRoot.resolve(LEAF)).orElseThrow());
        assertThat(cache.committedContentFingerprints().keySet())
                .as("feature 165's per-id fingerprints must cover exactly the artifacts this run published")
                .containsExactlyInAnyOrder("java.class:Caller", "java.class:Leaf");
        assertThat(cache.committedSnapshotSignature())
                .as("feature 173's snapshot digest must describe the snapshot this run actually wrote")
                .isNotBlank();
    }

    /**
     * TQ-007(f) / FR-006 / SC-007 — the manifest must not contradict the index it describes.
     *
     * <p>Reinstated links are published, so they must also be attributed to the producing plugin.
     * A run that publishes one link while reporting its producer at zero is a manifest that disagrees
     * with its own graph — and feature 162 FR-011 already settled that per-plugin counts must not
     * diverge merely because a link arrived by reload rather than by extraction.
     */
    @Test
    void theProducingPluginIsCreditedWithTheLinksTheRunActuallyPublished() throws IOException {
        IndexingCoordinator coordinator = coordinator(List.of(boundedExtractor(Set.of(OWNED), OWNED)));

        coordinator.index(projectRoot);
        failing.set(true);
        touch(LEAF, "// throwing run");
        IndexingManifest thrown = coordinator.index(projectRoot);

        PluginStatus status = thrown.pluginStatuses().getFirst();
        assertThat(status.pluginId()).isEqualTo(PLUGIN);
        assertThat(status.linkCount())
                .as("the plugin published one link this run; the manifest must say so")
                .isEqualTo(1);
        assertThat(status.runStatus())
                .as("a failure that still published links is PARTIAL, not FAILED")
                .isEqualTo(PluginRunStatus.PARTIAL);
    }

    /**
     * TQ-007(b) / SC-004 — the ONLY gate against producer-scoped reinstatement.
     *
     * <p>{@code Link.producer()} is the PLUGIN id, not the extractor: {@code JavaSourceRetrievalPlugin}
     * exposes four link extractors all stamping {@code "java-source"}. A remedy that reinstates "the
     * failed producer's cached links" therefore copies the healthy siblings' cached links on top of
     * what they just emitted. Here the healthy sibling's type must stay at exactly 1.
     */
    @Test
    void onlyTheFailedExtractorsDeclaredTypesAreReinstatedNotTheWholeProducers() throws IOException {
        IndexingCoordinator coordinator = coordinator(List.of(
                boundedExtractor(Set.of(OWNED_A), OWNED_A),
                healthyBoundedExtractor(Set.of(OWNED_B), OWNED_B)));

        IndexingManifest full = coordinator.index(projectRoot);
        assertThat(full.linkTypeCounts()).containsEntry(OWNED_A, 1).containsEntry(OWNED_B, 1);

        failing.set(true);
        touch(LEAF, "// throwing run");
        IndexingManifest thrown = coordinator.index(projectRoot);

        assertThat(thrown.linkTypeCounts())
                .as("exact equality with the pre-throw baseline — a producer-wide merge makes owned_b 2")
                .containsEntry(OWNED_A, 1)
                .containsEntry(OWNED_B, 1);
        assertThat(cachedTriples())
                .as("no file's cached links may hold the same (sourceId, type, targetId) twice")
                .doesNotHaveDuplicates();
    }

    /**
     * TQ-007(g) / FR-004 — an EMPTY declaration is a genuine no-op, never a producer-wide fallback.
     *
     * <p><b>Two things about this fixture are load-bearing and neither is style.</b>
     *
     * <p>First, the producer's cache must hold links of a type the thrower does NOT declare — supplied
     * by a completing sibling. Without them a wrong producer-wide merge and a correct no-op are
     * observationally identical: both reinstate nothing.
     *
     * <p>Second, the empty-declaring thrower must run FIRST. With the triple exclusion evaluated
     * against the run's current link list, a producer-wide merge that keeps the exclusion also
     * reinstates zero if the sibling has already contributed its links — identical observables again.
     * Ordering the thrower first means the wrong merge runs against a list that does not yet hold
     * {@code owned_b}, reinstates the cached copies, and the sibling then emits them again: 2, red.
     */
    @Test
    void anExtractorDeclaringNothingReinstatesNothingAndDoesNotFallBackToItsProducer() throws IOException {
        IndexingCoordinator coordinator = coordinator(List.of(
                boundedExtractor(Set.of(), OWNED_A),
                healthyBoundedExtractor(Set.of(OWNED_B), OWNED_B)));

        IndexingManifest full = coordinator.index(projectRoot);
        assertThat(full.linkTypeCounts()).containsEntry(OWNED_A, 1).containsEntry(OWNED_B, 1);
        // The setup is ASSERTED, not assumed: without the sibling's links genuinely in the cache the
        // producer-wide merge has nothing to wrongly resurrect and this test would gate nothing.
        assertThat(cachedLinks(CALLER))
                .as("the sibling's links must really be cached, or the fixture proves nothing")
                .anyMatch(link -> OWNED_B.equals(link.type()) && PLUGIN.equals(link.producer()));

        failing.set(true);
        touch(LEAF, "// throwing run");
        IndexingManifest thrown = coordinator.index(projectRoot);

        assertThat(severities(thrown, FAILED)).containsExactly(DiagnosticSeverity.ERROR);
        assertThat(diagnostics(thrown, FAILED).getFirst().details())
                .containsEntry("reinstatedLinkCount", 0)
                .containsEntry("declaredLinkTypes", List.of());
        assertThat(thrown.linkTypeCounts())
                .as("the healthy sibling's type must stay at its baseline; a producer-wide merge doubles it")
                .containsEntry(OWNED_B, 1);
        assertThat(thrown.linkTypeCounts())
                .as("declaring nothing means nothing is reinstated — the honest, stated residual")
                .doesNotContainKey(OWNED_A);
    }

    /**
     * TQ-007(c) / SC-002 / FR-004 — reinstatement is NOT gated on {@code boundedRelinkSafe}.
     *
     * <p>The unbounded lane self-heals on the next healthy run (measured: F3), so the permanent loss is
     * bounded-lane-specific. But the throwing run itself still ships a link-less index today, and an
     * extractor that declares its owned types can be repaired on this lane too. This fixture is the
     * only gate against wrapping the reinstatement in {@code extractorBoundedSafe}.
     */
    @Test
    void anUnboundedExtractorThatThrowsIsRepairedAndReportedAndTheNextRunStillRecovers() throws IOException {
        IndexingCoordinator coordinator = coordinator(List.of(unboundedExtractor(Set.of(OWNED), OWNED)));

        IndexingManifest full = coordinator.index(projectRoot);
        assertThat(full.linkTypeCounts()).containsEntry(OWNED, 1);

        failing.set(true);
        touch(LEAF, "// throwing run");
        IndexingManifest thrown = coordinator.index(projectRoot);

        assertThat(severities(thrown, FAILED))
                .as("the unbounded lane's one-run loss must not stay at WARN")
                .containsExactly(DiagnosticSeverity.ERROR);
        assertThat(thrown.linkCount())
                .as("a declared owned set is honoured whether or not this run bounded the extractor")
                .isEqualTo(full.linkCount());

        failing.set(false);
        touch(LEAF, "// healthy run");
        assertThat(coordinator.index(projectRoot).linkCount()).isEqualTo(full.linkCount());
    }

    /**
     * TQ-007(e) / SC-006 — the healthy path is untouched.
     *
     * <p>All new behaviour lives inside the catch block, so this holds by construction; the fixture
     * makes it executable. A guard that fires on the success path fails here.
     */
    @Test
    void aHealthyIncrementalIsUnchangedAndSaysNothingAboutFailure() throws IOException {
        IndexingCoordinator coordinator = coordinator(List.of(boundedExtractor(Set.of(OWNED), OWNED)));

        IndexingManifest full = coordinator.index(projectRoot);
        touch(LEAF, "// healthy incremental");
        IndexingManifest incremental = coordinator.index(projectRoot);

        assertThat(incremental.linkCount()).isEqualTo(full.linkCount());
        assertThat(incremental.linkTypeCounts()).containsEntry(OWNED, 1);
        assertThat(codes(incremental)).doesNotContain(FAILED);
        assertThat(incremental.pluginStatuses().getFirst().runStatus())
                .isEqualTo(PluginRunStatus.COMPLETED);
    }

    // ---------------------------------------------------------------------------------------------
    // Fixture scaffolding. Copied from BoundedLinkOwnershipTest (research D6) rather than extracted
    // from it, so feature 332's sabotage-verified gate is not on this feature's diff.
    // ---------------------------------------------------------------------------------------------

    /** A bounded-relink-safe extractor that throws whenever {@link #failing} is set. */
    private LinkExtractor boundedExtractor(Set<String> declared, String emitted) {
        return extractor(declared, emitted, true, true);
    }

    /** A bounded-relink-safe extractor that never throws — the healthy sibling. */
    private LinkExtractor healthyBoundedExtractor(Set<String> declared, String emitted) {
        return extractor(declared, emitted, true, false);
    }

    /** A NOT-bounded-relink-safe extractor that throws whenever {@link #failing} is set. */
    private LinkExtractor unboundedExtractor(Set<String> declared, String emitted) {
        return extractor(declared, emitted, false, true);
    }

    private LinkExtractor extractor(Set<String> declared, String emitted, boolean boundedSafe,
            boolean throwsWhenFailing) {
        return new LinkExtractor() {
            @Override
            public boolean boundedRelinkSafe(LinkContext context) {
                return boundedSafe;
            }

            @Override
            public Set<String> boundedOwnedLinkTypes(LinkContext context) {
                return declared;
            }

            @Override
            public List<Link> extract(LinkContext context) {
                if (throwsWhenFailing && failing.get()) {
                    throw new IllegalStateException("fixture: extractor failed");
                }
                List<Link> links = new ArrayList<>();
                // The CALLER owns the link. When the closure excludes it this emits nothing at all,
                // so every surviving link must have come from the cache — which is the whole point.
                if (context.accepts(CALLER)) {
                    context.recordResolutionKeys(CALLER, Set.of("type:Leaf"));
                    links.add(new Link("Caller:" + emitted + ":Leaf", "java.class:Caller",
                            "java.class:Leaf", emitted, Confidence.EXACT, "fixture", Map.of(), PLUGIN,
                            "g", List.of(evidence(CALLER, "Caller"))));
                }
                if (context.accepts(LEAF)) {
                    context.recordResolutionKeys(LEAF, Set.of("type:Leaf"));
                }
                return links;
            }
        };
    }

    private IndexingCoordinator coordinator(List<LinkExtractor> linkExtractors) {
        // MUST respect the selector — see the class javadoc. Returning both artifacts unconditionally
        // widens the closure until no non-closure file remains, and then nothing here is observable.
        ArtifactExtractor artifacts = (root, context) -> Stream.of(
                        artifact("java.class:Caller", "Caller", CALLER),
                        artifact("java.class:Leaf", "Leaf", LEAF))
                .filter(a -> context.accepts(a.evidence().get(0).sourcePath()))
                .toList();
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(new RetrievalPlugin() {
                    @Override
                    public PluginDescriptor descriptor() {
                        return new PluginDescriptor(PLUGIN, "0.1.0", List.of(), List.of(), List.of(),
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

    private void touch(String relpath, String marker) throws IOException {
        Files.writeString(projectRoot.resolve(relpath),
                Files.readString(projectRoot.resolve(relpath)) + marker + "\n");
    }

    private FileFactCache.CacheContents cache() {
        return FileFactCache.load(projectRoot.resolve(WORKSPACE)).orElseThrow();
    }

    private List<Link> cachedLinks(String relpath) {
        FileFactCache.FileFactEntry entry = cache().entries().get(relpath);
        return entry == null ? List.of() : entry.rawLinks();
    }

    private int cachedLinkCount(String relpath) {
        return cachedLinks(relpath).size();
    }

    private List<String> cachedTriples() {
        List<String> triples = new ArrayList<>();
        cache().entries().values().forEach(entry -> entry.rawLinks().forEach(link ->
                triples.add(link.sourceId() + "|" + link.type() + "|" + link.targetId())));
        return triples;
    }

    private static List<String> codes(IndexingManifest manifest) {
        return manifest.diagnostics().stream().map(Diagnostic::code).toList();
    }

    private static List<Diagnostic> diagnostics(IndexingManifest manifest, String code) {
        return manifest.diagnostics().stream().filter(d -> code.equals(d.code())).toList();
    }

    private static List<DiagnosticSeverity> severities(IndexingManifest manifest, String code) {
        return diagnostics(manifest, code).stream().map(Diagnostic::severity).toList();
    }

    private static Evidence evidence(String path, String name) {
        return new Evidence(PLUGIN, path, 1, 1, name, "fixture", Confidence.EXACT);
    }

    private static Artifact artifact(String id, String name, String path) {
        return new Artifact(id, "java.class", "m", name, name, "summary " + name, "search " + name,
                path + ":L1-L1", Map.of(), PLUGIN, "g", List.of(evidence(path, name)));
    }
}
