package io.effective.retrieval.core.runtime.unreferenced;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Feature 191 test fixtures (the CoverageFixtures pattern): an ADVERSARIAL (non-sorted, shuffleable)
 * insertion-order snapshot builder so determinism assertions prove the SORT drives the result, plus a
 * throwing {@code linksUnboundedScan} decorator (FR-012 audit) and a small registry/plugin factory for
 * the FR-015/FR-016 provenance assertions.
 */
final class UnreferencedFixtures {

    static final String GEN = "art-gen-1";
    static final String GRAPH_GEN = "graph-gen-1";
    private static final List<Evidence> EVIDENCE =
            List.of(new Evidence("test", "Fixture.java", 1, 1, "snippet", "fixture", Confidence.EXACT));

    private UnreferencedFixtures() {
    }

    static Artifact artifact(String id, String kind, String name, String module, String sourceLocation) {
        return artifact(id, kind, name, module, sourceLocation, Map.of());
    }

    /** Feature 255: an artifact carrying explicit {@code fields} (e.g. {@code architecturalRole}). */
    static Artifact artifact(String id, String kind, String name, String module, String sourceLocation,
                             Map<String, Object> fields) {
        return new Artifact(id, kind, module, name, name + ".qualified", name, name, sourceLocation,
                fields, "test", GEN, EVIDENCE);
    }

    /**
     * Feature 255: an {@link EntrypointKindRegistry} declaring {@code kinds} as entrypoint kinds (each
     * with a SELF/empty handler chain), built through the SAME {@code build(List&lt;RetrievalPlugin&gt;)}
     * boot path production uses (no test-only seam). Kinds must be namespaced (contain a {@code .}).
     */
    static EntrypointKindRegistry entrypointRegistry(String... kinds) {
        List<EntrypointKindDeclaration> declarations = new ArrayList<>();
        for (String kind : kinds) {
            declarations.add(new EntrypointKindDeclaration(kind, List.of()));
        }
        RetrievalPlugin plugin = new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return UnreferencedFixtures.plugin("entrypoint-fixture");
            }

            @Override
            public List<EntrypointKindDeclaration> entrypointKinds() {
                return declarations;
            }
        };
        return EntrypointKindRegistry.build(List.of(plugin));
    }

    static Link link(String sourceId, String targetId, String type) {
        return new Link(type + ":" + sourceId + "->" + targetId, sourceId, targetId, type,
                Confidence.INFERRED, "fixture-link", Map.of(), "test", GEN, EVIDENCE);
    }

    /** A plugin descriptor declaring {@code linkTypes} (15-arg back-compat ctor → bare-name edge decls). */
    static PluginDescriptor plugin(String id, String... linkTypes) {
        return new PluginDescriptor(id, "1.0.0", List.of(), List.of(), List.of(), List.of(linkTypes),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of());
    }

    /** The standard fixture registry: java-source owns calls/declares; tests-junit owns tests/same_method_as. */
    static EdgeTypeRegistry registry() {
        return EdgeTypeRegistry.build(List.of(
                plugin("java-source", "calls", "declares"),
                plugin("tests-junit", "tests", "same_method_as"),
                plugin("spring-beans", "injects")), null);
    }

    /** Active plugins matching {@link #registry()} with the junit producer PRESENT. */
    static List<String> allActive() {
        return List.of("java-source", "tests-junit", "spring-beans");
    }

    static Builder builder() {
        return new Builder();
    }

    static final class Builder {
        private final List<Artifact> artifacts = new ArrayList<>();
        private final List<Link> links = new ArrayList<>();
        private String artifactGen = GEN;
        private String graphGen = GRAPH_GEN;

        Builder generation(String artifactGen, String graphGen) {
            this.artifactGen = artifactGen;
            this.graphGen = graphGen;
            return this;
        }

        Builder add(String id, String kind, String name) {
            return add(id, kind, name, "root", "src/" + name + ".java");
        }

        Builder add(String id, String kind, String name, String module, String sourceLocation) {
            artifacts.add(artifact(id, kind, name, module, sourceLocation));
            return this;
        }

        /** Feature 255: add an artifact tagged with an {@code architecturalRole} field (e.g. role.entry). */
        Builder addWithRole(String id, String kind, String name, String role) {
            artifacts.add(artifact(id, kind, name, "root", "src/" + name + ".java",
                    Map.of(ArchitecturalRole.FIELD, role)));
            return this;
        }

        Builder link(String sourceId, String targetId, String type) {
            links.add(UnreferencedFixtures.link(sourceId, targetId, type));
            return this;
        }

        /** Deterministically shuffle insertion order (adversarial; proves the sort, 173 lesson). */
        Builder shuffle(long seed) {
            Collections.shuffle(artifacts, new Random(seed));
            Collections.shuffle(links, new Random(seed + 1));
            return this;
        }

        GraphSnapshot build() {
            return new GraphSnapshotStore().build(artifactGen, graphGen, artifacts, links);
        }

        GraphSnapshot buildNoUnboundedScan() {
            return new NoUnboundedScanSnapshot(build());
        }
    }

    /** Decorator: delegates every bounded accessor but THROWS on {@code linksUnboundedScan()} (FR-012). */
    static final class NoUnboundedScanSnapshot implements GraphSnapshot {
        private final GraphSnapshot delegate;

        NoUnboundedScanSnapshot(GraphSnapshot delegate) {
            this.delegate = delegate;
        }

        @Override
        public Iterable<Link> linksUnboundedScan() {
            throw new AssertionError("FindUnreferencedReadModel called linksUnboundedScan() on the "
                    + "read path (FR-012 violation: absence MUST come from per-node linksFrom/linksTo)");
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
