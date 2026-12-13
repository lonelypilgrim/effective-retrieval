package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 124: hbm inheritance elements (joined/subclass/union) + package-qualified FQN ids + extends field.
 * Exact assertions on ids, qualifiedNames, tables, evidence lines, diagnostic codes, and the auto maps_to.
 */
class HibernateMappingInheritanceTest {
    @TempDir
    Path tempDir;

    // T004 — joined-subclass under a package mapping: FQN id, simple name, table, extends, evidence line.
    @Test
    void joinedSubclassUnderPackageResolvesFqnTableAndExtends() throws Exception {
        write("Patient.hbm.xml", """
                <hibernate-mapping package="org.openmrs">
                  <class name="Person" table="person">
                    <joined-subclass name="Patient" table="patient" extends="Person"/>
                  </class>
                </hibernate-mapping>
                """);

        List<Artifact> artifacts = extract();

        Artifact patient = byId(artifacts, "jpa.entity:org.openmrs.Patient");
        assertThat(patient.kind()).isEqualTo("jpa.entity");
        assertThat(patient.name()).isEqualTo("Patient");
        assertThat(patient.qualifiedName()).isEqualTo("org.openmrs.Patient");
        assertThat(patient.fields()).containsEntry("table", "patient").containsEntry("extends", "org.openmrs.Person");
        assertThat(patient.evidence()).singleElement().satisfies(e -> {
            assertThat(e.lineStart()).isEqualTo(3);
            assertThat(e.lineEnd()).isEqualTo(3);
            assertThat(e.snippet()).isEqualTo("org.openmrs.Patient");
            assertThat(e.reason()).isEqualTo("Hibernate joined-subclass mapping");
            assertThat(e.confidence()).isEqualTo(Confidence.EXACT);
        });
        // The parent <class> still extracts (FQN-resolved), spanning its full element range.
        Artifact person = byId(artifacts, "jpa.entity:org.openmrs.Person");
        assertThat(person.fields()).containsEntry("table", "person");
        assertThat(person.evidence().getFirst().lineStart()).isEqualTo(2);
        assertThat(person.evidence().getFirst().lineEnd()).isEqualTo(4);
    }

    // T004 — union-subclass carries its own table.
    @Test
    void unionSubclassCarriesItsOwnTable() throws Exception {
        write("Pay.hbm.xml", """
                <hibernate-mapping package="org.openmrs">
                  <class name="Payment" table="payment">
                    <union-subclass name="CardPayment" table="card_payment"/>
                  </class>
                </hibernate-mapping>
                """);

        Artifact card = byId(extract(), "jpa.entity:org.openmrs.CardPayment");
        assertThat(card.qualifiedName()).isEqualTo("org.openmrs.CardPayment");
        assertThat(card.fields()).containsEntry("table", "card_payment");
    }

    // T007 — a plain <class> under a package mapping resolves to FQN (the high-blast-radius FR-002(b) case).
    @Test
    void classUnderPackageResolvesToFqnId() throws Exception {
        write("Concept.hbm.xml", """
                <hibernate-mapping package="org.openmrs">
                  <class name="Concept" table="concept"/>
                </hibernate-mapping>
                """);

        Artifact concept = byId(extract(), "jpa.entity:org.openmrs.Concept");
        assertThat(concept.name()).isEqualTo("Concept");
        assertThat(concept.qualifiedName()).isEqualTo("org.openmrs.Concept");
        assertThat(concept.fields()).containsEntry("table", "concept");
    }

    // T007 — a name that is already dotted is NOT re-prefixed by the package.
    @Test
    void dottedNameIsNotDoublePrefixed() throws Exception {
        write("Cn.hbm.xml", """
                <hibernate-mapping package="org.openmrs">
                  <joined-subclass name="org.openmrs.ConceptNumeric" table="concept_numeric" extends="org.openmrs.Concept"/>
                </hibernate-mapping>
                """);

        Artifact cn = byId(extract(), "jpa.entity:org.openmrs.ConceptNumeric");
        assertThat(cn.qualifiedName()).isEqualTo("org.openmrs.ConceptNumeric");
        assertThat(cn.fields()).containsEntry("extends", "org.openmrs.Concept");
    }

    // T007 — bare name with a blank package stays unqualified and emits the reduced-precision diagnostic.
    @Test
    void bareNameWithBlankPackageStaysUnqualifiedWithDiagnostic() throws Exception {
        write("Legacy.hbm.xml", """
                <hibernate-mapping package="  ">
                  <class name="LegacyThing" table="legacy"/>
                </hibernate-mapping>
                """);

        var result = new HibernateMappingArtifactExtractor().extractWithDiagnostics(tempDir);
        assertThat(byId(result.artifacts(), "jpa.entity:LegacyThing").qualifiedName()).isEqualTo("LegacyThing");
        assertThat(codes(result.diagnostics())).contains(JpaExtractionDiagnosticCodes.ENTITY_NAME_UNQUALIFIED);
    }

