package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.plugin.java.JavaArtifactFields;
import io.effective.retrieval.plugin.java.JavaSourceArtifactExtractor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 201 (T003, FR-007) — GREEN-from-substrate consumed-field contract guard, mirroring
 * {@code SpringDataConsumedFieldContractTest}. This is NOT a failing-first TDD test: it pins EXACTLY the
 * published {@link JavaArtifactFields} constants (and their string keys + value shapes) that the supertype
 * injection resolver consumes, so a future java-source rename breaks THIS plugin LOUDLY at build time rather
 * than silently dropping supertype-resolved {@code injects} edges.
 *
 * <p>Pinned constants and shapes (verified against {@code JavaDeclarationArtifactFactory}):
 * <ul>
 *   <li>{@link JavaArtifactFields#INTERFACES} = {@code "interfaces"} → a {@code List<String>} of the type's
 *       DIRECT declared interface names (SIMPLE names when declared simply).</li>
 *   <li>{@link JavaArtifactFields#SUPERCLASS} = {@code "superclass"} → a {@code String} (the DIRECT
 *       superclass name, blank when none).</li>
 *   <li>{@link JavaArtifactFields#IMPORTS} = {@code "imports"} → a {@code Map} keyed
 *       {@code normal}/{@code static}/{@code wildcard} with flat lists; a non-static wildcard carries a
 *       trailing {@code .*}.</li>
 *   <li>{@link JavaArtifactFields#PACKAGE_NAME} = {@code "packageName"} → a {@code String}.</li>
 * </ul>
 */
class SpringBeansConsumedJavaFieldContractTest {

    @TempDir
    Path projectRoot;

    @Test
    void consumedFieldConstantsHaveTheExpectedStringKeys() {
        // If java-source renames any of these constants, this plugin's production code stops compiling; if it
        // changes the STRING VALUE behind a constant, this assertion fails — both break the build loudly.
        assertThat(JavaArtifactFields.INTERFACES).isEqualTo("interfaces");
        assertThat(JavaArtifactFields.SUPERCLASS).isEqualTo("superclass");
        assertThat(JavaArtifactFields.IMPORTS).isEqualTo("imports");
        assertThat(JavaArtifactFields.PACKAGE_NAME).isEqualTo("packageName");
    }

    @Test
    @SuppressWarnings("unchecked")
    void implJavaClassCarriesDirectInterfacesSuperclassImportsAndPackageInImplContext() throws Exception {
        write("src/main/java/com/x/dao/PatientDAO.java",
                "package com.x.dao;\n"
                        + "public interface PatientDAO {\n}\n");
        write("src/main/java/com/x/dao/hibernate/HibernatePatientDAO.java",
                "package com.x.dao.hibernate;\n"
                        + "import com.x.dao.PatientDAO;\n"
                        + "public class HibernatePatientDAO extends BaseDao implements PatientDAO {\n}\n");
        write("src/main/java/com/x/dao/hibernate/BaseDao.java",
                "package com.x.dao.hibernate;\n"
                        + "public class BaseDao {\n}\n");

        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extract(projectRoot);
        Artifact impl = classArtifact(artifacts, "com.x.dao.hibernate.HibernatePatientDAO");

        // interfaces = direct declared interface SIMPLE names (the qualifying happens in the IMPL's context).
        assertThat((List<String>) impl.fields().get(JavaArtifactFields.INTERFACES)).containsExactly("PatientDAO");
        // superclass = the direct superclass simple name.
        assertThat(impl.fields().get(JavaArtifactFields.SUPERCLASS)).isEqualTo("BaseDao");
        // packageName = the impl's own package (qualifies a same-package supertype like BaseDao).
        assertThat(impl.fields().get(JavaArtifactFields.PACKAGE_NAME)).isEqualTo("com.x.dao.hibernate");
        // imports = the impl's own normal/static/wildcard import map (qualifies PatientDAO -> com.x.dao.PatientDAO).
        Map<String, List<String>> imports = (Map<String, List<String>>) impl.fields().get(JavaArtifactFields.IMPORTS);
        assertThat(imports).containsOnlyKeys("normal", "static", "wildcard");
        assertThat(imports.get("normal")).contains("com.x.dao.PatientDAO");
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
}
