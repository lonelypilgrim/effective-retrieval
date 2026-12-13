package io.effective.retrieval.plugin.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 202 (T005, US1) — the positive references_entity edges, driving the REAL java + jpa extractors so
 * the referencing class carries real returnType/parameters/fieldType/imports/packageName. Exact assertions:
 * one EXACT edge {@code java.class:DAO → jpa.entity:FQCN} per case (NEVER size > 0).
 */
class JpaEntityUsageLinkExtractorTest {

    @TempDir
    Path projectRoot;

    private static final String ENTITY =
            "package com.x.model;\n"
                    + "import javax.persistence.Entity;\n"
                    + "@Entity\n"
                    + "public class PatientIdentifier {}\n";

    private List<Link> extract() {
        return new JpaEntityUsageLinkExtractor().extract(JpaUsageFixtureArtifacts.linkContext(projectRoot));
    }

    private void assertExactlyOneEdge(List<Link> links, String ownerFqcn) {
        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.type()).isEqualTo("references_entity");
        assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(link.sourceId()).isEqualTo("java.class:" + ownerFqcn);
        assertThat(link.targetId()).isEqualTo("jpa.entity:com.x.model.PatientIdentifier");
        assertThat(link.producer()).isEqualTo("jpa-hibernate");
        assertThat(link.evidence()).isNotEmpty();
    }

    @Test
    void methodReturnTypeListOfEntityProducesEdge() throws IOException {
        // The row-075 shape: List<PatientIdentifier> return type, cross-package via import.
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/model/PatientIdentifier.java", ENTITY);
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/dao/HibernatePatientDAO.java",
                "package com.x.dao;\n"
                        + "import com.x.model.PatientIdentifier;\n"
                        + "import java.util.List;\n"
                        + "public class HibernatePatientDAO {\n"
                        + "    public List<PatientIdentifier> getPatientIdentifiers() { return null; }\n"
                        + "}\n");
        assertExactlyOneEdge(extract(), "com.x.dao.HibernatePatientDAO");
    }

    @Test
    void methodParameterTypeProducesEdge() throws IOException {
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/model/PatientIdentifier.java", ENTITY);
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/dao/HibernatePatientDAO.java",
                "package com.x.dao;\n"
                        + "import com.x.model.PatientIdentifier;\n"
                        + "public class HibernatePatientDAO {\n"
                        + "    public void save(PatientIdentifier identifier) {}\n"
                        + "}\n");
        assertExactlyOneEdge(extract(), "com.x.dao.HibernatePatientDAO");
    }

    @Test
    void fieldTypeProducesEdge() throws IOException {
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/model/PatientIdentifier.java", ENTITY);
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/dao/HibernatePatientDAO.java",
                "package com.x.dao;\n"
                        + "import com.x.model.PatientIdentifier;\n"
                        + "public class HibernatePatientDAO {\n"
                        + "    private PatientIdentifier cached;\n"
                        + "}\n");
        assertExactlyOneEdge(extract(), "com.x.dao.HibernatePatientDAO");
    }

    @Test
    void methodReturnOptionalOfEntityProducesEdge() throws IOException {
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/model/PatientIdentifier.java", ENTITY);
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/dao/HibernatePatientDAO.java",
                "package com.x.dao;\n"
                        + "import com.x.model.PatientIdentifier;\n"
                        + "import java.util.Optional;\n"
                        + "public class HibernatePatientDAO {\n"
                        + "    public Optional<PatientIdentifier> findOne() { return null; }\n"
                        + "}\n");
        assertExactlyOneEdge(extract(), "com.x.dao.HibernatePatientDAO");
    }

    @Test
    void arrayFieldOfEntityProducesEdge() throws IOException {
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/model/PatientIdentifier.java", ENTITY);
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/dao/HibernatePatientDAO.java",
                "package com.x.dao;\n"
                        + "import com.x.model.PatientIdentifier;\n"
                        + "public class HibernatePatientDAO {\n"
                        + "    private PatientIdentifier[] all;\n"
                        + "}\n");
        assertExactlyOneEdge(extract(), "com.x.dao.HibernatePatientDAO");
    }

    @Test
    void varargsParameterOfEntityProducesEdge() throws IOException {
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/model/PatientIdentifier.java", ENTITY);
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/dao/HibernatePatientDAO.java",
                "package com.x.dao;\n"
                        + "import com.x.model.PatientIdentifier;\n"
                        + "public class HibernatePatientDAO {\n"
                        + "    public void saveAll(PatientIdentifier... ids) {}\n"
                        + "}\n");
        assertExactlyOneEdge(extract(), "com.x.dao.HibernatePatientDAO");
    }

    @Test
    void samePackageUsageWithoutImportProducesEdge() throws IOException {
        // Entity and DAO in the SAME package: the field type resolves via package context, no import.
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/model/PatientIdentifier.java", ENTITY);
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/model/PatientIdentifierDao.java",
                "package com.x.model;\n"
                        + "public class PatientIdentifierDao {\n"
                        + "    private PatientIdentifier cached;\n"
                        + "}\n");
        List<Link> links = extract();
        assertThat(links).hasSize(1);
        assertThat(links.get(0).sourceId()).isEqualTo("java.class:com.x.model.PatientIdentifierDao");
        assertThat(links.get(0).targetId()).isEqualTo("jpa.entity:com.x.model.PatientIdentifier");
    }

    @Test
    void edgeIdAndReasonAreStableAndDescriptive() throws IOException {
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/model/PatientIdentifier.java", ENTITY);
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/dao/HibernatePatientDAO.java",
                "package com.x.dao;\n"
                        + "import com.x.model.PatientIdentifier;\n"
                        + "public class HibernatePatientDAO {\n"
                        + "    private PatientIdentifier cached;\n"
                        + "}\n");
        Link link = extract().get(0);
        assertThat(link.id()).isEqualTo(
                "java.class:com.x.dao.HibernatePatientDAO:references_entity:jpa.entity:com.x.model.PatientIdentifier");
        assertThat(link.reason()).contains("com.x.dao.HibernatePatientDAO")
                .contains("com.x.model.PatientIdentifier").contains("member type");
    }

    @Test
    void oneClassReferencingTwoEntitiesProducesTwoDistinctEdges() throws IOException {
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/model/PatientIdentifier.java", ENTITY);
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/model/Visit.java",
                "package com.x.model;\n"
                        + "import javax.persistence.Entity;\n"
                        + "@Entity\n"
                        + "public class Visit {}\n");
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/dao/CombinedDao.java",
                "package com.x.dao;\n"
                        + "import com.x.model.PatientIdentifier;\n"
                        + "import com.x.model.Visit;\n"
                        + "public class CombinedDao {\n"
                        + "    private PatientIdentifier id;\n"
                        + "    private Visit visit;\n"
                        + "}\n");
        List<Link> links = extract();
        assertThat(links).hasSize(2);
        assertThat(links).extracting(Link::targetId).containsExactlyInAnyOrder(
                "jpa.entity:com.x.model.PatientIdentifier", "jpa.entity:com.x.model.Visit");
        assertThat(links).extracting(Link::sourceId)
                .containsOnly("java.class:com.x.dao.CombinedDao");
    }

    @Test
    void entityToEntityOneToManyCollectionProducesEdge() throws IOException {
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/model/PatientIdentifier.java", ENTITY);
        // Patient is itself an @Entity with a @OneToMany List<PatientIdentifier> field — a wanted dependent.
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/model/Patient.java",
                "package com.x.model;\n"
                        + "import javax.persistence.Entity;\n"
                        + "import javax.persistence.OneToMany;\n"
                        + "import java.util.List;\n"
                        + "@Entity\n"
                        + "public class Patient {\n"
                        + "    @OneToMany\n"
                        + "    private List<PatientIdentifier> identifiers;\n"
                        + "}\n");
        List<Link> links = extract();
        // Patient -> PatientIdentifier only (PatientIdentifier has no member referencing Patient).
        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.type()).isEqualTo("references_entity");
        assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(link.sourceId()).isEqualTo("java.class:com.x.model.Patient");
        assertThat(link.targetId()).isEqualTo("jpa.entity:com.x.model.PatientIdentifier");
    }
}
