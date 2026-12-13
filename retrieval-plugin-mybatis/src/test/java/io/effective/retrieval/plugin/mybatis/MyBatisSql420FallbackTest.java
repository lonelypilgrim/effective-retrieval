package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.analysis;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.assertComplete;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.assertSingleSupport;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.dependency;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.path;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.statementId;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.support;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.table;
import static io.effective.retrieval.plugin.mybatis.MyBatisSql420Fixture.tableId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/** Guarded recovery asserts a positive slot and exact statement-local exclusions. */
class MyBatisSql420FallbackTest {
    @TempDir Path project;

    @Test
    void fallbackInsertKeepsSafeRolesAcrossBothWithHeadersWithoutBorrowingAnAliasTable() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("OutboxMapper.xml", "sample.Outbox", """
                <insert id="send">WITH pending (id) AS (SELECT id FROM sales.hidden) INSERT INTO audit.outbox WITH chosen (id) AS (SELECT id FROM sales.ignored) SELECT pending.id FROM pending JOIN sales.recoverable q ON q.id=pending.id JOIN chosen ON chosen.id=q.id WHERE details IS JSON OBJECT</insert>
                """);
        fixture.mapper("OtherMapper.xml", "sample.Other", """
                <select id="separate">SELECT id FROM pending JOIN chosen ON pending.id=chosen.id</select>
                """);

