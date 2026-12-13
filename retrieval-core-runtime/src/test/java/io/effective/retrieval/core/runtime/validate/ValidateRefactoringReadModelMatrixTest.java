package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 T012 (TQ item 1) — per-cell exact finding counts + severity + confidence + via + evidence on
 * built fixtures. class delete=B injection vs class rename=R injection; web/endpoint=B; signature-change emits
 * NO class-level injects/web (I-E); method factory-target configured_as=B (I3); every finding has a remediation.
 */
class ValidateRefactoringReadModelMatrixTest {

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    /** A class → conceptService bean ← 2 injectors (allergyProperties, serviceContext). */
    private static GraphSnapshot classInjectionGraph() {
        return ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.ConceptServiceImpl", "java.class", "ConceptServiceImpl", "X.java")
                .add("spring.bean:conceptService", "spring.bean", "conceptService", "ctx.xml")
                .add("spring.bean:allergyProperties", "spring.bean", "allergyProperties", "ctx.xml")
                .add("spring.bean:serviceContext", "spring.bean", "serviceContext", "ctx.xml")
                .link("spring.bean:conceptService", "java.class:org.x.ConceptServiceImpl", "configured_as",
                        Confidence.EXACT)
                .link("spring.bean:allergyProperties", "spring.bean:conceptService", "injects", Confidence.EXACT)
                .link("spring.bean:serviceContext", "spring.bean:conceptService", "injects", Confidence.EXACT)
                .build();
    }

    private List<Finding> findings(GraphSnapshot g, String id, ChangeType change) {
        return readModel.validate(g, id, change, null, null, null, true).findings();
    }

    private List<Finding> injection(GraphSnapshot g, String id, ChangeType change) {
        return findings(g, id, change).stream().filter(f -> f.domain().equals(Domains.SPRING_INJECTION))
                .toList();
    }

    @Test
    void classRenameInjectionFindingsAreReviewWithViaBeanHopAndDeclarationEvidence() {
        GraphSnapshot g = classInjectionGraph();
        List<Finding> injection = injection(g, "java.class:org.x.ConceptServiceImpl", ChangeType.RENAME);

        assertThat(injection).hasSize(2);
        assertThat(injection).extracting(Finding::dependentId)
                .containsExactly("spring.bean:allergyProperties", "spring.bean:serviceContext");
        assertThat(injection).allSatisfy(f -> {
            assertThat(f.severity()).isEqualTo(Severity.REVIEW);
            assertThat(f.confidence()).isEqualTo("EXACT");
            assertThat(f.linkType()).isEqualTo("injects");
            assertThat(f.via()).containsExactly("configured_as:spring.bean:conceptService");
            assertThat(f.evidence().sourcePath()).isEqualTo("spring/applicationContext.xml");
            assertThat(f.note()).contains("by-TYPE-wired");
            assertThat(f.remediation()).isNotBlank();
        });
    }

    @Test
    void classDeleteInjectionFindingsAreBreaking() {
        GraphSnapshot g = classInjectionGraph();
        List<Finding> injection = injection(g, "java.class:org.x.ConceptServiceImpl", ChangeType.DELETE);

        assertThat(injection).hasSize(2);
        assertThat(injection).allSatisfy(f -> assertThat(f.severity()).isEqualTo(Severity.BREAKING));
    }

    @Test
    void classRenameAndDeleteEmitTheBeanConfigFindingForTheBackingBean() {
        GraphSnapshot g = classInjectionGraph();
        List<Finding> beanConfig = findings(g, "java.class:org.x.ConceptServiceImpl", ChangeType.RENAME)
                .stream().filter(f -> f.domain().equals(Domains.SPRING_BEAN_CONFIG)).toList();
        assertThat(beanConfig).extracting(Finding::dependentId).containsExactly("spring.bean:conceptService");
        assertThat(beanConfig.get(0).severity()).isEqualTo(Severity.REVIEW);
    }

