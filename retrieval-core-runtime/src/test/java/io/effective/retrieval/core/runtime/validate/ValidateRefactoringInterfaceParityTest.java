package io.effective.retrieval.core.runtime.validate;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 266 US2 parity oracle (FR-010 / T029) — adding {@code java.interface} to the accepted-kind set
 * and the SeverityMatrix MUST NOT perturb any of the five already-supported kinds. This asserts the
 * {@code java.class} handler (the one the interface case now ALSO routes through) is byte-identical for a
 * class subject built side-by-side with an interface subject in the SAME snapshot: the interface routing
 * does not leak into the class result. The pre-existing per-kind golden suites
 * ({@code ValidateRefactoringReadModel*SubjectTest}) remain the authoritative byte baselines for the other
 * four kinds; this test guards the class↔interface shared-handler boundary specifically.
 */
class ValidateRefactoringInterfaceParityTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final ValidateRefactoringReadModel model = new ValidateRefactoringReadModel();

    /**
     * A class C and an interface I with structurally-identical incoming dependency shapes in one snapshot:
     * validating C must produce the SAME serialized findings whether or not I exists, AND C's serialized
     * result must equal I's result modulo the subject block (same handler, same matrix cells).
     */
    @Test
    void classAndInterfaceShareTheTypeHandlerWithoutCrossContamination() throws Exception {
        String classId = "java.class:com.example.Foo";
        String classBean = "spring.bean:fooImpl";
        String classInjector = "spring.bean:fooClient";
        GraphSnapshot classOnly = ValidateRefactoringFixtures.builder()
                .add(classId, "java.class", "Foo", "Foo.java")
                .add(classBean, "spring.bean", "fooImpl", "spring/applicationContext.xml")
                .add(classInjector, "spring.bean", "fooClient", "spring/applicationContext.xml")
                .link(classBean, classId, "configured_as", Confidence.EXACT)
                .link(classInjector, classBean, "injects", Confidence.EXACT)
                .build();

        ValidationResult classResultIsolated = model.validate(classOnly, classId, ChangeType.DELETE,
                null, null, null, true);

        // Same class wiring, PLUS an interface with an analogous wiring in the same graph.
        String ifaceId = "java.interface:com.example.Bar";
        String ifaceBean = "spring.bean:barImpl";
        String ifaceInjector = "spring.bean:barClient";
        GraphSnapshot withInterface = ValidateRefactoringFixtures.builder()
                .add(classId, "java.class", "Foo", "Foo.java")
                .add(classBean, "spring.bean", "fooImpl", "spring/applicationContext.xml")
                .add(classInjector, "spring.bean", "fooClient", "spring/applicationContext.xml")
                .add(ifaceId, "java.interface", "Bar", "Bar.java")
                .add(ifaceBean, "spring.bean", "barImpl", "spring/applicationContext.xml")
                .add(ifaceInjector, "spring.bean", "barClient", "spring/applicationContext.xml")
                .link(classBean, classId, "configured_as", Confidence.EXACT)
                .link(classInjector, classBean, "injects", Confidence.EXACT)
                .link(ifaceBean, ifaceId, "configured_as", Confidence.EXACT)
                .link(ifaceInjector, ifaceBean, "injects", Confidence.EXACT)
                .build();

        ValidationResult classResultWithInterface = model.validate(withInterface, classId, ChangeType.DELETE,
                null, null, null, true);

        // Parity: the class result is byte-identical whether or not the interface co-exists.
        assertThat(JSON.writeValueAsString(classResultWithInterface))
                .isEqualTo(JSON.writeValueAsString(classResultIsolated));

        // The interface result, rebased to the class subject, is byte-identical to the class result —
        // proving the shared handler + matrix cells produce equal findings/severities for equal wiring.
        ValidationResult ifaceResult = model.validate(withInterface, ifaceId, ChangeType.DELETE,
                null, null, null, true);
        assertThat(ifaceResult.findings()).hasSize(2);
        assertThat(JSON.writeValueAsString(ifaceResult.byDomain()))
                .isEqualTo(JSON.writeValueAsString(classResultIsolated.byDomain()));
        assertThat(JSON.writeValueAsString(ifaceResult.bySeverity()))
                .isEqualTo(JSON.writeValueAsString(classResultIsolated.bySeverity()));
        assertThat(ifaceResult.overall()).isEqualTo(classResultIsolated.overall());
    }

    /** Determinism: a supported kind's result is equal across repeated calls (A-PARITY equals oracle). */
    @Test
    void supportedKindsAreDeterministicAcrossCalls() {
        GraphSnapshot snapshot = ValidateRefactoringFixtures.builder()
                .add("java.class:com.example.Svc", "java.class", "Svc", "Svc.java")
                .add("java.method:com.example.Svc#m()", "java.method", "m", "Svc.java")
                .add("spring.bean:svc", "spring.bean", "svc", "spring/applicationContext.xml")
                .add("jpa.entity:com.example.E", "jpa.entity", "E", "E.java")
                .add("db.table:T", "db.table", "T", "schema.xml")
                .build();

        for (String id : new String[] {"java.class:com.example.Svc", "java.method:com.example.Svc#m()",
                "spring.bean:svc", "jpa.entity:com.example.E", "db.table:T"}) {
            ValidationResult a = model.validate(snapshot, id, ChangeType.DELETE, null, null, null, true);
            ValidationResult b = model.validate(snapshot, id, ChangeType.DELETE, null, null, null, true);
            assertThat(a).isEqualTo(b);
            assertThat(a.status()).isEqualTo(ValidationResult.STATUS_OK);
        }
    }
}
