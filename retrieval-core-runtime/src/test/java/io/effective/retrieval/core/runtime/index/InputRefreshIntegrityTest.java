package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static io.effective.retrieval.core.runtime.index.GenerationFixture.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InputRefreshIntegrityTest {
    @TempDir
    Path root;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void unreadableFileDoesNotBecomeDeletedEvenWhenForced(boolean force) throws Exception {
        try (var fixture = new GenerationFixture(root)) {
            var prior = fixture.coordinator.index(root);
            byte[] manifest = Files.readAllBytes(IndexingCoordinator.manifestPath(root));
            byte[] cache = Files.readAllBytes(FileFactCache.cachePath(fixture.workspace()));
            AtomicBoolean denied = new AtomicBoolean(true);
            fixture.coordinator.withInputAccess(new ChangeDetector.InputAccess() {
                @Override
                public String hash(Path file) throws IOException {
                    if (file.equals(root.resolve(BETA)) && denied.get()) {
                        throw new AccessDeniedException(file.toString());
                    }
                    return ChangeDetector.InputAccess.super.hash(file);
                }
            });

            assertThat(Files.exists(root.resolve(BETA))).isTrue();
            var failed = force ? fixture.service.indexProjectForced(root) : fixture.service.indexProject(root);

            assertThat(fixture.graphIds()).as("B is still present and must not become a deletion")
                    .containsExactlyInAnyOrder(A, B);
            assertThat(fixture.search.currentGenerationId()).contains(prior.generationId());
            assertThat(Files.readAllBytes(IndexingCoordinator.manifestPath(root))).isEqualTo(manifest);
            assertThat(Files.readAllBytes(FileFactCache.cachePath(fixture.workspace()))).isEqualTo(cache);
            assertThat(failed.freshness()).isEqualTo("FAILED");
            assertThat(failed.diagnostics()).singleElement().satisfies(d -> {
                assertThat(d.code()).isEqualTo("index.input_unreadable");
                assertThat(d.details()).containsEntry("path", BETA).containsEntry("operation", "read");
            });

            denied.set(false);
            assertThat(fixture.service.indexProject(root).freshness()).isEqualTo("FRESH");
            assertThat(fixture.graphIds()).containsExactlyInAnyOrder(A, B);
            Files.delete(root.resolve(BETA));
            fixture.coordinator.index(root);
            assertThat(fixture.graphIds()).containsExactly(A);
            assertThat(fixture.graphs.load(IndexingCoordinator.graphSnapshotPath(root)).linksFrom(A))
                    .extracting(Link::id).isEmpty();
        }
    }

    @Test
    void inaccessibleExcludedTreeDoesNotInvalidateAnOtherwiseVerifiedRefresh() throws Exception {
        try (var writer = new GenerationFixture(root)) {
            var first = writer.coordinator.index(root);
            Path directory = Files.createDirectories(root.resolve("target/unreadable"));
            Files.writeString(directory.resolve("Ignored.java"), "class Ignored {}");
            var mode = Files.getPosixFilePermissions(directory);
            Files.setPosixFilePermissions(directory, java.util.Set.of());
            try {
                org.junit.jupiter.api.Assumptions.assumeFalse(Files.isReadable(directory));
                var verified = writer.coordinator.index(root);
                assertThat(verified.generationId()).isEqualTo(first.generationId());
                assertThat(writer.graphIds()).containsExactlyInAnyOrder(A, B);
            } finally {
                Files.setPosixFilePermissions(directory, mode);
            }
        }
    }

    @Test
    void unreadableTreeOutsideAnAnchoredIncludeDoesNotRefuseSelectedFiles() throws Exception {
        try (var fixture = new GenerationFixture(root)) {
            Path privateTree = Files.createDirectory(root.resolve("private-data"));
            Files.writeString(privateTree.resolve("Ignored.java"), "class Ignored {}");
            var mode = Files.getPosixFilePermissions(privateTree);
            Files.setPosixFilePermissions(privateTree, java.util.Set.of());
            try {
                org.junit.jupiter.api.Assumptions.assumeFalse(Files.isReadable(privateTree));
                var selected = FileSelector.of(java.util.List.of("src/**/*.java"), java.util.List.of());
                var change = ChangeDetector.detect(root, selected, p -> false, java.util.Map.of());
                assertThat(change.observedHashes()).containsOnlyKeys(ALPHA, BETA);
                var broad = FileSelector.of(java.util.List.of("**/*.java"), java.util.List.of());
                assertThatThrownBy(() -> ChangeDetector.detect(root, broad, p -> false, java.util.Map.of()))
                        .isInstanceOf(IndexAttemptFailure.class)
                        .satisfies(ex -> assertThat(((IndexAttemptFailure) ex).diagnostic().details())
                                .containsEntry("path", "private-data").containsEntry("operation", "enumerate"));
            } finally {
                Files.setPosixFilePermissions(privateTree, mode);
            }
        }
    }

    @Test
    void failedEnumerationCannotProveDeletion() throws Exception {
        try (var fixture = new GenerationFixture(root)) {
            var prior = fixture.coordinator.index(root);
            var cache = fixture.cache().entries();
            var incomplete = new ChangeDetector.InputAccess() {
                @Override
                public Stream<Path> walk(Path path) {
                    return Stream.of(path.resolve(ALPHA), path.resolve("src")).map(entry -> {
                        if (Files.isDirectory(entry)) {
                            throw new UncheckedIOException(new AccessDeniedException(entry.toString()));
                        }
                        return entry;
                    });
                }
            };
            assertThatThrownBy(() -> ChangeDetector.detect(root, FileSelector.acceptAll(),
                    p -> false, cache, incomplete)).isInstanceOf(IndexingException.class);

            fixture.coordinator.withInputAccess(incomplete);
            var failed = fixture.service.indexProject(root);

            assertThat(failed.freshness()).isEqualTo("FAILED");
            assertThat(failed.diagnostics()).singleElement().satisfies(d -> {
                assertThat(d.code()).isEqualTo("index.input_unreadable");
                assertThat(d.details()).containsEntry("operation", "enumerate").containsEntry("path", "src");
            });
            assertThat(fixture.search.currentGenerationId()).contains(prior.generationId());
            assertThat(fixture.graphIds()).containsExactlyInAnyOrder(A, B);
            fixture.coordinator.withInputAccess(ChangeDetector.FILES);
            assertThat(fixture.service.indexProject(root).freshness()).isEqualTo("FRESH");
        }
    }
}