        var indexed = fixture.index();
        String send = statementId("sample.Outbox", "send");
        String separate = statementId("sample.Other", "separate");
        String outbox = table("AUDIT", "OUTBOX");
        String recoverable = table("SALES", "RECOVERABLE");
        String pending = tableId("@missing", "@missing", "u:PENDING");
        String chosen = tableId("@missing", "@missing", "u:CHOSEN");
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(outbox, recoverable, pending, chosen);
        assertThat(indexed.from(send)).extracting(Link::type, Link::targetId, link -> link.confidence().weight())
                .containsExactlyInAnyOrder(tuple("writes", outbox, 0.55), tuple("reads", recoverable, 0.55));
        assertThat(indexed.from(separate)).extracting(Link::type, Link::targetId, link -> link.confidence().weight())
                .containsExactlyInAnyOrder(tuple("reads", pending, 0.85), tuple("reads", chosen, 0.85));
        assertThat(indexed.from(send)).allSatisfy(link -> {
            assertSingleSupport(link, path("OutboxMapper.xml"), 2, Confidence.HEURISTIC);
            assertThat(support(link).getFirst()).containsEntry("fallbackReason", "parse_error");
            assertThat(dependency(link)).containsEntry("applicability", "UNKNOWN");
        });
        assertThat(indexed.from(separate)).allSatisfy(link ->
                assertSingleSupport(link, path("OtherMapper.xml"), 2, Confidence.INFERRED));
        assertThat(indexed.tableEvidence(pending)).extracting(Evidence::sourcePath)
                .containsExactly(path("OtherMapper.xml"));
        assertThat(indexed.tableEvidence(chosen)).extracting(Evidence::sourcePath)
                .containsExactly(path("OtherMapper.xml"));
        assertThat(indexed.artifact(send).fields()).containsEntry("tables", List.of("outbox", "recoverable"));
        assertThat(indexed.artifact(separate).fields()).containsEntry("tables", List.of("chosen", "pending"));
        assertFallback(indexed, send, true);
        assertComplete(indexed.artifact(separate));
        assertThat(indexed.diagnosticsFor(separate)).isEmpty();
    }

    @Test
    void quotedDottedCteNameDoesNotEraseItsQualifiedPhysicalHomonymInFallback() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("SnapshotMapper.xml", "sample.Snapshot", """
                <select id="recover">WITH "Snap.Shot" AS (SELECT id FROM stage.unseen) SELECT s.id FROM "Snap.Shot" s JOIN stage."Snap.Shot" p ON p.id=s.id WHERE details IS JSON OBJECT</select>
                """);
        fixture.mapper("PlainSnapshotMapper.xml", "sample.PlainSnapshot", """
                <select id="read">SELECT id FROM "Snap.Shot"</select>
                """);

        var indexed = fixture.index();
        String recovered = statementId("sample.Snapshot", "recover");
        String plain = statementId("sample.PlainSnapshot", "read");
        String qualified = tableId("@missing", "u:STAGE", "q:Snap.Shot");
        String unqualified = tableId("@missing", "@missing", "q:Snap.Shot");
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(qualified, unqualified);
        assertThat(indexed.from(recovered)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple("reads", qualified, Confidence.HEURISTIC));
        assertThat(indexed.from(plain)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple("reads", unqualified, Confidence.INFERRED));
        assertThat(indexed.artifact(qualified).fields()).containsEntry("tableOriginal", "Snap.Shot")
                .containsEntry("tableQuoted", true).containsEntry("schemaNormalized", "STAGE");
        assertThat(indexed.artifact(unqualified).fields()).containsEntry("schemaMissing", true);
        assertSingleSupport(indexed.link(recovered, "reads", qualified), path("SnapshotMapper.xml"), 2,
                Confidence.HEURISTIC);
        assertSingleSupport(indexed.link(plain, "reads", unqualified), path("PlainSnapshotMapper.xml"), 2,
                Confidence.INFERRED);
        assertFallback(indexed, recovered, true);
        assertComplete(indexed.artifact(plain));
    }

    @Test
    void returningIntoBindDoesNotBecomeAnotherWriteAfterOracleDialectParseFailure() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("ReturningMapper.xml", "sample.Returning", """
                <delete id="remove">DELETE FROM audit.orders WHERE id=1 RETURNING id INTO :removed_id</delete>
                <insert id="create">INSERT INTO archive.orders(id) VALUES (1) RETURNING id INTO :created_id</insert>
                """);

        var indexed = fixture.index();
        String remove = statementId("sample.Returning", "remove");
        String create = statementId("sample.Returning", "create");
        String removed = table("AUDIT", "ORDERS");
        String created = table("ARCHIVE", "ORDERS");
        assertThat(indexed.tableIds()).containsExactlyInAnyOrder(removed, created);
        assertThat(indexed.from(remove)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple("writes", removed, Confidence.HEURISTIC));
        assertThat(indexed.from(create)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple("writes", created, Confidence.HEURISTIC));
        assertSingleSupport(indexed.link(remove, "writes", removed), path("ReturningMapper.xml"), 2,
                Confidence.HEURISTIC);
        assertSingleSupport(indexed.link(create, "writes", created), path("ReturningMapper.xml"), 3,
                Confidence.HEURISTIC);
        assertFallback(indexed, remove, true);
        assertFallback(indexed, create, true);
        assertThat(indexed.artifact(remove).fields()).containsEntry("tables", List.of("orders"));
        assertThat(indexed.artifact(create).fields()).containsEntry("tables", List.of("orders"));
    }

    @Test
    void defaultValuesHasOneRecoverableDestinationWithoutAnyRead() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("DefaultMapper.xml", "sample.DefaultRow", """
                <insert id="save">INSERT INTO audit.orders DEFAULT VALUES</insert>
                """);

        var indexed = fixture.index();
        String save = statementId("sample.DefaultRow", "save");
        String orders = table("AUDIT", "ORDERS");
        assertThat(indexed.tableIds()).containsExactly(orders);
        assertThat(indexed.from(save)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple("writes", orders, Confidence.HEURISTIC));
        assertSingleSupport(indexed.link(save, "writes", orders), path("DefaultMapper.xml"), 2,
                Confidence.HEURISTIC);
        assertFallback(indexed, save, true);
    }

    @Test
    void insertAllCannotBeSimplifiedIntoOneOfItsPotentialDestinations() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("OracleMultiMapper.xml", "sample.MultiInsert", """
                <insert id="split">INSERT ALL INTO audit.orders (id) VALUES (id) INTO archive.orders (id) VALUES (id) SELECT id FROM sales.orders</insert>
                """);

        var indexed = fixture.index();
        String split = statementId("sample.MultiInsert", "split");
        assertThat(indexed.from(split)).isEmpty();
        assertThat(indexed.tableIds()).isEmpty();
        assertThat(analysis(indexed.artifact(split))).containsEntry("dependencies", List.of());
        assertFallback(indexed, split, false);
    }

    @Test
    void failedLateralBodyCannotSupplyAnUnprovenReadWhileLiteralSiblingStays() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("LateralMapper.xml", "sample.Lateral", """
                <select id="inspect">SELECT * FROM LATERAL (SELECT id FROM stage.unknown_scope) alias JOIN sales.accounts a ON a.id=alias.id WHERE details IS JSON OBJECT</select>
                """);

        var indexed = fixture.index();
        String inspect = statementId("sample.Lateral", "inspect");
        String accounts = table("SALES", "ACCOUNTS");
        assertThat(indexed.tableIds()).containsExactly(accounts);
        assertThat(indexed.from(inspect)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple("reads", accounts, Confidence.HEURISTIC));
        assertSingleSupport(indexed.link(inspect, "reads", accounts), path("LateralMapper.xml"), 2,
                Confidence.HEURISTIC);
        assertFallback(indexed, inspect, true);
    }

    @Test
    void qualifiedUpdateTargetSurvivesGuardedRecoveryWithoutPromotingAnUnparsedDerivedSource() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("QualifiedUpdateMapper.xml", "sample.QualifiedUpdate", """
                <update id="adjust">UPDATE audit.orders AS dest SET id=1 FROM (SELECT id FROM stage.base) AS src WHERE details IS JSON OBJECT</update>
                """);

        var indexed = fixture.index();
        String adjust = statementId("sample.QualifiedUpdate", "adjust");
        String orders = table("AUDIT", "ORDERS");
        assertThat(indexed.tableIds()).containsExactly(orders);
        assertThat(indexed.from(adjust)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple("writes", orders, Confidence.HEURISTIC));
        assertSingleSupport(indexed.link(adjust, "writes", orders), path("QualifiedUpdateMapper.xml"), 2,
                Confidence.HEURISTIC);
        assertFallback(indexed, adjust, true);
    }

    @Test
    void fallbackFunctionAndPseudoTableExclusionsDoNotImplyCompleteZeroLineage() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("NoRecoverableMapper.xml", "sample.NoRecoverable", """
                <select id="find">SELECT 1 FROM DUAL JOIN public.table_func(1) f ON true WHERE details IS JSON OBJECT</select>
                """);

        var indexed = fixture.index();
        String find = statementId("sample.NoRecoverable", "find");
        assertThat(indexed.tableIds()).isEmpty();
        assertThat(indexed.from(find)).isEmpty();
        assertThat(analysis(indexed.artifact(find))).containsEntry("dependencies", List.of());
        assertThat(indexed.artifact(find).fields()).containsEntry("tables", List.of());
        assertFallback(indexed, find, false);
    }

    @Test
    void oneDependencyCanHaveFallbackAndPrimarySupportFromSeparateSourceFiles() throws IOException {
        var fixture = new MyBatisSql420Fixture(project);
        fixture.mapper("UnsupportedArmMapper.xml", "sample.UnsupportedArm", """
                <sql id="query">SELECT id FROM sales.orders WHERE details IS JSON OBJECT</sql>
                """);
        fixture.mapper("PrimaryArmMapper.xml", "sample.PrimaryArm", """
                <sql id="query">SELECT id FROM sales.orders WHERE id=1</sql>
                """);
        fixture.mapper("MixedMapper.xml", "sample.Mixed", """
                <select id="find">
                  <choose>
                    <when test="special"><include refid="sample.UnsupportedArm.query"/></when>
                    <otherwise><include refid="sample.PrimaryArm.query"/></otherwise>
                  </choose>
                </select>
                """);

        var indexed = fixture.index();
        String find = statementId("sample.Mixed", "find");
        String orders = table("SALES", "ORDERS");
        assertThat(indexed.tableIds()).containsExactly(orders);
        assertThat(indexed.from(find)).extracting(Link::type, Link::targetId, Link::confidence)
                .containsExactly(tuple("reads", orders, Confidence.INFERRED));
        Link link = indexed.link(find, "reads", orders);
        assertThat(link.evidence()).extracting(Evidence::sourcePath, Evidence::lineStart, Evidence::lineEnd,
                Evidence::confidence, Evidence::reason).containsExactly(
                        tuple(path("PrimaryArmMapper.xml"), 2, 2, Confidence.INFERRED, "SQL table reference"),
                        tuple(path("UnsupportedArmMapper.xml"), 2, 2, Confidence.HEURISTIC,
                                "SQL table reference from guarded fallback"));
        assertThat(support(link)).extracting(item -> item.get("provenance"), item -> item.get("fallbackReason"),
                item -> item.get("variant")).containsExactly(
                        tuple("REGEX_FALLBACK", "parse_error", 0), tuple("JSQLPARSER", null, 1));
        assertThat(support(link).getFirst()).containsEntry("conditions", List.of(
                guard("when", 4, 0, true),
                include("sample.UnsupportedArm.query", "UnsupportedArmMapper.xml", 4, 1)));
        assertThat(support(link).getLast()).containsEntry("conditions", List.of(
                guard("when", 4, 0, false),
                guard("otherwise", 5, 2, true),
                include("sample.PrimaryArm.query", "PrimaryArmMapper.xml", 5, 3)));
        assertThat(dependency(link)).containsEntry("applicability", "UNKNOWN").containsEntry("omittedSupportCount", 0);
        assertThat(indexed.tableEvidence(orders)).containsExactlyInAnyOrderElementsOf(link.evidence());
        assertFallback(indexed, find, true);
    }

    private static Map<String, Object> guard(String kind, int line, int ordinal, boolean outcome) {
        return Map.of("path", path("MixedMapper.xml"), "lineStart", line, "lineEnd", line,
                "precision", "PARTIAL_LINE", "kind", kind, "branch", ordinal, "outcome", outcome);
    }

    private static Map<String, Object> include(String key, String file, int line, int ordinal) {
        return Map.of("path", path("MixedMapper.xml"), "lineStart", line, "lineEnd", line,
                "precision", "PARTIAL_LINE", "kind", "include", "branch", ordinal, "includeKey", key,
                "fragmentPath", path(file), "fragmentLineStart", 2, "fragmentLineEnd", 2);
    }

    private static void assertFallback(MyBatisSql420Fixture.Index indexed, String statement, boolean emitted) {
        assertThat(analysis(indexed.artifact(statement))).containsEntry("coverage", "INCOMPLETE")
                .containsEntry("reasonCodes", List.of("parse_error"));
        assertThat(indexed.diagnosticsFor(statement)).extracting(Diagnostic::code,
                diagnostic -> diagnostic.details().get("reason"), diagnostic -> diagnostic.details().get("targetEmitted"))
                .containsExactlyInAnyOrder(tuple("mybatis.dynamic_sql_unresolved", "parse_error", emitted),
                        tuple("mybatis.sql_fallback", "parse_error", emitted));
    }
}
