package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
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
import java.io.UncheckedIOException;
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
 * Feature 449 (IDX-13): links reinstated after a link-extractor failure are last-known-good, not verified.
 * The scope that failed must be retried from source on the next run even when no byte changed, so a
 * reinstated relationship that the source no longer states cannot outlive the failure and look current.
 *
 * <p>The extractor is CONTENT-sensitive: Caller emits {@code calls -> Leaf} only while its source mentions
 * {@code Leaf}. A third, unrelated file lets a healthy run happen with Caller outside the bounded closure.
 */
class ReinstatedLinkRetryTest {

    private static final String OWNED = "calls";
    private static final String CALLER = "src/Caller.java";
    private static final String LEAF = "src/Leaf.java";
    private static final String OTHER = "src/Other.java";
    private static final String PLUGIN = "owner";
    private static final String FAILED = "index.extractor_failed";
    private static final String TRIPLE = "java.class:Caller|calls|java.class:Leaf";

    @TempDir
    Path projectRoot;

    private final AtomicBoolean failing = new AtomicBoolean();

    @BeforeEach
    void writeSources() throws IOException {
        Files.createDirectories(projectRoot.resolve("src"));
        Files.writeString(projectRoot.resolve(CALLER), "class Caller { void go() { new Leaf().run(); } }\n");
        Files.writeString(projectRoot.resolve(LEAF), "class Leaf { void run() { } }\n");
        Files.writeString(projectRoot.resolve(OTHER), "class Other { }\n");
    }

    private static final String EXTRA = "src/Extra.java";
    private static final String EXTRA_TRIPLE = "java.class:Extra|calls|java.class:Leaf";
    private static final String RETRY = "prior_link_extractor_failure";

    private Set<String> declared = Set.of(OWNED);

    /** Healthy full index, then a FAILING run that edits Caller so it no longer calls Leaf. */
    private IndexingCoordinator failAfterRemovingTheCall() throws IOException {
        IndexingCoordinator coordinator = coordinator();
        assertThat(cachedTriples()).containsExactly(TRIPLE);
        failing.set(true);
        Files.writeString(projectRoot.resolve(CALLER), "class Caller { void go() { } }\n");
        IndexingManifest thrown = coordinator.index(projectRoot);
        assertThat(codes(thrown)).as("precondition: the run failed and retained the link").contains(FAILED);
        assertThat(cachedTriples()).as("precondition: 333 kept the last-known-good link").containsExactly(TRIPLE);
        failing.set(false);
        return coordinator;
    }

    private void assertRetriedFromSource(IndexingManifest retry) {
        assertThat(fallbackReason(retry)).isEqualTo(RETRY);
        assertThat(codes(retry)).doesNotContain("index.incremental_noop").doesNotContain(FAILED);
        assertThat(cachedTriples()).as("the source no longer states Caller -> Leaf").isEmpty();
        assertThat(graphTriples()).isEmpty();
    }

    @Test
    void anUnchangedTreeAfterAFailureRetriesFromSource() throws IOException {
        IndexingCoordinator coordinator = failAfterRemovingTheCall();

        assertRetriedFromSource(coordinator.index(projectRoot)); // nothing changed on disk
    }

    @Test
    void anUnrelatedEditAfterAFailureRetriesFromSource() throws IOException {
        IndexingCoordinator coordinator = failAfterRemovingTheCall();
        Files.writeString(projectRoot.resolve(OTHER), "class Other { int x; }\n");

        assertRetriedFromSource(coordinator.index(projectRoot)); // HEAD: bounded incremental, link kept
    }

    @Test
    void aStillFailingRetryReinstatesAgainAndRetriesAgain() throws IOException {
        IndexingCoordinator coordinator = failAfterRemovingTheCall();
        failing.set(true);
        IndexingManifest stillFailing = coordinator.index(projectRoot);

        assertThat(fallbackReason(stillFailing)).isEqualTo(RETRY);
        assertThat(codes(stillFailing)).contains(FAILED);
        assertThat(cachedTriples()).as("333 survivor facts hold on a failed retry").containsExactly(TRIPLE);

        failing.set(false);
        assertRetriedFromSource(coordinator.index(projectRoot));
    }

