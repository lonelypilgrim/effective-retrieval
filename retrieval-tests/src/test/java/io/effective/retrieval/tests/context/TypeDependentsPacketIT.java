package io.effective.retrieval.tests.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.context.EvidenceRecord;
import io.effective.retrieval.core.runtime.context.PathHop;
import io.effective.retrieval.core.runtime.context.RankedResource;
import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.context.RelatedContextResponse;
import io.effective.retrieval.core.runtime.context.RelatedIntent;
import io.effective.retrieval.core.runtime.context.RelationshipPath;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 501 (TQ-001, US1): a {@code modify} packet seeded with a type lists the types that use it, through the
 * real java-source extractors and the production runtime factory.
 *
 * <p>Red on master: no packet table names {@code references_type} or {@code implements}, so neither
 * {@code q.Holder} (a field of type {@code p.Mode}) nor {@code q.Impl} (implements {@code p.Shape}) is admitted.
 */
class TypeDependentsPacketIT {

    private static final String SRC = "src/main/java/";
    private static final Map<String, String> SOURCES = Map.of(
            "p/Mode.java", "package p;\n\npublic enum Mode { A, B }\n",
            "p/Shape.java", "package p;\n\npublic interface Shape {\n    double area();\n}\n",
            "p/Point.java", "package p;\n\npublic class Point {\n}\n",
            "q/Holder.java", "package q;\n\nimport p.Mode;\n\npublic class Holder {\n    private Mode mode;\n}\n",
            "q/Impl.java", "package q;\n\nimport p.Shape;\n\npublic class Impl implements Shape {\n"
                    + "    public double area() {\n        return 0;\n    }\n}\n",
            "q/Geo.java", "package q;\n\nimport p.Point;\n\npublic class Geo {\n    public void at(Point point) {\n    }\n}\n",
            "q/Unused.java", "package q;\n\nimport p.Mode;\n\npublic class Unused {\n}\n");

    @TempDir
    static Path root;
    private static RetrievalService service;

    @BeforeAll
    static void index() throws IOException {
        for (Map.Entry<String, String> source : SOURCES.entrySet()) {
            Path file = root.resolve(SRC + source.getKey());
            Files.createDirectories(file.getParent());
            Files.writeString(file, source.getValue());
        }
        service = RetrievalRuntimeFactory.localDefault().create(root);
        service.indexProject(root);
        service.loadStoredIndex(root);
    }

    private static RelatedContextResponse packet(RelatedIntent intent, String seed) {
        return service.assembleRelatedContext(RelatedContextRequest.builder("safely change " + seed)
                .intent(intent).seedArtifactIds(List.of(seed)).build());
    }

    /** The served resources that are types in package {@code q}: the only candidates for a dependent here. */
    private static List<String> dependents(RelatedContextResponse packet) {
        return packet.rankedResources().stream().map(RankedResource::artifactId)
                .filter(id -> id.startsWith("java.class:q.")).toList();
    }

    private static RankedResource resource(RelatedContextResponse packet, String id) {
        return packet.rankedResources().stream().filter(r -> r.artifactId().equals(id)).findFirst().orElseThrow();
    }

    private static List<String> hops(RelatedContextResponse packet) {
        return packet.relationshipPaths().stream().flatMap(p -> p.path().stream())
                .map(h -> h.sourceId() + " " + h.linkType() + " " + h.targetId()).toList();
    }

    @Test
    void aModifyPacketForAnEnumListsTheTypeThatHoldsItAndNotTheOneThatOnlyImportsIt() {
        RelatedContextResponse packet = packet(RelatedIntent.MODIFY, "java.enum:p.Mode");

        assertThat(dependents(packet)).containsExactly("java.class:q.Holder");
        assertThat(resource(packet, "java.class:q.Holder").whyRelated()).containsExactly("references_type to p.Mode");
        assertThat(hops(packet)).contains("java.class:q.Holder references_type java.enum:p.Mode");

        RelationshipPath path = packet.relationshipPaths().stream()
                .filter(p -> p.sourceId().equals("java.class:q.Holder") && p.targetId().equals("java.enum:p.Mode"))
                .findFirst().orElseThrow();
        PathHop hop = path.path().getFirst();
        assertThat(hop.linkType()).isEqualTo("references_type");
        assertThat(hop.evidenceRefs()).isNotEmpty();
        List<EvidenceRecord> evidence = packet.evidencePacket().stream()
                .filter(e -> hop.evidenceRefs().contains(e.id())).toList();
        assertThat(evidence).extracting(EvidenceRecord::sourcePath).containsOnly(SRC + "q/Holder.java");
        assertThat(evidence).extracting(EvidenceRecord::lineStart).contains(6);
    }

    @Test
    void aModifyPacketForAnInterfaceListsItsImplementor() {
        RelatedContextResponse packet = packet(RelatedIntent.MODIFY, "java.interface:p.Shape");

        assertThat(dependents(packet)).containsExactly("java.class:q.Impl");
        assertThat(resource(packet, "java.class:q.Impl").whyRelated()).containsExactly("implements to p.Shape");
        assertThat(hops(packet)).contains("java.class:q.Impl implements java.interface:p.Shape");
    }

    @Test
    void anUnderstandPacketListsNoDependent() {
        assertThat(dependents(packet(RelatedIntent.UNDERSTAND, "java.enum:p.Mode"))).isEmpty();
        assertThat(dependents(packet(RelatedIntent.UNDERSTAND, "java.interface:p.Shape"))).isEmpty();
    }
}
