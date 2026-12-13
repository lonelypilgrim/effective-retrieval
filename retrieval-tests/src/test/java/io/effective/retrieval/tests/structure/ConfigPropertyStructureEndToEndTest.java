package io.effective.retrieval.tests.structure;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.Direction;
import io.effective.retrieval.core.api.model.structure.StructureRelationship;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureTruncation;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 114 — end-to-end proof over the REAL {@link ArtifactStructureService} + {@code ServiceLoader}
 * plugin set that {@code ConfigPropertyStructureProvider} (1) suppresses
 * {@code artifact_structure.generic_fallback} for {@code config.property}, (2) yields the typed
 * {@code key}/{@code declaringFiles} sections, (3) lets CORE surface the {@code configures} usages in
 * the relationships block WITH their {@code INFERRED} confidence and bounding (the provider does NOT),
 * and (4) bounds the {@code declaringFiles} section + the whole response via core truncation metadata.
 */
class ConfigPropertyStructureEndToEndTest {

    private final ArtifactStructureService service =
            new ArtifactStructureService(StructureProviderRegistry.fromServiceLoader());

    @Test
    void duplicatedKeyGetsTypedSectionsNoFallbackExactConfidence() {
        Artifact property = property("error.title", 19, List.of(
                ev("src/main/resources/messages.properties", 4),
                ev("src/main/resources/messages_fr.properties", 9)));
        GraphSnapshot snapshot = new GraphSnapshotStore().build("gen-1", "gen-1", List.of(property), List.of());

        ArtifactStructure result = service.describe(snapshot, StructureRequest.of(property.id()), List.of());

        assertThat(codes(result)).doesNotContain("artifact_structure.generic_fallback");
        assertThat(result.responseConfidence()).isEqualTo(Confidence.EXACT);
        assertThat(result.sections()).extracting(StructureSection::name).containsExactly("key", "declaringFiles");
        assertThat(items(result, "key")).containsExactly(
                "key=error.title", "occurrenceCount=19",
                "duplicateNote=Key declared 19 times across declaring files; occurrences merged.");
        assertThat(items(result, "declaringFiles")).containsExactly(
                "src/main/resources/messages.properties=null",
                "src/main/resources/messages_fr.properties=null");
        // No configures link present → relationships empty (NOT fabricated).
        assertThat(result.relationships()).isEmpty();
    }

    @Test
    void configuresUsageAppearsInCoreRelationshipsWithConfidenceNotInProviderSections() {
        Artifact property = property("dataSource.url", 2, List.of(ev("src/main/resources/db.properties", 1)));
        Artifact bean = new Artifact("spring.bean:dataSource", "spring.bean", "root", "dataSource",
                "dataSource", "Spring bean", "dataSource", "applicationContext.xml", Map.of(), "spring",
                "gen-1", List.of(new Evidence("spring", "applicationContext.xml", 3, 3, "dataSource",
                        "bean", Confidence.EXACT)));
        // The configures producer is ~90% pruned/noisy → the persisted link is INFERRED.
        Link configures = new Link("configures:" + property.id() + "->" + bean.id(), property.id(),
                bean.id(), "configures", Confidence.INFERRED, "Property key segment matches consumer name",
                Map.of(), "properties", "gen-1",
                List.of(new Evidence("properties", "src/main/resources/db.properties", 1, 1, "dataSource.url",
                        "configures", Confidence.INFERRED)));
        GraphSnapshot snapshot = new GraphSnapshotStore().build("gen-1", "gen-1",
                List.of(property, bean), List.of(configures));

        ArtifactStructure result = service.describe(snapshot, StructureRequest.of(property.id()), List.of());

        assertThat(codes(result)).doesNotContain("artifact_structure.generic_fallback");
        // configures usage is in the CORE relationships block, with confidence + neighbor metadata.
        assertThat(result.relationships()).hasSize(1);
        StructureRelationship rel = result.relationships().get(0);
        assertThat(rel.direction()).isEqualTo(Direction.OUTGOING);
        assertThat(rel.type()).isEqualTo("configures");
        assertThat(rel.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(rel.neighborKind()).isEqualTo("spring.bean");
        assertThat(rel.neighborName()).isEqualTo("dataSource");
        // The provider's OWN sections must NOT contain the usage.
        assertThat(result.sections()).extracting(StructureSection::name).containsExactly("key", "declaringFiles");
        assertThat(items(result, "declaringFiles"))
                .containsExactly("src/main/resources/db.properties=null");
    }

    @Test
    void declaringFilesSectionIsTruncatedByCoreWhenOverTheCap() {
        List<Evidence> evidence = new ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            evidence.add(ev("src/main/resources/messages_" + i + ".properties", i));
        }
        Artifact property = property("big.key", 7, evidence);
        GraphSnapshot snapshot = new GraphSnapshotStore().build("gen-1", "gen-1", List.of(property), List.of());

        StructureRequest request = StructureRequest.of(property.id()).withMaxItemsPerSection(2);
        ArtifactStructure result = service.describe(snapshot, request, List.of());

        // Core caps the section to 2 items and records a section:declaringFiles truncation + follow-up.
        StructureSection files = section(result, "declaringFiles");
        assertThat(files.items()).hasSize(2);
        assertThat(result.truncation()).extracting(StructureTruncation::scope)
                .contains("section:declaringFiles");
        assertThat(followupKinds(result)).contains("CONTINUE_SECTION");
        assertThat(result.responseConfidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void wholeResponseIsTruncatedUnderATinyByteBudget() {
        Artifact property = property("k", 3, List.of(
                ev("src/main/resources/a.properties", 1), ev("src/main/resources/b.properties", 2)));
        GraphSnapshot snapshot = new GraphSnapshotStore().build("gen-1", "gen-1", List.of(property), List.of());

        StructureRequest request = StructureRequest.of(property.id()).withMaxResponseSize(64);
        ArtifactStructure result = service.describe(snapshot, request, List.of());

        assertThat(result.truncation()).extracting(StructureTruncation::scope).contains("response");
        assertThat(result.responseConfidence()).isEqualTo(Confidence.INFERRED);
    }

    // ---- helpers ----

    private static Artifact property(String key, Integer duplicateCount, List<Evidence> evidence) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("key", key);
        if (duplicateCount != null) {
            fields.put("duplicateOccurrenceCount", duplicateCount);
        }
        return new Artifact("config.property:" + key, "config.property", "root", key, key,
                "Configuration property " + key, key, evidence.get(0).sourcePath(), fields, "properties",
                "gen-1", evidence);
    }

    private static Evidence ev(String path, int line) {
        return new Evidence("properties", path, line, line, "k", "Configuration property declaration",
                Confidence.EXACT);
    }

    private static List<String> codes(ArtifactStructure result) {
        return result.diagnostics().stream().map(Diagnostic::code).toList();
    }

    private static StructureSection section(ArtifactStructure result, String name) {
        return result.sections().stream().filter(s -> name.equals(s.name())).findFirst().orElseThrow();
    }

    private static List<String> items(ArtifactStructure result, String sectionName) {
        return section(result, sectionName).items().stream()
                .map(i -> i.label() + "=" + i.value()).toList();
    }

    private static List<String> followupKinds(ArtifactStructure result) {
        return result.followupHandles().stream()
                .map(io.effective.retrieval.core.api.model.structure.StructureFollowup::kind).toList();
    }
}