    @Test
    void aSuccessfulRetryEndsTheRule() throws IOException {
        IndexingCoordinator coordinator = failAfterRemovingTheCall();
        coordinator.index(projectRoot); // the retry

        IndexingManifest after = coordinator.index(projectRoot);

        // A NOOP republishes the prior (retry) manifest's diagnostics, its own incremental_fallback included,
        // so "no fallback" is not observable here. What must hold: a NOOP, and no failure left on record.
        assertThat(codes(after)).contains("index.incremental_noop").doesNotContain(FAILED);
    }

    @Test
    void forceAndEarlierReasonsKeepTheirReason() throws IOException {
        IndexingCoordinator coordinator = failAfterRemovingTheCall();
        assertThat(fallbackReason(coordinator.index(projectRoot, true))).isEqualTo("forced_recovery");

        IndexingCoordinator again = failAfterRemovingTheCallOn(coordinator);
        Files.writeString(projectRoot.resolve("src/New.java"), "class New { }\n"); // an ADD
        assertThat(fallbackReason(again.index(projectRoot))).isEqualTo("unsupported_edit_class");
    }

    private IndexingCoordinator failAfterRemovingTheCallOn(IndexingCoordinator coordinator) throws IOException {
        Files.writeString(projectRoot.resolve(CALLER), "class Caller { void go() { new Leaf().run(); } }\n");
        coordinator.index(projectRoot);
        assertThat(cachedTriples()).containsExactly(TRIPLE);
        failing.set(true);
        Files.writeString(projectRoot.resolve(CALLER), "class Caller { void go() { } }\n");
        assertThat(codes(coordinator.index(projectRoot))).contains(FAILED);
        failing.set(false);
        return coordinator;
    }

    @Test
    void aRetainedLinkTheSourceStillStatesSurvivesTheRetry() throws IOException {
        IndexingCoordinator coordinator = coordinator();
        failing.set(true);
        Files.writeString(projectRoot.resolve(CALLER), "class Caller { void go() { new Leaf().run(); } } // edited\n");
        assertThat(codes(coordinator.index(projectRoot))).contains(FAILED);
        failing.set(false);

        IndexingManifest retry = coordinator.index(projectRoot);

        assertThat(fallbackReason(retry)).isEqualTo(RETRY);
        assertThat(cachedTriples()).containsExactly(TRIPLE);
        assertThat(graphTriples()).containsExactly(TRIPLE);
    }

    @Test
    void aDeletedOwnersLinksAreNotReinstated() throws IOException {
        Files.writeString(projectRoot.resolve(EXTRA), "class Extra { void go() { new Leaf().run(); } }\n");
        IndexingCoordinator coordinator = coordinator();
        assertThat(cachedTriples()).containsExactlyInAnyOrder(TRIPLE, EXTRA_TRIPLE);

        failing.set(true);
        Files.delete(projectRoot.resolve(EXTRA));
        IndexingManifest thrown = coordinator.index(projectRoot);

        Diagnostic failure = failures(thrown).get(0);
        assertThat(failure.details()).containsEntry("reinstatedLinkCount", 1);
        assertThat(cachedTriples()).as("the surviving owner's link is still retained").containsExactly(TRIPLE);
    }

