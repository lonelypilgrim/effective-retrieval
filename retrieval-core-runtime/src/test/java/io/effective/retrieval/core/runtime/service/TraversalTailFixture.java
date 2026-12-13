package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.CachingGraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Feature 197 (T003, FR-009(ii)) — the constructed skew corpus: a hand-built graph snapshot plus a
 * REAL in-memory Lucene fixture index with CONTROLLED skew between the two sources, wired into a
 * {@link RetrievalService} exactly as production wires them (the 196
 * {@code SearchEnvelopeByteIdentityTest} pattern), plus counting {@code getById}/legacy-lookup
 * seams for the structural-laziness pin.
 *
 * <h2>Membership skew (the controlled divergences — everything else is identical in both sources)</h2>
 * <ul>
 *   <li><b>PRIMARY legacy db.table resolve divergence</b>: {@link #LEGACY_TABLE_ID}
 *       ({@code db.table:patient}) is registered in the SNAPSHOT as its own artifact (name
 *       {@code patient_snapshot}) and reachable as a paged flow step AND a dataStores terminal from
 *       {@link #LEGACY_ENTRY_ID}; Lucene does NOT store that exact id but stores the canonical
 *       {@link #LEGACY_CANONICAL_ID} carrying {@code legacyId="db.table:PATIENT"}, so
 *       {@code getArtifact(LEGACY_TABLE_ID)} legacy-resolves to a DIFFERENT record.</li>
 *   <li><b>Row-3 graph-derived shape</b>: {@link #DERIVED_ID} is snapshot-present / Lucene-absent,
 *       reachable as a flow step from {@link #DERIVED_ENTRY_ID} and as an impact hop into
 *       {@link #IMPACT_ORIGIN_ID}.</li>
 *   <li><b>Stale-generation skew</b>: {@link #SKEWED_ID} exists in BOTH sources with DIFFERING
 *       name/sourceLocation (snapshot: {@code Skewed_snapshot}; Lucene: {@code Skewed_lucene}).</li>
 * </ul>
 *
 * <p>Defensive both-miss shapes (truth-table rows 2/4 — NOT constructible through the real builder,
 * which drops dangling links) are provided via {@link #stubSnapshot}, a hand-rolled
 * {@link GraphSnapshot} that DOES expose links to unregistered ids.
 */
final class TraversalTailFixture {
    private TraversalTailFixture() {
    }

    static final String GENERATION = "generation-197";

    // ---- parity subgraph (entry walks ONLY both-source-identical records)
    static final String ENTRY_ID = "java.class:fixture.Entry";
    static final String ALPHA_ID = "java.class:fixture.Alpha";
    static final String BETA_ID = "java.class:fixture.Beta";           // blank architecturalRole ""
    static final String GAMMA_ID = "java.class:fixture.Gamma";         // null sourceLocation, no role field
    static final String DELTA_ID = "java.class:fixture.Delta";         // empty "" sourceLocation
    static final String TABLE_ORDERS_ID = "db.table:catalog=@missing;schema=@missing;table=u:FIXTURE_ORDERS";
    static final String TABLE_AUDIT_ID = "db.table:catalog=@missing;schema=@missing;table=u:FIXTURE_AUDIT";
    static final String TABLE_META_ID = "db.table:catalog=@missing;schema=@missing;table=u:FIXTURE_META";

    // ---- single-oversized-step subgraph
    static final String OVERSIZED_ENTRY_ID = "java.class:fixture.OversizedEntry";
    static final String OVERSIZED_ID = "java.class:fixture.OversizedStepTarget";

    // ---- legacy divergence subgraph (PRIMARY constructed parity case)
    static final String LEGACY_ENTRY_ID = "java.class:fixture.LegacyEntry";
    static final String LEGACY_TABLE_ID = "db.table:patient";
    static final String LEGACY_CANONICAL_ID = "db.table:catalog=@missing;schema=@missing;table=u:PATIENT";

    // ---- row-3 graph-derived subgraph
    static final String DERIVED_ENTRY_ID = "java.class:fixture.DerivedEntry";
    static final String DERIVED_ID = "graph.derived:fixture.Synth";

    // ---- stale-skew subgraph
    static final String SKEW_ENTRY_ID = "java.class:fixture.SkewEntry";
    static final String SKEWED_ID = "java.class:fixture.Skewed";

    // ---- impact subgraphs: a PARITY origin (both-source-identical hops only) and a DIVERGENCE
    //      origin (row-3 graph-derived hop + legacy-shaped hop beside one parity hop)
    static final String PARITY_IMPACT_ORIGIN_ID = "java.class:fixture.ParityImpactOrigin";
    static final String IMPACT_ORIGIN_ID = "java.class:fixture.ImpactOrigin";
    static final String IMPACT_CALLER_ONE_ID = "java.class:fixture.ImpactCallerOne";
    static final String IMPACT_CALLER_NULL_LOC_ID = "java.class:fixture.ImpactCallerNullLoc";
    static final String IMPACT_SECOND_HOP_ID = "java.class:fixture.ImpactSecondHop";
    static final String ISOLATED_ID = "java.class:fixture.Isolated";   // zero-hop impact origin

    // ---- trace_boundary_flow rider subgraph
    static final String ENDPOINT_ID = "spring.endpoint:GET /fixture/orders";
    static final String HANDLER_ID = "java.method:fixture.Handler#handle()";

    /** The fixture wiring: service + counting seams + the PINNED snapshot instance. */
    record Wiring(RetrievalService service,
                  CountingLuceneArtifactSearch lucene,
                  GraphSnapshotStore graphStore,
                  GraphSnapshot snapshot,
                  IndexingManifestStore manifestStore,
                  Path projectRoot) {
    }

    /**
     * Builds and SELF-ASSERTS the fixture under {@code projectRoot} (a per-test temp dir).
     * The graph store is a {@link CachingGraphSnapshotStore} so every {@code load} of the saved
     * snapshot returns the SAME pinned instance the service traverses (oracle compares share it).
     */
    static Wiring build(Path projectRoot) {
        CountingLuceneArtifactSearch lucene = new CountingLuceneArtifactSearch();
        lucene.index(luceneArtifacts(), GENERATION);
        GraphSnapshotStore graphStore = new CachingGraphSnapshotStore();
        GraphSnapshot built = graphStore.build(GENERATION, GENERATION, snapshotArtifacts(), links());
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot), built);
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest(GENERATION,
                snapshotArtifacts().size(), Map.of(), List.of(), List.of(), "2026-06-11T08:00:00Z"));
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(), graphStore,
                manifestStore, projectRoot)
                // Feature 249: the registry-driven read model recognizes spring.endpoint only when its
                // owner declares it; this fixture supplies that declaration so the rider envelope resolves.
                .withEntrypointKindRegistry(io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry
                        .build(java.util.List.of(springEndpointDeclaringPlugin())));
        GraphSnapshot snapshot = graphStore.load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        Wiring wiring = new Wiring(service, lucene, graphStore, snapshot, manifestStore, projectRoot);
        selfAssert(wiring);
        return wiring;
    }

    /** Feature 249: a synthetic plugin declaring the {@code spring.endpoint} entrypoint kind used here. */
    private static io.effective.retrieval.core.api.plugin.RetrievalPlugin springEndpointDeclaringPlugin() {
        return new io.effective.retrieval.core.api.plugin.RetrievalPlugin() {
            @Override
            public io.effective.retrieval.core.api.model.PluginDescriptor descriptor() {
                return new io.effective.retrieval.core.api.model.PluginDescriptor("traversal-tail-fixture",
                        "0.1.0", List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of());
            }

            @Override
            public List<io.effective.retrieval.core.api.model.EntrypointKindDeclaration> entrypointKinds() {
                return List.of(new io.effective.retrieval.core.api.model.EntrypointKindDeclaration(
                        "spring.endpoint", List.of("spring.endpoint.handled_by")));
            }
        };
    }

    /**
     * Fixture preconditions (T003 acceptance) — the skew really is what the suites assume.
     * Plain {@code IllegalStateException}s so a silently-rotted fixture cannot fake green parity.
     */
    private static void selfAssert(Wiring wiring) {
        // (a) the legacy id resolves through getArtifact to a DIFFERENT canonical record.
        Artifact resolved = wiring.service().getArtifact(LEGACY_TABLE_ID).orElseThrow(
                () -> new IllegalStateException("fixture: legacy id must be getArtifact-resolvable"));
        if (!LEGACY_CANONICAL_ID.equals(resolved.id())) {
            throw new IllegalStateException("fixture: legacy id must resolve to the canonical record, got "
                    + resolved.id());
        }
        Artifact snapshotLegacy = wiring.snapshot().artifact(LEGACY_TABLE_ID).orElseThrow(
                () -> new IllegalStateException("fixture: legacy id must be snapshot-present"));
        if (snapshotLegacy.name().equals(resolved.name())) {
            throw new IllegalStateException("fixture: legacy snapshot record must DIFFER from the canonical");
        }
        // (b) the graph-derived id is Lucene-absent but snapshot-present.
        if (wiring.lucene().uncountedGetById(DERIVED_ID).isPresent()) {
            throw new IllegalStateException("fixture: derived id must be Lucene-absent");
        }
        if (wiring.snapshot().artifact(DERIVED_ID).isEmpty()) {
            throw new IllegalStateException("fixture: derived id must be snapshot-present");
        }
        // (c) the stale-skew id differs between the sources.
        Artifact skewLucene = wiring.lucene().uncountedGetById(SKEWED_ID).orElseThrow(
                () -> new IllegalStateException("fixture: skewed id must be Lucene-present"));
        Artifact skewSnapshot = wiring.snapshot().artifact(SKEWED_ID).orElseThrow(
                () -> new IllegalStateException("fixture: skewed id must be snapshot-present"));
        if (skewLucene.name().equals(skewSnapshot.name())) {
            throw new IllegalStateException("fixture: skewed records must differ between sources");
        }
        // (d) the parity-entry dataStores shape yields >=1 reads + >=1 writes + >=1 non-access terminal.
        boolean reads = false;
        boolean writes = false;
        boolean nonAccess = false;
        for (Link link : wiring.snapshot().linksFrom(ENTRY_ID)) {
            reads |= "reads".equals(link.type());
            writes |= "writes".equals(link.type());
        }
        for (Link link : wiring.snapshot().linksFrom(BETA_ID)) {
            nonAccess |= "calls".equals(link.type()) && TABLE_META_ID.equals(link.targetId());
        }
        if (!reads || !writes || !nonAccess) {
            throw new IllegalStateException("fixture: dataStores shape must carry reads+writes+non-access");
        }
    }

    // ------------------------------------------------------------------ artifact inventory

    /** Records present in BOTH sources with IDENTICAL bytes (the parity membership). */
    private static List<Artifact> sharedArtifacts() {
        List<Artifact> shared = new ArrayList<>(List.of(
                artifact(ENTRY_ID, "java.class", "Entry", "fixture.Entry", "role.entry",
                        "src/fixture/Entry.java:L1-L9"),
                artifact(ALPHA_ID, "java.class", "Alpha", "fixture.Alpha", "role.service",
                        "src/fixture/Alpha.java:L1-L9"),
                artifact(BETA_ID, "java.class", "Beta", "fixture.Beta", "",
                        "src/fixture/Beta.java:L1-L9"),
                artifact(GAMMA_ID, "java.class", "Gamma", "fixture.Gamma", null, null),
                artifact(DELTA_ID, "java.class", "Delta", "fixture.Delta", "role.service", ""),
                artifact(TABLE_ORDERS_ID, "db.table", "FIXTURE_ORDERS", "FIXTURE_ORDERS", null,
                        "db/fixture-orders.sql:L1-L4"),
                artifact(TABLE_AUDIT_ID, "db.table", "FIXTURE_AUDIT", "FIXTURE_AUDIT", null,
                        "db/fixture-audit.sql:L1-L4"),
                artifact(TABLE_META_ID, "db.table", "FIXTURE_META", "FIXTURE_META", null,
                        "db/fixture-meta.sql:L1-L4"),
                artifact(OVERSIZED_ENTRY_ID, "java.class", "OversizedEntry", "fixture.OversizedEntry",
                        "role.entry", "src/fixture/OversizedEntry.java:L1-L9"),
                artifact(OVERSIZED_ID, "java.class", "OversizedStepTarget",
                        "fixture.OversizedStepTarget" + ".pad".repeat(200), "role.service",
                        "src/fixture/OversizedStepTarget.java:L1-L9"),
                artifact(LEGACY_ENTRY_ID, "java.class", "LegacyEntry", "fixture.LegacyEntry", "role.entry",
                        "src/fixture/LegacyEntry.java:L1-L9"),
                artifact(DERIVED_ENTRY_ID, "java.class", "DerivedEntry", "fixture.DerivedEntry", "role.entry",
                        "src/fixture/DerivedEntry.java:L1-L9"),
                artifact(SKEW_ENTRY_ID, "java.class", "SkewEntry", "fixture.SkewEntry", "role.entry",
                        "src/fixture/SkewEntry.java:L1-L9"),
                artifact(PARITY_IMPACT_ORIGIN_ID, "java.class", "ParityImpactOrigin",
                        "fixture.ParityImpactOrigin", "role.service",
                        "src/fixture/ParityImpactOrigin.java:L1-L9"),
                artifact(IMPACT_ORIGIN_ID, "java.class", "ImpactOrigin", "fixture.ImpactOrigin", "role.service",
                        "src/fixture/ImpactOrigin.java:L1-L9"),
                artifact(IMPACT_CALLER_ONE_ID, "java.class", "ImpactCallerOne", "fixture.ImpactCallerOne",
                        "role.service", "src/fixture/ImpactCallerOne.java:L1-L9"),
                artifact(IMPACT_CALLER_NULL_LOC_ID, "java.class", "ImpactCallerNullLoc",
                        "fixture.ImpactCallerNullLoc", "role.service", null),
                artifact(IMPACT_SECOND_HOP_ID, "java.class", "ImpactSecondHop", "fixture.ImpactSecondHop",
                        "role.service", "src/fixture/ImpactSecondHop.java:L1-L9"),
                artifact(ISOLATED_ID, "java.class", "Isolated", "fixture.Isolated", "role.service",
                        "src/fixture/Isolated.java:L1-L9"),
                artifact(HANDLER_ID, "java.method", "handle", "fixture.Handler#handle", "role.service",
                        "src/fixture/Handler.java:L3-L9")));
        shared.add(new Artifact(ENDPOINT_ID, "spring.endpoint", "fixture", "GET /fixture/orders",
                "GET /fixture/orders", "summary GET /fixture/orders", "fixture endpoint",
                "src/fixture/OrdersApi.java:L10-L20",
                Map.of("urlPatterns", List.of("/fixture/orders"), "httpMethods", List.of("GET")),
                "fixture-197", GENERATION, List.of(evidence("src/fixture/OrdersApi.java"))));
        // The canonical legacy target lives in BOTH sources (as on a real corpus); the skew is the
        // legacy-SHAPED id below, which only the snapshot registers.
        shared.add(new Artifact(LEGACY_CANONICAL_ID, "db.table", "fixture", "PATIENT_CANONICAL",
                "public.PATIENT", "summary PATIENT", "patient table", "db/patient.sql:L1-L6",
                Map.of("legacyId", "db.table:PATIENT"), "fixture-197", GENERATION,
                List.of(evidence("db/patient.sql"))));
        return shared;
    }

    /** Lucene = shared + the Lucene-side stale-skew variant. (NO legacy-shaped id, NO derived id.) */
    static List<Artifact> luceneArtifacts() {
        List<Artifact> artifacts = new ArrayList<>(sharedArtifacts());
        artifacts.add(artifact(SKEWED_ID, "java.class", "Skewed_lucene", "fixture.Skewed_lucene",
                "role.service", "lucene/fixture/Skewed.java:L1-L9"));
        return artifacts;
    }

    /** Snapshot = shared + legacy-shaped id + graph-derived id + the snapshot-side stale-skew variant. */
    static List<Artifact> snapshotArtifacts() {
        List<Artifact> artifacts = new ArrayList<>(sharedArtifacts());
        artifacts.add(artifact(LEGACY_TABLE_ID, "db.table", "patient_snapshot", "patient_snapshot", null,
                "snapshot/patient.sql:L1-L2"));
        artifacts.add(artifact(DERIVED_ID, "graph.derived", "Synth", "fixture.Synth", "role.derived",
                "snapshot/Synth.txt:L1-L1"));
        artifacts.add(artifact(SKEWED_ID, "java.class", "Skewed_snapshot", "fixture.Skewed_snapshot",
                "role.service", "snapshot/fixture/Skewed.java:L1-L9"));
        return artifacts;
    }

    static List<Link> links() {
        return List.of(
                // parity subgraph: 7 accepted edges from ENTRY (depth<=3), incl. a B->A path-local cycle.
                link(ENTRY_ID, ALPHA_ID, "calls"),
                link(ENTRY_ID, TABLE_ORDERS_ID, "reads"),
                link(ENTRY_ID, TABLE_ORDERS_ID, "writes"),
                link(ALPHA_ID, BETA_ID, "calls"),
                link(ALPHA_ID, GAMMA_ID, "calls"),
                link(ALPHA_ID, TABLE_AUDIT_ID, "reads"),
                link(BETA_ID, TABLE_META_ID, "calls"),
                link(BETA_ID, ALPHA_ID, "calls"),          // path-local cycle -> flow.cycle_detected
                link(GAMMA_ID, DELTA_ID, "calls"),
                // single-oversized-step subgraph
                link(OVERSIZED_ENTRY_ID, OVERSIZED_ID, "calls"),
                // legacy divergence: paged step AND dataStores terminal via reads
                link(LEGACY_ENTRY_ID, LEGACY_TABLE_ID, "reads"),
                // row-3 graph-derived flow step
                link(DERIVED_ENTRY_ID, DERIVED_ID, "calls"),
                // stale skew flow step
                link(SKEW_ENTRY_ID, SKEWED_ID, "calls"),
                // PARITY impact subgraph (impact walks neighborsIn(origin): sources become hops)
                link(IMPACT_CALLER_ONE_ID, PARITY_IMPACT_ORIGIN_ID, "calls"),
                link(IMPACT_CALLER_NULL_LOC_ID, PARITY_IMPACT_ORIGIN_ID, "calls"),
                link(IMPACT_SECOND_HOP_ID, IMPACT_CALLER_ONE_ID, "calls"),
                link(PARITY_IMPACT_ORIGIN_ID, IMPACT_CALLER_ONE_ID, "calls"), // reverse-walk cycle
                // DIVERGENCE impact subgraph
                link(DERIVED_ID, IMPACT_ORIGIN_ID, "uses"),            // row-3 impact hop
                link(LEGACY_TABLE_ID, IMPACT_ORIGIN_ID, "reads"),      // legacy-shaped impact hop
                link(IMPACT_CALLER_ONE_ID, IMPACT_ORIGIN_ID, "calls"), // parity hop beside the divergences
                // rider subgraph
                link(ENDPOINT_ID, HANDLER_ID, "spring.endpoint.handled_by"),
                link(HANDLER_ID, ENTRY_ID, "calls"));
    }

    // ------------------------------------------------------------------ defensive stub snapshot

    /**
     * A hand-rolled {@link GraphSnapshot} exposing links whose target/source ids are NOT registered
     * artifacts — the shape the production builder makes impossible (it drops dangling links) — so
     * the defensive truth-table rows 2/4 are reachable via direct engine/service calls.
     *
     * @param artifacts the registered artifacts ({@code artifact(id)} present)
     * @param links     served verbatim from {@code linksFrom}/{@code linksTo}/neighbor views,
     *                  INCLUDING dangling ones
     */
    static GraphSnapshot stubSnapshot(String generationId, List<Artifact> artifacts, List<Link> links) {
        LinkedHashMap<String, Artifact> byId = new LinkedHashMap<>();
        for (Artifact artifact : artifacts) {
            byId.put(artifact.id(), artifact);
        }
        return new GraphSnapshot() {
            @Override
            public String schemaVersion() {
                return "stub-197";
            }

            @Override
            public String artifactGenerationId() {
                return generationId;
            }

            @Override
            public String graphGenerationId() {
                return generationId;
            }

            @Override
            public long artifactCount() {
                return byId.size();
            }

            @Override
            public long linkCount() {
                return links.size();
            }

            @Override
            public Optional<Artifact> artifact(String id) {
                return id == null ? Optional.empty() : Optional.ofNullable(byId.get(id));
            }

            @Override
            public boolean exists(String id) {
                return id != null && byId.containsKey(id);
            }

            @Override
            public Iterable<Artifact> artifacts() {
                return List.copyOf(byId.values());
            }

            @Override
            public Iterable<String> neighborsOut(String id) {
                return links.stream().filter(l -> l.sourceId().equals(id)).map(Link::targetId).toList();
            }

            @Override
            public Iterable<String> neighborsIn(String id) {
                return links.stream().filter(l -> l.targetId().equals(id)).map(Link::sourceId).toList();
            }

            @Override
            public Iterable<Link> linksFrom(String id) {
                return links.stream().filter(l -> l.sourceId().equals(id)).toList();
            }

            @Override
            public Iterable<Link> linksTo(String id) {
                return links.stream().filter(l -> l.targetId().equals(id)).toList();
            }

            @Override
            public Iterable<Link> linksUnboundedScan() {
                return List.copyOf(links);
            }
        };
    }

    /** A {@link GraphSnapshotStore} whose {@code load} serves the given (stub) snapshot. */
    static GraphSnapshotStore stubStore(GraphSnapshot snapshot) {
        return new GraphSnapshotStore() {
            @Override
            public GraphSnapshot load(Path file) {
                return snapshot;
            }
        };
    }

    // ------------------------------------------------------------------ counting seam

    /**
     * Counts every {@code getById} / {@code findByLegacyId} the service issues — the structural
     * laziness referee (plan R2): an eager {@code Optional.orElse(...)} fallback stays byte-green
     * but COUNTS, so the zero-getById pin turns eagerness into a suite failure.
     */
    static final class CountingLuceneArtifactSearch extends LuceneArtifactSearch {
        final AtomicInteger getByIdCalls = new AtomicInteger();
        final AtomicInteger findByLegacyIdCalls = new AtomicInteger();

        @Override
        public synchronized Optional<Artifact> getById(String id) {
            getByIdCalls.incrementAndGet();
            return super.getById(id);
        }

        @Override
        public synchronized List<Artifact> findByLegacyId(String legacyId, int maxResults) {
            findByLegacyIdCalls.incrementAndGet();
            return super.findByLegacyId(legacyId, maxResults);
        }

        /** Self-assertion probe that does not perturb the counters ({@code super} call bypasses the override). */
        Optional<Artifact> uncountedGetById(String id) {
            return super.getById(id);
        }

        void resetCounters() {
            getByIdCalls.set(0);
            findByLegacyIdCalls.set(0);
        }
    }

    // ------------------------------------------------------------------ helpers

    static Artifact artifact(String id, String kind, String name, String qualifiedName, String role,
                             String sourceLocation) {
        Map<String, Object> fields = role == null ? Map.of() : Map.of("architecturalRole", role);
        String evidencePath = sourceLocation == null || sourceLocation.isBlank()
                ? "src/fixture/unknown.txt"
                : sourceLocation.substring(0, sourceLocation.lastIndexOf(":L") > 0
                        ? sourceLocation.lastIndexOf(":L") : sourceLocation.length());
        return new Artifact(id, kind, "fixture", name, qualifiedName, "summary " + name,
                "search " + name, sourceLocation, fields, "fixture-197", GENERATION,
                List.of(evidence(evidencePath)));
    }

    static Evidence evidence(String sourcePath) {
        return new Evidence("fixture-197", sourcePath, 1, 3, "fixture snippet", "fixture", Confidence.EXACT);
    }

    static Link link(String sourceId, String targetId, String type) {
        Evidence linkEvidence = new Evidence("fixture-197", "src/fixture/links.txt", 1, 1, type, "fixture",
                Confidence.EXACT);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, Confidence.EXACT,
                "fixture " + type, Map.of(), "fixture-197", GENERATION, List.of(linkEvidence));
    }
}
