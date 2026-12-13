package io.effective.retrieval.core.runtime.validate;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 500 (T008, FR-001): the shared type-kind predicate and the routing it drives. An enum, a record and an
 * annotation type take the {@code java.class} row in every cell and move like a class. Every other kind, and every
 * kind that only looks like a type (an enum constant, a record component), stays outside.
 */
class SeverityMatrixTypeKindTest {

    private static final List<String> ALL_DOMAINS = List.of(
            Domains.SPRING_INJECTION, Domains.SPRING_BEAN_CONFIG, Domains.WEB_SERVLET, Domains.SPRING_ENDPOINT,
            Domains.JUNIT_CALLER, Domains.JAVA_CALLER, Domains.JPA_MAPPING, Domains.LIQUIBASE, Domains.CONFIG_REF,
            Domains.MYBATIS_MAPPER, Domains.STRUTS_ACTION, Domains.JAVA_TYPE_REFERENCE, Domains.COLLISION);

    @Test
    void theTypeKindsAreExactlyTheFiveJavaTypeKindsInOrder() {
        assertThat(SeverityMatrix.TYPE_KINDS).containsExactly(
                "java.class", "java.interface", "java.enum", "java.record", "java.annotation");
        assertThat(SeverityMatrix.KIND_ENUM).isEqualTo("java.enum");
        assertThat(SeverityMatrix.KIND_RECORD).isEqualTo("java.record");
        assertThat(SeverityMatrix.KIND_ANNOTATION).isEqualTo("java.annotation");
    }

    @ParameterizedTest
    @ValueSource(strings = {"java.class", "java.interface", "java.enum", "java.record", "java.annotation"})
    void isTypeKindIsTrueForEachTypeKind(String kind) {
        assertThat(SeverityMatrix.isTypeKind(kind)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"java.method", "spring.bean", "jpa.entity", "db.table", "java.field",
            "java.enum_constant", "java.record_component", "spring.endpoint", "java.Enum", "java.enum ", "",
            "java", "enum"})
    void isTypeKindIsFalseForEveryOtherKind(String kind) {
        assertThat(SeverityMatrix.isTypeKind(kind)).isFalse();
    }

    @Test
    void isTypeKindIsFalseForNull() {
        assertThat(SeverityMatrix.isTypeKind(null)).isFalse();
    }

    /** Each new kind gets exactly the class cell for every change type and domain, a move included. */
    @ParameterizedTest
    @ValueSource(strings = {"java.enum", "java.record", "java.annotation", "java.interface"})
    void everyCellOfANewTypeKindEqualsTheClassCell(String kind) {
        int nonEmpty = 0;
        for (ChangeType change : ChangeType.values()) {
            for (String domain : ALL_DOMAINS) {
                var expected = SeverityMatrix.severity(SeverityMatrix.KIND_CLASS, change, domain);
                assertThat(SeverityMatrix.severity(kind, change, domain))
                        .as("%s × %s × %s", kind, change, domain).isEqualTo(expected);
                if (expected.isPresent()) {
                    nonEmpty++;
                }
            }
        }
        // Not vacuous: delete, rename and move each carry the class row's ten bands plus the collision cell, and
        // signature-change carries only the collision cell.
        assertThat(nonEmpty).isEqualTo(34);
    }

    @ParameterizedTest
    @ValueSource(strings = {"java.enum", "java.record", "java.annotation"})
    void aMoveOfANewTypeKindUsesTheRenameRow(String kind) {
        for (String domain : ALL_DOMAINS) {
            assertThat(SeverityMatrix.severity(kind, ChangeType.MOVE, domain)).as(domain)
                    .isEqualTo(SeverityMatrix.severity(kind, ChangeType.RENAME, domain));
        }
        assertThat(SeverityMatrix.severity(kind, ChangeType.MOVE, Domains.WEB_SERVLET)).contains(Severity.BREAKING);
        assertThat(SeverityMatrix.severity(kind, ChangeType.MOVE, Domains.JAVA_TYPE_REFERENCE))
                .contains(Severity.REVIEW);
    }

    @ParameterizedTest
    @ValueSource(strings = {"java.enum_constant", "java.record_component", "java.field"})
    void aKindThatOnlyLooksLikeATypeGetsNoCell(String kind) {
        for (ChangeType change : ChangeType.values()) {
            for (String domain : ALL_DOMAINS) {
                if (Domains.COLLISION.equals(domain)) {
                    continue; // collision is uniform for any kind; the read model refuses these kinds first
                }
                assertThat(SeverityMatrix.severity(kind, change, domain)).as("%s × %s", change, domain).isEmpty();
            }
        }
    }
}