    @Test
    void theDiagnosticCountsLinksRetainedFromChangedFiles() throws IOException {
        IndexingCoordinator coordinator = coordinator();
        failing.set(true);
        Files.writeString(projectRoot.resolve(CALLER), "class Caller { void go() { new Leaf().run(); } } // edited\n");
        Diagnostic ownerEdited = failures(coordinator.index(projectRoot)).get(0);

        assertThat(ownerEdited.details()).containsEntry("reinstatedLinkCount", 1)
                .containsEntry("reinstatedFromChangedFiles", 1);
        assertThat(ownerEdited.message()).endsWith(" The next index run retries this scope from source.");
        // Diagnostic copies details with Map.copyOf, so the key SET is the contract, not an order.
        assertThat(ownerEdited.details().keySet()).containsExactlyInAnyOrder("pluginId", "declaredLinkTypes",
                "reinstatedLinkCount", "reinstatedFromChangedFiles");

        Files.writeString(projectRoot.resolve(OTHER), "class Other { int y; }\n");
        Diagnostic otherEdited = failures(coordinator.index(projectRoot)).get(0);
        assertThat(otherEdited.details()).containsEntry("reinstatedLinkCount", 1)
                .containsEntry("reinstatedFromChangedFiles", 0);
    }

    @Test
    void aFailureThatReinstatedNothingStillRetries() throws IOException {
        declared = Set.of();
        IndexingCoordinator coordinator = coordinator();
        failing.set(true);
        Files.writeString(projectRoot.resolve(OTHER), "class Other { int z; }\n");
        Diagnostic failure = failures(coordinator.index(projectRoot)).get(0);
        assertThat(failure.details()).containsEntry("reinstatedLinkCount", 0)
                .containsEntry("reinstatedFromChangedFiles", 0);
        failing.set(false);

        assertThat(fallbackReason(coordinator.index(projectRoot))).isEqualTo(RETRY);
    }

    @Test
    void theArtifactExtractorWarnDoesNotTriggerTheRule() {
        Diagnostic linkError = new Diagnostic(FAILED, DiagnosticSeverity.ERROR, "m", List.of(), null, List.of(),
                "r", "g", "indexing-coordinator", Map.of("pluginId", "p", "reinstatedLinkCount", 0));
        Diagnostic artifactWarn = new Diagnostic(FAILED, DiagnosticSeverity.WARN, "m", List.of(), null, List.of(),
                "r", "g", "indexing-coordinator", Map.of("pluginId", "p", "reinstatedLinkCount", 0));
        Diagnostic errorWithoutCount = new Diagnostic(FAILED, DiagnosticSeverity.ERROR, "m", List.of(), null,
                List.of(), "r", "g", "indexing-coordinator", Map.of("pluginId", "p"));
        Diagnostic otherCode = new Diagnostic("index.other", DiagnosticSeverity.ERROR, "m", List.of(), null,
                List.of(), "r", "g", "indexing-coordinator", Map.of("reinstatedLinkCount", 1));

        assertThat(IndexingCoordinator.retainsFailedLinks(List.of(linkError))).isTrue();
        assertThat(IndexingCoordinator.retainsFailedLinks(List.of(artifactWarn))).isFalse();
        assertThat(IndexingCoordinator.retainsFailedLinks(List.of(errorWithoutCount))).isFalse();
        assertThat(IndexingCoordinator.retainsFailedLinks(List.of(otherCode))).isFalse();
        assertThat(IndexingCoordinator.retainsFailedLinks(List.of())).isFalse();
    }

    private List<String> cachedTriples() {
        List<String> out = new ArrayList<>();
        FileFactCache.load(projectRoot.resolve(".effective-retrieval")).orElseThrow().entries().values()
                .forEach(e -> e.rawLinks().forEach(l -> out.add(l.sourceId() + "|" + l.type() + "|" + l.targetId())));
        return out;
    }

    private List<String> graphTriples() {
        GraphSnapshot snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        List<String> out = new ArrayList<>();
        snapshot.linksFrom("java.class:Caller").forEach(l -> out.add(l.sourceId() + "|" + l.type() + "|" + l.targetId()));
        return out;
    }

