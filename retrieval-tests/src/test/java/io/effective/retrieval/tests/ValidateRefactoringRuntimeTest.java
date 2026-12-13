package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.validate.ChangeType;
import io.effective.retrieval.core.runtime.validate.Finding;
import io.effective.retrieval.core.runtime.validate.Severity;
import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import io.effective.retrieval.core.runtime.validate.ValidateRefactoringReadModel;
import io.effective.retrieval.core.runtime.validate.ValidationResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Feature 151 T044 (SC-001..SC-008) — assume-gated corpus probe over a REAL openmrs-core index (mirrors
 * {@code OpenMrsWebXmlProbeTest}). SKIPPED unless {@code er.openmrs.root} (default
 * {@code /home/maks/projects/openmrs-core}) exists AND has been indexed. Once gated in, the §7 finding
 * counts/severities are HARD assertions (only the two ENVIRONMENT gates may skip). Aggregate-only evidence:
 * exact counts + ids; no corpus source is copied.
 */
class ValidateRefactoringRuntimeTest {

    private static final String TABLE_WITH_CHANGESETS = "db.table:catalog=@missing;schema=@missing;table=u:ALLERGY";

    private GraphSnapshot loadSnapshot() {
        Path root = Path.of(System.getProperty("er.openmrs.root", "/home/maks/projects/openmrs-core"));
        assumeTrue(Files.isDirectory(root), "OpenMRS source not present — skipping (manual corpus probe)");
        assumeTrue(Files.exists(IndexingCoordinator.graphSnapshotPath(root)),
                "OpenMRS not indexed — run `index` first; skipping");
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
    }

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    private List<Finding> findings(GraphSnapshot g, String id, ChangeType change, String domain) {
        return readModel.validate(g, id, change, null, null, null, true).findings().stream()
                .filter(f -> f.domain().equals(domain)).toList();
    }

    @Test
    void conceptServiceImplRenameYieldsTwoReviewInjectionFindingsViaBeanHop() {
        GraphSnapshot g = loadSnapshot();
        List<Finding> injection = findings(g, "java.class:org.openmrs.api.impl.ConceptServiceImpl",
                ChangeType.RENAME, Domains.SPRING_INJECTION);
        assertThat(injection).hasSize(2);
        assertThat(injection).extracting(Finding::dependentId)
                .containsExactly("spring.bean:allergyProperties", "spring.bean:serviceContext");
        assertThat(injection).allSatisfy(f -> {
            assertThat(f.severity()).isEqualTo(Severity.REVIEW);
            assertThat(f.confidence()).isEqualTo("EXACT");
            assertThat(f.via()).containsExactly("configured_as:spring.bean:conceptService");
        });
    }

    @Test
    void conceptServiceImplDeleteYieldsTwoBreakingInjectionFindings() {
        GraphSnapshot g = loadSnapshot();
        List<Finding> injection = findings(g, "java.class:org.openmrs.api.impl.ConceptServiceImpl",
                ChangeType.DELETE, Domains.SPRING_INJECTION);
        assertThat(injection).hasSize(2);
        assertThat(injection).allSatisfy(f -> assertThat(f.severity()).isEqualTo(Severity.BREAKING));
    }

    @Test
    void adminServiceDeleteYieldsThreeBreakingInjectionFindings() {
        GraphSnapshot g = loadSnapshot();
        List<Finding> injection = findings(g, "spring.bean:adminService", ChangeType.DELETE,
                Domains.SPRING_INJECTION);
        assertThat(injection).hasSize(3);
        assertThat(injection).extracting(Finding::dependentId).containsExactly(
                "spring.bean:allergyProperties", "spring.bean:openmrsEventListeners", "spring.bean:serviceContext");
        assertThat(injection).allSatisfy(f -> assertThat(f.severity()).isEqualTo(Severity.BREAKING));
    }

