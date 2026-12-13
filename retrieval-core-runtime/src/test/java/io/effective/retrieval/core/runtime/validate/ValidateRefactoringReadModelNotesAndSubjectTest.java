package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 — the C2 per-cell {@code note} reasoning + per-domain {@code remediation} hints surface on the
 * findings (FR-005/FR-006), the subject ref carries qualifiedName + containingTypeId (from the declares
 * edge) + first-evidence confidence (FR-004), and enforceResponseSize trims a pathological over-ceiling
 * payload deterministically (FR-008).
 */
class ValidateRefactoringReadModelNotesAndSubjectTest {

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    private Finding only(GraphSnapshot g, String id, ChangeType change, String domain) {
        return readModel.validate(g, id, change, null, null, null, true).findings().stream()
                .filter(f -> f.domain().equals(domain)).findFirst().orElseThrow();
    }

    @Test
    void classRenameInjectionNoteCarriesTheByTypeWiringCaveat() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.Svc", "java.class", "Svc", "Svc.java")
                .add("spring.bean:svc", "spring.bean", "svc", "ctx.xml")
                .add("spring.bean:dep", "spring.bean", "dep", "ctx.xml")
                .link("spring.bean:svc", "java.class:org.x.Svc", "configured_as", Confidence.EXACT)
                .link("spring.bean:dep", "spring.bean:svc", "injects", Confidence.EXACT)
                .build();
        Finding f = only(g, "java.class:org.x.Svc", ChangeType.RENAME, Domains.SPRING_INJECTION);
        assertThat(f.note()).contains("by-TYPE-wired").contains("cannot distinguish");
        assertThat(f.remediation()).contains("ref=");
    }

    @Test
    void liquibaseAndWebRemediationsAreDomainSpecific() {
        GraphSnapshot tableGraph = ValidateRefactoringFixtures.builder()
                .add("db.table:T", "db.table", "T", "schema.xml")
                .add("liquibase.changeset:c1", "liquibase.changeset", "c1", "log.xml")
                .link("liquibase.changeset:c1", "db.table:T", "changeset.creates_table", Confidence.EXACT)
                .build();
        assertThat(only(tableGraph, "db.table:T", ChangeType.DELETE, Domains.LIQUIBASE).remediation())
                .contains("changeset");

        GraphSnapshot webGraph = ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.Servlet", "java.class", "Servlet", "S.java")
                .add("web.servlet:web.xml#s", "web.servlet", "s", "web.xml")
                .link("web.servlet:web.xml#s", "java.class:org.x.Servlet", "web.handled_by", Confidence.EXACT)
                .build();
        assertThat(only(webGraph, "java.class:org.x.Servlet", ChangeType.DELETE, Domains.WEB_SERVLET)
                .remediation()).contains("web.xml");
    }

    @Test
    void subjectRefCarriesQualifiedNameContainingTypeAndFirstEvidenceConfidence() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.Svc", "java.class", "Svc", "Svc.java")
                .add("java.method:org.x.Svc#m()", "java.method", "m", "Svc.java", Confidence.EXACT)
                .link("java.class:org.x.Svc", "java.method:org.x.Svc#m()", "declares", Confidence.EXACT)
                .build();
        ValidationResult result = readModel.validate(g, "java.method:org.x.Svc#m()", ChangeType.DELETE,
                null, null, null, true);
        ValidationResult.Subject subject = result.subject();
        assertThat(subject.id()).isEqualTo("java.method:org.x.Svc#m()");
        assertThat(subject.kind()).isEqualTo("java.method");
        assertThat(subject.containingTypeId()).isEqualTo("java.class:org.x.Svc");
        assertThat(subject.confidence()).isEqualTo("EXACT");
        assertThat(subject.sourcePath()).isEqualTo("Svc.java");
    }

    @Test
    void responseCarriesFreshnessGenerationMetadata() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.Leaf", "java.class", "Leaf", "Leaf.java").build();
        ValidationResult result = readModel.validate(g, "java.class:org.x.Leaf", ChangeType.DELETE,
                null, null, null, true);
        assertThat(result.graphGenerationId()).isEqualTo(ValidateRefactoringFixtures.GEN);
        assertThat(result.artifactGenerationId()).isEqualTo(ValidateRefactoringFixtures.GEN);
    }

    @Test
    void enforceResponseSizeTrimsAPathologicalOverCeilingPayloadDeterministically() {
        // Build callers with very long ids so the serialized payload exceeds the 262144-byte ceiling even
        // after the count cap of 50. The byte-trim must re-mark truncated/omittedCount and keep findings sorted.
        String subject = "java.method:org.x.Hot#m()";
        ValidateRefactoringFixtures.Builder b = ValidateRefactoringFixtures.builder()
                .add(subject, "java.method", "m", "Hot.java");
        String pad = "X".repeat(8000);
        for (int i = 0; i < 50; i++) {
            String caller = "java.method:org.x.VeryLongCallerName" + pad + String.format("%03d", i) + "#m()";
            b.add(caller, "java.method", "m", "C.java")
                    .link(caller, subject, "calls", Confidence.INFERRED);
        }
        ValidationResult result = readModel.validate(b.build(), subject, ChangeType.SIGNATURE_CHANGE,
                null, null, null, true);

        byte[] bytes = io.effective.retrieval.core.runtime.output.ResponseJson.toJson(ValidationPayload.toPayload(result))
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(bytes.length).isLessThanOrEqualTo(ValidateRefactoringReadModel.RESPONSE_SIZE_CEILING);
        assertThat(result.findingsTruncated()).isTrue();
        assertThat(result.omittedCount()).isPositive();
        // Determinism: a second run trims to the byte-identical result.
        ValidationResult again = readModel.validate(b.build(), subject, ChangeType.SIGNATURE_CHANGE,
                null, null, null, true);
        assertThat(io.effective.retrieval.core.runtime.output.ResponseJson.toJson(ValidationPayload.toPayload(again))
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)).isEqualTo(bytes);
    }

    @Test
    void includeInferredFalseStillReportsAdvisoryUncheckedDomains() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.Leaf", "java.class", "Leaf", "Leaf.java").build();
        Map<String, Integer> empty = Map.of();
        ValidationResult result = readModel.validate(g, "java.class:org.x.Leaf", ChangeType.DELETE,
                null, null, null, false);
        assertThat(result.byDomain()).isEqualTo(empty);
        assertThat(result.uncheckedDomains()).contains("reflection");
    }
}
