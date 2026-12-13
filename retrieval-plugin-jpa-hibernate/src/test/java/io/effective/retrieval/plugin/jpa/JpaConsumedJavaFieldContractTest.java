package io.effective.retrieval.plugin.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.plugin.java.JavaArtifactFields;
import io.effective.retrieval.plugin.java.JavaSourceArtifactExtractor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 202 (T003, NFR-002) — consumed-field contract guard mirroring
 * {@code SpringBeansConsumedJavaFieldContractTest}. The references_entity extractor consumes the PUBLISHED
 * {@link JavaArtifactFields} constants of {@code java.class}/{@code java.method}/{@code java.field}
 * artifacts. This pins EXACTLY those constants' string keys AND drives the REAL java extractor to assert
 * the actual field SHAPES, so a future java-source rename/reshape breaks THIS plugin LOUDLY at build time
 * rather than silently dropping edges.
 */
class JpaConsumedJavaFieldContractTest {

    @TempDir
    Path projectRoot;

    @Test
    void consumedFieldConstantsHaveTheExpectedStringKeys() {
        assertThat(JavaArtifactFields.RETURN_TYPE).isEqualTo("returnType");
        assertThat(JavaArtifactFields.PARAMETERS).isEqualTo("parameters");
        assertThat(JavaArtifactFields.FIELD_TYPE).isEqualTo("fieldType");
        assertThat(JavaArtifactFields.IMPORTS).isEqualTo("imports");
        assertThat(JavaArtifactFields.PACKAGE_NAME).isEqualTo("packageName");
        assertThat(JavaArtifactFields.CONTAINING_TYPE).isEqualTo("containingType");
    }

    @Test
    @SuppressWarnings("unchecked")
    void realJavaArtifactsCarryTheConsumedMemberTypeShapes() throws Exception {
        write("src/main/java/com/x/model/PatientIdentifier.java",
                "package com.x.model;\npublic class PatientIdentifier {}\n");
        write("src/main/java/com/x/dao/HibernatePatientDAO.java",
                "package com.x.dao;\n"
                        + "import com.x.model.PatientIdentifier;\n"
                        + "import java.util.List;\n"
                        + "public class HibernatePatientDAO {\n"
                        + "    private PatientIdentifier cached;\n"
                        + "    public List<PatientIdentifier> findAll() { return null; }\n"
                        + "    public void save(PatientIdentifier id) {}\n"
                        + "}\n");

        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extract(projectRoot);
        Artifact dao = classArtifact(artifacts, "com.x.dao.HibernatePatientDAO");

        // packageName + imports (the qualification context the resolver consumes).
        assertThat(dao.fields().get(JavaArtifactFields.PACKAGE_NAME)).isEqualTo("com.x.dao");
        Map<String, List<String>> imports =
                (Map<String, List<String>>) dao.fields().get(JavaArtifactFields.IMPORTS);
        assertThat(imports).containsKeys("normal", "static", "wildcard");
        assertThat(imports.get("normal")).contains("com.x.model.PatientIdentifier");

        // java.field carries fieldType (SOURCE-FORM) + containingType.
        Artifact field = member(artifacts, "java.field", "com.x.dao.HibernatePatientDAO", "cached");
        assertThat(field.fields().get(JavaArtifactFields.FIELD_TYPE)).isEqualTo("PatientIdentifier");
        assertThat(field.fields().get(JavaArtifactFields.CONTAINING_TYPE))
                .isEqualTo("com.x.dao.HibernatePatientDAO");

        // java.method carries returnType (SOURCE-FORM, generics intact) + containingType.
        Artifact findAll = member(artifacts, "java.method", "com.x.dao.HibernatePatientDAO", "findAll");
        assertThat(findAll.fields().get(JavaArtifactFields.RETURN_TYPE)).isEqualTo("List<PatientIdentifier>");
        assertThat(findAll.fields().get(JavaArtifactFields.CONTAINING_TYPE))
                .isEqualTo("com.x.dao.HibernatePatientDAO");

        // parameters = List<Map> with a SOURCE-FORM "type" key.
        Artifact save = member(artifacts, "java.method", "com.x.dao.HibernatePatientDAO", "save");
        List<Map<String, Object>> parameters =
                (List<Map<String, Object>>) save.fields().get(JavaArtifactFields.PARAMETERS);
        assertThat(parameters).hasSize(1);
        assertThat(parameters.get(0).get("type")).isEqualTo("PatientIdentifier");
    }

    private void write(String relative, String content) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static Artifact classArtifact(List<Artifact> artifacts, String fqn) {
        return artifacts.stream()
                .filter(a -> "java.class".equals(a.kind()) && fqn.equals(a.qualifiedName()))
                .findFirst().orElseThrow(() -> new AssertionError("no java.class for " + fqn));
    }

    private static Artifact member(List<Artifact> artifacts, String kind, String owner, String name) {
        return artifacts.stream()
                .filter(a -> kind.equals(a.kind()) && name.equals(a.name())
                        && owner.equals(a.fields().get(JavaArtifactFields.CONTAINING_TYPE)))
                .findFirst().orElseThrow(() -> new AssertionError("no " + kind + " " + owner + "#" + name));
    }
}
