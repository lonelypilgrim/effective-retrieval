package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.plugin.mybatis.MyBatisGuardPredicate.Kind;
import io.effective.retrieval.plugin.mybatis.MyBatisGuardPredicate.Literal;
import io.effective.retrieval.plugin.mybatis.MyBatisGuardPredicate.Predicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 458 (FR-003): the simple OGNL guard subset, its canonical form and its complement. */
class MyBatisGuardPredicateTest {
    private static final Literal NULL = new Literal("null", null);

    @Test
    void truthinessAndItsNegationsParseButOnlyTheTwoNegatedSpellingsShareAKey() {
        assertThat(MyBatisGuardPredicate.parse("useNew")).isEqualTo(new Predicate("useNew", Kind.TRUTHY, null, false));
        assertThat(MyBatisGuardPredicate.parse(" !useNew ")).isEqualTo(new Predicate("useNew", Kind.TRUTHY, null, true));
        assertThat(MyBatisGuardPredicate.parse("! useNew")).isEqualTo(new Predicate("useNew", Kind.TRUTHY, null, true));
        assertThat(MyBatisGuardPredicate.parse("not useNew")).isEqualTo(new Predicate("useNew", Kind.TRUTHY, null, true));
        assertThat(MyBatisGuardPredicate.parse("filter.tenant.active"))
                .isEqualTo(new Predicate("filter.tenant.active", Kind.TRUTHY, null, false));
        // Diff gate (Opus, Critical): MyBatis reads a top-level String as non-null, OGNL's ! as parseBoolean.
        Predicate plain = MyBatisGuardPredicate.parse("useNew");
        Predicate negated = MyBatisGuardPredicate.parse("!useNew");
        assertThat(plain.key()).isNotEqualTo(negated.key());
        assertThat(negated.key()).isEqualTo(MyBatisGuardPredicate.parse("not useNew").key());
        assertThat(negated.outcome(negated.keyValue(true))).isTrue();
        assertThat(negated.outcome(negated.keyValue(false))).isFalse();
        assertThat(plain.outcome(plain.keyValue(false))).isFalse();
    }

    @Test
    void equalityIsCanonicalAcrossOperatorSpellingsAndOperandOrder() {
        Predicate equalsNull = new Predicate("tenant", Kind.EQUALS, NULL, false);
        Predicate notNull = new Predicate("tenant", Kind.EQUALS, NULL, true);
        assertThat(MyBatisGuardPredicate.parse("tenant == null")).isEqualTo(equalsNull);
        assertThat(MyBatisGuardPredicate.parse("tenant eq null")).isEqualTo(equalsNull);
        assertThat(MyBatisGuardPredicate.parse("null == tenant")).isEqualTo(equalsNull);
        assertThat(MyBatisGuardPredicate.parse("tenant!=null")).isEqualTo(notNull);
        assertThat(MyBatisGuardPredicate.parse("tenant neq null")).isEqualTo(notNull);
        assertThat(MyBatisGuardPredicate.parse("null != tenant")).isEqualTo(notNull);
        assertThat(equalsNull.key()).isEqualTo(notNull.key());
        assertThat(equalsNull.outcome(true)).isTrue();
        assertThat(notNull.outcome(true)).isFalse();
        assertThat(notNull.outcome(false)).isTrue();
    }

    @Test
    void literalsAreTypedAndStringsAreUnquoted() {
        Literal oracle = new Literal("string", "oracle");
        assertThat(MyBatisGuardPredicate.parse("_databaseId == 'oracle'"))
                .isEqualTo(new Predicate("_databaseId", Kind.EQUALS, oracle, false));
        assertThat(MyBatisGuardPredicate.parse("_databaseId == \"oracle\""))
                .isEqualTo(new Predicate("_databaseId", Kind.EQUALS, oracle, false));
        assertThat(MyBatisGuardPredicate.parse("'oracle' != _databaseId"))
                .isEqualTo(new Predicate("_databaseId", Kind.EQUALS, oracle, true));
        assertThat(MyBatisGuardPredicate.parse("count == 10"))
                .isEqualTo(new Predicate("count", Kind.EQUALS, new Literal("integer", 10L), false));
        assertThat(MyBatisGuardPredicate.parse("count == 0"))
                .isEqualTo(new Predicate("count", Kind.EQUALS, new Literal("integer", 0L), false));
        assertThat(MyBatisGuardPredicate.parse("flag == true"))
                .isEqualTo(new Predicate("flag", Kind.EQUALS, new Literal("boolean", true), false));
        assertThat(MyBatisGuardPredicate.parse("flag eq false"))
                .isEqualTo(new Predicate("flag", Kind.EQUALS, new Literal("boolean", false), false));
        assertThat(MyBatisGuardPredicate.parse("v == \"Y\"").key())
                .isNotEqualTo(MyBatisGuardPredicate.parse("v == 10").key());
        assertThat(MyBatisGuardPredicate.parse("v").key()).isNotEqualTo(MyBatisGuardPredicate.parse("v != null").key());
    }

    @Test
    void theRootIsTheFirstPathSegment() {
        assertThat(MyBatisGuardPredicate.parse("filter.tenant != null").root()).isEqualTo("filter");
        assertThat(MyBatisGuardPredicate.parse("useNew").root()).isEqualTo("useNew");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "  ", "true", "false", "null", "not", "p.size() > 0", "p.isEmpty()", "p[0] != null", "a and b",
            "a && b", "a or b", "a || b", "a > 1", "a >= 1", "a lt 2", "p ne null", "p == 'Y'", "p == ''",
            "p == -1", "p == +1", "p == 010", "p == 0x1F", "p == 1.5", "p == 12345678901234567890",
            "p + 1 == 2", "p == 'a\\'b'", "p == \"a\\\"b\"", "p == 'abc", "p == q", "null == null",
            "'x' == 'y'", "!!p", "not not p", "p.", ".p", "p..q", "p == null == null", "(p)", "p != null and q",
            "a.b.c.d.e.f.g.h.i.j == null x", "p instanceof q", "_databaseId == ${db}", "@java.lang.Math@max(a, b)"
    })
    void anythingOutsideTheSubsetIsNotSimple(String test) {
        assertThat(MyBatisGuardPredicate.parse(test)).as(test).isNull();
    }
}
