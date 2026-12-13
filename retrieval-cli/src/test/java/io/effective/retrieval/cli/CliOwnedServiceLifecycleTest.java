package io.effective.retrieval.cli;

import static io.effective.retrieval.cli.CliLifecycleFixture.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.index.IndexWriterLock;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.testing.Sequential;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.nio.file.Path;
import org.apache.lucene.index.DirectoryReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Sequential // lazy-read tests temporarily set user.dir
class CliOwnedServiceLifecycleTest {
    @TempDir Path directory;

    @ParameterizedTest(name = "switch replacement sameRoot={0}")
    @ValueSource(booleans = {false, true})
    void acceptedSwitchReleasesOldReaderAndKeepsNewBinding(boolean sameRoot) throws Exception {
        var first = new CliLifecycleFixture(directory.resolve("first"));
        var second = sameRoot ? first : new CliLifecycleFixture(directory.resolve("second"));
        RetrievalCliFacade facade = first.facade();
        RetrievalService old = null;
        try {
            assertThat(facade.switchProject(first.root).artifactGenerationId()).isEqualTo(first.generation);
            old = active(facade);
            DirectoryReader oldReader = openReader(old);

            assertThat(facade.switchProject(second.root).artifactGenerationId()).isEqualTo(second.generation);

            assertThat(active(facade)).isNotSameAs(old);
            assertThat(activeRoot(facade)).isEqualTo(second.root);
            DirectoryReader replacement = openReader(active(facade));
            assertThat(oldReader.getRefCount()).as("accepted switch releases the old instance").isZero();
            assertThat(replacement.getRefCount()).as("replacement is still serving").isPositive();
            assertThat(facade.get(SUBJECT).result().id()).isEqualTo(SUBJECT);
        } finally {
            releaseActiveAfterAssertion(facade);
            if (old != null) old.release();
        }
    }

    @ParameterizedTest(name = "index replacement sameRoot={0}")
    @ValueSource(booleans = {false, true})
    void indexingReplacementReleasesPreviouslyLoadedService(boolean sameRoot) throws Exception {
        var first = new CliLifecycleFixture(directory.resolve("first"));
        var second = sameRoot ? first : new CliLifecycleFixture(directory.resolve("second"));
        RetrievalCliFacade facade = first.facade();
        RetrievalService old = null;
        try {
            assertThat(facade.switchProject(first.root).artifactGenerationId()).isEqualTo(first.generation);
            old = active(facade);
            DirectoryReader oldReader = openReader(old);

            assertThat(facade.index(second.root).freshness()).isEqualTo("FRESH");

            assertThat(activeRoot(facade)).isEqualTo(second.root);
            assertThat(active(facade)).isNotSameAs(old);
            assertThat(facade.get(SUBJECT).result().id()).isEqualTo(SUBJECT);
            assertThat(oldReader.getRefCount()).as("index publication transfers and releases ownership").isZero();
            assertThat(openReader(active(facade)).getRefCount()).isPositive();
        } finally {
            releaseActiveAfterAssertion(facade);
            if (old != null) old.release();
        }
    }

    @Test
    void explicitCloseReleasesRealActiveResourceAndDetachesBothReferences() throws Exception {
        var fixture = new CliLifecycleFixture(directory);
        RetrievalCliFacade facade = fixture.facade();
        RetrievalService owned = null;
        try {
            assertThat(facade.switchProject(fixture.root).artifactGenerationId()).isEqualTo(fixture.generation);
            owned = active(facade);
            DirectoryReader reader = openReader(owned);

            closeFacade(facade);
            closeFacade(facade);

            assertThat(reader.getRefCount()).isZero();
            assertThat(active(facade)).isNull();
            assertThat(activeRoot(facade)).isNull();
        } finally {
            if (owned != null) owned.release();
        }
    }

    @Test
    void closingBorrowedFacadeLeavesTheCallersRealServiceOpen() throws Exception {
        var fixture = new CliLifecycleFixture(directory);
        RetrievalService borrowed = fixture.loadedService();
        try {
            DirectoryReader reader = openReader(borrowed);
            RetrievalCliFacade facade = new RetrievalCliFacade(borrowed);
            assertThat(facade.get(SUBJECT).result().id()).isEqualTo(SUBJECT);

            closeFacade(facade);
            closeFacade(facade);

            assertThat(reader.getRefCount()).as("borrowed resource is not the facade's to close").isPositive();
            assertThat(borrowed.getArtifact(SUBJECT)).get().extracting(a -> a.id()).isEqualTo(SUBJECT);
        } finally {
            borrowed.release();
        }
    }

