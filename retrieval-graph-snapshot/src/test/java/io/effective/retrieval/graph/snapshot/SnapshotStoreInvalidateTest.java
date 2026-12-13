package io.effective.retrieval.graph.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 383 (FR-004, T001/T002) — {@code invalidate()} gives the parsed snapshot back.
 *
 * <p>Feature 136's {@link CachingGraphSnapshotStore} retains one fully parsed snapshot, which at
 * OpenMRS scale is tens of MB and is the largest single item a bound project holds after its
 * artifact list. Its javadoc calls the cache "bounded: at most ONE parsed snapshot", and that is
 * true <em>per instance</em> — but the MCP runtime builds one instance per bound project, so the
 * total was unbounded. Feature 383 bounds the project cache; this method is how an evicted
 * project's snapshot is actually released rather than merely dereferenced.
 *
 * <p>The assertion is <b>instance identity</b>, which feature 136's own suite established as an
 * exact proxy for "parsed": the base store builds a fresh snapshot object on every parse, so a
 * second load returning the SAME instance proves a cache hit and a DIFFERENT instance proves a
 * re-parse. A test that only called {@code invalidate()} and checked it did not throw would pass
 * against an empty body.
 */
class SnapshotStoreInvalidateTest {

    @TempDir
    Path tempDir;

    private Path saved() {
        GraphSnapshot snapshot = new GraphSnapshotStore().build("gen-1", "gen-1",
                List.of(MigrationFixtures.artifact("java.class:N0"),
                        MigrationFixtures.artifact("java.class:N1")),
                List.<Link>of(MigrationFixtures.link("java.class:N0", "java.class:N1", "calls")));
        Path file = tempDir.resolve("snapshot.json");
        new GraphSnapshotStore().save(file, snapshot);
        return file;
    }

    @Test
    void invalidate_drops_the_cached_snapshot_so_the_next_load_re_parses() {
        CachingGraphSnapshotStore store = new CachingGraphSnapshotStore();
        Path file = saved();
        GraphSnapshot first = store.load(file);
        assertThat(store.load(file))
                .as("precondition: an unchanged file is a cache hit — same instance")
                .isSameAs(first);

        store.invalidate();

        assertThat(store.load(file))
                .as("FR-004: after invalidate the snapshot is gone and the store re-parses")
                .isNotSameAs(first);
    }

    @Test
    void invalidate_is_idempotent_and_safe_before_any_load() {
        // The release path cannot know whether a bound project ever loaded its snapshot: a bind that
        // failed partway still leaves a cache entry to release.
        CachingGraphSnapshotStore store = new CachingGraphSnapshotStore();

        assertThatCode(store::invalidate).doesNotThrowAnyException();
        assertThatCode(store::invalidate).doesNotThrowAnyException();

        Path file = saved();
        GraphSnapshot loaded = store.load(file);
        assertThat(loaded.artifacts()).as("the store still works after redundant invalidation")
                .extracting(Artifact::id)
                .containsExactly("java.class:N0", "java.class:N1");
    }

    @Test
    void the_base_store_invalidate_is_a_harmless_no_op() {
        // T001's base declaration exists so RetrievalService can call invalidate() through the
        // field's declared type instead of testing instanceof on a decorator. The base retains
        // nothing, so the only contract is that calling it changes no answer.
        GraphSnapshotStore store = new GraphSnapshotStore();
        Path file = saved();
        GraphSnapshot before = store.load(file);

        store.invalidate();

        GraphSnapshot after = store.load(file);
        assertThat(after.artifacts()).extracting(Artifact::id)
                .containsExactly("java.class:N0", "java.class:N1");
        assertThat(after.linksFrom("java.class:N0")).extracting(Link::type).containsExactly("calls");
        assertThat(before.exists("java.class:N1")).isTrue();
    }
}
