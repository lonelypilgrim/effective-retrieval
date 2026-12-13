package io.effective.retrieval.core.api.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 347 (T022/T023, FR-016) — transient run-state slots.
 *
 * <p><b>The shape this replaces, and why.</b> The source branch declared
 * {@code JAVA_PARSE_CACHE_SLOT} and {@code JAVA_PARSE_ASM_INDEX_SLOT} as public constants on this
 * class so that {@code RoleAssignmentService} in core-runtime could name them and release them. That
 * puts Java-parse vocabulary in core to serve a core-side call, which Constitution Principle I
 * forbids: core owns the run-state MECHANISM, plugins own what goes in it.
 *
 * <p>The replacement inverts the direction. The seam that creates a slot declares it transient at
 * creation; core releases <em>all</em> transient slots at a defined point and never learns a single
 * key. Adding a third transient slot (347 adds a refused-path set) then needs no core change at all —
 * which is the real test of whether the boundary is in the right place.
 */
class ParseRunStateTransientSlotTest {

    @Test
    void aSlotIsRetainedUntilItIsDeclaredTransientAndReleased() {
        ParseRunState state = ParseRunState.create();
        Map<String, String> cache = state.computeIfAbsent("some.cache", LinkedHashMap::new);
        cache.put("a", "1");

        // Not transient: a release must not touch it.
        state.releaseTransient();
        assertThat(state.<Map<String, String>>get("some.cache")).containsEntry("a", "1");
    }

    @Test
    void releaseTransientDropsEveryDeclaredSlotAndNothingElse() {
        ParseRunState state = ParseRunState.create();
        Map<String, String> transientCache =
                state.computeIfAbsentTransient("java-parse.parse-cache", LinkedHashMap::new);
        Map<String, String> durable = state.computeIfAbsent("some.durable", LinkedHashMap::new);
        transientCache.put("k", "v");
        durable.put("k", "v");

        state.releaseTransient();

        assertThat(state.<Map<String, String>>get("java-parse.parse-cache"))
                .as("a transient slot is unbound by release")
                .isNull();
        assertThat(state.<Map<String, String>>get("some.durable"))
                .as("a slot nobody declared transient is untouched")
                .containsEntry("k", "v");
    }

    @Test
    void releaseAlsoClearsAReleasedCollectionSoAnAliasCannotKeepItAlive() {
        // The whole point is heap, not tidiness: ParseService holds its own reference to the cache
        // map. Unbinding the slot while an alias still points at a full map frees nothing, so the
        // released value is cleared as well.
        ParseRunState state = ParseRunState.create();
        Map<String, String> alias =
                state.computeIfAbsentTransient("java-parse.parse-cache", LinkedHashMap::new);
        alias.put("k", "v");

        state.releaseTransient();

        assertThat(alias)
                .as("the aliased map is cleared, not merely unbound — an alias holding a full map "
                        + "defeats the release entirely")
                .isEmpty();
    }

    @Test
    void releasingTwiceIsANoOp() {
        ParseRunState state = ParseRunState.create();
        state.computeIfAbsentTransient("java-parse.parse-cache", LinkedHashMap::new);
        state.releaseTransient();
        state.releaseTransient();
        assertThat(state.<Object>get("java-parse.parse-cache")).isNull();
    }

    @Test
    void releasingWithNothingBoundIsANoOp() {
        ParseRunState state = ParseRunState.create();
        state.releaseTransient();
        assertThat(state.<Object>get("anything")).isNull();
    }

    @Test
    void aTransientSlotIsStillComputeIfAbsent() {
        ParseRunState state = ParseRunState.create();
        List<String> first = state.computeIfAbsentTransient("slot", ArrayList::new);
        List<String> second = state.computeIfAbsentTransient("slot", ArrayList::new);
        assertThat(second).isSameAs(first);
    }

    @Test
    void aSlotDeclaredTransientOnceStaysTransientEvenIfLaterFetchedPlainly() {
        ParseRunState state = ParseRunState.create();
        state.computeIfAbsentTransient("slot", LinkedHashMap::new);
        state.computeIfAbsent("slot", LinkedHashMap::new);
        state.releaseTransient();
        assertThat(state.<Object>get("slot"))
                .as("a plain fetch must not silently downgrade a slot's transient declaration")
                .isNull();
    }

    @Test
    void anOwnerSuppliedReleaseActionRunsForStateCoreCannotDrainItself() {
        // The parse cache is a Map and the refused-path set is a Collection, both of which core can
        // empty generically. The bytecode fact index is neither — it is an opaque object with several
        // maps inside — and unbinding the slot frees nothing while the enricher still holds a field
        // pointing at it. The owner therefore supplies the "empty yourself" action.
        ParseRunState state = ParseRunState.create();
        Opaque opaque = state.computeIfAbsentTransient("java-parse.asm-fact-index",
                Opaque::release, Opaque::new);
        opaque.contents.add("a fact");

        state.releaseTransient();

        assertThat(state.<Opaque>get("java-parse.asm-fact-index")).isNull();
        assertThat(opaque.contents)
                .as("an object core cannot introspect is still emptied, because its owner said how")
                .isEmpty();
        assertThat(opaque.released).isTrue();
    }

    @Test
    void aReleaseActionIsNotRunForASlotNobodyDeclaredTransient() {
        ParseRunState state = ParseRunState.create();
        Opaque opaque = state.computeIfAbsent("durable", Opaque::new);
        opaque.contents.add("a fact");

        state.releaseTransient();

        assertThat(opaque.released).isFalse();
        assertThat(opaque.contents).containsExactly("a fact");
    }

    /** Stands in for the bytecode fact index: opaque to core, emptied only by its owner. */
    private static final class Opaque {
        private final List<String> contents = new ArrayList<>();
        private boolean released;

        void release() {
            contents.clear();
            released = true;
        }
    }

    @Test
    void nullKeyIsRejectedOnTheTransientPathToo() {
        ParseRunState state = ParseRunState.create();
        assertThatThrownBy(() -> state.computeIfAbsentTransient(null, ArrayList::new))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("key");
    }
}
