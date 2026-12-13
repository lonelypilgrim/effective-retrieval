package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.version.FrameworkSelection;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.plugin.jpa.JpaHibernateRetrievalPlugin;
import io.effective.retrieval.plugin.sql.SqlSchemaRetrievalPlugin;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 122 T062 [Polish]: the full quickstart exercise end-to-end through the REAL indexing pipeline
 * (coordinator → Lucene + graph snapshot + manifest), over ONE on-disk multi-module reactor fixture
 * carrying all four shapes at once (RC-005, quickstart Steps):
 *
 * <ul>
 *   <li>a jakarta entity ({@code jak/}) and a javax entity ({@code jav/}) → decided file-scope bands
 *       (SC-001);</li>
 *   <li>a genuinely-unknown HBM entity ({@code unk/}, no persistence namespace) → {@code jpa-unknown}
 *       + exactly one {@code framework_version_unknown} (SC-005);</li>
 *   <li>a same-file javax+jakarta pair ({@code amb/}, partially-migrated) → exactly one
 *       {@code framework_version_ambiguous} (FR-003a);</li>
 *   <li>a cross-module {@code com.acme.Patient} declared javax under {@code moduleA/} and jakarta under
 *       {@code moduleB/} → the SAME {@code jpa.entity:com.acme.Patient} id collapses at dedup into
 *       exactly one {@code framework_version_conflict}, the {@code jpa-conflict} survivor, and a
 *       deterministic {@code path}-scope conflict id keyed at {@code min(relpath)} (SC-002, FR-012).</li>
 * </ul>
 *
 * <p>Assertions cover, end-to-end: each entity artifact's exact band/confidence/decisionId; all THREE
 * diagnostic COUNTs (each exactly 1); the single-occurrence {@code maps_to} link decision id byte-equals
 * the entity's file-scope id (SC-004); both original conflict file-scope decisions plus the path-scope
 * conflict survivor are present in the persisted manifest store.
 */
class FrameworkVersionEndToEndTest {

    private static final String DID_PREFIX = "jpa-hibernate:jakarta-persistence:persistence-api:";

    @TempDir
    Path projectRoot;

    private IndexingManifest manifest;
    private GraphSnapshot snapshot;

