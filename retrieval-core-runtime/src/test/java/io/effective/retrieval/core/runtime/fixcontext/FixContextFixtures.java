package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 086 test fixtures: a SYNTHETIC graph builder (no OpenMRS/large enterprise corpus data) that constructs
 * {@link GraphSnapshot}s with per-artifact source paths and per-{@code calls}-link honesty fields
 * ({@code resolutionStrategy}/{@code candidateCount}), supports ADVERSARIAL insertion order (so determinism
 * assertions prove the SORT drives the result), and exposes a throwing {@code linksUnboundedScan} decorator
 * that fails any read-path unbounded scan loudly (FR-014).
 */
final class FixContextFixtures {

    static final String GEN = "generation-fixcontext";

    private FixContextFixtures() {
    }

    private static Evidence evidence(String sourcePath, Confidence confidence) {
        return new Evidence("test", sourcePath, 10, 20, "snippet", "fixture", confidence);
    }

    static Artifact artifact(String id, String kind, String name, String sourcePath, Confidence confidence) {
        return new Artifact(id, kind, "root", name, name, name, name, sourcePath,
                Map.of(), "test", GEN, List.of(evidence(sourcePath, confidence)));
    }

    static Builder builder() {
        return new Builder();
    }

    static final class Builder {
        private final List<Artifact> artifacts = new ArrayList<>();
        private final List<Link> links = new ArrayList<>();

        Builder add(String id, String kind, String name, String sourcePath) {
            return add(id, kind, name, sourcePath, Confidence.EXACT);
        }

        Builder add(String id, String kind, String name, String sourcePath, Confidence confidence) {
            artifacts.add(artifact(id, kind, name, sourcePath, confidence));
            return this;
        }

        /** Feature 189: an artifact in a specific Maven module (the crossed_boundary_count input). */
        Builder addInModule(String id, String kind, String name, String sourcePath, String module) {
            artifacts.add(new Artifact(id, kind, module, name, name, name, name, sourcePath,
                    Map.of(), "test", GEN, List.of(evidence(sourcePath, Confidence.EXACT))));
            return this;
        }

        /** Feature 156: an artifact carrying an {@code architecturalRole} field (the role-weight input). */
        Builder addWithRole(String id, String kind, String name, String sourcePath, Confidence confidence,
                            String architecturalRole) {
            artifacts.add(new Artifact(id, kind, "root", name, name, name, name, sourcePath,
                    Map.of("architecturalRole", architecturalRole), "test", GEN,
                    List.of(evidence(sourcePath, confidence))));
            return this;
        }

        /** Feature 168: an artifact carrying arbitrary {@code fields} (e.g. {@code annotations} for 166). */
        Builder addWithFields(String id, String kind, String name, String sourcePath,
                              Map<String, Object> fields) {
            artifacts.add(new Artifact(id, kind, "root", name, name, name, name, sourcePath,
                    Map.copyOf(fields), "test", GEN, List.of(evidence(sourcePath, Confidence.EXACT))));
            return this;
        }

        /** A {@code calls} edge carrying the feature-084 honesty fields. */
        Builder calls(String sourceId, String targetId, Confidence confidence, String resolutionStrategy,
                      Integer candidateCount) {
            Map<String, Object> fields = new LinkedHashMap<>();
            if (resolutionStrategy != null) {
                fields.put("resolutionStrategy", resolutionStrategy);
            }
            if (candidateCount != null) {
                fields.put("candidateCount", candidateCount);
            }
            links.add(link(sourceId, targetId, "calls", confidence, fields));
            return this;
        }

        /** A {@code calls} edge whose {@code candidateCount} is persisted as a STRING (coercion path). */
        Builder callsStringCandidateCount(String sourceId, String targetId, Confidence confidence,
                                          String resolutionStrategy, String candidateCount) {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("resolutionStrategy", resolutionStrategy);
            fields.put("candidateCount", candidateCount);
            links.add(link(sourceId, targetId, "calls", confidence, fields));
            return this;
        }

        /**
         * Feature 343: a {@code calls} edge carrying the 084 honesty fields PLUS the two calls-facet keys.
         * A null {@code invocationForm}/{@code targetResolution} OMITS that key, so the unlabelled and
         * one-key-only shapes an index predating the mint produces are reachable from a fixture.
         */
        Builder callsWithFacets(String sourceId, String targetId, Confidence confidence,
                String resolutionStrategy, Integer candidateCount, String invocationForm,
                String targetResolution) {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("resolutionStrategy", resolutionStrategy);
            fields.put("candidateCount", candidateCount);
            if (invocationForm != null) {
                fields.put("invocationForm", invocationForm);
            }
            if (targetResolution != null) {
                fields.put("targetResolution", targetResolution);
            }
            links.add(link(sourceId, targetId, "calls", confidence, fields));
            return this;
        }

        /** A {@code calls} edge whose link {@code fields()} OMITS resolutionStrategy/candidateCount. */
        Builder callsNoFields(String sourceId, String targetId, Confidence confidence) {
            links.add(link(sourceId, targetId, "calls", confidence, Map.of()));
            return this;
        }

