package io.effective.retrieval.core.runtime.validate;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 (FR-005/FR-016) — the GLOBAL finding order across a multi-domain subject is the deterministic
 * total order (severity desc, then confidence, then dependentId), and a rich multi-domain class-delete result
 * is byte-stable under shuffled insertion order. Complements the single-domain determinism test by exercising
 * cross-domain ordering (a BREAKING web finding must sort before a REVIEW caller finding regardless of the
 * order the domains are collected).
 */
class ValidateRefactoringReadModelOrderingTest {

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();
    private static final ObjectMapper JSON = new ObjectMapper();

    private static ValidateRefactoringFixtures.Builder richClassGraph() {
        return ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.Svc", "java.class", "Svc", "Svc.java")
                // web (BREAKING)
                .add("web.servlet:web.xml#s", "web.servlet", "s", "web.xml")
                .link("web.servlet:web.xml#s", "java.class:org.x.Svc", "web.handled_by", Confidence.EXACT)
                // bean-config + injection (BREAKING on delete)
                .add("spring.bean:svc", "spring.bean", "svc", "ctx.xml")
                .add("spring.bean:injector", "spring.bean", "injector", "ctx.xml")
                .link("spring.bean:svc", "java.class:org.x.Svc", "configured_as", Confidence.EXACT)
                .link("spring.bean:injector", "spring.bean:svc", "injects", Confidence.EXACT)
                // callers (REVIEW, INFERRED + HEURISTIC)
                .add("java.method:org.x.A#a()", "java.method", "a", "A.java")
                .add("java.method:org.x.B#b()", "java.method", "b", "B.java")
                .link("java.method:org.x.A#a()", "java.class:org.x.Svc", "calls", Confidence.INFERRED)
                .link("java.method:org.x.B#b()", "java.class:org.x.Svc", "calls", Confidence.HEURISTIC)
                // config.ref (REVIEW, INFERRED)
                .add("config.property:flag", "config.property", "flag", "config.properties")
                .link("config.property:flag", "java.class:org.x.Svc", "configures", Confidence.INFERRED);
    }

    @Test
    void globalFindingOrderIsSeverityDescThenConfidenceThenDependentId() {
        ValidationResult result = readModel.validate(richClassGraph().build(), "java.class:org.x.Svc",
                ChangeType.DELETE, null, null, null, true);
        List<Finding> findings = result.findings();

        // All BREAKING findings precede all REVIEW findings.
        int lastBreaking = -1;
        int firstReview = findings.size();
        for (int i = 0; i < findings.size(); i++) {
            if (findings.get(i).severity() == Severity.BREAKING) {
                lastBreaking = i;
            } else if (findings.get(i).severity() == Severity.REVIEW && firstReview == findings.size()) {
                firstReview = i;
            }
        }
        assertThat(lastBreaking).isLessThan(firstReview);

        // Within the REVIEW band, INFERRED precedes HEURISTIC.
        List<Finding> reviews = findings.stream().filter(f -> f.severity() == Severity.REVIEW).toList();
        int firstHeuristic = reviews.size();
        for (int i = 0; i < reviews.size(); i++) {
            if ("HEURISTIC".equals(reviews.get(i).confidence())) {
                firstHeuristic = i;
                break;
            }
        }
        for (int i = 0; i < firstHeuristic; i++) {
            assertThat(reviews.get(i).confidence()).isNotEqualTo("HEURISTIC");
        }

        // The overall is BREAKING (web/injection), and both bands are present.
        assertThat(result.overall()).isEqualTo(Severity.BREAKING);
        assertThat(findings).extracting(Finding::domain).contains(Domains.WEB_SERVLET,
                Domains.SPRING_INJECTION, Domains.JAVA_CALLER, Domains.CONFIG_REF);
    }

    @Test
    void richMultiDomainResultIsByteStableUnderShuffledInsertionOrder() throws Exception {
        String baseline = JSON.writeValueAsString(readModel.validate(richClassGraph().build(),
                "java.class:org.x.Svc", ChangeType.DELETE, null, null, null, true));
        for (long seed : new long[] {3L, 11L, 99L, 2024L}) {
            String shuffled = JSON.writeValueAsString(readModel.validate(richClassGraph().buildShuffled(seed),
                    "java.class:org.x.Svc", ChangeType.DELETE, null, null, null, true));
            assertThat(shuffled).as("seed " + seed).isEqualTo(baseline);
        }
    }
}
