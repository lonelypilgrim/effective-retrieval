package io.effective.retrieval.tests.structure;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 065 — end-to-end proof that the {@code mybatis.mapper} aggregate kind resolves
 * through the {@code META-INF/services}-discovered {@link StructureProviderRegistry} to
 * {@link io.effective.retrieval.plugin.mybatis.MyBatisStructureProvider}, so a real
 * {@link ArtifactStructureService#describe} call (the {@code describe_artifact_structure}
 * surface) returns the whole-file mapper view in one response AND suppresses the
 * {@code artifact_structure.generic_fallback} diagnostic. The mybatis-module unit test
 * exercises the provider directly; this proves the runtime SPI wiring + descriptor kind
 * registration that the unit test cannot see.
 */
class MyBatisMapperStructureEndToEndTest {

    private final ArtifactStructureService service =
            new ArtifactStructureService(StructureProviderRegistry.fromServiceLoader());

    @Test
    void mapperKindGetsAggregatedSectionsAndNoGenericFallback() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("namespace", "com.acme.EventLogMapper");
        fields.put("sourcePath", "src/main/resources/EventLogMapper.xml");
        fields.put("statementCount", 3);
        fields.put("statements", List.of("findById", "insertEvent", "purgeOld"));
        fields.put("tables", List.of("EVENT_LOG", "EVENT_ARCHIVE"));
        Map<String, Integer> sqlTypeCounts = new TreeMap<>();
        sqlTypeCounts.put("SELECT", 1);
        sqlTypeCounts.put("INSERT", 1);
        sqlTypeCounts.put("DELETE", 1);
        fields.put("sqlTypeCounts", sqlTypeCounts);
        Artifact mapper = artifact("mybatis.mapper:com.acme.EventLogMapper", "mybatis.mapper",
                "EventLogMapper", fields, "mybatis", "src/main/resources/EventLogMapper.xml");
        GraphSnapshot snapshot = new GraphSnapshotStore().build("gen-1", "gen-1", List.of(mapper), List.of());

        ArtifactStructure result = service.describe(snapshot, StructureRequest.of(mapper.id()), List.of());

        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("artifact_structure.generic_fallback");
        assertThat(result.sections()).extracting(StructureSection::name)
                .containsExactly("mapper", "statements", "tables");
        assertThat(section(result, "statements").items()).extracting(StructureSectionItem::label)
                .containsExactly("findById", "insertEvent", "purgeOld");
        assertThat(section(result, "tables").items()).extracting(StructureSectionItem::label)
                .containsExactly("EVENT_LOG", "EVENT_ARCHIVE");
        assertThat(section(result, "mapper").items()).extracting(StructureSectionItem::label)
                .contains("namespace", "statementCount", "DELETE", "INSERT", "SELECT");
    }

    private static StructureSection section(ArtifactStructure result, String name) {
        return result.sections().stream().filter(s -> s.name().equals(name)).findFirst().orElseThrow();
    }

    private static Artifact artifact(String id, String kind, String name, Map<String, Object> fields,
            String producer, String sourcePath) {
        return new Artifact(id, kind, "module", name, name, kind + " " + name, name, sourcePath, fields,
                producer, "gen-1",
                List.of(new Evidence(producer, sourcePath, 1, 1, "", "test", Confidence.EXACT)));
    }
}