    @BeforeEach
    void indexMixedReactorFixture() throws Exception {
        // ---- setup: stage ONE reactor whose five modules exercise every version-axis outcome ----
        write("pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>org.example</groupId><artifactId>example</artifactId><version>1.0</version>
                  <packaging>pom</packaging>
                  <modules>
                    <module>jak</module><module>jav</module><module>unk</module>
                    <module>amb</module><module>moduleA</module><module>moduleB</module>
                  </modules>
                </project>""");
        for (String module : List.of("jak", "jav", "unk", "amb", "moduleA", "moduleB")) {
            write(module + "/pom.xml", """
                    <project xmlns="http://maven.apache.org/POM/4.0.0">
                      <groupId>org.example</groupId><artifactId>example-%s</artifactId><version>1.0</version>
                    </project>""".formatted(module));
        }
        // Decided bands from a single decisive import (jakarta / javax).
        write("jak/src/main/java/com/acme/JakEntity.java", """
                package com.acme;
                import jakarta.persistence.Entity;
                import jakarta.persistence.Table;
                @Entity
                @Table(name = "jak")
                public class JakEntity { private Long id; }
                """);
        write("jav/src/main/java/com/acme/JavEntity.java", """
                package com.acme;
                import javax.persistence.Entity;
                import javax.persistence.Table;
                @Entity
                @Table(name = "jav")
                public class JavEntity { private Long id; }
                """);
        // Genuinely unknown: an HBM mapping with no persistence-API namespace.
        write("unk/src/main/resources/com/acme/Unk.hbm.xml", """
                <?xml version="1.0"?>
                <hibernate-mapping package="com.acme">
                  <class name="Unk" table="unk"/>
                </hibernate-mapping>
                """);
        // Same-file ambiguous: a javax and a jakarta entity in ONE source file (one :file: key).
        write("amb/src/main/java/com/acme/MixedEntities.java", """
                package com.acme;
                @javax.persistence.Entity
                @javax.persistence.Table(name = "legacy_patient")
                class LegacyPatient { private Long id; }
                @jakarta.persistence.Entity
                @jakarta.persistence.Table(name = "modern_patient")
                class ModernPatient { private Long id; }
                """);
        // Cross-id collision: same FQN, javax under moduleA, jakarta under moduleB.
        write("moduleA/src/main/java/com/acme/Patient.java", """
                package com.acme;
                import javax.persistence.Entity;
                import javax.persistence.Table;
                @Entity
                @Table(name = "patient")
                public class Patient { private Long id; }
                """);
        write("moduleB/src/main/java/com/acme/Patient.java", """
                package com.acme;
                import jakarta.persistence.Entity;
                import jakarta.persistence.Table;
                @Entity
                @Table(name = "patient")
                public class Patient { private Long id; }
                """);

        // ---- action: index ONCE through the REAL coordinator + served snapshot/manifest ----
        manifest = new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(),
                List.of(new JavaSourceRetrievalPlugin(), new JpaHibernateRetrievalPlugin(),
                        new SqlSchemaRetrievalPlugin()))
                .index(projectRoot);
        snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    @Test
    void decidedEntitiesCarryExactFileScopeBandConfidenceAndDecisionId() {
        // jakarta → jpa-jakarta / INFERRED at its own file-scope id (SC-001, quickstart §2).
        Artifact jakarta = entity("jpa.entity:com.acme.JakEntity");
        assertThat(jakarta.fields()).containsEntry("versionBand", "jpa-jakarta");
        assertThat(jakarta.fields()).containsEntry("versionConfidence", "INFERRED");
        assertThat(jakarta.fields()).containsEntry("frameworkDecisionId",
                DID_PREFIX + "file:jak/src/main/java/com/acme/JakEntity.java");

        // javax → jpa-javax / INFERRED (US1 AS-2).
        Artifact javax = entity("jpa.entity:com.acme.JavEntity");
        assertThat(javax.fields()).containsEntry("versionBand", "jpa-javax");
        assertThat(javax.fields()).containsEntry("versionConfidence", "INFERRED");
        assertThat(javax.fields()).containsEntry("frameworkDecisionId",
                DID_PREFIX + "file:jav/src/main/java/com/acme/JavEntity.java");
    }

    @Test
    void unknownEntityCarriesSentinelBandAndFileScopeDecisionId() {
        // No decisive namespace evidence → jpa-unknown / HEURISTIC, file-scope id present (SC-005).
        Artifact unknown = entity("jpa.entity:com.acme.Unk");
        assertThat(unknown.fields()).containsEntry("versionBand", "jpa-unknown");
        assertThat(unknown.fields()).containsEntry("versionConfidence", "HEURISTIC");
        assertThat(unknown.fields()).containsEntry("frameworkDecisionId",
                DID_PREFIX + "file:unk/src/main/resources/com/acme/Unk.hbm.xml");
    }

    @Test
    void crossIdCollisionCollapsesToOneStableConflictSurvivorAtMinRelpath() {
        // The two same-id occurrences collapse at dedup; the survivor id is UNCHANGED (no version suffix),
        // rewritten to jpa-conflict / HEURISTIC, repointed to the path-scope conflict id at min(relpath).
        Artifact survivor = entity("jpa.entity:com.acme.Patient");
        assertThat(survivor.id()).isEqualTo("jpa.entity:com.acme.Patient");
        assertThat(survivor.fields()).containsEntry("versionBand", "jpa-conflict");
        assertThat(survivor.fields()).containsEntry("versionConfidence", "HEURISTIC");
        assertThat(survivor.fields()).containsEntry("frameworkDecisionId",
                DID_PREFIX + "path:moduleA/src/main/java/com/acme/Patient.java");

        // The path-scope conflict record lists both candidate bands SORTED.
        FrameworkSelection conflict = manifest.frameworkSelections()
                .get(DID_PREFIX + "path:moduleA/src/main/java/com/acme/Patient.java");
        assertThat(conflict).isNotNull();
        assertThat(conflict.candidateBands()).containsExactly("jpa-jakarta", "jpa-javax");

        // BOTH original file-scope decisions survive intact in the persisted manifest store (FR-012).
        Map<String, FrameworkSelection> selections = manifest.frameworkSelections();
        assertThat(selections.get(DID_PREFIX + "file:moduleA/src/main/java/com/acme/Patient.java").versionBand())
                .isEqualTo("jpa-javax");
        assertThat(selections.get(DID_PREFIX + "file:moduleB/src/main/java/com/acme/Patient.java").versionBand())
                .isEqualTo("jpa-jakarta");
    }

    @Test
    void dbTableReachedViaTheConflictedEntityCarriesNoneOfTheThreeVersionFields() {
        // FR-009 under the CONFLICT path (not just the happy path): the patient db.table materialized
        // from the jpa-conflict survivor entity must still carry NONE of the three version fields — a band
        // on a table would be fabricated and producer-order-dependent.
        List<Artifact> patientTables = new java.util.ArrayList<>();
        snapshot.artifacts().forEach(a -> {
            if ("db.table".equals(a.kind()) && a.id().contains("PATIENT")) {
                patientTables.add(a);
            }
        });
        assertThat(patientTables).as("a db.table materialized for the conflicted entity").isNotEmpty();
        assertThat(patientTables).allSatisfy(table -> {
            assertThat(table.fields()).doesNotContainKey("versionBand");
            assertThat(table.fields()).doesNotContainKey("versionConfidence");
            assertThat(table.fields()).doesNotContainKey("frameworkDecisionId");
        });
    }

    @Test
    void allThreeDiagnosticCountsAreExactlyOne() {
        // Exactly one of each version diagnostic across the whole index (RC-006 bounded sampling, count==1).
        assertThat(diagnosticCount("jpa-hibernate.framework_version_unknown")).isEqualTo(1);
        assertThat(diagnosticCount("jpa-hibernate.framework_version_ambiguous")).isEqualTo(1);
        assertThat(diagnosticCount("jpa-hibernate.framework_version_conflict")).isEqualTo(1);
    }

    @Test
    void conflictDiagnosticNamesBothBandsAndBothModulePaths() {
        String message = manifest.diagnostics().stream()
                .filter(d -> "jpa-hibernate.framework_version_conflict".equals(d.code()))
                .map(d -> d.message())
                .findFirst().orElseThrow();
        assertThat(message).contains("jpa-javax").contains("jpa-jakarta")
                .contains("moduleA/src/main/java/com/acme/Patient.java")
                .contains("moduleB/src/main/java/com/acme/Patient.java");
    }

    @Test
    void singleOccurrenceMapsToLinkCopiesEntityFileScopeDecisionIdByteForByte() {
        // SC-004: for a single-occurrence entity the maps_to link's frameworkDecisionId is byte-identical
        // to the stamped entity artifact's file-scope id (copied verbatim, no second resolution).
        Artifact jakarta = entity("jpa.entity:com.acme.JakEntity");
        Link link = mapsTo("jpa.entity:com.acme.JakEntity");
        assertThat(link.fields().get("frameworkDecisionId"))
                .isEqualTo(jakarta.fields().get("frameworkDecisionId"))
                .isEqualTo(DID_PREFIX + "file:jak/src/main/java/com/acme/JakEntity.java");
    }

    @Test
    void unknownBandEntityMapsToLinkCarriesTheFileScopeUnknownDecisionIdVerbatim() {
        // US4 × unknown: even when the band is the jpa-unknown sentinel, the maps_to link copies the
        // entity's file-scope frameworkDecisionId verbatim (it never references the band itself).
        Artifact unknown = entity("jpa.entity:com.acme.Unk");
        Link link = mapsTo("jpa.entity:com.acme.Unk");
        assertThat(link.fields().get("frameworkDecisionId"))
                .isEqualTo(unknown.fields().get("frameworkDecisionId"))
                .isEqualTo(DID_PREFIX + "file:unk/src/main/resources/com/acme/Unk.hbm.xml");
    }

    private Artifact entity(String id) {
        List<Artifact> matches = new java.util.ArrayList<>();
        snapshot.artifacts().forEach(a -> {
            if (id.equals(a.id())) {
                matches.add(a);
            }
        });
        assertThat(matches).as("exactly one artifact for " + id).hasSize(1);
        return matches.get(0);
    }

    private Link mapsTo(String sourceId) {
        for (Link link : snapshot.linksUnboundedScan()) {
            if ("maps_to".equals(link.type()) && sourceId.equals(link.sourceId())) {
                return link;
            }
        }
        throw new IllegalStateException("no maps_to link from " + sourceId);
    }

    private long diagnosticCount(String code) {
        return manifest.diagnostics().stream().filter(d -> code.equals(d.code())).count();
    }

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