    @Test
    void classWebServletFindingIsBreakingOnRenameAndDelete() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.DispatcherServlet", "java.class", "DispatcherServlet", "DS.java")
                .add("web.servlet:web.xml#openmrs", "web.servlet", "openmrs", "web.xml")
                .link("web.servlet:web.xml#openmrs", "java.class:org.x.DispatcherServlet", "web.handled_by",
                        Confidence.EXACT)
                .build();
        for (ChangeType c : new ChangeType[] {ChangeType.RENAME, ChangeType.DELETE}) {
            List<Finding> web = findings(g, "java.class:org.x.DispatcherServlet", c).stream()
                    .filter(f -> f.domain().equals(Domains.WEB_SERVLET)).toList();
            assertThat(web).hasSize(1);
            assertThat(web.get(0).severity()).isEqualTo(Severity.BREAKING);
            assertThat(web.get(0).dependentId()).isEqualTo("web.servlet:web.xml#openmrs");
            assertThat(web.get(0).evidence().sourcePath()).isEqualTo("WEB-INF/web.xml");
        }
    }

    @Test
    void methodSignatureChangeEmitsNoClassLevelInjectsOrWeb() {
        // A method with an incoming spring.endpoint + a caller; even if injects edges target it (they cannot),
        // the matrix never emits class-level injection/web for a method.
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.method:org.x.Controller#hello()", "java.method", "hello", "C.java")
                .add("spring.endpoint:org.x.Controller#hello()", "spring.endpoint", "hello", "C.java")
                .add("java.method:org.x.Caller#go()", "java.method", "go", "Caller.java")
                .link("spring.endpoint:org.x.Controller#hello()", "java.method:org.x.Controller#hello()",
                        "spring.endpoint.handled_by", Confidence.EXACT)
                .link("java.method:org.x.Caller#go()", "java.method:org.x.Controller#hello()", "calls",
                        Confidence.INFERRED)
                .build();
        List<Finding> all = findings(g, "java.method:org.x.Controller#hello()", ChangeType.SIGNATURE_CHANGE);

        assertThat(all).extracting(Finding::domain).doesNotContain(Domains.SPRING_INJECTION,
                Domains.WEB_SERVLET);
        assertThat(all).filteredOn(f -> f.domain().equals(Domains.SPRING_ENDPOINT))
                .singleElement().satisfies(f -> assertThat(f.severity()).isEqualTo(Severity.BREAKING));
        assertThat(all).filteredOn(f -> f.domain().equals(Domains.JAVA_CALLER))
                .singleElement().satisfies(f -> assertThat(f.severity()).isEqualTo(Severity.REVIEW));
    }

    @Test
    void methodFactoryTargetConfiguredAsIsBreaking() {
        // A factory-method bean: bean → method via configured_as. Deleting/renaming the method = B.
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.method:org.x.Factory#build()", "java.method", "build", "F.java")
                .add("spring.bean:widget", "spring.bean", "widget", "ctx.xml")
                .link("spring.bean:widget", "java.method:org.x.Factory#build()", "configured_as",
                        Confidence.EXACT)
                .build();
        List<Finding> beanConfig = findings(g, "java.method:org.x.Factory#build()", ChangeType.DELETE)
                .stream().filter(f -> f.domain().equals(Domains.SPRING_BEAN_CONFIG)).toList();
        assertThat(beanConfig).singleElement().satisfies(f -> {
            assertThat(f.severity()).isEqualTo(Severity.BREAKING);
            assertThat(f.dependentId()).isEqualTo("spring.bean:widget");
        });
    }

    @Test
    void classFactoryMethodBeanReachedViaDeclaresHop() {
        // class declares method; method ← configured_as bean. A class rename reaches the factory bean (I3).
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.Factory", "java.class", "Factory", "F.java")
                .add("java.method:org.x.Factory#build()", "java.method", "build", "F.java")
                .add("spring.bean:widget", "spring.bean", "widget", "ctx.xml")
                .link("java.class:org.x.Factory", "java.method:org.x.Factory#build()", "declares",
                        Confidence.EXACT)
                .link("spring.bean:widget", "java.method:org.x.Factory#build()", "configured_as",
                        Confidence.EXACT)
                .build();
        List<Finding> beanConfig = findings(g, "java.class:org.x.Factory", ChangeType.RENAME).stream()
                .filter(f -> f.domain().equals(Domains.SPRING_BEAN_CONFIG)).toList();
        assertThat(beanConfig).extracting(Finding::dependentId).contains("spring.bean:widget");
        assertThat(beanConfig).anySatisfy(f -> assertThat(f.via())
                .containsExactly("declares:java.method:org.x.Factory#build()"));
    }
}
