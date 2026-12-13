package io.effective.retrieval.plugin.sql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SqlSchemaReverseLinkExtractorTest {

    private final SqlSchemaReverseLinkExtractor extractor = new SqlSchemaReverseLinkExtractor();

    @Test
    void selectStatementEmitsTableReadByLink() {
        Artifact table = table("db.table:CUSTOMER", "CUSTOMER");
        Artifact stmt = statement("mybatis.statement:findCustomer",
                "SELECT", List.of("CUSTOMER"));

        List<Link> links = extractor.extract(List.of(table), List.of(stmt));

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.type()).isEqualTo("table.read_by");
        assertThat(link.sourceId()).isEqualTo(table.id());
        assertThat(link.targetId()).isEqualTo(stmt.id());
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.producer()).isEqualTo("sql-schema");
        assertThat(link.fields()).containsEntry("sqlType", "SELECT")
                .containsEntry("tableName", "CUSTOMER");
    }

    @Test
    void insertUpdateDeleteEmitTableWrittenByLink() {
        Artifact table = table("db.table:CUSTOMER", "CUSTOMER");
        Artifact insertStmt = statement("mybatis.statement:insertCustomer",
                "INSERT", List.of("CUSTOMER"));
        Artifact updateStmt = statement("mybatis.statement:updateCustomer",
                "UPDATE", List.of("CUSTOMER"));
        Artifact deleteStmt = statement("mybatis.statement:deleteCustomer",
                "DELETE", List.of("CUSTOMER"));

        List<Link> links = extractor.extract(List.of(table),
                List.of(insertStmt, updateStmt, deleteStmt));

        assertThat(links).hasSize(3);
        assertThat(links).extracting(Link::type)
                .containsOnly("table.written_by");
        assertThat(links).extracting(Link::targetId)
                .containsExactlyInAnyOrder("mybatis.statement:insertCustomer",
                        "mybatis.statement:updateCustomer", "mybatis.statement:deleteCustomer");
    }

    @Test
    void d12SplitPreservesReadVsWriteDirectionality() {
        // Critical D12 assertion: a single table referenced by both SELECT and
        // UPDATE statements produces TWO different link types, NOT a collapsed
        // table.referenced_by type. Agents can filter by linkType to answer
        // "what writes to X" without post-traversal filter.
        Artifact table = table("db.table:CUSTOMER", "CUSTOMER");
        Artifact reader = statement("mybatis.statement:findCustomer", "SELECT", List.of("CUSTOMER"));
        Artifact writer = statement("mybatis.statement:updateCustomer", "UPDATE", List.of("CUSTOMER"));

        List<Link> links = extractor.extract(List.of(table), List.of(reader, writer));

        assertThat(links).hasSize(2);
        assertThat(links).extracting(Link::type)
                .containsExactlyInAnyOrder("table.read_by", "table.written_by");
    }

    @Test
    void statementReferencingMultipleTablesEmitsOneLinkPerTable() {
        Artifact customer = table("db.table:CUSTOMER", "CUSTOMER");
        Artifact audit = table("db.table:AUDIT", "AUDIT");
        Artifact stmt = statement("mybatis.statement:updateBoth", "UPDATE",
                List.of("CUSTOMER", "AUDIT"));

        List<Link> links = extractor.extract(List.of(customer, audit), List.of(stmt));

        assertThat(links).hasSize(2);
        assertThat(links).extracting(Link::sourceId)
                .containsExactlyInAnyOrder("db.table:CUSTOMER", "db.table:AUDIT");
        assertThat(links).extracting(Link::type).containsOnly("table.written_by");
    }

    @Test
    void evidenceCarriesStatementLineProducerSqlSchemaPerD11() {
        Artifact table = table("db.table:CUSTOMER", "CUSTOMER");
        Artifact stmt = statementAtLine("mybatis.statement:findCustomer",
                "SELECT", List.of("CUSTOMER"), 42);

        Link link = extractor.extract(List.of(table), List.of(stmt)).get(0);

        Evidence ev = link.evidence().get(0);
        assertThat(ev.producer()).isEqualTo("sql-schema"); // D11: owning plugin
        assertThat(ev.sourcePath()).isEqualTo(stmt.sourceLocation());
        assertThat(ev.lineStart()).isEqualTo(42);
        assertThat(ev.confidence()).isEqualTo(Confidence.INFERRED); // D10: BOTH Link AND Evidence
    }

    @Test
    void statementReferencingUnknownTableEmitsNoLink() {
        Artifact knownTable = table("db.table:CUSTOMER", "CUSTOMER");
        Artifact stmt = statement("mybatis.statement:findUnknown",
                "SELECT", List.of("UNKNOWN_TABLE"));

        assertThat(extractor.extract(List.of(knownTable), List.of(stmt))).isEmpty();
    }

    @Test
    void statementWithMissingSqlTypeOrTablesIsSkipped() {
        Artifact table = table("db.table:CUSTOMER", "CUSTOMER");
        Map<String, Object> noSqlType = new LinkedHashMap<>();
        noSqlType.put("tables", List.of("CUSTOMER"));
        Artifact missingSqlType = statementWithFields("mybatis.statement:bad1", noSqlType);

        Map<String, Object> noTables = new LinkedHashMap<>();
        noTables.put("sqlType", "SELECT");
        Artifact missingTables = statementWithFields("mybatis.statement:bad2", noTables);

        assertThat(extractor.extract(List.of(table), List.of(missingSqlType, missingTables))).isEmpty();
    }

    @Test
    void tableNameMatchingIsCaseInsensitive() {
        Artifact table = table("db.table:CUSTOMER", "CUSTOMER");
        Artifact stmt = statement("mybatis.statement:lowercase",
                "SELECT", List.of("customer"));

        List<Link> links = extractor.extract(List.of(table), List.of(stmt));

        assertThat(links).hasSize(1);
        assertThat(links.get(0).fields()).containsEntry("tableName", "CUSTOMER");
    }

    @Test
    void unknownSqlVerbIsSkipped() {
        Artifact table = table("db.table:CUSTOMER", "CUSTOMER");
        Artifact stmt = statement("mybatis.statement:weird",
                "TRUNCATE", List.of("CUSTOMER")); // not in READ_VERBS or WRITE_VERBS

        assertThat(extractor.extract(List.of(table), List.of(stmt))).isEmpty();
    }

    @Test
    void emptyInputsReturnEmptyList() {
        assertThat(extractor.extract(List.of(), List.of())).isEmpty();
    }

    @Test
    void analyzedDependenciesUseCanonicalIdsAndRolesIndependentOfTheMapperVerb() {
        Artifact source = table("db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS", "orders");
        Artifact destination = table("db.table:catalog=@missing;schema=u:AUDIT;table=u:ORDERS", "orders");
        Artifact unrelated = table("db.table:catalog=@missing;schema=u:OTHER;table=u:ORDERS", "orders");
        var reader = support("src/main/resources/mappers/SharedFragment.xml", 14, 17, "HEURISTIC");
        var writer = support("src/main/resources/mappers/CustomerMapper.xml", 4, 4, "INFERRED");
        Artifact stmt = analyzedStatement(List.of(
                dependency(source.id(), "reads", "HEURISTIC", List.of(reader)),
                dependency(destination.id(), "writes", "INFERRED", List.of(writer))));

        List<Link> links = extractor.extract(List.of(source, destination, unrelated), List.of(stmt));

        assertThat(links).extracting(Link::sourceId, Link::targetId, Link::type, Link::confidence)
                .containsExactlyInAnyOrder(
                        tuple(source.id(), stmt.id(), "table.read_by", Confidence.HEURISTIC),
                        tuple(destination.id(), stmt.id(), "table.written_by", Confidence.INFERRED));
        assertThat(links).filteredOn(link -> link.sourceId().equals(source.id())).singleElement()
                .satisfies(link -> {
                    assertThat(link.fields()).containsEntry("sqlType", "INSERT").containsEntry("tableName", "ORDERS");
                    assertThat(link.producer()).isEqualTo("sql-schema");
                    assertThat(link.evidence()).containsExactly(new Evidence("mybatis",
                            "src/main/resources/mappers/SharedFragment.xml", 14, 17, null,
                            "SQL table reference from guarded fallback", Confidence.HEURISTIC,
                            EvidencePrecision.PARTIAL_LINE));
                });
        assertThat(links).filteredOn(link -> link.sourceId().equals(destination.id())).singleElement()
                .satisfies(link -> assertThat(link.evidence()).containsExactly(new Evidence("mybatis",
                        "src/main/resources/mappers/CustomerMapper.xml", 4, 4, null,
                        "SQL table reference", Confidence.INFERRED, EvidencePrecision.PARTIAL_LINE)));
    }

    @Test
    void currentAnalysisPresenceDisablesLegacyGuessingForUnresolvedOrMalformedResults() {
        Artifact source = table("db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS", "orders");
        var goodSupport = support("src/main/resources/mappers/CustomerMapper.xml", 3, 3, "INFERRED");
        Artifact unsupported = analyzedStatement(List.of());
        Artifact malformed = analyzedStatement(List.of(
                dependency(source.id(), "mentions", "INFERRED", List.of(goodSupport)),
                dependency("db.table:catalog=@missing;schema=u:OTHER;table=u:ORDERS", "reads", "INFERRED",
                        List.of(goodSupport)),
                dependency(source.id(), "reads", "INFERRED",
                        List.of(support("../outside.xml", 3, 3, "INFERRED"))),
                dependency(source.id(), "reads", "INFERRED",
                        List.of(support("src/main/resources/mappers/CustomerMapper.xml", 0, 3, "INFERRED"))),
                dependency(source.id(), "reads", "INFERRED",
                        List.of(support("src/main/resources/mappers/CustomerMapper.xml", 5, 4, "INFERRED"))),
                dependency(source.id(), "reads", "INFERRED",
                        List.of(support("src/main/resources/mappers/CustomerMapper.xml", 3, 3, "HEURISTIC")))));
        Artifact wrongShape = statementWithFields("mybatis.statement:wrongShape",
                Map.of("sqlType", "SELECT", "tables", List.of("orders"), "mybatis.analysis", "malformed"));

        for (Artifact statement : List.of(unsupported, malformed, wrongShape)) {
            assertThat(extractor.extract(List.of(source), List.of(statement))).as(statement.fields().toString())
                    .isEmpty();
        }
    }

    @Test
    void reverseProjectionKeepsBothBandsWhenBothSupportTheSameDependency() {
        Artifact source = table("db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS", "orders");
        String mapper = "src/main/resources/mappers/CustomerMapper.xml";
        Map<String, Object> fallback = support(mapper, 10, 12, "HEURISTIC");
        Map<String, Object> primary = support(mapper, 14, 14, "INFERRED");
        Artifact stmt = analyzedStatement(List.of(
                dependency(source.id(), "reads", "INFERRED", List.of(fallback, primary, primary))));

        assertThat(extractor.extract(List.of(source), List.of(stmt))).singleElement().satisfies(link -> {
            assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(link.evidence()).extracting(Evidence::sourcePath, Evidence::lineStart,
                    Evidence::lineEnd, Evidence::confidence).containsExactly(
                            tuple(mapper, 14, 14, Confidence.INFERRED),
                            tuple(mapper, 10, 12, Confidence.HEURISTIC));
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"/absolute/Mapper.xml", "C:/outside/Mapper.xml", "src\\Mapper.xml",
        "src/../../outside/Mapper.xml", "src/mapper\n.xml", " "})
    void unsafeEvidencePathsCannotBePublished(String path) {
        Artifact source = table("db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS", "orders");
        Artifact stmt = analyzedStatement(List.of(
                dependency(source.id(), "reads", "INFERRED", List.of(support(path, 1, 1, "INFERRED")))));

        assertThat(extractor.extract(List.of(source), List.of(stmt))).isEmpty();
    }

    @Test
    void analyzedReferencesCannotBindAnExactLegacyAliasIdOrUnknownBand() {
        Artifact legacy = table("db.table:ORDERS", "orders");
        Artifact current = table("db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS", "orders");
        var evidence = List.of(support("src/main/resources/mappers/CustomerMapper.xml", 3, 3, "INFERRED"));
        Artifact stmt = analyzedStatement(List.of(
                dependency(legacy.id(), "reads", "INFERRED", evidence),
                dependency(current.id(), "reads", "EXACT", evidence)));

        assertThat(extractor.extract(List.of(legacy, current), List.of(stmt))).isEmpty();
    }

    @Test
    void malformedSupportAndDependencyEntriesDoNotCreateUnverifiedEvidence() {
        Artifact source = table("db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS", "orders");
        String mapper = "src/main/resources/mappers/CustomerMapper.xml";
        Map<String, Object> wrongProvenance = Map.of("provenance", "REGEX_FALLBACK", "confidence", "INFERRED",
                "evidence", Map.of("path", mapper, "lineStart", 9, "lineEnd", 9, "precision", "PARTIAL_LINE"));
        Map<String, Object> wrongPrecision = persistedSupport(mapper, 8, 8, "UNSUPPORTED_PRECISION");
        Map<String, Object> nonIntegralLine = persistedSupport(mapper, 7.5, 9, "EXACT_RANGE");
        Map<String, Object> outOfRangeLine = persistedSupport(mapper, 7L, Long.MAX_VALUE, "EXACT_RANGE");
        Map<String, Object> valid = persistedSupport(mapper, 22L, 24L, "EXACT_RANGE");
        Artifact stmt = statementWithFields("mybatis.statement:mixed", Map.of(
                "tables", List.of("orders"), "mybatis.analysis", Map.of("dependencies", List.of(
                        "invalid entry",
                        Map.of("direction", "reads"),
                        Map.of("targetId", source.id(), "support", List.of(valid)),
                        Map.of("targetId", source.id(), "direction", "reads", "support", "invalid support"),
                        Map.of("targetId", source.id(), "direction", "reads", "confidence", "INFERRED", "support",
                                List.of("invalid item", Map.of("confidence", "INFERRED"),
                                        Map.of("evidence", Map.of("lineStart", 3, "lineEnd", 3)),
                                        Map.of("evidence", Map.of("path", mapper, "lineStart", 3, "lineEnd", 3)),
                                        wrongProvenance, wrongPrecision, nonIntegralLine, outOfRangeLine, valid))))));

        assertThat(extractor.extract(List.of(source), List.of(stmt))).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("table.read_by");
            assertThat(link.fields()).containsExactlyEntriesOf(Map.of("tableName", "ORDERS"));
            assertThat(link.evidence()).containsExactly(new Evidence("mybatis", mapper, 22, 24, null,
                    "SQL table reference", Confidence.INFERRED, EvidencePrecision.EXACT_RANGE));
        });
    }

    private static Map<String, Object> persistedSupport(String path, Number start, Number end, String precision) {
        return Map.of("confidence", "INFERRED", "provenance", "JSQLPARSER",
                "evidence", Map.of("path", path, "lineStart", start, "lineEnd", end, "precision", precision));
    }

    private static Artifact analyzedStatement(List<Map<String, Object>> dependencies) {
        return statementWithFields("mybatis.statement:moveOrders", Map.of(
                "sqlType", "INSERT", "tables", List.of("orders"),
                "mybatis.analysis", Map.of("coverage", "INCOMPLETE", "dependencies", dependencies)));
    }

    private static Map<String, Object> dependency(String tableId, String direction, String confidence,
            List<Map<String, Object>> support) {
        return Map.of("targetId", tableId, "direction", direction, "confidence", confidence, "support", support);
    }

    private static Map<String, Object> support(String path, int start, int end, String confidence) {
        return Map.of("confidence", confidence, "provenance",
                "HEURISTIC".equals(confidence) ? "REGEX_FALLBACK" : "JSQLPARSER",
                "evidence", Map.of("path", path, "lineStart", start, "lineEnd", end, "precision", "PARTIAL_LINE"));
    }

    private static Artifact table(String id, String name) {
        return new Artifact(id, "db.table", "root", name, name,
                "Table " + name, name, "src/main/resources/db/schema.sql",
                Map.of(), "sql-schema", "artifacts-1",
                List.of(new Evidence("sql-schema", "src/main/resources/db/schema.sql",
                        1, 4, "", "create table", Confidence.EXACT)));
    }

    private static Artifact statement(String id, String sqlType, List<String> tables) {
        return statementAtLine(id, sqlType, tables, 1);
    }

    private static Artifact statementAtLine(String id, String sqlType, List<String> tables, int line) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("sqlType", sqlType);
        fields.put("tables", tables);
        return new Artifact(id, "mybatis.statement", "root", id, id,
                "MyBatis " + sqlType + " statement", id,
                "src/main/resources/mappers/CustomerMapper.xml", fields,
                "mybatis", "artifacts-1",
                List.of(new Evidence("mybatis", "src/main/resources/mappers/CustomerMapper.xml",
                        line, line, "", "statement", Confidence.EXACT)));
    }

    private static Artifact statementWithFields(String id, Map<String, Object> fields) {
        return new Artifact(id, "mybatis.statement", "root", id, id,
                "MyBatis statement", id,
                "src/main/resources/mappers/CustomerMapper.xml", fields,
                "mybatis", "artifacts-1",
                List.of(new Evidence("mybatis", "src/main/resources/mappers/CustomerMapper.xml",
                        1, 1, "", "statement", Confidence.EXACT)));
    }
}