    private static String fallbackReason(IndexingManifest manifest) {
        return manifest.diagnostics().stream()
                .filter(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_FALLBACK))
                .map(d -> String.valueOf(d.details().get("reason"))).findFirst().orElse("<no fallback>");
    }

    private static List<Diagnostic> failures(IndexingManifest manifest) {
        return manifest.diagnostics().stream()
                .filter(d -> FAILED.equals(d.code()) && d.severity() == DiagnosticSeverity.ERROR).toList();
    }

    private static List<String> codes(IndexingManifest manifest) {
        return manifest.diagnostics().stream().map(Diagnostic::code).toList();
    }

    private String read(String rel) {
        try {
            return Files.readString(projectRoot.resolve(rel));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private LinkExtractor extractor() {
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
                if (failing.get()) {
                    throw new IllegalStateException("fixture: extractor failed");
                }
                List<Link> links = new ArrayList<>();
                if (context.accepts(CALLER)) {
                    boolean callsLeaf = read(CALLER).contains("Leaf");
                    context.recordResolutionKeys(CALLER, callsLeaf ? Set.of("type:Leaf") : Set.of());
                    if (callsLeaf) {
                        links.add(new Link("Caller:calls:Leaf", "java.class:Caller", "java.class:Leaf", OWNED,
                                Confidence.EXACT, "fixture", Map.of(), PLUGIN, "g", List.of(evidence(CALLER, "Caller"))));
                    }
                }
                if (Files.exists(projectRoot.resolve(EXTRA)) && context.accepts(EXTRA)) {
                    context.recordResolutionKeys(EXTRA, Set.of("type:Leaf"));
                    links.add(new Link("Extra:calls:Leaf", "java.class:Extra", "java.class:Leaf", OWNED,
                            Confidence.EXACT, "fixture", Map.of(), PLUGIN, "g", List.of(evidence(EXTRA, "Extra"))));
                }
                for (String f : List.of(LEAF, OTHER)) {
                    if (context.accepts(f)) {
                        context.recordResolutionKeys(f, Set.of());
                    }
                }
                return links;
            }
        };
    }

    /** A coordinator over the fixture, with its first (healthy, full) index already run. */
    private IndexingCoordinator coordinator() {
        IndexingCoordinator coordinator = bare();
        coordinator.index(projectRoot);
        return coordinator;
    }

    private IndexingCoordinator bare() {
        LinkExtractor links = extractor();
        ArtifactExtractor artifacts = (root, context) -> Stream.of(
                        artifact("java.class:Caller", "Caller", CALLER),
                        artifact("java.class:Leaf", "Leaf", LEAF),
                        artifact("java.class:Other", "Other", OTHER),
                        artifact("java.class:Extra", "Extra", EXTRA))
                .filter(a -> Files.exists(projectRoot.resolve(a.evidence().get(0).sourcePath())))
                .filter(a -> context.accepts(a.evidence().get(0).sourcePath()))
                .toList();
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(new RetrievalPlugin() {
                    @Override
                    public PluginDescriptor descriptor() {
                        return new PluginDescriptor(PLUGIN, "0.1.0", List.of(), List.of(), List.of(),
                                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                                List.of(), List.of(), List.of(IncrementalCapabilities.PER_FILE_SAFE), List.of());
                    }

                    @Override
                    public List<ArtifactExtractor> artifactExtractors() {
                        return List.of(artifacts);
                    }

                    @Override
                    public List<LinkExtractor> linkExtractors() {
                        return List.of(links);
                    }

                    @Override
                    public Optional<ResolutionKeyDeriver> resolutionKeyDeriver() {
                        return Optional.of(artifact -> Set.of("type:" + artifact.name()));
                    }
                }));
    }

    private static Evidence evidence(String path, String name) {
        return new Evidence(PLUGIN, path, 1, 1, name, "fixture", Confidence.EXACT);
    }

    private static Artifact artifact(String id, String name, String path) {
        return new Artifact(id, "java.class", "m", name, name, "summary " + name, "search " + name,
                path + ":L1-L1", Map.of(), PLUGIN, "g", List.of(evidence(path, name)));
    }
}
