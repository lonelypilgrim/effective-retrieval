package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.claims.ModuleCycleOracle;
import java.util.List;

/**
 * Feature 321: supplies the {@code no-cycle} predicate's module facts from
 * {@link ArchitectureFactsIndex}, which is package-private here.
 *
 * <p>This class exists so the dependency points the right way. The claim engine was lifted out of
 * this package precisely so the new surface would not depend on the review packet (research D2), and
 * {@code ArchitectureFactsIndex}'s accessors are package-private — so rather than widen that shipped
 * API for one caller, the adapter lives HERE and hands out the narrow interface the engine declared.
 * Callers outside this package get {@link ModuleCycleOracle} and never see the index.
 */
public final class ArchitectureCycleOracle implements ModuleCycleOracle {

    private final ArchitectureFactsIndex index;

    private ArchitectureCycleOracle(ArchitectureFactsIndex index) {
        this.index = index;
    }

    /** Build cycle facts for {@code snapshot}, or {@code null} when there is nothing to build from. */
    public static ModuleCycleOracle of(GraphSnapshot snapshot) {
        return snapshot == null ? null : new ArchitectureCycleOracle(ArchitectureFactsIndex.of(snapshot));
    }

    /** Wrap an already-built index (the review packet has one in hand and must not build a second). */
    static ModuleCycleOracle over(ArchitectureFactsIndex index) {
        return index == null ? null : new ArchitectureCycleOracle(index);
    }

    @Override
    public boolean knowsModule(String module) {
        return index.knowsModule(module);
    }

    @Override
    public List<String> cyclePath(String module) {
        ArchitectureFactsIndex.CycleResult cycle = index.cycle(module);
        return cycle.cyclic() ? cycle.path() : List.of();
    }
}
