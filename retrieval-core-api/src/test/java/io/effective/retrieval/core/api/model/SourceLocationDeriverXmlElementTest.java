package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 127 (T017): XML-backed artifacts whose extractor emits an element range yield
 * {@link RangePrecision#ARTIFACT_RANGE} from the deriver — not merely {@code FILE_ONLY}. Covers
 * the contract that precise range identification is extractor-capability-driven (generic, not
 * corpus-specific). Also covers a Hibernate {@code .hbm.xml} / Spring bean scenario as the spec
 * describes (edge case in spec.md).
 */
class SourceLocationDeriverXmlElementTest {

    @Test
    void hibernateMappingElementWithRangeYieldsArtifactRange() {
        // arrange: a Hibernate .hbm.xml artifact whose extractor emitted an element range
        Evidence ev = new Evidence("hibernate-extractor", "src/main/resources/Patient.hbm.xml",
                18, 58, "snippet", "Hibernate mapping element", Confidence.EXACT);
        Artifact artifact = new Artifact("jpa.entity:com.example.Patient", "jpa.entity", "domain",
                "Patient", "com.example.Patient", "summary", "Patient entity",
                "src/main/resources/Patient.hbm.xml", Map.of(),
                "hibernate-extractor", "gen-1", List.of(ev));

        // act
        SourceLocation loc = SourceLocationDeriver.derive(artifact);

        // assert: ARTIFACT_RANGE — extractor emitted a real range (not just FILE_ONLY)
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.ARTIFACT_RANGE);
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.PRIMARY_EVIDENCE);
        assertThat(loc.path()).isEqualTo("src/main/resources/Patient.hbm.xml");
        assertThat(loc.startLine()).isEqualTo(18);
        assertThat(loc.endLine()).isEqualTo(58);
    }

    @Test
    void springBeanElementWithRangeYieldsArtifactRange() {
        // arrange: a Spring bean element whose extractor emitted an element range
        Evidence ev = new Evidence("spring-extractor", "src/main/resources/applicationContext.xml",
                42, 55, "snippet", "Spring bean definition", Confidence.EXACT);
        Artifact artifact = new Artifact("spring.bean:orderServiceBean", "spring.bean", "api",
                "orderServiceBean", "orderServiceBean", "summary", "Spring bean",
                "src/main/resources/applicationContext.xml", Map.of(),
                "spring-extractor", "gen-1", List.of(ev));

        // act
        SourceLocation loc = SourceLocationDeriver.derive(artifact);

        // assert
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.ARTIFACT_RANGE);
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.PRIMARY_EVIDENCE);
        assertThat(loc.startLine()).isEqualTo(42);
        assertThat(loc.endLine()).isEqualTo(55);
    }

    @Test
    void xmlArtifactWithPathOnlyAndNoLinesYieldsFileOnly() {
        // arrange: extractor emits only a path (no lines) — yields FILE_ONLY, not ARTIFACT_RANGE
        Evidence ev = new Evidence("xml-extractor", "config/beans.xml", null, null,
                "snippet", "XML configuration file", Confidence.HEURISTIC);
        Artifact artifact = new Artifact("spring.bean:genericBean", "spring.bean", "root",
                "genericBean", "genericBean", "summary", "Spring bean",
                "config/beans.xml", Map.of(),
                "xml-extractor", "gen-1", List.of(ev));

        // act
        SourceLocation loc = SourceLocationDeriver.derive(artifact);

        // assert: FILE_ONLY — extractor did NOT emit a range (generic, not corpus-specific behavior)
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.FILE_ONLY);
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.PRIMARY_EVIDENCE);
        assertThat(loc.path()).isEqualTo("config/beans.xml");
        assertThat(loc.startLine()).isNull();
        assertThat(loc.endLine()).isNull();
    }

    @Test
    void liquidbaseChangesetWithSingleLineYieldsDeclarationLine() {
        // arrange: a Liquibase changeset whose extractor emits a single line (declaration line)
        Evidence ev = new Evidence("liquibase-extractor",
                "src/main/resources/db/changelog-1.0.xml", 25, 25,
                "snippet", "Liquibase changeset declaration", Confidence.EXACT);
        Artifact artifact = new Artifact("liquibase.changeset:db/create_patient_table",
                "liquibase.changeset", "root",
                "create_patient_table", "db/create_patient_table", "summary", "changeset",
                "src/main/resources/db/changelog-1.0.xml", Map.of(),
                "liquibase-extractor", "gen-1", List.of(ev));

        // act
        SourceLocation loc = SourceLocationDeriver.derive(artifact);

        // assert: DECLARATION_LINE
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.DECLARATION_LINE);
        assertThat(loc.startLine()).isEqualTo(25);
        assertThat(loc.endLine()).isEqualTo(25);
    }
}