    @ParameterizedTest(name = "failed switch throws={0}")
    @ValueSource(booleans = {false, true})
    void rejectedOrThrowingSwitchReleasesCandidateAndPreservesOld(boolean throwsOnLoad) {
        List<String> events = new ArrayList<>();
        Candidate old = new Candidate("old", events);
        Candidate candidate = new Candidate("candidate", events);
        candidate.loaded = new RetrievalStatus(null, null, "NOT_INDEXED", List.of());
        if (throwsOnLoad) {
            candidate.loadFailure = new IllegalStateException("load failed 436");
            candidate.releaseFailure = new IllegalStateException("candidate cleanup failed 436");
        }
        AtomicInteger creates = new AtomicInteger();
        RetrievalCliFacade facade = wired(root -> creates.getAndIncrement() == 0 ? old : candidate);
        facade.switchProject(directory);
        assertThat(active(facade)).isSameAs(old);
        events.clear();

        RetrievalStatus refused = facade.switchProject(directory.resolve("other"));

        assertThat(refused.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(refused.diagnostics()).extracting(Diagnostic::code).containsExactly("index.switch_failed");
        assertThat(active(facade)).isSameAs(old);
        assertThat(activeRoot(facade)).isEqualTo(directory);
        assertThat(creates.get()).isEqualTo(2);
        assertThat(events).containsExactly("load:candidate", "release:candidate");
        assertThat(candidate.releases).isEqualTo(1);
        assertThat(old.releases).isZero();
    }

    @Test
    void rejectedFirstSwitchDoesNotPublishAnUnusableCandidate() {
        Candidate candidate = new Candidate("unbound", new ArrayList<>());
        candidate.loaded = new RetrievalStatus(null, null, "NOT_INDEXED", List.of());
        RetrievalCliFacade facade = wired(root -> candidate);

        assertThat(facade.switchProject(directory).freshness()).isEqualTo("NOT_INDEXED");

        assertThat(active(facade)).isNull();
        assertThat(activeRoot(facade)).isNull();
        assertThat(candidate.releases).isEqualTo(1);
    }

    @ParameterizedTest(name = "factory failure through index={0}")
    @ValueSource(booleans = {false, true})
    void creatorFailurePreservesPriorBindingAndIndexLockCloses(boolean throughIndex) throws Exception {
        Path root = markerRoot("creator-failure");
        Candidate old = new Candidate("old", new ArrayList<>());
        RuntimeException original = new IllegalStateException("creator failed 436");
        AtomicInteger creates = new AtomicInteger();
        RetrievalCliFacade facade = wired(path -> {
            if (creates.getAndIncrement() == 0) return old;
            throw original;
        });
        facade.switchProject(root);
        assertThat(active(facade)).isSameAs(old);

        if (throughIndex) {
            assertThatThrownBy(() -> facade.index(root)).isSameAs(original);
            try (var retryOwner = new IndexWriterLock().tryAcquire(root).orElseThrow()) {
                retryOwner.requireRoot(root);
            }
        } else {
            var refused = facade.switchProject(directory.resolve("new"));
            assertThat(refused.freshness()).isEqualTo("NOT_INDEXED");
            assertThat(refused.diagnostics()).extracting(Diagnostic::code).containsExactly("index.switch_failed");
        }

        assertThat(creates.get()).isEqualTo(2);
        assertThat(active(facade)).isSameAs(old);
        assertThat(activeRoot(facade)).isEqualTo(root);
        assertThat(old.releases).isZero();
    }

    @ParameterizedTest(name = "failed indexing throws={0}")
    @ValueSource(booleans = {false, true})
    void indexPublishesThenReleasesOldBeforeWorkAndRetainsFailedNewBinding(boolean throwsOnIndex) throws Exception {
        Path oldRoot = markerRoot("old");
        Path newRoot = markerRoot("new");
        List<String> events = new ArrayList<>();
        Candidate old = new Candidate("old", events);
        Candidate next = new Candidate("next", events);
        next.indexed = new RetrievalStatus("failed-generation", "failed-generation", "FAILED", List.of());
        RuntimeException original = new IllegalStateException("index failed 436");
        if (throwsOnIndex) next.indexFailure = original;
        AtomicInteger creates = new AtomicInteger();
        RetrievalCliFacade facade = wired(root -> creates.getAndIncrement() == 0 ? old : next);
        facade.switchProject(oldRoot);
        events.clear();
        next.duringIndex = () -> {
            assertThat(active(facade)).isSameAs(next);
            assertThat(activeRoot(facade)).isEqualTo(newRoot);
            assertThat(old.releases).as("old resource closes before index work starts").isEqualTo(1);
        };

        if (throwsOnIndex) assertThatThrownBy(() -> facade.index(newRoot)).isSameAs(original);
        else assertThat(facade.index(newRoot)).isSameAs(next.indexed);

        assertThat(events).containsExactly("release:old", "index:next");
        assertThat(next.releases).isZero();
        assertThat(active(facade)).isSameAs(next);
        assertThat(activeRoot(facade)).isEqualTo(newRoot);
        closeFacade(facade);
        assertThat(next.releases).isEqualTo(1);
        assertThat(old.releases).isEqualTo(1);
    }

    @Test
    void openFacadeGuardAndBusyRefusalsDoNotCreateOrReplaceServices() throws Exception {
        Path root = markerRoot("busy");
        Candidate old = new Candidate("old", new ArrayList<>());
        AtomicInteger creates = new AtomicInteger();
        RetrievalCliFacade facade = wired(path -> { creates.incrementAndGet(); return old; });
        facade.switchProject(root);
        Path absent = directory.resolve("absent");

        var missing = facade.index(absent);
        assertThat(missing.freshness()).isEqualTo("FAILED");
        assertThat(missing.diagnostics()).extracting(Diagnostic::code).containsExactly("index.root_not_found");
        assertThat(absent).doesNotExist();
        try (var held = new IndexWriterLock().tryAcquire(root).orElseThrow()) {
            var busy = facade.index(root);
            assertThat(busy.freshness()).isEqualTo("FAILED");
            assertThat(busy.diagnostics()).extracting(Diagnostic::code).containsExactly("index.duplicate_writer");
            held.requireRoot(root);
        }
        assertThat(creates.get()).isEqualTo(1);
        assertThat(active(facade)).isSameAs(old);
        assertThat(old.releases).isZero();
    }

    @Test
    void lazyLoadFailureReleasesCandidateAndRetriesWithoutBindingResidue() throws Exception {
        List<String> events = new ArrayList<>();
        Candidate failed = new Candidate("failed", events);
        failed.loadFailure = new IllegalStateException("lazy load failed 436");
        failed.releaseFailure = new IllegalStateException("failed lazy cleanup 436");
        Candidate retry = new Candidate("retry", events);
        retry.loaded = new RetrievalStatus(null, null, "NOT_INDEXED", List.of());
        AtomicInteger creates = new AtomicInteger();
        RetrievalCliFacade facade = wired(root -> creates.getAndIncrement() == 0 ? failed : retry);
        withWorkingDirectory(directory, () -> {
            assertThatThrownBy(facade::status).isSameAs(failed.loadFailure);
            assertThat(active(facade)).isNull();
            assertThat(activeRoot(facade)).isNull();
            assertThat(failed.releases).isEqualTo(1);
            assertThat(facade.status().freshness()).isEqualTo("NOT_INDEXED");
            assertThat(facade.status().freshness()).isEqualTo("NOT_INDEXED");
            assertThat(active(facade)).isSameAs(retry);
            assertThat(activeRoot(facade)).isEqualTo(directory);
            assertThat(creates.get()).isEqualTo(2);
            assertThat(events).containsExactly("load:failed", "release:failed", "load:retry");
            assertThat(retry.releases).isZero();
        });
    }

    @ParameterizedTest(name = "accepted real binding lazy={0}")
    @ValueSource(booleans = {false, true})
    void transferredCandidateRemainsOpenBeforeAnyReadCanReopenIt(boolean lazy) throws Exception {
        var fixture = new CliLifecycleFixture(directory);
        ObservedBinding candidate = new ObservedBinding(fixture.factory.create(directory));
        RetrievalCliFacade facade = new RetrievalCliFacade(new RetrievalService(), fixture.factory, root -> candidate);
        try {
            withWorkingDirectory(directory, () -> {
                RetrievalStatus status = lazy ? facade.status() : facade.switchProject(directory);
                assertThat(status.artifactGenerationId()).isEqualTo(fixture.generation);
                assertThat(active(facade)).isSameAs(candidate);
                assertThat(candidate.releases).as("accepted candidate must not fall through failed-load cleanup").isZero();
                assertThat(candidate.loadedReader.getRefCount()).as("check before a read could reopen a released service").isPositive();
                assertThat(facade.get(SUBJECT).result().id()).isEqualTo(SUBJECT);
            });
        } finally {
            candidate.inner.release();
        }
    }

    @Test
    void runtimeReleaseFailureDoesNotRollBackAnAcceptedReplacementOrPreventLaterClose() throws Exception {
        Candidate old = new Candidate("old", new ArrayList<>());
        old.releaseFailure = new IllegalStateException("cleanup failed 436");
        Candidate next = new Candidate("next", new ArrayList<>());
        AtomicInteger creates = new AtomicInteger();
        RetrievalCliFacade facade = wired(root -> creates.getAndIncrement() == 0 ? old : next);
        facade.switchProject(directory);

        facade.switchProject(directory.resolve("next"));

        assertThat(old.releases).isEqualTo(1);
        assertThat(active(facade)).isSameAs(next);
        assertThat(activeRoot(facade)).isEqualTo(directory.resolve("next"));
        closeFacade(facade);
        closeFacade(facade);
        assertThat(next.releases).isEqualTo(1);
        assertThat(active(facade)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"FRESH", "INVALID", "survivors"})
    void acceptedLoadsRemainBoundEvenWhenLaterManifestStatusIsUnavailable(String freshness) {
        Candidate candidate = new Candidate("accepted", new ArrayList<>());
        List<Diagnostic> diagnostics = freshness.equals("survivors")
                ? List.of(new Diagnostic("index.artifact_extraction_incomplete",
                    io.effective.retrieval.core.api.model.DiagnosticSeverity.WARN, "Readable survivors",
                    List.of(), null, List.of(), "Inspect extraction diagnostics", "candidate", "fixture"))
                : List.of();
        candidate.loaded = new RetrievalStatus("candidate", "candidate",
                freshness.equals("survivors") ? "FAILED" : freshness, diagnostics);
        RetrievalCliFacade facade = wired(root -> candidate);

        RetrievalStatus status = facade.switchProject(directory);

        assertThat(status.freshness()).as("manifest absence does not roll back accepted binding").isEqualTo("NOT_INDEXED");
        assertThat(status.diagnostics()).extracting(Diagnostic::code).containsExactly("index.switch_failed");
        assertThat(active(facade)).isSameAs(candidate);
        assertThat(activeRoot(facade)).isEqualTo(directory);
        assertThat(candidate.releases).isZero();
    }

    private RetrievalCliFacade wired(java.util.function.Function<Path, RetrievalService> creator) {
        return new RetrievalCliFacade(new RetrievalService(), RetrievalRuntimeFactory.withPlugins(List.of()), creator);
    }

    private Path markerRoot(String name) throws Exception {
        Path root = Files.createDirectories(directory.resolve(name));
        Files.writeString(root.resolve("pom.xml"), "<project><modelVersion>4.0.0</modelVersion></project>");
        return root;
    }

    private static void withWorkingDirectory(Path root, Runnable operation) {
        String previous = System.getProperty("user.dir");
        System.setProperty("user.dir", root.toString());
        try { operation.run(); }
        finally {
            if (previous == null) System.clearProperty("user.dir");
            else System.setProperty("user.dir", previous);
        }
    }

    private static final class Candidate extends RetrievalService {
        final String name;
        final List<String> events;
        RetrievalStatus loaded = new RetrievalStatus("candidate", "candidate", "FRESH", List.of());
        RetrievalStatus indexed = loaded;
        RuntimeException loadFailure;
        RuntimeException indexFailure;
        RuntimeException releaseFailure;
        Runnable duringIndex = () -> {};
        int releases;

        Candidate(String name, List<String> events) { this.name = name; this.events = events; }

        @Override public RetrievalStatus loadStoredIndex(Path root) {
            events.add("load:" + name);
            if (loadFailure != null) throw loadFailure;
            return loaded;
        }

        @Override public RetrievalStatus indexProjectOwned(Path root, boolean force, IndexWriterLock.LockHandle owner) {
            owner.requireRoot(root);
            events.add("index:" + name);
            duringIndex.run();
            if (indexFailure != null) throw indexFailure;
            return indexed;
        }

        @Override public void release() {
            events.add("release:" + name);
            releases++;
            if (releaseFailure != null) throw releaseFailure;
        }
    }

    /** Retains actual factory wiring; the observer runs before the facade can release a candidate. */
    private static final class ObservedBinding extends RetrievalService {
        final RetrievalService inner;
        DirectoryReader loadedReader;
        int releases;
        ObservedBinding(RetrievalService inner) { this.inner = inner; }
        @Override public RetrievalStatus loadStoredIndex(Path root) {
            RetrievalStatus result = inner.loadStoredIndex(root);
            loadedReader = openReader(inner);
            return result;
        }
        @Override public RetrievalStatus status() { return inner.status(); }
        @Override public Optional<Artifact> getArtifact(String id) { return inner.getArtifact(id); }
        @Override public void release() { releases++; inner.release(); }
    }
}