    @Test
    void dispatcherServletDeleteYieldsOneBreakingWebServletFinding() {
        GraphSnapshot g = loadSnapshot();
        List<Finding> web = findings(g, "java.class:org.openmrs.web.DispatcherServlet", ChangeType.DELETE,
                Domains.WEB_SERVLET);
        assertThat(web).hasSize(1);
        assertThat(web.get(0).severity()).isEqualTo(Severity.BREAKING);
        assertThat(web.get(0).confidence()).isEqualTo("EXACT");
        assertThat(web.get(0).dependentId())
                .isEqualTo("web.servlet:webapp/src/main/webapp/WEB-INF/web.xml#openmrs");
        assertThat(web.get(0).evidence()).isNotNull();
    }

    @Test
    void contextGetConceptServiceSignatureChangeBoundsTheFourHundredThirtyThreeCallers() {
        GraphSnapshot g = loadSnapshot();
        ValidationResult result = readModel.validate(g,
                "java.method:org.openmrs.api.context.Context#getConceptService()", ChangeType.SIGNATURE_CHANGE,
                null, null, null, true);
        List<Finding> callers = result.findings().stream()
                .filter(f -> f.domain().equals(Domains.JAVA_CALLER)).toList();
        assertThat(callers).hasSize(ValidateRefactoringReadModel.MAX_FINDINGS_PER_DOMAIN);
        assertThat(result.findingsTruncated()).isTrue();
        assertThat(result.omittedCount()).isEqualTo(433 - 50);
        assertThat(result.followupHandle()).isNotNull();
        assertThat(callers).allSatisfy(f -> {
            assertThat(f.severity()).isEqualTo(Severity.REVIEW);
            assertThat(f.confidence()).isIn("INFERRED", "HEURISTIC");
        });
    }

    @Test
    void patientRenameYieldsMapsToReviewFinding() {
        GraphSnapshot g = loadSnapshot();
        List<Finding> mapping = findings(g, "jpa.entity:org.openmrs.Patient", ChangeType.RENAME,
                Domains.JPA_MAPPING);
        assertThat(mapping).hasSize(1);
        assertThat(mapping.get(0).severity()).isEqualTo(Severity.REVIEW);
        assertThat(mapping.get(0).confidence()).isEqualTo("EXACT");
        assertThat(mapping.get(0).dependentId())
                .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:PATIENT");
    }

    @Test
    void changesetBackedTableDeleteYieldsBreakingLiquibaseFindings() {
        GraphSnapshot g = loadSnapshot();
        assumeTrue(g.exists(TABLE_WITH_CHANGESETS), "ALLERGY table absent — skipping");
        List<Finding> liquibase = findings(g, TABLE_WITH_CHANGESETS, ChangeType.DELETE, Domains.LIQUIBASE);
        assertThat(liquibase).hasSize(8);
        assertThat(liquibase).allSatisfy(f -> {
            assertThat(f.severity()).isEqualTo(Severity.BREAKING);
            assertThat(f.confidence()).isEqualTo("EXACT");
        });
    }

    @Test
    void allergiesAddOverloadSignatureChangeYieldsBreakingCollision() {
        GraphSnapshot g = loadSnapshot();
        assumeTrue(g.exists("java.method:org.openmrs.Allergies#add(Allergy)"), "Allergies#add absent — skip");
        ValidationResult result = readModel.validate(g, "java.method:org.openmrs.Allergies#add(Allergy)",
                ChangeType.SIGNATURE_CHANGE, null, "add(int,Allergy)", null, true);
        List<Finding> collision = result.findings().stream()
                .filter(f -> f.domain().equals(Domains.COLLISION)).toList();
        assertThat(collision).hasSize(1);
        assertThat(collision.get(0).severity()).isEqualTo(Severity.BREAKING);
        assertThat(collision.get(0).dependentId())
                .isEqualTo("java.method:org.openmrs.Allergies#add(int,Allergy)");
        assertThat(collision.get(0).note()).contains("overloadCollision");
    }
}
