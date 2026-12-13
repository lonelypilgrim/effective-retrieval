package io.effective.retrieval.core.runtime.index;

import java.nio.file.Path;
import java.util.Optional;
import java.util.function.BiPredicate;

/**
 * Feature 248 (D-LAYER): the minimal collaborator the {@link AsyncIndexingCoordinator} consults to decide
 * whether a persisted STALE_LOCK / dead-RUNNING job record can be auto-recovered from a complete on-disk
 * index manifest. It returns the manifest generation iff the manifest is authoritative for serving — i.e.
 * {@link ManifestStatusReader#manifestDerived(Path, String, String)} yields a present status with
 * {@code state == "SUCCEEDED"}, {@code freshness == "FRESH"}, and a non-blank generation id (FR-009). An
 * absent, corrupt, or fingerprint-INCOMPATIBLE manifest yields {@link Optional#empty()} → no recovery
 * (FR-007).
 *
 * <p>This is a generic manifest-freshness reader, NOT plugin knowledge (Principle I): the coordinator stays
 * free of plugin coupling. The seam exists so coordinator unit tests can inject a deterministic FRESH/absent
 * verdict without building a real on-disk manifest + Lucene fixture (TQ-003); production wires
 * {@link #manifestBacked()} (the real {@link ManifestStatusReader}).
 */
@FunctionalInterface
public interface ManifestFreshnessProbe {

    /**
     * @return the manifest generation iff a complete, compatible, completed manifest exists for {@code root}
     *     (SUCCEEDED + FRESH + non-blank generation); {@link Optional#empty()} otherwise (absent / corrupt /
     *     incompatible). The coordinator probes with {@code asyncGenerationId == null}, so served generation
     *     == manifest generation is authoritative (no {@code index.generation_mismatch} on this route, M-2).
     */
    Optional<String> freshGeneration(Path root);

    /** Successful jobs may reuse a coherent generation that was demoted for coverage alone. */
    default Optional<String> eligibleReuseGeneration(Path root) {
        return freshGeneration(root);
    }

    /** A no-op probe (never recovers) — the default for the existing constructors so current behavior holds. */
    ManifestFreshnessProbe NONE = root -> Optional.empty();

    /** The production probe backed by the shared {@link ManifestStatusReader}. */
    static ManifestFreshnessProbe manifestBacked() {
        return manifestBacked(new ManifestStatusReader());
    }

    /** The production probe backed by a supplied {@link ManifestStatusReader} (the real freshness source). */
    static ManifestFreshnessProbe manifestBacked(ManifestStatusReader reader) {
        return manifestBacked(reader, (root, generation) -> true);
    }

    /** Verify installed plugin compatibility before reusing a published generation for a refresh. */
    public static ManifestFreshnessProbe manifestBacked(ManifestStatusReader reader,
            BiPredicate<Path, String> reuseCompatible) {
        java.util.Objects.requireNonNull(reader, "reader");
        java.util.Objects.requireNonNull(reuseCompatible, "reuseCompatible");
        return new ManifestFreshnessProbe() {
            @Override
            public Optional<String> freshGeneration(Path root) {
                return verified(root, false);
            }

            @Override
            public Optional<String> eligibleReuseGeneration(Path root) {
                return verified(root, true);
            }

            private Optional<String> verified(Path root, boolean allowCoverageDemotion) {
                return reader.manifestDerived(root, null, null)
                        .filter(status -> "SUCCEEDED".equals(status.state())
                                && ("FRESH".equals(status.freshness()) || allowCoverageDemotion
                                        && CoverageVerdictEvaluator.freshButForCoverage(
                                                status.freshness(), status.diagnostics())))
                        .map(io.effective.retrieval.core.api.model.RetrievalStatus::artifactGenerationId)
                        .filter(generation -> {
                            var publication = GenerationPublication.inspect(root);
                            return publication.reusable() && generation.equals(publication.generation())
                                    && reuseCompatible.test(root, generation);
                        });
            }
        };
    }
}