    // T009 — single-table <subclass> inherits the nearest enclosing table, transitively through nesting.
    @Test
    void subclassInheritsEnclosingTableTransitively() throws Exception {
        write("Animal.hbm.xml", """
                <hibernate-mapping package="org.zoo">
                  <class name="Animal" table="animal">
                    <subclass name="Dog">
                      <subclass name="Puppy"/>
                    </subclass>
                  </class>
                </hibernate-mapping>
                """);

        List<Artifact> artifacts = extract();
        assertThat(byId(artifacts, "jpa.entity:org.zoo.Dog").fields()).containsEntry("table", "animal");
        // Puppy (subclass-in-subclass) inherits the same table transitively from <class Animal>.
        assertThat(byId(artifacts, "jpa.entity:org.zoo.Puppy").fields()).containsEntry("table", "animal");
    }

    // T009 — multi-line nested subclass: evidence lineStart is the subclass's OWN line (guards the
    // real-localName-into-startLine fix, not a parent <class> line).
    @Test
    void nestedSubclassEvidencePointsToItsOwnLine() throws Exception {
        write("Multi.hbm.xml", """
                <hibernate-mapping package="org.zoo">
                  <class
                      name="Animal"
                      table="animal">
                    <subclass
                        name="Cat"/>
                  </class>
                </hibernate-mapping>
                """);

        assertThat(byId(extract(), "jpa.entity:org.zoo.Cat").evidence().getFirst().lineStart()).isEqualTo(5);
    }

    // T009 — a subclass with no resolvable enclosing table is still emitted, without a table, with a diagnostic.
    @Test
    void tablelessSubclassIsEmittedWithoutTablePlusDiagnostic() throws Exception {
        write("Orphan.hbm.xml", """
                <hibernate-mapping package="org.zoo">
                  <subclass name="Orphan"/>
                </hibernate-mapping>
                """);

        var result = new HibernateMappingArtifactExtractor().extractWithDiagnostics(tempDir);
        Artifact orphan = byId(result.artifacts(), "jpa.entity:org.zoo.Orphan");
        assertThat(orphan.fields()).doesNotContainKey("table").doesNotContainKey("tableId");
        assertThat(codes(result.diagnostics())).contains(JpaExtractionDiagnosticCodes.SUBCLASS_TABLE_UNRESOLVED);
    }

    // T010 / C1 — a joined-subclass missing its required table is labeled with its own element kind.
    @Test
    void joinedSubclassMissingTableReportsItsElementKind() throws Exception {
        write("Bad.hbm.xml", """
                <hibernate-mapping package="org.zoo">
                  <class name="Base" table="base">
                    <joined-subclass name="NoTable"/>
                  </class>
                </hibernate-mapping>
                """);

        Diagnostic missing = new HibernateMappingArtifactExtractor().extractWithDiagnostics(tempDir)
                .diagnostics().stream()
                .filter(d -> JpaExtractionDiagnosticCodes.XML_MISSING_REQUIRED_ATTRIBUTE.equals(d.code()))
                .findFirst().orElseThrow();
        assertThat(missing.details()).containsEntry("element", "joined-subclass");
    }

    // T011 — extends variants: bare+package prefixed; absent leaves the field unset.
    @Test
    void extendsFieldResolvesWithPackageAndIsUnsetWhenAbsent() throws Exception {
        write("Ext.hbm.xml", """
                <hibernate-mapping package="org.openmrs">
                  <class name="Person" table="person"/>
                  <joined-subclass name="Patient" table="patient" extends="Person"/>
                </hibernate-mapping>
                """);

        List<Artifact> artifacts = extract();
        assertThat(byId(artifacts, "jpa.entity:org.openmrs.Patient").fields())
                .containsEntry("extends", "org.openmrs.Person");
        assertThat(byId(artifacts, "jpa.entity:org.openmrs.Person").fields()).doesNotContainKey("extends");
    }

    // T013 — end-to-end auto maps_to: the inheritance entity links to its db.table (row-018 reachability).
    @Test
    void joinedSubclassEntityAutoLinksToItsTable() throws Exception {
        write("Patient.hbm.xml", """
                <hibernate-mapping package="org.openmrs">
                  <class name="Person" table="person">
                    <joined-subclass name="Patient" table="patient" extends="Person"/>
                  </class>
                </hibernate-mapping>
                """);

        List<Artifact> artifacts = extract();
        String expectedTableId = ArtifactIds.databaseTable(
                DatabaseTableIdentity.qualified(null, null, "patient", "hibernate.xml"));
        List<Link> links = new JpaEntityExtractor().links(artifacts);
        assertThat(links)
                .filteredOn(l -> "jpa.entity:org.openmrs.Patient".equals(l.sourceId()))
                .singleElement()
                .satisfies(l -> {
                    assertThat(l.type()).isEqualTo("maps_to");
                    assertThat(l.targetId()).isEqualTo(expectedTableId);
                });
    }

