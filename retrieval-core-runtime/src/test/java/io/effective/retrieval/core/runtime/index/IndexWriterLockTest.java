package io.effective.retrieval.core.runtime.index;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IndexWriterLockTest {
    @TempDir
    Path projectRoot;

    @Test
    void sameRootLockPreventsSecondWriterUntilFirstHandleCloses() {
        IndexWriterLock writerLock = new IndexWriterLock();

        try (IndexWriterLock.LockHandle first = writerLock.tryAcquire(projectRoot).orElseThrow()) {
            assertThat(first.projectRoot()).isEqualTo(projectRoot.toAbsolutePath().normalize());
            assertThat(writerLock.tryAcquire(projectRoot)).isEmpty();
        }

        assertThat(writerLock.tryAcquire(projectRoot)).isPresent()
                .get()
                .satisfies(IndexWriterLock.LockHandle::close);
    }

    @Test
    void differentProjectRootsHaveIndependentLocks() {
        IndexWriterLock writerLock = new IndexWriterLock();
        Path otherRoot = projectRoot.resolveSibling(projectRoot.getFileName() + "-other");

        try (IndexWriterLock.LockHandle first = writerLock.tryAcquire(projectRoot).orElseThrow();
                IndexWriterLock.LockHandle second = writerLock.tryAcquire(otherRoot).orElseThrow()) {
            assertThat(first.projectRoot()).isNotEqualTo(second.projectRoot());
            assertThat(first.lockPath()).isNotEqualTo(second.lockPath());
        }
    }

    @Test
    void lockPathLivesUnderEffectiveRetrievalWorkspace() {
        IndexWriterLock writerLock = new IndexWriterLock();

        try (IndexWriterLock.LockHandle handle = writerLock.tryAcquire(projectRoot).orElseThrow()) {
            assertThat(handle.lockPath()).isEqualTo(projectRoot.toAbsolutePath().normalize()
                    .resolve(".effective-retrieval/index-writer.lock"));
            assertThat(Files.exists(handle.lockPath())).isTrue();
        }
    }

    @Test
    void releasesLockWhenProtectedIndexingCodeThrows() {
        IndexWriterLock writerLock = new IndexWriterLock();

        assertThatThrownBy(() -> {
            try (IndexWriterLock.LockHandle ignored = writerLock.tryAcquire(projectRoot).orElseThrow()) {
                throw new IllegalStateException("synthetic indexing failure");
            }
        }).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("synthetic indexing failure");

        assertThat(writerLock.tryAcquire(projectRoot)).isPresent()
                .get()
                .satisfies(IndexWriterLock.LockHandle::close);
    }
}
