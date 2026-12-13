package io.effective.retrieval.core.api.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Feature 241 (FR-003/SC-003, D3): the opaque per-run {@link ParseRunState} holder's own API contract —
 * {@code computeIfAbsent} installs once then reuses (the factory runs exactly once per key), distinct
 * keys hold independent values, {@code get} returns null for an absent key, and a null key is rejected.
 * Distinct from {@code ParseRunStateWiringTest}, which exercises context wiring + the parse cache built
 * ON TOP of this holder.
 */
class ParseRunStateTest {

    @Test
    void computeIfAbsentRunsFactoryOnceThenReusesTheStoredValue() {
        ParseRunState state = ParseRunState.create();
        AtomicInteger factoryCalls = new AtomicInteger();

        List<String> first = state.computeIfAbsent("cache", () -> {
            factoryCalls.incrementAndGet();
            return new ArrayList<>();
        });
        first.add("x");
        List<String> second = state.computeIfAbsent("cache", () -> {
            factoryCalls.incrementAndGet();
            return new ArrayList<>();
        });

        // Same instance on the second call; the second factory is NEVER invoked.
        assertThat(second).isSameAs(first);
        assertThat(second).containsExactly("x");
        assertThat(factoryCalls.get()).isEqualTo(1);
    }

    @Test
    void distinctKeysHoldIndependentValues() {
        ParseRunState state = ParseRunState.create();
        Object cache = state.computeIfAbsent("parse-cache", Object::new);
        Object index = state.computeIfAbsent("asm-index", Object::new);

        assertThat(index).isNotSameAs(cache);
        // Re-reading each key returns its own value.
        assertThat(state.<Object>get("parse-cache")).isSameAs(cache);
        assertThat(state.<Object>get("asm-index")).isSameAs(index);
    }

    @Test
    void getReturnsNullForAnAbsentKey() {
        ParseRunState state = ParseRunState.create();
        assertThat(state.<Object>get("never-installed")).isNull();
    }

    @Test
    void getReturnsTheComputeIfAbsentInstalledValue() {
        ParseRunState state = ParseRunState.create();
        List<Integer> installed = state.computeIfAbsent("k", ArrayList::new);
        assertThat(state.<List<Integer>>get("k")).isSameAs(installed);
    }

    @Test
    void nullKeyIsRejected() {
        ParseRunState state = ParseRunState.create();
        assertThatThrownBy(() -> state.computeIfAbsent(null, Object::new))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("key");
    }

    @Test
    void eachCreateYieldsAnIndependentEmptyHolder() {
        ParseRunState a = ParseRunState.create();
        ParseRunState b = ParseRunState.create();
        a.computeIfAbsent("k", () -> "value-in-a");
        // b does not see a's slot.
        assertThat(b.<String>get("k")).isNull();
        assertThat(a).isNotSameAs(b);
    }
}