    // T014 — a namespace-prefixed root still captures the package (localName strips the prefix).
    @Test
    void namespacedRootStillCapturesPackage() throws Exception {
        write("Ns.hbm.xml", """
                <hbm:hibernate-mapping xmlns:hbm="urn:nhibernate-mapping" package="org.openmrs">
                  <hbm:class name="Visit" table="visit"/>
                </hbm:hibernate-mapping>
                """);

        assertThat(extract()).extracting(Artifact::id).contains("jpa.entity:org.openmrs.Visit");
    }

    // T014 — a class with no name (e.g. dynamic/entity-name mapping) does not crash; it is diagnosed.
    @Test
    void classWithoutNameDoesNotCrash() throws Exception {
        write("Dyn.hbm.xml", """
                <hibernate-mapping package="org.openmrs">
                  <class entity-name="Dynamic" table="dynamic"/>
                </hibernate-mapping>
                """);

        var result = new HibernateMappingArtifactExtractor().extractWithDiagnostics(tempDir);
        assertThat(result.artifacts()).noneMatch(a -> "jpa.entity".equals(a.kind()));
        assertThat(codes(result.diagnostics()))
                .contains(JpaExtractionDiagnosticCodes.XML_MISSING_REQUIRED_ATTRIBUTE);
    }

    // T011 — an explicit blank extends="" is treated like absent (distinct from the absent branch).
    @Test
    void blankExtendsLeavesFieldUnset() throws Exception {
        write("Blank.hbm.xml", """
                <hibernate-mapping package="org.openmrs">
                  <class name="Thing" table="thing" extends=""/>
                </hibernate-mapping>
                """);

        assertThat(byId(extract(), "jpa.entity:org.openmrs.Thing").fields()).doesNotContainKey("extends");
    }

    // Per-kind evidence reason matrix: a union-subclass is labeled with its own kind and line.
    @Test
    void unionSubclassEvidenceReasonAndLine() throws Exception {
        write("Pay2.hbm.xml", """
                <hibernate-mapping package="org.openmrs">
                  <class name="Payment" table="payment">
                    <union-subclass name="CardPayment" table="card_payment"/>
                  </class>
                </hibernate-mapping>
                """);

        assertThat(byId(extract(), "jpa.entity:org.openmrs.CardPayment").evidence().getFirst()).satisfies(e -> {
            assertThat(e.lineStart()).isEqualTo(3);
            assertThat(e.reason()).isEqualTo("Hibernate union-subclass mapping");
        });
    }

    // The reduced-precision diagnostic is anchored to the entity's element line (bare name, no package).
    @Test
    void reducedPrecisionDiagnosticIsLineAnchored() throws Exception {
        write("Legacy2.hbm.xml", """
                <hibernate-mapping>
                  <class name="LegacyThing" table="legacy"/>
                </hibernate-mapping>
                """);

        Diagnostic d = new HibernateMappingArtifactExtractor().extractWithDiagnostics(tempDir)
                .diagnostics().stream()
                .filter(x -> JpaExtractionDiagnosticCodes.ENTITY_NAME_UNQUALIFIED.equals(x.code()))
                .findFirst().orElseThrow();
        assertThat(d.details()).containsEntry("lineStart", 2);
        assertThat(d.evidence().getFirst().lineStart()).isEqualTo(2);
    }

    // Interaction: a missing required table short-circuits before the unqualified-name diagnostic.
    @Test
    void missingTableTakesPrecedenceOverUnqualifiedNameDiagnostic() throws Exception {
        write("BadBare.hbm.xml", """
                <hibernate-mapping>
                  <class name="Nameless"/>
                </hibernate-mapping>
                """);

        var result = new HibernateMappingArtifactExtractor().extractWithDiagnostics(tempDir);
        assertThat(codes(result.diagnostics()))
                .contains(JpaExtractionDiagnosticCodes.XML_MISSING_REQUIRED_ATTRIBUTE)
                .doesNotContain(JpaExtractionDiagnosticCodes.ENTITY_NAME_UNQUALIFIED);
        assertThat(result.artifacts()).noneMatch(a -> "jpa.entity".equals(a.kind()));
    }

    private List<Artifact> extract() {
        return new HibernateMappingArtifactExtractor().extract(tempDir);
    }

    private void write(String name, String content) throws Exception {
        Path file = tempDir.resolve("src/main/resources/" + name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static Artifact byId(List<Artifact> artifacts, String id) {
        return artifacts.stream().filter(a -> id.equals(a.id())).findFirst()
                .orElseThrow(() -> new AssertionError("no artifact " + id + " in " + artifacts.stream()
                        .map(Artifact::id).toList()));
    }

    private static List<String> codes(List<Diagnostic> diagnostics) {
        return diagnostics.stream().map(Diagnostic::code).toList();
    }
}
