package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.effective.retrieval.core.api.model.Artifact;
import java.nio.file.Path;
import java.util.List;
import org.apache.lucene.index.DirectoryReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 383 (FR-004, T004) — {@code close()} must actually give the resources back.
 *
 * <p><b>Why this test asserts effects and not calls.</b> Feature 383 bounds the MCP server's
 * per-project service cache, and eviction drops the reference to a {@code RetrievalService}. For the
 * heap that is enough: the artifact list and the parsed graph snapshot become unreachable and the
 * collector takes them. For this class it is <b>not</b> enough. A loaded index holds an
 * {@code FSDirectory} and a cached {@link DirectoryReader}; on Lucene 10 the directory maps segments
 * through a shared {@code Arena}, which is released on an explicit close and is <b>not</b> reclaimed
 * merely because the object became unreachable. An eviction that only dropped the reference would
 * trade the measured heap exhaustion for a descriptor and address-space leak that is quieter and
 * harder to attribute than the crash it replaced.
 *
 * <p>So the assertions here are {@code getRefCount() == 0} on the superseded reader and a different
 * directory afterwards — both observable, both false against an empty {@code close()} body. A test
 * that asserted only "close() returned normally", or only that a search came back empty, would pass
 * against exactly the no-op this test exists to forbid (NC-001 control 2).
 */
class LuceneArtifactSearchCloseTest {

    private static List<Artifact> corpus() {
        return List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders", "OrderService",
                        "com.example.OrderService", "OrderService listAll customers",
                        "src/main/java/com/example/OrderService.java"),
                artifact("java.class:com.example.RefundService", "java.class", "payments", "RefundService",
                        "com.example.RefundService", "RefundService refund payments",
                        "src/main/java/com/example/RefundService.java"));
    }

    /** A search serving a real on-disk (FSDirectory-backed) index, which is what eviction meets. */
    private static LuceneArtifactSearch loadedFromDisk(Path workspace) {
        LuceneArtifactSearch writer = new LuceneArtifactSearch();
        writer.index(corpus(), "generation-1");
        writer.save(workspace);

        LuceneArtifactSearch loaded = new LuceneArtifactSearch();
        loaded.load(workspace);
        return loaded;
    }

    @Test
    void close_releases_the_cached_reader_and_the_directory(@TempDir Path workspace) {
        LuceneArtifactSearch search = loadedFromDisk(workspace);
        // A read is what materialises the cached reader/searcher pair; without it there is nothing
        // to observe being released and the test would be vacuous.
        assertThat(search.getById("java.class:com.example.OrderService")).isPresent();
        DirectoryReader servingReader = search.peekCachedReader();
        assertThat(servingReader).as("a served read must have cached a reader to release").isNotNull();
        assertThat(servingReader.getRefCount())
                .as("precondition: the serving reader is open before close()")
                .isPositive();

        search.close();

        assertThat(servingReader.getRefCount())
                .as("FR-004: the superseded reader is closed, not merely dereferenced — refCount 0")
                .isZero();
        assertThat(search.peekCachedReader())
                .as("FR-004: no reader is retained over the released directory")
                .isNull();
    }

    @Test
    void a_closed_search_is_empty_and_valid_rather_than_poisoned(@TempDir Path workspace) {
        // C15. Callers look a service up and then use it outside any lock, so a caller can hold a
        // reference across an eviction. Released-and-empty makes that caller see no results;
        // closed-and-poisoned would surface AlreadyClosedException on an unrelated call, which is a
        // worse failure than the one being fixed.
        LuceneArtifactSearch search = loadedFromDisk(workspace);
        assertThat(search.getById("java.class:com.example.OrderService")).isPresent();

        search.close();

        assertThatCode(() -> search.getById("java.class:com.example.OrderService"))
                .as("C15: a stale holder gets an empty answer, never an exception")
                .doesNotThrowAnyException();
        assertThat(search.getById("java.class:com.example.OrderService"))
                .as("C15: released means empty")
                .isEmpty();
    }

    @Test
    void close_is_idempotent(@TempDir Path workspace) {
        // C14 at this layer: the cache releases exactly once, but RetrievalService.release() is
        // itself idempotent, so this must not depend on the caller counting.
        LuceneArtifactSearch search = loadedFromDisk(workspace);
        assertThat(search.getById("java.class:com.example.RefundService")).isPresent();

        search.close();

        assertThatCode(search::close).as("C14: a second close is a no-op").doesNotThrowAnyException();
        assertThat(search.getById("java.class:com.example.RefundService")).isEmpty();
    }

    @Test
    void close_on_a_search_that_never_loaded_anything_is_harmless(@TempDir Path workspace) {
        // The eviction path cannot know whether a service ever completed a load: a bind that failed
        // partway still leaves an entry in the cache, and releasing it must not throw.
        LuceneArtifactSearch never = new LuceneArtifactSearch();

        assertThatCode(never::close).doesNotThrowAnyException();
        assertThat(never.peekCachedReader()).isNull();
    }
}
