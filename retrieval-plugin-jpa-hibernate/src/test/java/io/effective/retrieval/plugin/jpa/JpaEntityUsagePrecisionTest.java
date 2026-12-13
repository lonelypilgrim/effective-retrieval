package io.effective.retrieval.plugin.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Link;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 202 (T009/T010, US2) — precision: the extractor never mints a dangling/guessed/self/bare-import
 * edge, and deduplicates multi-reference classes to one edge. Each negative asserts NO references_entity
 * edge explicitly (not size > 0).
 */
class JpaEntityUsagePrecisionTest {

    @TempDir
    Path projectRoot;

    private static final String ENTITY =
            "package com.x.model;\n"
                    + "import javax.persistence.Entity;\n"
                    + "@Entity\n"
                    + "public class PatientIdentifier {}\n";

    private List<Link> references() {
        return new JpaEntityUsageLinkExtractor().extract(JpaUsageFixtureArtifacts.linkContext(projectRoot))
                .stream().filter(link -> "references_entity".equals(link.type())).toList();
    }

    @Test
    void referenceToNonEntityTypeProducesNoEdge() throws IOException {
        // PlainModel is NOT an @Entity, so no jpa.entity is indexed for it.
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/model/PlainModel.java",
                "package com.x.model;\npublic class PlainModel {}\n");
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/dao/Dao.java",
                "package com.x.dao;\n"
                        + "import com.x.model.PlainModel;\n"
                        + "public class Dao {\n"
                        + "    private PlainModel ref;\n"
                        + "}\n");
        assertThat(references()).isEmpty();
    }

    @Test
    void simpleNameCollisionResolvingElsewhereProducesNoEdge() throws IOException {
        // com.x.model.PatientIdentifier IS an indexed entity, but the DAO imports a DIFFERENT
        // com.other.PatientIdentifier with the same simple name -> resolves elsewhere -> no false edge.
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/model/PatientIdentifier.java", ENTITY);
        JpaUsageFixtureArtifacts.write(projectRoot, "com/other/PatientIdentifier.java",
                "package com.other;\npublic class PatientIdentifier {}\n");
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/dao/Dao.java",
                "package com.x.dao;\n"
                        + "import com.other.PatientIdentifier;\n"
                        + "public class Dao {\n"
                        + "    private PatientIdentifier ref;\n"
                        + "}\n");
        assertThat(references()).isEmpty();
    }

    @Test
    void entityOwnBackingClassSelfReferenceProducesNoEdge() throws IOException {
        // The entity's OWN class references its own type (factory method) -> self-edge skipped by FQCN.
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/model/PatientIdentifier.java",
                "package com.x.model;\n"
                        + "import javax.persistence.Entity;\n"
                        + "@Entity\n"
                        + "public class PatientIdentifier {\n"
                        + "    public PatientIdentifier copy() { return null; }\n"
                        + "    private PatientIdentifier self;\n"
                        + "}\n");
        assertThat(references()).isEmpty();
    }

    @Test
    void bareImportWithNoMemberUseProducesNoEdge() throws IOException {
        // SC-006: a bare import of the entity but NO field/param/return use -> NOT a usage -> no edge.
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/model/PatientIdentifier.java", ENTITY);
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/dao/Dao.java",
                "package com.x.dao;\n"
                        + "import com.x.model.PatientIdentifier;\n"
                        + "public class Dao {\n"
                        + "    private String unrelated;\n"
                        + "}\n");
        assertThat(references()).isEmpty();
    }

    @Test
    void classWithNoMembersProducesNoEdge() throws IOException {
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/model/PatientIdentifier.java", ENTITY);
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/dao/Empty.java",
                "package com.x.dao;\n"
                        + "import com.x.model.PatientIdentifier;\n"
                        + "public class Empty {}\n");
        assertThat(references()).isEmpty();
    }

    @Test
    void noIndexedEntitiesMeansNoEdgesEvenWhenMembersReferenceTypes() throws IOException {
        // No @Entity anywhere -> indexedEntityIds is empty -> the gate short-circuits, no edges.
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/model/PatientIdentifier.java",
                "package com.x.model;\npublic class PatientIdentifier {}\n");
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/dao/Dao.java",
                "package com.x.dao;\n"
                        + "import com.x.model.PatientIdentifier;\n"
                        + "public class Dao {\n"
                        + "    private PatientIdentifier ref;\n"
                        + "}\n");
        assertThat(references()).isEmpty();
    }

    @Test
    void multipleReferencesFromOneClassYieldExactlyOneEdge() throws IOException {
        // FR-006 dedup: field + return + param all reference the same entity -> exactly ONE edge.
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/model/PatientIdentifier.java", ENTITY);
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/dao/Dao.java",
                "package com.x.dao;\n"
                        + "import com.x.model.PatientIdentifier;\n"
                        + "import java.util.List;\n"
                        + "public class Dao {\n"
                        + "    private PatientIdentifier cached;\n"
                        + "    public List<PatientIdentifier> findAll() { return null; }\n"
                        + "    public void save(PatientIdentifier id) {}\n"
                        + "}\n");
        List<Link> links = references();
        assertThat(links).hasSize(1);
        assertThat(links.get(0).sourceId()).isEqualTo("java.class:com.x.dao.Dao");
        assertThat(links.get(0).targetId()).isEqualTo("jpa.entity:com.x.model.PatientIdentifier");
    }
}
