package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.analysis;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.assertComplete;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.assertSingleSupport;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.path;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.statementId;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.table;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.tableId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/** Delimited table tokens, dialect literals and the guarded scan's verified source boundary. */
class MyBatisSql420LexicalTest {
    @TempDir Path project;

    @Test
    void oracleNationalStringProtectsItsInternalQuoteSemicolonAndDecoyDuringRecovery() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("NationalLiteralMapper.xml", "sample.NationalLiteral", """
                <select id="read">SELECT nq'{don't break; FROM phantom JOIN another}' FROM sales.orders WHERE details IS JSON OBJECT</select>
                """);

        var indexed = fixture.index();
        String read = statementId("sample.NationalLiteral", "read");
        String orders = table("SALES", "ORDERS");
        assertThat(indexed.tableIds()).containsExactly(orders);
        assertThat(indexed.from(read)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple("reads", orders, Confidence.HEURISTIC));
        assertSingleSupport(indexed.link(read, "reads", orders), path("NationalLiteralMapper.xml"), 2,
                Confidence.HEURISTIC);
        assertThat(analysis(indexed.artifact(read))).containsEntry("coverage", "INCOMPLETE")
                .containsEntry("reasonCodes", List.of("parse_error"));
    }

    @Test
    void xmlEscapedQuotesRemainIdentifierDelimitersWhenNameContainsCommentText() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("EscapedMapper.xml", "sample.Escaped", """
                <select id="read">SELECT id FROM &quot;Archive Zone&quot;.&quot;Orders /* FROM phantom */&quot; WHERE label = &apos;FROM literal_decoy&apos;</select>
                """);

        var indexed = fixture.index();
        String read = statementId("sample.Escaped", "read");
        String orders = tableId("@missing", "q:Archive Zone", "q:Orders /* FROM phantom */");
        assertThat(indexed.tableIds()).containsExactly(orders);
        assertThat(indexed.from(read)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple("reads", orders, Confidence.INFERRED));
        assertSingleSupport(indexed.link(read, "reads", orders), path("EscapedMapper.xml"), 2,
                Confidence.INFERRED);
        assertThat(indexed.artifact(orders).fields()).containsEntry("tableOriginal", "Orders /* FROM phantom */")
                .containsEntry("tableQuoted", true);
        assertComplete(indexed.artifact(read));
        assertThat(indexed.diagnosticsFor(read)).isEmpty();
    }

    @Test
    void unsupportedDoubledIdentifierDelimiterCannotBeTruncatedToAnExistingShortTable() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("QuotedEscapeMapper.xml", "sample.QuotedEscape", """
                <select id="escaped">SELECT * FROM stage."Order""Log" q JOIN sales.accounts a ON q.id=a.id</select>
                <select id="shortName">SELECT * FROM stage."Order"</select>
                """);

        var indexed = fixture.index();
        String escaped = statementId("sample.QuotedEscape", "escaped");
        String shortName = statementId("sample.QuotedEscape", "shortName");
        String order = tableId("@missing", "u:STAGE", "q:Order");
        String accounts = table("SALES", "ACCOUNTS");
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(order, accounts);
        assertThat(indexed.from(escaped)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple("reads", accounts, Confidence.INFERRED));
        assertThat(indexed.from(shortName)).extracting(Link::type, Link::targetId)
                .containsExactly(tuple("reads", order));
        assertThat(analysis(indexed.artifact(escaped))).containsEntry("coverage", "INCOMPLETE")
                .containsEntry("reasonCodes", List.of("unsupported_sql"));
        assertSingleSupport(indexed.link(escaped, "reads", accounts), path("QuotedEscapeMapper.xml"), 2,
                Confidence.INFERRED);
        assertThat(indexed.tableEvidence(order)).extracting(evidence -> evidence.lineStart()).containsExactly(3);
        assertThat(indexed.diagnosticsFor(escaped)).extracting(Diagnostic::code)
                .containsExactlyInAnyOrder("mybatis.dynamic_sql_unresolved", "mybatis.sql_fallback");
    }

    @Test
    void byteBoundaryCanEndInARealNameWhenOnlyNonTokenTextFollows() {
        String prefix = "SELECT DISTINCT " + "1+".repeat(2_046) + "1 FROM ";
        String name = "orders";
        String throughBoundary = prefix + " ".repeat(16_384 - prefix.length() - name.length()) + name;
        assertThat(throughBoundary.getBytes(StandardCharsets.UTF_8)).hasSize(16_384);
        String sql = throughBoundary + " /* FROM phantom */   ";
        var result = new MyBatisSqlAnalyzer().analyze(sql, "select", "mybatis.statement:sample.Boundary.read", null);

        assertThat(result.reasons()).containsExactly("primary_limit");
        assertThat(result.fallbackAttempted()).isTrue();
        assertThat(result.references()).singleElement().satisfies(ref -> {
            assertThat(ref.identity().id()).isEqualTo(tableId("@missing", "@missing", "u:ORDERS"));
            assertThat(ref.direction()).isEqualTo("reads");
            assertThat(ref.fallbackReason()).isEqualTo("primary_limit");
            assertThat(ref.end()).isEqualTo(throughBoundary.length());
            assertThat(sql.substring(ref.start(), ref.end())).isEqualTo(name);
        });
    }

    @Test
    void legacyLiteralProofDoesNotWithdrawFromAmbiguousLiveNamesOrCommentOnlyMatches() {
        var abandoned = DatabaseTableIdentity.unqualified("ABANDONED", "mybatis.sql");
        String literal = "SELECT $text$JOIN abandoned ON 1=1$text$ FROM sales.orders";
        String oracle = "SELECT nq'{don't JOIN abandoned}' FROM sales.orders";
        assertThat(MyBatisSqlAnalyzer.invalidatesLegacyLiteralReference(literal, abandoned, "reads")).isTrue();
        assertThat(MyBatisSqlAnalyzer.invalidatesLegacyLiteralReference(oracle, abandoned, "reads")).isTrue();

        String liveColumn = literal + " WHERE abandoned = 1";
        String liveQualifier = literal + " JOIN sales.abandoned a ON 1=1";
        String commentsOnly = "SELECT 1 FROM sales.orders /* JOIN abandoned ON 1=1 */";
        assertThat(MyBatisSqlAnalyzer.invalidatesLegacyLiteralReference(liveColumn, abandoned, "reads")).isFalse();
        assertThat(MyBatisSqlAnalyzer.invalidatesLegacyLiteralReference(liveQualifier, abandoned, "reads")).isFalse();
        assertThat(MyBatisSqlAnalyzer.invalidatesLegacyLiteralReference(commentsOnly, abandoned, "reads")).isFalse();
    }
}
