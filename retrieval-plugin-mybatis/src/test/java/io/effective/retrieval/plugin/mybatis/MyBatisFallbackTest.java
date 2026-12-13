package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.plugin.mybatis.MyBatisSqlAnalysisTest.index;
import static io.effective.retrieval.plugin.mybatis.MyBatisSqlAnalysisTest.qualified;
import static io.effective.retrieval.plugin.mybatis.MyBatisSqlAnalysisTest.unqualified;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class MyBatisFallbackTest {
    @TempDir Path project;

    @Test
    void failedJsonPredicatePreservesOnlyLiteralSourceAcrossGraphAndMetadata() throws IOException {
        var indexed = index(project, "select", """
                SELECT 'FROM PHANTOM' AS label FROM sales.orders WHERE details IS JSON OBJECT
                """);

        assertThat(indexed.links()).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple("reads", qualified("SALES", "ORDERS"), Confidence.HEURISTIC));
        assertThat(indexed.tableIds()).containsExactly(qualified("SALES", "ORDERS"));
        assertThat(indexed.statement().fields()).containsEntry("tables", List.of("orders"));
        assertThat(indexed.analysis()).containsEntry("coverage", "INCOMPLETE");
        assertThat(indexed.diagnostics()).extracting(Diagnostic::code).contains("mybatis.sql_fallback");
    }

    @Test
    void successfulZeroTableSqlIsCompleteWithoutFallback() throws IOException {
        var indexed = index(project, "select", "SELECT 1");

        assertThat(indexed.links()).isEmpty();
        assertThat(indexed.tableIds()).isEmpty();
        assertThat(indexed.analysis()).containsEntry("coverage", "COMPLETE");
        assertThat(indexed.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("mybatis.sql_fallback", "mybatis.dynamic_sql_unresolved");
    }

    @Test
    void unknownJoinIdentifierCannotTruncateOrEraseIndependentBaseRead() throws IOException {
        var indexed = index(project, "select", """
                SELECT * FROM sales.orders o
                JOIN audit.${tenantTable} AS t ON t.id = o.id
                """);

        assertThat(indexed.links()).extracting(Link::type, Link::targetId)
                .containsExactly(tuple("reads", qualified("SALES", "ORDERS")));
        assertThat(indexed.tableIds()).containsExactly(qualified("SALES", "ORDERS"));
        assertThat(indexed.analysis()).containsEntry("coverage", "INCOMPLETE");
    }

    @Test
    void fallbackWithUncertainCteScopeCannotPromoteAliasToPhysicalTable() throws IOException {
        var indexed = index(project, "select", """
                WITH c AS (SELECT 1) SELECT * FROM C
                JOIN sales.orders o ON 1 = 1
                WHERE o.details IS JSON OBJECT
                """);

        assertThat(indexed.links()).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple("reads", qualified("SALES", "ORDERS"), Confidence.HEURISTIC));
        assertThat(indexed.tableIds()).containsExactly(qualified("SALES", "ORDERS"));
    }

    @Test
    void fallbackIgnoresCommentAndExpressionFromTokens() throws IOException {
        var indexed = index(project, "select", """
                SELECT EXTRACT(YEAR FROM stamp)
                FROM /* FROM PHANTOM */ sales.orders
                WHERE details IS JSON OBJECT
                """);

        assertThat(indexed.links()).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple("reads", qualified("SALES", "ORDERS"), Confidence.HEURISTIC));
        assertThat(indexed.tableIds()).containsExactly(qualified("SALES", "ORDERS"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unsafeShapes")
    void unsafeShapeCannotProduceFallbackOrSpeculativeFacts(String scenario, String sql) {
        var result = new MyBatisSqlAnalyzer().analyze(sql, "select", "mybatis.statement:Mapper.find", null);

        assertThat(result.reasons()).as(scenario).containsExactly("unsupported_sql");
        assertThat(result.references()).isEmpty();
        assertThat(result.fallbackAttempted()).isFalse();
    }

    private static Stream<Arguments> unsafeShapes() {
        return Stream.of(
                Arguments.of("second statement is never analyzed",
                        "SELECT 1 FROM orders; SELECT 1 FROM fabricated"),
                Arguments.of("comment after delimiter can carry another real statement",
                        "SELECT 1 FROM orders; /* no statement here */ DELETE FROM fabricated"),
                Arguments.of("unterminated block comment does not leave a proved table span",
                        "SELECT 1 FROM orders /* FROM fabricated"),
                Arguments.of("unterminated literal does not expose fake keywords",
                        "SELECT 'FROM fabricated FROM orders"),
                Arguments.of("executable version comment may change roles",
                        "SELECT 1 FROM orders /*! JOIN fabricated ON 1=1 */"),
                Arguments.of("MariaDB executable comment may change roles",
                        "SELECT 1 FROM orders /*M! JOIN fabricated ON 1=1 */"),
                Arguments.of("nested comments are dialect-dependent",
                        "SELECT 1 FROM orders /* /* FROM fabricated */ */"),
                Arguments.of("hash comments have dialect-dependent lexical meaning",
                        "SELECT 1 FROM orders # FROM fabricated"),
                Arguments.of("backslash quote termination is dialect-dependent",
                        "SELECT 'escaped\\' FROM fabricated' FROM orders"),
                Arguments.of("unbalanced parentheses cannot establish query scope",
                        "SELECT 1 FROM orders WHERE id IN (SELECT id FROM fabricated"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("guardedShapes")
    void fallbackUsesOnlyCompleteTopLevelSlots(String scenario, String sql, List<String> expected) {
        var result = new MyBatisSqlAnalyzer().analyze(sql, "unknown", "mybatis.statement:Mapper.find", null);

        assertThat(result.reasons()).as(scenario).containsExactly("parse_error");
        assertThat(result.fallbackAttempted()).isTrue();
        assertThat(result.references()).extracting(ref -> ref.direction() + " " + ref.identity().id())
                .containsExactlyInAnyOrderElementsOf(expected);
        assertThat(result.references()).allSatisfy(ref -> {
            assertThat(ref.fallbackReason()).isEqualTo("parse_error");
            assertThat(sql.substring(ref.start(), ref.end())).doesNotContain("PHANTOM");
        });
    }

    private static Stream<Arguments> guardedShapes() {
        String readOrders = "reads " + qualified("SALES", "ORDERS");
        String writeOrders = "writes " + qualified("SALES", "ORDERS");
        String readAudit = "reads " + qualified("AUDIT", "EVENTS");
        String unsupported = " WHERE details IS JSON OBJECT";
        return Stream.of(
                Arguments.of("comment and explicit alias after read anchor",
                        "SELECT * FROM /* FROM PHANTOM */ sales.orders AS o" + unsupported, List.of(readOrders)),
                Arguments.of("dollar quote shields inner keywords",
                        "SELECT $txt$FROM PHANTOM JOIN PHANTOM$txt$ FROM sales.orders" + unsupported,
                        List.of(readOrders)),
                Arguments.of("Oracle alternative quote shields an interior quote",
                        "SELECT q'[it's FROM PHANTOM]' FROM sales.orders" + unsupported, List.of(readOrders)),
                Arguments.of("doubled single quote shields an interior quote",
                        "SELECT 'it''s FROM PHANTOM' FROM sales.orders" + unsupported, List.of(readOrders)),
                Arguments.of("identifier text cannot introduce a read slot",
                        "SELECT \"FROM PHANTOM\" FROM sales.orders" + unsupported, List.of(readOrders)),
                Arguments.of("top-level DISTINCT FROM is an expression operator",
                        "SELECT x IS NOT DISTINCT FROM PHANTOM FROM sales.orders" + unsupported, List.of(readOrders)),
                Arguments.of("DISTINCT FROM operator with no relation does not mint a table",
                        "SELECT x IS DISTINCT FROM PHANTOM" + unsupported, List.of()),
                Arguments.of("read after a table function is real",
                        "SELECT * FROM f(1) AS PHANTOM JOIN sales.orders o ON 1=1" + unsupported, List.of(readOrders)),
                Arguments.of("pseudo-table alongside physical source is excluded",
                        "SELECT * FROM dual JOIN sales.orders o ON 1=1" + unsupported, List.of(readOrders)),
                Arguments.of("comma relation list before predicate",
                        "SELECT * FROM sales.orders o, audit.events a" + unsupported, List.of(readOrders, readAudit)),
                Arguments.of("separate insert roles",
                        "INSERT INTO sales.orders (id) SELECT id FROM audit.events" + unsupported,
                        List.of(writeOrders, readAudit)),
                Arguments.of("update has an assignment witness",
                        "UPDATE sales.orders AS o SET id=1" + unsupported, List.of(writeOrders)),
                Arguments.of("delete FROM target is write-only",
                        "DELETE FROM sales.orders o" + unsupported, List.of(writeOrders)),
                Arguments.of("delete USING form without a known dialect is ambiguous",
                        "DELETE FROM o USING sales.orders o" + unsupported, List.of()),
                Arguments.of("update FROM alias cannot mint a write",
                        "UPDATE o SET id=1 FROM sales.orders o" + unsupported, List.of()),
                Arguments.of("proven CTE header excludes matching write target",
                        "WITH c AS (SELECT 1) UPDATE C SET id=1" + unsupported, List.of()),
                Arguments.of("proven CTE header leaves unrelated unqualified source eligible",
                        "WITH c AS (SELECT 1) SELECT * FROM orders JOIN C ON 1=1" + unsupported,
                        List.of("reads " + unqualified("ORDERS"))),
                Arguments.of("qualified fallback source may coexist with unclassified CTE name",
                        "WITH c AS (SELECT 1 FROM PHANTOM) SELECT * FROM c JOIN sales.orders ON 1=1" + unsupported,
                        List.of(readOrders)));
    }

    @Test
    void fallbackStopsAtItsUtf8BudgetEvenIfTheLiteralConsumesFewerUtf16Units() {
        String sql = "SELECT '" + "雪".repeat(5_500) + "' FROM sales.orders WHERE details IS JSON OBJECT";

        var result = new MyBatisSqlAnalyzer().analyze(sql, "select", "mybatis.statement:Mapper.find", null);

        assertThat(result.reasons()).containsExactly("parse_error");
        assertThat(result.references()).isEmpty();
        assertThat(result.fallbackAttempted()).isTrue();
    }

    @Test
    void retainedLastTokenCannotMasqueradeAsTheEndOfAQualifiedName() {
        String prefix = "SELECT DISTINCT " + "1+".repeat(2_046) + "1 FROM ";
        var analyzer = new MyBatisSqlAnalyzer();

        var truncated = analyzer.analyze(prefix + "sales.orders", "select", "mybatis.statement:Mapper.find", null);
        var completeName = analyzer.analyze(prefix + "orders", "select", "mybatis.statement:Mapper.find", null);

        assertThat(truncated.reasons()).containsExactly("primary_limit");
        assertThat(truncated.fallbackAttempted()).isTrue();
        assertThat(truncated.references()).isEmpty();
        assertThat(completeName.reasons()).containsExactly("primary_limit");
        assertThat(completeName.references()).extracting(ref -> ref.identity().id(), ref -> ref.fallbackReason())
                .containsExactly(tuple(unqualified("ORDERS"), "primary_limit"));
    }

    @Test
    void openingParenthesisBeyondFallbackByteBudgetCannotTurnFunctionIntoTable() {
        String prefix = "SELECT 1 FROM sales.orders JOIN sales.generate_series";
        String sql = prefix + " ".repeat(16_384 - prefix.length())
                + "(1, 2) f ON true WHERE details IS JSON OBJECT";

        var result = new MyBatisSqlAnalyzer().analyze(sql, "select", "mybatis.statement:Mapper.find", null);

        assertThat(result.reasons()).containsExactly("parse_error");
        assertThat(result.fallbackAttempted()).isTrue();
        assertThat(result.references()).extracting(ref -> ref.identity().id(), ref -> ref.fallbackReason())
                .containsExactly(tuple(qualified("SALES", "ORDERS"), "parse_error"));
    }

    @Test
    void boundedUpdateCannotAssumeThatAFarAwayFromAliasIsAbsent() {
        String prefix = "UPDATE orders SET id = 1";
        String sql = prefix + " ".repeat(16_384 - prefix.length())
                + "FROM sales.orders AS orders WHERE details IS JSON OBJECT";

        var result = new MyBatisSqlAnalyzer().analyze(sql, "update", "mybatis.statement:Mapper.change", null);

        assertThat(result.reasons()).containsExactly("parse_error");
        assertThat(result.fallbackAttempted()).isTrue();
        assertThat(result.references()).isEmpty();
    }

    @Test
    void legacyLiteralProofRequiresExactAnchorAndRejectsPossibleLiveSpelling() {
        var oldTarget = io.effective.retrieval.core.api.model.DatabaseTableIdentity.qualified(
                null, null, "PHANTOM", "mybatis.sql");

        assertThat(MyBatisSqlAnalyzer.invalidatesLegacyLiteralReference(
                "SELECT 'FROM PHANTOM' FROM orders WHERE details IS JSON OBJECT", oldTarget, "reads")).isTrue();
        assertThat(MyBatisSqlAnalyzer.invalidatesLegacyLiteralReference(
                "SELECT 'FROM PHANTOM' FROM phantom WHERE details IS JSON OBJECT", oldTarget, "reads")).isFalse();
        assertThat(MyBatisSqlAnalyzer.invalidatesLegacyLiteralReference(
                "SELECT 'FROM PHANTOM' FROM \"PHANTOM\" WHERE details IS JSON OBJECT", oldTarget, "reads")).isFalse();
        assertThat(MyBatisSqlAnalyzer.invalidatesLegacyLiteralReference(
                "SELECT 'FROM PHANTOM_ARCHIVE' FROM orders WHERE details IS JSON OBJECT", oldTarget, "reads")).isFalse();
        assertThat(MyBatisSqlAnalyzer.invalidatesLegacyLiteralReference(
                "SELECT 'FROM PHANTOM' FROM orders; SELECT 1 FROM phantom", oldTarget, "reads")).isFalse();
        assertThat(MyBatisSqlAnalyzer.invalidatesLegacyLiteralReference(
                "SELECT 'FROM PHANTOM' FROM __ER_MYBATIS_HOLE__", oldTarget, "reads")).isFalse();
        assertThat(MyBatisSqlAnalyzer.invalidatesLegacyLiteralReference(
                "SELECT 'FROM PHANTOM' FROM orders", oldTarget, "writes")).isFalse();
    }

    @Test
    void rawSqlHoleRetainsOnlyRelationsWhoseTokensAndBoundaryAreSourceBacked() {
        var analyzer = new MyBatisSqlAnalyzer();
        var result = analyzer.analyze("""
                SELECT 1 FROM orders JOIN schema.__ER_MYBATIS_HOLE__ h ON 1=1
                JOIN neighboring_table ON 1=1
                """, "select", "mybatis.statement:Mapper.find", null);

        assertThat(result.reasons()).containsExactly("unknown_substitution");
        assertThat(result.references()).extracting(ref -> ref.identity().id()).containsExactly(unqualified("ORDERS"));
        assertThat(result.fallbackAttempted()).isFalse();

        var fragmentFollowingName = analyzer.analyze("SELECT 1 FROM schema __ER_MYBATIS_HOLE__",
                "select", "mybatis.statement:Mapper.find", null);
        assertThat(fragmentFollowingName.reasons()).containsExactly("unknown_substitution");
        assertThat(fragmentFollowingName.references()).isEmpty();
    }
}
