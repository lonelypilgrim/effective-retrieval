package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import java.util.Map;

/**
 * Feature 168 test fixtures (T011): three persistent synthetic graph fixtures the downstream packing/reconcile/
 * omitted/next-steps goldens reuse. No corpus data; pure builders over {@link FixContextFixtures}.
 *
 * <ul>
 *   <li>{@link #springReachablePersistedEntityMethod()} — a {@code java.method} whose declaring class is a
 *       persisted {@code jpa.entity} (high dataRisk), reachable via a {@code spring.endpoint} (public
 *       entrypoint), with MANY callers (high blastRadius), callees, CALL-EVIDENCE covering tests, and a
 *       {@code @Generated} annotation that fires a DO_NOT_EDIT negative constraint.</li>
 *   <li>{@link #plainLibraryMethod()} — a plain method with one caller/callee, no entrypoint, no entity, no
 *       constraint, no covering test (the second idiom, SC-005).</li>
 *   <li>{@link #namingOnlyCovered()} — a method covered ONLY by a naming-only {@code TestCoverageView} hit
 *       (a {@code tests} edge, NO {@code same_method_as}/{@code calls} sibling join), so recommend_tests'
 *       call-evidence tier is EMPTY → the reconciled {@code coverageGap} flips legacy {@code false} to
 *       {@code true}.</li>
 * </ul>
 */
final class ChangePacketFixtures {

    private ChangePacketFixtures() {
    }

    static final String SPRING_SUBJECT =
            "java.method:com.acme.order.OrderService#save(Order)";
    static final String SPRING_SUBJECT_TYPE = "java.class:com.acme.order.OrderService";
    static final String SPRING_ENTITY = "jpa.entity:com.acme.order.OrderService";
    static final String SPRING_TABLE = "db.table:orders";
    static final String SPRING_ENDPOINT = "spring.endpoint:POST /orders";

    static final String PLAIN_SUBJECT = "java.method:com.acme.util.StringUtils#trim(String)";

    static final String NAMING_SUBJECT = "java.method:com.acme.calc.Calculator#add(int,int)";

    /**
     * Idiom 1 — a Spring-reachable persisted-entity method with a rich neighborhood. The number of callers/
     * callees/tests is parameterizable so the packing/omitted goldens can scale the full-packet size.
     */
    static GraphSnapshot springReachablePersistedEntityMethod() {
        return springReachablePersistedEntityMethod(6, 4, 3);
    }

    static GraphSnapshot springReachablePersistedEntityMethod(int callers, int callees, int callEvidenceTests) {
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                // subject method carrying a @Generated annotation (fires DoNotEditGenerated → negativeConstraints)
                .addWithFields(SPRING_SUBJECT, "java.method", "save", "src/main/java/com/acme/order/OrderService.java",
                        Map.of("annotations", List.of("Generated")))
                .add(SPRING_SUBJECT_TYPE, "java.class", "OrderService",
                        "src/main/java/com/acme/order/OrderService.java")
                .declares(SPRING_SUBJECT_TYPE, SPRING_SUBJECT)
                // persisted-entity member: declaring class FQN == jpa.entity with a maps_to table (dataRisk)
                .add(SPRING_ENTITY, "jpa.entity", "OrderService", "src/main/java/com/acme/order/OrderService.java")
                .add(SPRING_TABLE, "db.table", "orders", "src/main/resources/schema.sql")
                .mapsTo(SPRING_ENTITY, SPRING_TABLE)
                // public entrypoint: a spring.endpoint targets the subject (blastRadius amplifier)
                .add(SPRING_ENDPOINT, "spring.endpoint", "POST /orders", "src/main/java/com/acme/order/OrderApi.java")
                .springEndpointHandledBy(SPRING_ENDPOINT, SPRING_SUBJECT);

        // MANY callers → high blastRadius (>5 inbound).
        for (int i = 0; i < callers; i++) {
            String caller = "java.method:com.acme.web.Controller" + i + "#handle(Req)";
            b.add(caller, "java.method", "handle", "src/main/java/com/acme/web/Controller" + i + ".java");
            b.calls(caller, SPRING_SUBJECT, Confidence.EXACT, "exact-member", null);
        }
        // callees.
        for (int i = 0; i < callees; i++) {
            String callee = "java.method:com.acme.dao.Dao" + i + "#persist(Order)";
            b.add(callee, "java.method", "persist", "src/main/java/com/acme/dao/Dao" + i + ".java");
            b.calls(SPRING_SUBJECT, callee, Confidence.INFERRED, "declaring-class-fallback", 2);
        }
        // CALL-EVIDENCE covering tests via the 118 sibling join (test → java.method sibling --calls--> subject).
        for (int i = 0; i < callEvidenceTests; i++) {
            String test = "test.junit.method:com.acme.order.OrderServiceTest" + i + "#save" + i;
            String sibling = "java.method:com.acme.order.OrderServiceTest" + i + "#save" + i;
            b.add(test, "test.junit.method", "save" + i,
                    "src/test/java/com/acme/order/OrderServiceTest" + i + ".java");
            b.add(sibling, "java.method", "save" + i,
                    "src/test/java/com/acme/order/OrderServiceTest" + i + ".java");
            b.sameMethodAs(test, sibling);
            b.calls(sibling, SPRING_SUBJECT, Confidence.EXACT, "exact-member", null);
        }
        return b.build();
    }

    /** Idiom 2 — a plain library method: one caller, one callee, no entity/entrypoint/constraint/test. */
    static GraphSnapshot plainLibraryMethod() {
        String caller = "java.method:com.acme.app.Main#run()";
        String callee = "java.method:java.lang.String#strip()";
        return FixContextFixtures.builder()
                .add(PLAIN_SUBJECT, "java.method", "trim", "src/main/java/com/acme/util/StringUtils.java")
                .add(caller, "java.method", "run", "src/main/java/com/acme/app/Main.java")
                .add(callee, "java.method", "strip", "src/main/java/java/lang/String.java")
                .calls(caller, PLAIN_SUBJECT, Confidence.EXACT, "exact-member", null)
                .calls(PLAIN_SUBJECT, callee, Confidence.EXACT, "exact-member", null)
                .build();
    }

    /**
     * Idiom 3 — naming-only coverage: a {@code tests} edge (HEURISTIC naming hit) with NO call-evidence sibling
     * join, so the legacy {@code coverage} is non-empty (legacy coverageGap=false) but recommend_tests'
     * call-evidence tier is empty → reconciled coverageGap=true (the OWNED C2 flip).
     */
    static GraphSnapshot namingOnlyCovered() {
        String namingTest = "test.junit.method:com.acme.calc.CalculatorTest#add";
        return FixContextFixtures.builder()
                .add(NAMING_SUBJECT, "java.method", "add", "src/main/java/com/acme/calc/Calculator.java")
                .add(namingTest, "test.junit.method", "add", "src/test/java/com/acme/calc/CalculatorTest.java")
                .tests(namingTest, NAMING_SUBJECT, Confidence.HEURISTIC)
                .build();
    }
}
