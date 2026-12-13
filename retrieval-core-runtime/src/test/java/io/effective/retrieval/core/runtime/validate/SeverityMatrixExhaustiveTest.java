package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 (FR-006 normative) — an EXHAUSTIVE sweep of EVERY {@code (subjectKind × changeType × domain)}
 * cell against an INDEPENDENT expected-value table built directly from the spec matrix. This is the drift
 * guard for the whole table: any single-cell regression in {@link SeverityMatrix} fails here with the exact
 * coordinate, complementing the focused decision-cell tests in {@code SeverityMatrixTest}.
 */
class SeverityMatrixExhaustiveTest {

    private static final List<String> ALL_DOMAINS = List.of(
            Domains.SPRING_INJECTION, Domains.SPRING_BEAN_CONFIG, Domains.WEB_SERVLET, Domains.SPRING_ENDPOINT,
            Domains.JUNIT_CALLER, Domains.JAVA_CALLER, Domains.JPA_MAPPING, Domains.LIQUIBASE, Domains.CONFIG_REF,
            Domains.MYBATIS_MAPPER, Domains.STRUTS_ACTION, Domains.JAVA_TYPE_REFERENCE);

    private static final String B = "BREAKING";
    private static final String R = "REVIEW";

    /** The independent expected table: kind -> change -> (domain -> band) for every NON-empty cell. */
    private static Map<String, Map<ChangeType, Map<String, String>>> expected() {
        Map<String, Map<ChangeType, Map<String, String>>> m = new LinkedHashMap<>();

        // java.class delete: injection/bean-config/web/endpoint/maps_to/mybatis = B; junit/caller/config.ref = R
        put(m, SeverityMatrix.KIND_CLASS, ChangeType.DELETE, Map.of(
                Domains.SPRING_INJECTION, B, Domains.SPRING_BEAN_CONFIG, B, Domains.WEB_SERVLET, B,
                Domains.SPRING_ENDPOINT, B, Domains.JPA_MAPPING, B, Domains.MYBATIS_MAPPER, B,
                Domains.JUNIT_CALLER, R, Domains.JAVA_CALLER, R, Domains.CONFIG_REF, R,
                Domains.JAVA_TYPE_REFERENCE, R)); // 493: REVIEW cell, EXACT promoted by the read model
        // java.class rename: injection/bean-config/config.ref = R; web/endpoint/maps_to/mybatis = B; junit/caller = R
        put(m, SeverityMatrix.KIND_CLASS, ChangeType.RENAME, Map.of(
                Domains.SPRING_INJECTION, R, Domains.SPRING_BEAN_CONFIG, R, Domains.CONFIG_REF, R,
                Domains.WEB_SERVLET, B, Domains.SPRING_ENDPOINT, B, Domains.JPA_MAPPING, B,
                Domains.MYBATIS_MAPPER, B, Domains.JUNIT_CALLER, R, Domains.JAVA_CALLER, R,
                Domains.JAVA_TYPE_REFERENCE, R));

        // java.method delete/rename/signature-change: bean-config/endpoint/junit = B; caller = R (identical, I-E)
        Map<String, String> methodSet = Map.of(Domains.SPRING_BEAN_CONFIG, B, Domains.SPRING_ENDPOINT, B,
                Domains.JUNIT_CALLER, B, Domains.JAVA_CALLER, R);
        put(m, SeverityMatrix.KIND_METHOD, ChangeType.DELETE, methodSet);
        put(m, SeverityMatrix.KIND_METHOD, ChangeType.RENAME, methodSet);
        put(m, SeverityMatrix.KIND_METHOD, ChangeType.SIGNATURE_CHANGE, methodSet);

        // spring.bean rename: injection/struts = B; bean-config = R. delete: injection/bean-config/struts = B.
        put(m, SeverityMatrix.KIND_BEAN, ChangeType.RENAME, Map.of(
                Domains.SPRING_INJECTION, B, Domains.STRUTS_ACTION, B, Domains.SPRING_BEAN_CONFIG, R));
        put(m, SeverityMatrix.KIND_BEAN, ChangeType.DELETE, Map.of(
                Domains.SPRING_INJECTION, B, Domains.STRUTS_ACTION, B, Domains.SPRING_BEAN_CONFIG, B));

        // jpa.entity rename: maps_to = R; delete: maps_to = B.
        put(m, SeverityMatrix.KIND_ENTITY, ChangeType.RENAME, Map.of(Domains.JPA_MAPPING, R));
        put(m, SeverityMatrix.KIND_ENTITY, ChangeType.DELETE, Map.of(Domains.JPA_MAPPING, B));

        // db.table rename/delete: maps_to + liquibase = B.
        put(m, SeverityMatrix.KIND_TABLE, ChangeType.RENAME, Map.of(Domains.JPA_MAPPING, B, Domains.LIQUIBASE, B));
        put(m, SeverityMatrix.KIND_TABLE, ChangeType.DELETE, Map.of(Domains.JPA_MAPPING, B, Domains.LIQUIBASE, B));
        return m;
    }

    private static void put(Map<String, Map<ChangeType, Map<String, String>>> m, String kind, ChangeType c,
                            Map<String, String> cells) {
        m.computeIfAbsent(kind, k -> new LinkedHashMap<>()).put(c, cells);
    }

    @Test
    void everyCellMatchesTheIndependentExpectedTable() {
        Map<String, Map<ChangeType, Map<String, String>>> exp = expected();
        for (String kind : List.of(SeverityMatrix.KIND_CLASS, SeverityMatrix.KIND_METHOD,
                SeverityMatrix.KIND_BEAN, SeverityMatrix.KIND_ENTITY, SeverityMatrix.KIND_TABLE)) {
            for (ChangeType change : ChangeType.values()) {
                for (String domain : ALL_DOMAINS) {
                    Optional<Severity> actual = SeverityMatrix.severity(kind, change, domain);
                    String want = wanted(exp, kind, change, domain);
                    String got = actual.map(Severity::name).orElse(null);
                    assertThat(got)
                            .as("cell %s × %s × %s", kind, change, domain)
                            .isEqualTo(want);
                }
            }
        }
    }

    /** The expected band for a cell, resolving MOVE to the RENAME row (the read model handles same-FQN). */
    private static String wanted(Map<String, Map<ChangeType, Map<String, String>>> exp, String kind,
                                 ChangeType change, String domain) {
        // move is supported only for the Java type kinds and jpa.entity (Q6, 266, 500); other kinds → empty.
        if (change == ChangeType.MOVE
                && !(SeverityMatrix.isTypeKind(kind) || SeverityMatrix.KIND_ENTITY.equals(kind))) {
            return null;
        }
        ChangeType effective = change == ChangeType.MOVE ? ChangeType.RENAME : change;
        Map<ChangeType, Map<String, String>> byChange = exp.get(kind);
        if (byChange == null) {
            return null;
        }
        Map<String, String> cells = byChange.get(effective);
        return cells == null ? null : cells.get(domain);
    }

    @Test
    void collisionIsBreakingForEveryKindAndChange() {
        for (String kind : List.of(SeverityMatrix.KIND_CLASS, SeverityMatrix.KIND_METHOD,
                SeverityMatrix.KIND_BEAN, SeverityMatrix.KIND_ENTITY, SeverityMatrix.KIND_TABLE)) {
            for (ChangeType change : ChangeType.values()) {
                assertThat(SeverityMatrix.severity(kind, change, Domains.COLLISION))
                        .as("collision %s × %s", kind, change).contains(Severity.BREAKING);
            }
        }
    }
}
