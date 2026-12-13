package io.effective.retrieval.core.runtime.index;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 355 (FR-002 / FR-003 / TQ-008). The rule deciding whether an unchanged file's cached
 * artifacts may be reloaded wholesale.
 *
 * <p><b>Why the rule changed.</b> Feature 162 filtered per artifact, on {@code Artifact.producer()},
 * against a set built from **plugin descriptor ids** — and asserted in a comment that
 * "{@code producer()} equals the plugin id for every declared plugin". It does not:
 * {@code SqlConfigTableArtifactFactory} mints under {@code "sqlconfig"} while its plugin is
 * {@code "properties"}, so every config-SQL {@code db.table} was silently dropped on every incremental
 * re-index, along with every link into it. The file's recorded producer plugins are the honest key.
 */
class IncrementalReloadProducerRuleTest {

    private static Set<String> safe(String... ids) {
        return new LinkedHashSet<>(List.of(ids));
    }

    /** Every declared plugin id in the run — safe and unsafe alike. */
    private static final List<String> ACTIVE = List.of("safe-a", "safe-b", "unsafe-agg");

    private static boolean rule(List<String> recorded, Set<String> safeProducers) {
        return IndexingCoordinator.reloadsEveryCachedArtifact(recorded, safeProducers, ACTIVE);
    }

    @Test
    void aFileWhoseProducersAreAllSafeReloadsWholesale() {
        assertThat(rule(List.of("safe-a"), safe("safe-a", "safe-b"))).isTrue();
        assertThat(rule(List.of("safe-a", "safe-b"), safe("safe-a", "safe-b"))).isTrue();
    }

    /**
     * FR-003. Feature 162's rationale is preserved exactly: a file touched by a safe AND an unsafe
     * plugin must not reload wholesale, because the per-file producer list cannot separate the two
     * producers within that one file.
     */
    @Test
    void aFileWithAnyUnsafeProducerDoesNotReloadWholesale() {
        assertThat(rule(List.of("safe-a", "unsafe-agg"), safe("safe-a"))).isFalse();
        assertThat(rule(List.of("unsafe-agg"), safe("safe-a"))).isFalse();
    }

    /**
     * TQ-008, and it is kill criterion 1. "Every recorded producer is safe" is **vacuously true of an
     * empty list**, so a cache entry with no recorded producers would take the permissive branch and
     * reload anything at all — including an unsafe producer's artifacts, which is the one thing
     * feature 162 exists to prevent. The emptiness check is not defensive tidiness.
     */
    @Test
    void anEmptyProducerListDoesNotTakeThePermissiveBranch() {
        assertThat(rule(List.of(), safe("safe-a")))
                .as("vacuous truth must not open the gate")
                .isFalse();
        assertThat(rule(List.of(), safe())).isFalse();
    }

    @Test
    void aNullProducerListIsTreatedAsEmpty() {
        assertThat(rule(null, safe("safe-a"))).isFalse();
    }

    /**
     * The defect in one case: `properties` is per-file-safe, so a file it owns reloads wholesale and
     * the `sqlconfig`-produced db.table inside it comes back — where the old per-artifact filter
     * dropped it for having a producer that is not a plugin id.
     */
    /**
     * The defect, in the shape the cache actually records it. {@code FileFactEntry.producerPluginIds}
     * is populated from {@code Artifact.producer()}, so a file whose owning plugin mints under a
     * second, synthetic producer records BOTH — not just the plugin id. A rule demanding that every
     * entry be a safe plugin id rejects precisely that file, which is why the first version of this
     * fix changed nothing at all.
     */
    @Test
    void theSyntheticProducerShapeReloads() {
        assertThat(rule(List.of("safe-a", "synthetic"), safe("safe-a")))
                .as("a producer that is no plugin's id cannot be an UNSAFE plugin, and a safe plugin "
                        + "owns the file")
                .isTrue();
    }

    /**
     * An unrecognised producer is ignored, not trusted: on its own it demonstrates ownership by
     * nothing, so the permissive branch stays shut.
     */
    @Test
    void anUnrecognisedProducerAloneIsNotEnough() {
        assertThat(rule(List.of("synthetic"), safe("safe-a"))).isFalse();
    }

    /** An unsafe PLUGIN still vetoes, even alongside a safe one and an unrecognised producer. */
    @Test
    void anUnsafePluginVetoesEvenBesideAnUnrecognisedProducer() {
        assertThat(rule(List.of("safe-a", "synthetic", "unsafe-agg"), safe("safe-a"))).isFalse();
    }

    /**
     * <b>A KNOWN RESIDUAL, pinned so it is visible rather than discovered.</b> The veto keys on an
     * unsafe plugin's ID appearing in the file's recorded producers. If an UNSAFE plugin were to mint
     * artifacts for a file under a synthetic producer only — never under its own id — its id would not
     * appear, the file would look safe-owned, and its artifacts WOULD be reloaded. That is the one
     * shape this rule cannot see.
     *
     * <p>It is unreachable today and the reason is structural rather than lucky: the only producer
     * string in the tree belonging to a non-per-file-safe plugin is emitted by a LINK extractor, and
     * links are never reloaded from the cache — {@code materializedArtifacts()} is the only thing this
     * predicate gates. {@code NonPluginProducerGuardTest} is what keeps that true: a new synthetic
     * producer cannot be added without an explicit acknowledgement, and that acknowledgement is where
     * "is its owning plugin per-file-safe?" has to be answered.
     *
     * <p>Closing it properly needs a producer-to-plugin mapping the cache does not carry, which is a
     * format change this feature deliberately does not make (FR-008).
     */
    @Test
    void anUnsafePluginsSyntheticProducerWouldNotBeSeen() {
        assertThat(rule(List.of("safe-a", "synthetic-from-unsafe"), safe("safe-a")))
                .as("documented residual: the rule cannot attribute a synthetic producer to its plugin")
                .isTrue();
    }
}
