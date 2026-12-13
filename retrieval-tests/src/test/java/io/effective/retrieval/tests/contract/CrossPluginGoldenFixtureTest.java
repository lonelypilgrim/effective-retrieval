package io.effective.retrieval.tests.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.SourceLocationDeriver;
import io.effective.retrieval.core.api.output.ArtifactRefFactory;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 130 (US3 / T033, FR-015): the SINGLE cross-plugin golden fixture — spanning Java, Spring,
 * JPA/Hibernate, Liquibase, properties, and tests — asserts that every family serializes its artifact
 * reference through ONE shared shape: the same compact {@link ArtifactRefFactory} field discipline,
 * the same {@code location} object shape ({@code rangePrecision}/{@code coordinateSource} always
 * present; line keys only when known), the same {@code module} omission rule, and the same null/empty
 * omission through the single {@link ResponseJson} serializer. The "golden" assertion is the SHARED
 * SHAPE (a structural snapshot), not per-id bytes — so it is deterministic across families.
 */
class CrossPluginGoldenFixtureTest {

    @TempDir
    static Path projectRoot;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Set<String> RANGE_PRECISIONS = Set.of(
            "ARTIFACT_RANGE", "DECLARATION_LINE", "FILE_ONLY", "DERIVED_FROM_SOURCE_LOCATION", "UNKNOWN");

    private static GraphSnapshot snapshot;
    private static List<Artifact> artifacts;

    @BeforeAll
    static void indexOnce() throws Exception {
        List<RetrievalPlugin> plugins = ContractFixture.plugins();
        snapshot = ContractFixture.indexCrossPluginFixture(projectRoot, plugins);
        artifacts = new ArrayList<>();
        snapshot.artifacts().forEach(artifacts::add);
    }

    @Test
    void everyFamilySerializesThroughOneSharedLocationAndEnvelopeShape() {
        // One representative artifact per family, serialized through the single shared path.
        for (String kind : List.of("java.class", "java.method", "spring.bean", "jpa.entity",
                "db.table", "config.property", "test.junit.method")) {
            Artifact artifact = firstOfKind(kind);
            assertThat(artifact).as("the golden fixture must produce a %s artifact", kind).isNotNull();

            Map<String, Object> ref = ArtifactRefFactory.compactRef(
                    artifact.id(), artifact.name(), artifact.qualifiedName(), artifact.kind(),
                    artifact.module(), null, SourceLocationDeriver.derive(artifact), null);
            JsonNode node = parse(ResponseJson.toJson(ref));

            // (1) Shared identity shape: id + name always; never the dropped artifactId/sourceLocation.
            assertThat(node.has("id")).as("%s ref has id", kind).isTrue();
            assertThat(node.has("name")).as("%s ref has name", kind).isTrue();
            assertThat(node.has("artifactId")).as("%s ref drops artifactId", kind).isFalse();
            assertThat(node.has("sourceLocation")).as("%s ref drops the sourceLocation string", kind).isFalse();

            // (2) Shared location shape: an object with mandatory rangePrecision + coordinateSource from
            //     the closed enum sets; line keys present only when known (never null).
            JsonNode location = node.get("location");
            assertThat(location).as("%s ref carries a structured location object", kind).isNotNull();
            assertThat(location.isObject()).isTrue();
            assertThat(RANGE_PRECISIONS).contains(location.get("rangePrecision").asText());
            assertThat(location.has("coordinateSource")).as("%s location has coordinateSource", kind).isTrue();
            if (location.has("startLine")) {
                assertThat(location.get("startLine").isNull()).as("%s startLine never null", kind).isFalse();
            }

            // (3) Shared module rule: when present, module is a non-blank string (DEFAULTED root omitted).
            if (node.has("module")) {
                assertThat(node.get("module").asText()).as("%s module non-blank", kind).isNotBlank();
            }

            // (4) Shared null/empty omission: no field in the serialized ref is null or an empty value.
            node.fields().forEachRemaining(e -> {
                assertThat(e.getValue().isNull()).as("%s field %s not null", kind, e.getKey()).isFalse();
                if (e.getValue().isTextual()) {
                    assertThat(e.getValue().asText()).as("%s field %s not empty", kind, e.getKey()).isNotEmpty();
                }
            });
        }
    }

    @Test
    void qualifiedNameIsRetainedForNonDerivableKindsAndOmittedForJavaMethod() {
        // FR-003/FR-004: spring.bean qualifiedName (the backing class) is NOT derivable from id ⇒ kept.
        Artifact bean = firstOfKind("spring.bean");
        JsonNode beanRef = parse(ResponseJson.toJson(refOf(bean)));
        if (bean.qualifiedName() != null && !bean.qualifiedName().isBlank()
                && !bean.qualifiedName().equals(idSuffix(bean.id()))) {
            assertThat(beanRef.has("qualifiedName"))
                    .as("spring.bean qualifiedName is not derivable from id ⇒ retained").isTrue();
        }
        // java.method qualifiedName == id suffix ⇒ omitted under Rule 2a (self-verifying).
        Artifact method = firstOfKind("java.method");
        JsonNode methodRef = parse(ResponseJson.toJson(refOf(method)));
        if (method.qualifiedName() != null && method.qualifiedName().equals(idSuffix(method.id()))) {
            assertThat(methodRef.has("qualifiedName"))
                    .as("java.method qualifiedName == id-suffix ⇒ omitted (Rule 2a)").isFalse();
        }
    }

    private static Map<String, Object> refOf(Artifact a) {
        return ArtifactRefFactory.compactRef(a.id(), a.name(), a.qualifiedName(), a.kind(),
                a.module(), null, SourceLocationDeriver.derive(a), null);
    }

    private static String idSuffix(String id) {
        int colon = id.indexOf(':');
        return colon < 0 ? id : id.substring(colon + 1);
    }

    private static Artifact firstOfKind(String kind) {
        return artifacts.stream().filter(a -> kind.equals(a.kind())).findFirst().orElse(null);
    }

    private static JsonNode parse(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