        /**
         * Feature 156: a DISTINCT {@code calls} edge from {@code sourceId} to {@code targetId} carrying a
         * unique {@code callSite} discriminator in its link id, so multiple call sites of one caller produce
         * multiple (non-merging) {@code calls} edges — the call-site MULTIPLICITY input. The Neighbor still
         * shares one {@code targetId} (the caller id), so its edges are a contiguous run under NEIGHBOR_ORDER.
         */
        Builder callsAt(String sourceId, String targetId, Confidence confidence, String callSite) {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("resolutionStrategy", "exact-member");
            String id = "calls:" + sourceId + "->" + targetId + "@" + callSite;
            links.add(new Link(id, sourceId, targetId, "calls", confidence, "fixture-link", fields, "test",
                    GEN, List.of(new Evidence("test", "Link.java", 1, 1, "snippet", "fixture", confidence))));
            return this;
        }

        Builder declares(String typeId, String memberId) {
            links.add(link(typeId, memberId, "declares", Confidence.EXACT, Map.of()));
            return this;
        }

        /** Feature 153: a {@code maps_to} edge (jpa.entity → db.table). */
        Builder mapsTo(String entityId, String tableId) {
            links.add(link(entityId, tableId, "maps_to", Confidence.EXACT, Map.of()));
            return this;
        }

        /** Feature 153: a 0-hop {@code has_risk} edge (subject → migration.risk). */
        Builder hasRisk(String subjectId, String riskId) {
            links.add(link(subjectId, riskId, "has_risk", Confidence.HEURISTIC, Map.of()));
            return this;
        }

        /** Feature 153: a {@code web.handled_by} edge (servlet → java.class entrypoint). */
        Builder webHandledBy(String servletId, String classId) {
            links.add(link(servletId, classId, "web.handled_by", Confidence.EXACT, Map.of()));
            return this;
        }

        /** Feature 153: a {@code spring.endpoint.handled_by} edge (endpoint → java.method). */
        Builder springEndpointHandledBy(String endpointId, String methodId) {
            links.add(link(endpointId, methodId, "spring.endpoint.handled_by", Confidence.EXACT, Map.of()));
            return this;
        }

        Builder tests(String sourceId, String targetId, Confidence confidence) {
            links.add(link(sourceId, targetId, "tests", confidence, Map.of()));
            return this;
        }

        Builder sameMethodAs(String testId, String methodId) {
            links.add(link(testId, methodId, "same_method_as", Confidence.EXACT, Map.of()));
            return this;
        }

        private static Link link(String sourceId, String targetId, String type, Confidence confidence,
                                 Map<String, Object> fields) {
            return new Link(type + ":" + sourceId + "->" + targetId, sourceId, targetId, type, confidence,
                    "fixture-link", fields, "test", GEN,
                    List.of(new Evidence("test", "Link.java", 1, 1, "snippet", "fixture", confidence)));
        }

        GraphSnapshot build() {
            return new GraphSnapshotStore().build(GEN, GEN, artifacts, links);
        }

        GraphSnapshot buildNoUnboundedScan() {
            return new NoUnboundedScanSnapshot(build());
        }
    }

    /** Decorator: delegates every bounded accessor but THROWS on {@link #linksUnboundedScan()} (FR-014). */
    static final class NoUnboundedScanSnapshot implements GraphSnapshot {
        private final GraphSnapshot delegate;

        NoUnboundedScanSnapshot(GraphSnapshot delegate) {
            this.delegate = delegate;
        }

        @Override
        public Iterable<Link> linksUnboundedScan() {
            throw new AssertionError("FixContextReadModel called linksUnboundedScan() on the read path "
                    + "(FR-014 violation: fix-context MUST come from per-node artifact/linksFrom/linksTo)");
        }

        @Override
        public String schemaVersion() {
            return delegate.schemaVersion();
        }

        @Override
        public String artifactGenerationId() {
            return delegate.artifactGenerationId();
        }

        @Override
        public String graphGenerationId() {
            return delegate.graphGenerationId();
        }

        @Override
        public long artifactCount() {
            return delegate.artifactCount();
        }

        @Override
        public long linkCount() {
            return delegate.linkCount();
        }

        @Override
        public java.util.Optional<Artifact> artifact(String id) {
            return delegate.artifact(id);
        }

        @Override
        public boolean exists(String id) {
            return delegate.exists(id);
        }

        @Override
        public Iterable<Artifact> artifacts() {
            return delegate.artifacts();
        }

        @Override
        public Iterable<String> neighborsOut(String id) {
            return delegate.neighborsOut(id);
        }

        @Override
        public Iterable<String> neighborsIn(String id) {
            return delegate.neighborsIn(id);
        }

        @Override
        public Iterable<Link> linksFrom(String id) {
            return delegate.linksFrom(id);
        }

        @Override
        public Iterable<Link> linksTo(String id) {
            return delegate.linksTo(id);
        }
    }
}
