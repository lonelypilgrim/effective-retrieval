package io.effective.retrieval.core.runtime.structure;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.Direction;
import io.effective.retrieval.core.api.model.structure.StructureFollowup;
import io.effective.retrieval.core.api.model.structure.StructureRelationship;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.api.model.structure.StructureTruncation;
import io.effective.retrieval.core.api.plugin.StructureContext;
import io.effective.retrieval.core.api.plugin.StructureProvider;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ArtifactStructureServiceTest {

    private static final String GEN = "gen-1";

    // ----- US1: resolution + generic fallback + dispatch + confidence -----

    @Test
    void unknownIdYieldsNotFoundWithNoArtifactBlock() {
        ArtifactStructureService service = service();
        FakeSnapshot snapshot = new FakeSnapshot();

        ArtifactStructure result = service.describe(snapshot, StructureRequest.of("java.class:Missing"), List.of());

        assertThat(result.artifact()).isNull();
        assertThat(result.sections()).isEmpty();
        assertThat(result.relationships()).isEmpty();
        assertThat(codes(result)).containsExactly("artifact_structure.not_found");
        assertThat(result.responseConfidence()).isEqualTo(Confidence.INFERRED);
        assertThat(result.generation()).isEqualTo(GEN);
    }

    @Test
    void blankIdYieldsNotFound() {
        ArtifactStructure result = service().describe(new FakeSnapshot(), StructureRequest.of("   "), List.of());

        assertThat(result.artifact()).isNull();
        assertThat(codes(result)).containsExactly("artifact_structure.not_found");
    }

    @Test
    void genericFallbackSurfacesSafeFieldsWithDenylistAndCap() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("owner", "team-a");
        fields.put("content", "RAW SHOULD NOT LEAK");          // denylisted
        fields.put("searchableText", "RAW TEXT");              // denylisted
        fields.put("methodBody", "void run() { secret(); }");  // denylisted
        fields.put("source", "package x; class Y {}");         // denylisted
        fields.put("tags", List.of("alpha", "beta"));          // list rendering
        fields.put("description", "x".repeat(600));            // over the 512 cap

        FakeSnapshot snapshot = new FakeSnapshot()
                .add(artifact("spring.bean:OrderRepo", "spring.bean", fields));

        ArtifactStructure result = service().describe(snapshot,
                StructureRequest.of("spring.bean:OrderRepo"), List.of());

        assertThat(result.artifact().id()).isEqualTo("spring.bean:OrderRepo");
        assertThat(result.artifact().kind()).isEqualTo("spring.bean");
        assertThat(result.sections()).hasSize(1);
        StructureSection fieldsSection = result.sections().get(0);
        assertThat(fieldsSection.name()).isEqualTo("fields");

        Map<String, String> byLabel = fieldsSection.items().stream()
                .collect(Collectors.toMap(StructureSectionItem::label, StructureSectionItem::value));
        assertThat(byLabel).containsKeys("owner", "tags", "description");
        assertThat(byLabel).doesNotContainKeys("content", "searchableText", "methodBody", "source");
        assertThat(byLabel.get("owner")).isEqualTo("team-a");
        assertThat(byLabel.get("tags")).isEqualTo("[alpha, beta]");
        assertThat(byLabel.get("description")).isEqualTo("<600 chars omitted>");

        assertThat(codes(result)).contains("artifact_structure.generic_fallback");
        assertThat(severity(result, "artifact_structure.generic_fallback")).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(result.responseConfidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void richProviderDispatchProducesExactConfidence() {
        StructureProvider provider = fakeProvider("demo-plugin", "demo.rich",
                List.of(StructureSection.of("declaration", "Declaration",
                        List.of(StructureSectionItem.of("visibility", "fact", "public")))));
        ArtifactStructureService service = new ArtifactStructureService(
                new StructureProviderRegistry(List.of(provider)));

        FakeSnapshot snapshot = new FakeSnapshot().add(artifact("demo.rich:Thing", "demo.rich", Map.of()));

        ArtifactStructure result = service.describe(snapshot, StructureRequest.of("demo.rich:Thing"), List.of());

        assertThat(result.sections()).extracting(StructureSection::name).containsExactly("declaration");
        assertThat(codes(result)).doesNotContain("artifact_structure.generic_fallback");
        assertThat(result.responseConfidence()).isEqualTo(Confidence.EXACT);
    }

    // ----- US5: degradation -----

    @Test
    void throwingProviderFallsBackWithProviderErrorAndInferred() {
        StructureProvider throwing = new StructureProvider() {
            @Override public String pluginId() { return "bad-plugin"; }
            @Override public java.util.Set<String> supportedKinds() { return java.util.Set.of("demo.rich"); }
            @Override public List<StructureSection> sections(Artifact a, StructureContext c) {
                throw new IllegalStateException("boom");
            }
        };
        ArtifactStructureService service = new ArtifactStructureService(
                new StructureProviderRegistry(List.of(throwing)));
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("owner", "team-a");
        fields.put("content", "RAW SHOULD NOT LEAK ON THE ERROR PATH");
        FakeSnapshot snapshot = new FakeSnapshot().add(artifact("demo.rich:Thing", "demo.rich", fields));

        ArtifactStructure result = service.describe(snapshot, StructureRequest.of("demo.rich:Thing"), List.of());

        assertThat(codes(result)).contains("artifact_structure.provider_error");
        assertThat(codes(result)).doesNotContain("artifact_structure.generic_fallback");
        assertThat(result.artifact()).isNotNull();
        assertThat(result.sections()).extracting(StructureSection::name).containsExactly("fields");
        // the generic recovery path still enforces the denylist
        assertThat(result.sections().get(0).items()).extracting(StructureSectionItem::label)
                .contains("owner").doesNotContain("content");
        assertThat(result.responseConfidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void freshnessDiagnosticsAreSurfacedAndStructureStillReturned() {
        Diagnostic stale = new Diagnostic("retrieval.stale_generation", DiagnosticSeverity.WARN,
                "stale", List.of(), null, List.of(), "reindex", GEN, "core-runtime");
        FakeSnapshot snapshot = new FakeSnapshot().add(artifact("spring.bean:A", "spring.bean", Map.of("k", "v")));

        ArtifactStructure result = service().describe(snapshot, StructureRequest.of("spring.bean:A"),
                List.of(stale));

        assertThat(codes(result)).contains("retrieval.stale_generation");
        assertThat(result.artifact()).isNotNull();
        assertThat(result.sections()).isNotEmpty();
    }

    // ----- US3: relationships -----

    @Test
    void relationshipsGroupedWithNeighborIdentityAndEvidence() {
        FakeSnapshot snapshot = new FakeSnapshot()
                .add(artifact("demo.a:Subject", "demo.a", Map.of()))
                .add(artifact("demo.b:Target", "demo.b", Map.of()))
                .add(artifact("demo.c:Caller", "demo.c", Map.of()))
                .link(link("demo.a:Subject", "demo.b:Target", "demo.uses"))
                .link(link("demo.c:Caller", "demo.a:Subject", "demo.calls"));

        ArtifactStructure result = service().describe(snapshot, StructureRequest.of("demo.a:Subject"), List.of());

        assertThat(result.relationships()).hasSize(2);
        StructureRelationship out = result.relationships().stream()
                .filter(r -> r.direction() == Direction.OUTGOING).findFirst().orElseThrow();
        assertThat(out.type()).isEqualTo("demo.uses");
        assertThat(out.neighborId()).isEqualTo("demo.b:Target");
        assertThat(out.neighborKind()).isEqualTo("demo.b");
        assertThat(out.neighborName()).isEqualTo("Target");
        assertThat(out.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(out.reason()).isEqualTo("reason demo.uses");
        // the link's own evidence is carried, not a fabricated one
        assertThat(out.evidence()).isNotNull();
        assertThat(out.evidence().producer()).isEqualTo("test-producer");
        assertThat(out.evidence().reason()).isEqualTo("link");

        StructureRelationship in = result.relationships().stream()
                .filter(r -> r.direction() == Direction.INCOMING).findFirst().orElseThrow();
        assertThat(in.type()).isEqualTo("demo.calls");
        assertThat(in.neighborId()).isEqualTo("demo.c:Caller");
        // envelope evidence carries primary + link evidence
        assertThat(result.evidence()).contains(out.evidence(), in.evidence());
    }

    @Test
    void relationshipsOmittedWhenDisabled() {
        FakeSnapshot snapshot = new FakeSnapshot()
                .add(artifact("demo.a:Subject", "demo.a", Map.of()))
                .add(artifact("demo.b:Target", "demo.b", Map.of()))
                .link(link("demo.a:Subject", "demo.b:Target", "demo.uses"));

        ArtifactStructure result = service().describe(snapshot,
                StructureRequest.of("demo.a:Subject").withIncludeRelationships(false), List.of());

        assertThat(result.relationships()).isEmpty();
    }

    @Test
    void missingNeighborRecordedNotDropped() {
        FakeSnapshot snapshot = new FakeSnapshot()
                .add(artifact("demo.a:Subject", "demo.a", Map.of()))
                .link(link("demo.a:Subject", "demo.ghost:Gone", "demo.uses"));

        ArtifactStructure result = service().describe(snapshot, StructureRequest.of("demo.a:Subject"), List.of());

        assertThat(result.relationships()).hasSize(1);
        StructureRelationship rel = result.relationships().get(0);
        assertThat(rel.neighborId()).isEqualTo("demo.ghost:Gone");
        assertThat(rel.neighborKind()).isNull();
        assertThat(rel.neighborName()).isNull();
    }

    // ----- US4: limits, truncation, follow-ups, size budget -----

    @Test
    void sectionItemsCappedWithContinueSectionFollowup() {
        StructureProvider provider = fakeProvider("demo-plugin", "demo.rich",
                List.of(new StructureSection("members", "Members", items(5), null)));
        ArtifactStructureService service = new ArtifactStructureService(
                new StructureProviderRegistry(List.of(provider)));
        FakeSnapshot snapshot = new FakeSnapshot().add(artifact("demo.rich:Thing", "demo.rich", Map.of()));

        ArtifactStructure result = service.describe(snapshot,
                StructureRequest.of("demo.rich:Thing").withMaxItemsPerSection(2), List.of());

        StructureSection section = result.sections().get(0);
        assertThat(section.items()).hasSize(2);
        assertThat(section.truncation()).isNotNull();
        assertThat(section.truncation().scope()).isEqualTo("section:members");
        assertThat(section.truncation().limit()).isEqualTo(2);
        assertThat(section.truncation().returned()).isEqualTo(2);
        assertThat(section.truncation().omitted()).isEqualTo(3);

        StructureFollowup followup = section.truncation().followupHandle();
        assertThat(followup.kind()).isEqualTo("CONTINUE_SECTION");
        assertThat(followup.params()).containsEntry("artifactId", "demo.rich:Thing")
                .containsEntry("section", "members").containsEntry("maxItemsPerSection", 5);

        assertThat(result.truncation()).extracting(StructureTruncation::scope).contains("section:members");
        assertThat(codes(result)).contains("artifact_structure.truncated");
        assertThat(result.responseConfidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void outgoingRelationshipsCappedWithExpandFollowup() {
        FakeSnapshot snapshot = new FakeSnapshot().add(artifact("demo.a:Subject", "demo.a", Map.of()));
        for (int i = 0; i < 5; i++) {
            snapshot.add(artifact("demo.b:T" + i, "demo.b", Map.of()))
                    .link(link("demo.a:Subject", "demo.b:T" + i, "demo.uses"));
        }

        ArtifactStructure result = service().describe(snapshot,
                StructureRequest.of("demo.a:Subject").withMaxOutgoingLinks(2), List.of());

        assertThat(result.relationships()).hasSize(2);
        StructureTruncation truncation = result.truncation().stream()
                .filter(t -> t.scope().equals("relationships:OUTGOING")).findFirst().orElseThrow();
        assertThat(truncation.limit()).isEqualTo(2);
        assertThat(truncation.omitted()).isEqualTo(3);
        assertThat(truncation.followupHandle().kind()).isEqualTo("EXPAND_RELATIONSHIPS");
        assertThat(truncation.followupHandle().params()).containsEntry("maxOutgoingLinks", 5);
        assertThat(codes(result)).contains("artifact_structure.truncated");
    }

    @Test
    void continueSectionFollowupReissuedReturnsOmittedItems() {
        StructureProvider provider = fakeProvider("demo-plugin", "demo.rich",
                List.of(new StructureSection("members", "Members", items(5), null)));
        ArtifactStructureService service = new ArtifactStructureService(
                new StructureProviderRegistry(List.of(provider)));
        FakeSnapshot snapshot = new FakeSnapshot().add(artifact("demo.rich:Thing", "demo.rich", Map.of()));

        ArtifactStructure first = service.describe(snapshot,
                StructureRequest.of("demo.rich:Thing").withMaxItemsPerSection(2), List.of());
        int reissueCap = (int) first.sections().get(0).truncation().followupHandle().params().get("maxItemsPerSection");

        ArtifactStructure second = service.describe(snapshot,
                StructureRequest.of("demo.rich:Thing").withMaxItemsPerSection(reissueCap), List.of());

        assertThat(second.sections().get(0).items()).extracting(StructureSectionItem::label)
                .containsExactly("item0", "item1", "item2", "item3", "item4");
        assertThat(second.sections().get(0).truncation()).isNull();
    }

    @Test
    void expandRelationshipsFollowupReissuedReturnsOmittedNeighbors() {
        FakeSnapshot snapshot = new FakeSnapshot().add(artifact("demo.a:Subject", "demo.a", Map.of()));
        for (int i = 0; i < 5; i++) {
            snapshot.add(artifact("demo.b:T" + i, "demo.b", Map.of()))
                    .link(link("demo.a:Subject", "demo.b:T" + i, "demo.uses"));
        }
        ArtifactStructureService service = service();

        ArtifactStructure first = service.describe(snapshot,
                StructureRequest.of("demo.a:Subject").withMaxOutgoingLinks(2), List.of());
        int reissue = (int) first.truncation().stream()
                .filter(t -> t.scope().equals("relationships:OUTGOING")).findFirst().orElseThrow()
                .followupHandle().params().get("maxOutgoingLinks");

        ArtifactStructure second = service.describe(snapshot,
                StructureRequest.of("demo.a:Subject").withMaxOutgoingLinks(reissue), List.of());

        assertThat(second.relationships()).hasSize(5);
    }

    @Test
    void maxSectionsCapDropsExtraSectionsWithTruncationEntry() {
        StructureProvider provider = fakeProvider("demo-plugin", "demo.rich", List.of(
                StructureSection.of("a", "A", List.of(StructureSectionItem.of("x", "f", "1"))),
                StructureSection.of("b", "B", List.of(StructureSectionItem.of("y", "f", "2"))),
                StructureSection.of("c", "C", List.of(StructureSectionItem.of("z", "f", "3")))));
        ArtifactStructureService service = new ArtifactStructureService(
                new StructureProviderRegistry(List.of(provider)));
        FakeSnapshot snapshot = new FakeSnapshot().add(artifact("demo.rich:Thing", "demo.rich", Map.of()));

        ArtifactStructure result = service.describe(snapshot,
                StructureRequest.of("demo.rich:Thing").withMaxSections(2), List.of());

        assertThat(result.sections()).extracting(StructureSection::name).containsExactly("a", "b");
        StructureTruncation truncation = result.truncation().stream()
                .filter(t -> t.scope().equals("sections")).findFirst().orElseThrow();
        assertThat(truncation.limit()).isEqualTo(2);
        assertThat(truncation.omitted()).isEqualTo(1);
        assertThat(codes(result)).contains("artifact_structure.truncated");
    }

    @Test
    void incomingRelationshipsCappedWithExpandFollowup() {
        FakeSnapshot snapshot = new FakeSnapshot().add(artifact("demo.a:Subject", "demo.a", Map.of()));
        for (int i = 0; i < 3; i++) {
            snapshot.add(artifact("demo.c:C" + i, "demo.c", Map.of()))
                    .link(link("demo.c:C" + i, "demo.a:Subject", "demo.calls"));
        }

        ArtifactStructure result = service().describe(snapshot,
                StructureRequest.of("demo.a:Subject").withMaxIncomingLinks(1), List.of());

        assertThat(result.relationships()).hasSize(1);
        StructureTruncation truncation = result.truncation().stream()
                .filter(t -> t.scope().equals("relationships:INCOMING")).findFirst().orElseThrow();
        assertThat(truncation.omitted()).isEqualTo(2);
        assertThat(truncation.followupHandle().params()).containsEntry("maxIncomingLinks", 3);
    }

    @Test
    void outgoingRelationshipsOrderedByTypeThenNeighborId() {
        FakeSnapshot snapshot = new FakeSnapshot()
                .add(artifact("demo.a:Subject", "demo.a", Map.of()))
                .add(artifact("demo.b:Z", "demo.b", Map.of()))
                .add(artifact("demo.b:A", "demo.b", Map.of()))
                .add(artifact("demo.b:M", "demo.b", Map.of()))
                .link(link("demo.a:Subject", "demo.b:Z", "demo.writes"))
                .link(link("demo.a:Subject", "demo.b:M", "demo.reads"))
                .link(link("demo.a:Subject", "demo.b:A", "demo.reads"));

        ArtifactStructure result = service().describe(snapshot, StructureRequest.of("demo.a:Subject"), List.of());

        // grouped by type (reads before writes), then neighborId ascending within a type
        assertThat(result.relationships()).extracting(r -> r.type() + "/" + r.neighborId())
                .containsExactly("demo.reads/demo.b:A", "demo.reads/demo.b:M", "demo.writes/demo.b:Z");
    }

    @Test
    void tinyResponseSizeRetainsIdentityAndRecordsResponseTruncation() {
        FakeSnapshot snapshot = new FakeSnapshot()
                .add(artifact("demo.a:Subject", "demo.a", Map.of("a", "1", "b", "2")))
                .add(artifact("demo.b:Target", "demo.b", Map.of()))
                .link(link("demo.a:Subject", "demo.b:Target", "demo.uses"));

        ArtifactStructure result = service().describe(snapshot,
                StructureRequest.of("demo.a:Subject").withMaxResponseSize(1), List.of());

        assertThat(result.artifact()).isNotNull();
        assertThat(result.artifact().id()).isEqualTo("demo.a:Subject");
        assertThat(result.relationships()).isEmpty();
        assertThat(result.truncation()).extracting(StructureTruncation::scope).contains("response");
        assertThat(codes(result)).contains("artifact_structure.truncated");
        assertThat(result.responseConfidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void generousResponseSizeHasNoResponseTruncation() {
        FakeSnapshot snapshot = new FakeSnapshot()
                .add(artifact("demo.a:Subject", "demo.a", Map.of("a", "1")))
                .add(artifact("demo.b:Target", "demo.b", Map.of()))
                .link(link("demo.a:Subject", "demo.b:Target", "demo.uses"));

        ArtifactStructure result = service().describe(snapshot, StructureRequest.of("demo.a:Subject"), List.of());

        assertThat(result.truncation()).extracting(StructureTruncation::scope).doesNotContain("response");
        assertThat(result.responseConfidence()).isEqualTo(Confidence.INFERRED); // fallback kind → INFERRED
    }

    // ----- Feature 059: FETCH_CLUSTER follow-up emission (R6 revised) -----

    @Test
    void clusteredSubjectEmitsFetchClusterFollowup() {
        FakeSnapshot snapshot = new FakeSnapshot()
                .add(artifact("spring.bean:OrderRepo", "spring.bean", Map.of()));
        io.effective.retrieval.cluster.api.ClusterSnapshotService clusterService =
                new io.effective.retrieval.core.runtime.cluster.FakeClusterSnapshotService(
                        List.of(),
                        List.of(new io.effective.retrieval.cluster.api.ClusterMembership(
                                "spring.bean:OrderRepo", "c-orders", List.of(), 1.0)),
                        false,
                        io.effective.retrieval.core.runtime.cluster.FakeClusterSnapshotService.Mode.MEMBERSHIP_ONLY);

        ArtifactStructure result = service().describe(snapshot,
                StructureRequest.of("spring.bean:OrderRepo"), List.of(), clusterService);

        List<StructureFollowup> fetchClusters = result.followupHandles().stream()
                .filter(f -> f.kind().equals("FETCH_CLUSTER")).toList();
        assertThat(fetchClusters).hasSize(1);
        assertThat(fetchClusters.get(0).params()).containsEntry("artifactId", "spring.bean:OrderRepo");
    }

    @Test
    void unclusteredSubjectEmitsNoFetchClusterFollowup() {
        FakeSnapshot snapshot = new FakeSnapshot()
                .add(artifact("spring.bean:Lonely", "spring.bean", Map.of()));
        io.effective.retrieval.cluster.api.ClusterSnapshotService clusterService =
                new io.effective.retrieval.core.runtime.cluster.FakeClusterSnapshotService(
                        List.of(), List.of(), false,
                        io.effective.retrieval.core.runtime.cluster.FakeClusterSnapshotService.Mode.MEMBERSHIP_ONLY);

        ArtifactStructure result = service().describe(snapshot,
                StructureRequest.of("spring.bean:Lonely"), List.of(), clusterService);

        assertThat(result.followupHandles()).noneMatch(f -> f.kind().equals("FETCH_CLUSTER"));
    }

    @Test
    void backCompatThreeArgDescribeNeverEmitsFetchCluster() {
        FakeSnapshot snapshot = new FakeSnapshot()
                .add(artifact("spring.bean:OrderRepo", "spring.bean", Map.of()));

        // Existing 3-arg call site (058 back-compat) — null cluster service path.
        ArtifactStructure result = service().describe(snapshot,
                StructureRequest.of("spring.bean:OrderRepo"), List.of());

        assertThat(result.followupHandles()).noneMatch(f -> f.kind().equals("FETCH_CLUSTER"));
    }

    // ----- helpers -----

    private static ArtifactStructureService service() {
        return new ArtifactStructureService(new StructureProviderRegistry(List.of()));
    }

    private static List<StructureSectionItem> items(int count) {
        List<StructureSectionItem> items = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            items.add(StructureSectionItem.of("item" + i, "member", "v" + i));
        }
        return items;
    }

    private static List<String> codes(ArtifactStructure result) {
        return result.diagnostics().stream().map(Diagnostic::code).toList();
    }

    private static DiagnosticSeverity severity(ArtifactStructure result, String code) {
        return result.diagnostics().stream().filter(d -> d.code().equals(code)).findFirst()
                .orElseThrow().severity();
    }

    private static StructureProvider fakeProvider(String pluginId, String kind, List<StructureSection> sections) {
        return new StructureProvider() {
            @Override public String pluginId() { return pluginId; }
            @Override public java.util.Set<String> supportedKinds() { return java.util.Set.of(kind); }
            @Override public List<StructureSection> sections(Artifact a, StructureContext c) { return sections; }
        };
    }

    private static Artifact artifact(String id, String kind, Map<String, Object> fields) {
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "mod", name, id, "summary of " + id, "", "src/Main.java", fields,
                "test-producer", GEN, List.of(evidence("artifact")));
    }

    private static Evidence evidence(String reason) {
        return new Evidence("test-producer", "src/Main.java", 1, 2, "snippet", reason, Confidence.EXACT);
    }

    private static Link link(String source, String target, String type) {
        return new Link(type + ":" + source + "->" + target, source, target, type, Confidence.INFERRED,
                "reason " + type, Map.of(), "test-producer", GEN, List.of(evidence("link")));
    }

    /** Hand-rolled snapshot giving per-id link control and forbidding the unbounded scan (FR-004). */
    private static final class FakeSnapshot implements GraphSnapshot {
        private final Map<String, Artifact> artifacts = new LinkedHashMap<>();
        private final Map<String, List<Link>> out = new HashMap<>();
        private final Map<String, List<Link>> in = new HashMap<>();

        FakeSnapshot add(Artifact artifact) {
            artifacts.put(artifact.id(), artifact);
            return this;
        }

        FakeSnapshot link(Link link) {
            out.computeIfAbsent(link.sourceId(), k -> new ArrayList<>()).add(link);
            in.computeIfAbsent(link.targetId(), k -> new ArrayList<>()).add(link);
            return this;
        }

        @Override public String schemaVersion() { return "graph-snapshot.v1"; }
        @Override public String artifactGenerationId() { return GEN; }
        @Override public String graphGenerationId() { return GEN; }
        @Override public long artifactCount() { return artifacts.size(); }
        @Override public long linkCount() {
            return out.values().stream().mapToLong(List::size).sum();
        }

        @Override public Optional<Artifact> artifact(String id) {
            return Optional.ofNullable(id == null ? null : artifacts.get(id));
        }

        @Override public boolean exists(String id) {
            return id != null && artifacts.containsKey(id);
        }

        @Override public Iterable<Artifact> artifacts() { return artifacts.values(); }

        @Override public Iterable<String> neighborsOut(String id) {
            return out.getOrDefault(id, List.of()).stream().map(Link::targetId).toList();
        }

        @Override public Iterable<String> neighborsIn(String id) {
            return in.getOrDefault(id, List.of()).stream().map(Link::sourceId).toList();
        }

        @Override public Iterable<Link> linksFrom(String id) {
            return Collections.unmodifiableList(out.getOrDefault(id, List.of()));
        }

        @Override public Iterable<Link> linksTo(String id) {
            return Collections.unmodifiableList(in.getOrDefault(id, List.of()));
        }

        @Override public Iterable<Link> linksUnboundedScan() {
            throw new AssertionError("linksUnboundedScan must not be called on the structure request path (FR-004)");
        }
    }
}
