package io.effective.retrieval.core.api.sql;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.sql.SqlTableReferenceExtractor.Residue;
import io.effective.retrieval.core.api.sql.SqlTableReferenceExtractor.Result;
import io.effective.retrieval.core.api.sql.SqlTableReferenceExtractor.SalvagedRef;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 288 (T002/T003) — the bulk of the test LOC. Parameterized-by-hand positive cases (each a
 * distinct salvage behavior, exact minted-identity/band asserted) and every negative control
 * (each an exact-ZERO / exact-residue assertion, never a fabricated table) plus the genericity guard
 * (AC-014 / SC-005).
 */
class SqlTableReferenceExtractorTest {

    // ---- SQL detection (FR-001, AC-001) ----

    @Test
    void selectIsDetectedAsSql() {
        Result result = SqlTableReferenceExtractor.salvage("SELECT id FROM CMS_RESOURCES");
        assertThat(result.refs()).extracting(r -> r.identity().qualifiedName()).containsExactly("CMS_RESOURCES");
    }

    @Test
    void lowercaseSelectIsDetectedCaseInsensitively() {
        // FR-001 mandates case-INSENSITIVE detection: a lowercase leading verb is SQL too.
        Result result = SqlTableReferenceExtractor.salvage("select id from cms_resources");
        assertThat(result.refs()).extracting(r -> r.identity().qualifiedName()).containsExactly("cms_resources");
    }

    @Test
    void mixedCaseFromKeywordIsStillRecognizedAsAnAnchor() {
        // The anchor patterns (FROM/JOIN/etc.) are case-insensitive too, independent of the leading-verb
        // gate checked above.
        Result result = SqlTableReferenceExtractor.salvage("SELECT id From CMS_RESOURCES");
        assertThat(result.refs()).extracting(r -> r.identity().qualifiedName()).containsExactly("CMS_RESOURCES");
    }

    @Test
    void innerJoinKeywordIsRecognizedAsAReadAnchorDistinctFromPlainJoin() {
        Result result = SqlTableReferenceExtractor.salvage(
                "SELECT * FROM a INNER JOIN b ON a.id = b.id");
        assertThat(result.refs()).extracting(r -> r.identity().qualifiedName()).containsExactly("a", "b");
        assertThat(result.refs()).allSatisfy(ref -> assertThat(ref.linkType()).isEqualTo("reads"));
    }

    @Test
    void selectModeIsWordAnchoredRejected() {
        assertThat(SqlTableReferenceExtractor.salvage("SELECT_MODE").isEmpty()).isTrue();
    }

    @Test
    void updatedAtIsWordAnchoredRejected() {
        assertThat(SqlTableReferenceExtractor.salvage("UPDATED_AT").isEmpty()).isTrue();
    }

    @Test
    void plainWordEnabledIsRejected() {
        assertThat(SqlTableReferenceExtractor.salvage("enabled").isEmpty()).isTrue();
    }

    @Test
    void blankAndNullValuesAreRejectedWithoutThrowing() {
        assertThat(SqlTableReferenceExtractor.salvage(null).isEmpty()).isTrue();
        assertThat(SqlTableReferenceExtractor.salvage("").isEmpty()).isTrue();
        assertThat(SqlTableReferenceExtractor.salvage("   ").isEmpty()).isTrue();
    }

    @Test
    void plainNumberIsRejected() {
        assertThat(SqlTableReferenceExtractor.salvage("42").isEmpty()).isTrue();
    }

    @Test
    void leadingWhitespaceBeforeTheVerbIsToleratedByTheSqlDetectionGate() {
        Result result = SqlTableReferenceExtractor.salvage("   SELECT * FROM CMS_RESOURCES");
        assertThat(result.refs()).extracting(r -> r.identity().qualifiedName()).containsExactly("CMS_RESOURCES");
    }

    @Test
    void redactedValueIsRejectedAsNonSql() {
        assertThat(SqlTableReferenceExtractor.salvage("[REDACTED]").isEmpty()).isTrue();
    }

    // ---- read extraction: alias / comma-join / qualified / quoted / CTE / comment noise (FR-002/004/004a, AC-002) ----

    @Test
    void aliasIsStrippedFromUnqualifiedRead() {
        Result result = SqlTableReferenceExtractor.salvage("SELECT * FROM CMS_RESOURCES r");
        assertThat(result.refs()).singleElement().satisfies(ref -> {
            assertThat(ref.identity().qualifiedName()).isEqualTo("CMS_RESOURCES");
            assertThat(ref.linkType()).isEqualTo("reads");
            assertThat(ref.confidence()).isEqualTo(Confidence.INFERRED);
        });
    }

    @Test
    void commaJoinListSplitsIntoBothTables() {
        Result result = SqlTableReferenceExtractor.salvage("SELECT * FROM orders o, line_item li");
        assertThat(result.refs()).extracting(r -> r.identity().qualifiedName())
                .containsExactly("orders", "line_item");
        assertThat(result.refs()).allSatisfy(ref -> assertThat(ref.confidence()).isEqualTo(Confidence.INFERRED));
    }

    @Test
    void schemaQualifiedReadEncodesSchemaComponent() {
        Result result = SqlTableReferenceExtractor.salvage("SELECT * FROM CMS.CMS_RESOURCES");
        assertThat(result.refs()).singleElement().satisfies(ref ->
                assertThat(ref.identity().id())
                        .isEqualTo("db.table:catalog=@missing;schema=u:CMS;table=u:CMS_RESOURCES"));
    }

    @Test
    void catalogSchemaQualifiedReadEncodesAllThreeComponents() {
        Result result = SqlTableReferenceExtractor.salvage("SELECT * FROM CAT.CMS.T");
        assertThat(result.refs()).singleElement().satisfies(ref ->
                assertThat(ref.identity().id())
                        .isEqualTo("db.table:catalog=u:CAT;schema=u:CMS;table=u:T"));
    }

    @Test
    void quotedIdentifierEncodesQuotedComponent() {
        Result result = SqlTableReferenceExtractor.salvage("SELECT * FROM \"Order\"");
        assertThat(result.refs()).singleElement().satisfies(ref ->
                assertThat(ref.identity().id())
                        .isEqualTo("db.table:catalog=@missing;schema=@missing;table=q:Order"));
    }

    @Test
    void cteDefinitionIsStrippedSoOnlyTheRealTableIsRead() {
        Result result = SqlTableReferenceExtractor.salvage(
                "WITH c AS (SELECT * FROM base) SELECT * FROM real_t");
        assertThat(result.refs()).extracting(r -> r.identity().qualifiedName()).containsExactly("real_t");
    }

    @Test
    void blockCommentAndLineCommentNoiseDoNotProduceExtraReads() {
        Result result = SqlTableReferenceExtractor.salvage("SELECT /*x*/ id FROM T -- y");
        assertThat(result.refs()).extracting(r -> r.identity().qualifiedName()).containsExactly("T");
    }

    // ---- write extraction: all verbs (FR-003, AC-003) ----

    @Test
    void insertIntoProducesSingleWriteReference() {
        Result result = SqlTableReferenceExtractor.salvage("INSERT INTO CMS_LOG (id) VALUES (1)");
        assertThat(result.refs()).singleElement().satisfies(ref -> {
            assertThat(ref.identity().qualifiedName()).isEqualTo("CMS_LOG");
            assertThat(ref.linkType()).isEqualTo("writes");
        });
    }

    @Test
    void updateSetProducesSingleWriteReferenceAndNoPhantomRead() {
        Result result = SqlTableReferenceExtractor.salvage("UPDATE CMS_USERS SET active = 1");
        assertThat(result.refs()).extracting(SalvagedRef::linkType).containsExactly("writes");
        assertThat(result.refs()).extracting(r -> r.identity().qualifiedName()).containsExactly("CMS_USERS");
    }

    @Test
    void deleteFromProducesSingleWriteReference() {
        Result result = SqlTableReferenceExtractor.salvage("DELETE FROM CMS_LOCKS WHERE id = 1");
        assertThat(result.refs()).singleElement().satisfies(ref -> {
            assertThat(ref.identity().qualifiedName()).isEqualTo("CMS_LOCKS");
            assertThat(ref.linkType()).isEqualTo("writes");
        });
    }

    @Test
    void mergeIntoProducesSingleWriteReferenceAndDoesNotScanEmbeddedUpdate() {
        Result result = SqlTableReferenceExtractor.salvage(
                "MERGE INTO CMS_OFFLINE USING src ON (1=1) WHEN MATCHED THEN UPDATE SET x=1");
        assertThat(result.refs()).singleElement().satisfies(ref -> {
            assertThat(ref.identity().qualifiedName()).isEqualTo("CMS_OFFLINE");
            assertThat(ref.linkType()).isEqualTo("writes");
        });
    }

    @Test
    void replaceIntoProducesSingleWriteReference() {
        Result result = SqlTableReferenceExtractor.salvage("REPLACE INTO CMS_ONLINE (id) VALUES (1)");
        assertThat(result.refs()).singleElement().satisfies(ref -> {
            assertThat(ref.identity().qualifiedName()).isEqualTo("CMS_ONLINE");
            assertThat(ref.linkType()).isEqualTo("writes");
        });
    }

    @Test
    void chainedMultipleCteDefinitionsAreAllStrippedLeavingOnlyTheRealTable() {
        // "Repeated for chained CTEs" (stripCteDefinitions): TWO CTE definitions in one value, neither
        // of whose names may leak into table position.
        Result result = SqlTableReferenceExtractor.salvage(
                "WITH a AS (SELECT * FROM x), b AS (SELECT * FROM y) SELECT * FROM real_t");
        assertThat(result.refs()).extracting(r -> r.identity().qualifiedName()).containsExactly("real_t");
    }

    @Test
    void repeatedMacroTokenWithinOneValueDedupesToASingleResidue() {
        // Per-value residue dedup is BY TOKEN (FR-013/data-model §1): the SAME macro appearing twice in
        // one value contributes exactly one residue, not two.
        Result result = SqlTableReferenceExtractor.salvage(
                "SELECT * FROM ${tbl} a JOIN ${tbl} b ON a.id = b.id");
        assertThat(result.refs()).isEmpty();
        assertThat(result.residues()).singleElement()
                .satisfies(residue -> assertThat(residue.token()).isEqualTo("${tbl}"));
    }

    // ---- WITH-prefixed direction: effective verb after CTE strip (FR-001a, AC-003a) ----

    @Test
    void withPrefixedInsertEmitsSingleWriteAndZeroCteReads() {
        Result result = SqlTableReferenceExtractor.salvage(
                "WITH c AS (SELECT * FROM base) INSERT INTO T (id) VALUES (1)");
        assertThat(result.refs()).singleElement().satisfies(ref -> {
            assertThat(ref.identity().qualifiedName()).isEqualTo("T");
            assertThat(ref.linkType()).isEqualTo("writes");
        });
    }

    @Test
    void withPrefixedUpdateEmitsSingleWriteAndZeroCteReads() {
        Result result = SqlTableReferenceExtractor.salvage(
                "WITH c AS (SELECT * FROM base) UPDATE T SET x=1");
        assertThat(result.refs()).singleElement().satisfies(ref -> {
            assertThat(ref.identity().qualifiedName()).isEqualTo("T");
            assertThat(ref.linkType()).isEqualTo("writes");
        });
    }

    @Test
    void withPrefixedDeleteEmitsSingleWriteAndZeroCteReads() {
        Result result = SqlTableReferenceExtractor.salvage(
                "WITH c AS (SELECT * FROM base) DELETE FROM T WHERE id=1");
        assertThat(result.refs()).singleElement().satisfies(ref -> {
            assertThat(ref.identity().qualifiedName()).isEqualTo("T");
            assertThat(ref.linkType()).isEqualTo("writes");
        });
    }

    @Test
    void withPrefixedInsertSelectWritesTargetNotReadsSource() {
        // FR-001a: a WITH-prefixed `INSERT INTO T SELECT ... FROM src` must classify as a WRITE to
        // the INSERT target T, NOT a READ of the SELECT's own data-source table. The prior
        // stripCteDefinitions over-blanked past "INSERT INTO T" up to the INSERT's inner SELECT
        // (mistaking it for "the surviving SELECT after WITH"), losing the write entirely and
        // misclassifying the value as a read of `staging`. The under-read of `staging` itself is an
        // ACCEPTED Non-Goal (effective-verb=insert routes to writes only) — only the lost write is a bug.
        Result result = SqlTableReferenceExtractor.salvage(
                "WITH c AS (SELECT 1) INSERT INTO orders SELECT * FROM staging");
        assertThat(result.refs()).singleElement().satisfies(ref -> {
            assertThat(ref.identity().qualifiedName()).isEqualTo("orders");
            assertThat(ref.linkType()).isEqualTo("writes");
            assertThat(ref.confidence()).isEqualTo(Confidence.INFERRED);
        });
    }

    @Test
    void withPrefixedMergeEmitsSingleWriteAndDoesNotDoubleCountViaEmbeddedUpdate() {
        // Regression guard for the effective-verb leftmost-match fix (VERB_ANYWHERE): a WITH-prefixed
        // MERGE whose WHEN MATCHED clause embeds "UPDATE SET" must NOT also scan UPDATE_TABLE (that
        // would spuriously double the write, exactly the bug the DELETE-after-CTE case exposed).
        Result result = SqlTableReferenceExtractor.salvage(
                "WITH c AS (SELECT * FROM base) MERGE INTO T USING s ON (1=1) WHEN MATCHED THEN UPDATE SET x=1");
        assertThat(result.refs()).singleElement().satisfies(ref -> {
            assertThat(ref.identity().qualifiedName()).isEqualTo("T");
            assertThat(ref.linkType()).isEqualTo("writes");
        });
    }

    // ---- word-anchored SQL detection for every leading verb, not just SELECT/UPDATE (FR-001) ----

    @Test
    void deletedAsABareValueIsWordAnchoredRejected() {
        assertThat(SqlTableReferenceExtractor.salvage("DELETED_FLAG").isEmpty()).isTrue();
    }

    @Test
    void mergedAsABareValueIsWordAnchoredRejected() {
        assertThat(SqlTableReferenceExtractor.salvage("MERGED_STATUS").isEmpty()).isTrue();
    }

    @Test
    void replacedAsABareValueIsWordAnchoredRejected() {
        assertThat(SqlTableReferenceExtractor.salvage("REPLACED_AT").isEmpty()).isTrue();
    }

    @Test
    void insertedAsABareValueIsWordAnchoredRejected() {
        assertThat(SqlTableReferenceExtractor.salvage("INSERTED_BY").isEmpty()).isTrue();
    }

    // ---- mixed quoting / three-part identifiers (FR-004) ----

    @Test
    void mixedQuotingAcrossCatalogSchemaTableIsHandledPerComponent() {
        Result result = SqlTableReferenceExtractor.salvage("SELECT * FROM CAT.\"Sales\".ORDERS");
        assertThat(result.refs()).singleElement().satisfies(ref ->
                assertThat(ref.identity().id())
                        .isEqualTo("db.table:catalog=u:CAT;schema=q:Sales;table=u:ORDERS"));
    }

    @Test
    void commaListWithAMacroInTheMiddlePartiallySalvagesBothRealTablesAndReportsOneResidue() {
        // Partial salvage inside a comma-JOIN LIST (distinct from the earlier JOIN-clause partial-salvage
        // case): a ${} macro sandwiched between two literal tables must not suppress either literal, and
        // must contribute exactly one residue for itself.
        Result result = SqlTableReferenceExtractor.salvage("SELECT * FROM a, ${b}, c");
        assertThat(result.refs()).extracting(r -> r.identity().qualifiedName()).containsExactly("a", "c");
        assertThat(result.residues()).singleElement()
                .satisfies(residue -> assertThat(residue.token()).isEqualTo("${b}"));
    }

    // ---- Result.isEmpty() contract (FR-013) ----

    @Test
    void resultIsEmptyIsFalseWhenRefsArePresentAndTrueForNonSql() {
        assertThat(SqlTableReferenceExtractor.salvage("SELECT * FROM T").isEmpty()).isFalse();
        assertThat(SqlTableReferenceExtractor.salvage("not sql at all").isEmpty()).isTrue();
    }

    @Test
    void resultIsEmptyIsFalseWhenOnlyAResidueIsPresent() {
        // A table-position macro produces zero refs but one residue: NOT empty (isEmpty() requires BOTH
        // refs and residues empty), so a caller checking isEmpty() alone never silently drops the residue.
        Result result = SqlTableReferenceExtractor.salvage("SELECT * FROM ${x}");
        assertThat(result.refs()).isEmpty();
        assertThat(result.residues()).isNotEmpty();
        assertThat(result.isEmpty()).isFalse();
    }

    // ---- no-fabrication: dynamic table position (FR-008, AC-008) ----

    @Test
    void tablePositionDollarMacroMintsNothingAndReportsResidue() {
        Result result = SqlTableReferenceExtractor.salvage("SELECT * FROM ${tableName}");
        assertThat(result.refs()).isEmpty();
        assertThat(result.residues()).singleElement().satisfies(residue -> {
            assertThat(residue.code()).isEqualTo(SqlTableReferenceExtractor.RESIDUE_DYNAMIC_UNRESOLVED);
            assertThat(residue.token()).isEqualTo("${tableName}");
        });
    }

    @Test
    void tablePositionHashMacroInWritePositionMintsNothingAndReportsResidue() {
        Result result = SqlTableReferenceExtractor.salvage("INSERT INTO #{tbl} (id) VALUES (1)");
        assertThat(result.refs()).isEmpty();
        assertThat(result.residues()).singleElement().satisfies(residue -> {
            assertThat(residue.code()).isEqualTo(SqlTableReferenceExtractor.RESIDUE_DYNAMIC_UNRESOLVED);
            assertThat(residue.token()).isEqualTo("#{tbl}");
        });
    }

    @Test
    void partialSalvageExtractsLiteralTableAndReportsResidueForTheDynamicOne() {
        Result result = SqlTableReferenceExtractor.salvage(
                "SELECT * FROM CMS_RESOURCES a JOIN ${dyn} d ON a.id = d.id");
        assertThat(result.refs()).singleElement().satisfies(ref -> {
            assertThat(ref.identity().qualifiedName()).isEqualTo("CMS_RESOURCES");
            // The value bears a ${} placeholder elsewhere, so the surviving literal ref is HEURISTIC (FR-007).
            assertThat(ref.confidence()).isEqualTo(Confidence.HEURISTIC);
        });
        assertThat(result.residues()).singleElement().satisfies(residue ->
                assertThat(residue.token()).isEqualTo("${dyn}"));
    }

    @Test
    void garbageAfterVerbNeverFabricatesATable() {
        // AC-008: a garbage/unparseable table position must mint NO table AND must surface exactly
        // one dynamic_sql_unresolved residue (via the SAME mechanism ${}/#{} use) so the drop is
        // visible to agents instead of silently vanishing.
        Result result = SqlTableReferenceExtractor.salvage("SELECT @@@ FROM ;");
        assertThat(result.refs()).isEmpty();
        assertThat(result.residues()).singleElement().satisfies(residue ->
                assertThat(residue.code()).isEqualTo(SqlTableReferenceExtractor.RESIDUE_DYNAMIC_UNRESOLVED));
    }

    @Test
    void garbageIdentifierInTablePositionAlsoReportsResidue() {
        // A second, more literal "garbage token" shape (not just a stray delimiter): the FROM anchor
        // is followed by a token that cannot be parsed as any identifier at all.
        Result result = SqlTableReferenceExtractor.salvage("SELECT * FROM @@@garbage");
        assertThat(result.refs()).isEmpty();
        assertThat(result.residues()).singleElement().satisfies(residue -> {
            assertThat(residue.code()).isEqualTo(SqlTableReferenceExtractor.RESIDUE_DYNAMIC_UNRESOLVED);
            assertThat(residue.token()).isEqualTo("@@@garbage");
        });
    }

    // ---- string-literal / comment phantom guard (FR-004a, AC-004b) ----

    @Test
    void stringLiteralContainingFromKeywordIsNotMinted() {
        Result result = SqlTableReferenceExtractor.salvage(
                "SELECT * FROM real_t WHERE x = 'FROM PHANTOM'");
        assertThat(result.refs()).extracting(r -> r.identity().qualifiedName()).containsExactly("real_t");
    }

    @Test
    void lineCommentContainingFromKeywordIsNotMinted() {
        Result result = SqlTableReferenceExtractor.salvage("SELECT * FROM T -- FROM notatable");
        assertThat(result.refs()).extracting(r -> r.identity().qualifiedName()).containsExactly("T");
    }

    // ---- function / dual / derived-table guards (FR-004, AC-004) ----

    @Test
    void dualPseudoTableIsNeverMinted() {
        assertThat(SqlTableReferenceExtractor.salvage("SELECT 1 FROM dual").refs()).isEmpty();
    }

    @Test
    void schemaQualifiedDualIsNotTreatedAsThePseudoTableAndIsMinted() {
        // The pseudo-table guard applies ONLY to a bare, unqualified "dual" — a schema-qualified
        // "sys.dual" names a REAL (if oddly-named) table and must still be salvaged, not silently
        // dropped as if it were the ANSI/Oracle no-op pseudo-table.
        Result result = SqlTableReferenceExtractor.salvage("SELECT 1 FROM sys.dual");
        assertThat(result.refs()).singleElement().satisfies(ref ->
                assertThat(ref.identity().qualifiedName()).isEqualTo("sys.dual"));
    }

    // ---- qualifier-source tagging (Complexity Tracking: the util's own provenance tag) ----

    @Test
    void everySalvagedIdentityCarriesTheConfigSqlQualifierSource() {
        Result result = SqlTableReferenceExtractor.salvage("SELECT * FROM CMS_RESOURCES");
        assertThat(result.refs()).singleElement()
                .satisfies(ref -> assertThat(ref.identity().qualifierSource()).isEqualTo("config.sql"));
    }

    @Test
    void tableValuedFunctionCallInFromPositionIsSkipped() {
        assertThat(SqlTableReferenceExtractor.salvage("SELECT * FROM unnest(x) t").refs()).isEmpty();
    }

    @Test
    void qualifiedFunctionCallInFromPositionIsSkipped() {
        assertThat(SqlTableReferenceExtractor.salvage("SELECT * FROM schema.func(1) f").refs()).isEmpty();
    }

    @Test
    void realTableBesideAFunctionInACommaListIsStillExtracted() {
        Result result = SqlTableReferenceExtractor.salvage("SELECT * FROM real_t, unnest(x) t");
        assertThat(result.refs()).extracting(r -> r.identity().qualifiedName()).containsExactly("real_t");
    }

    @Test
    void lateralDerivedTableAliasIsExcludedButRealTableIsExtracted() {
        Result result = SqlTableReferenceExtractor.salvage(
                "SELECT * FROM real_t LEFT JOIN LATERAL (SELECT 1) x ON true");
        assertThat(result.refs()).extracting(r -> r.identity().qualifiedName()).containsExactly("real_t");
    }

    // ---- confidence banding (FR-007, AC-007) ----

    @Test
    void placeholderOutsideTablePositionBandsTheSurvivingRefHeuristicNotDrop() {
        Result result = SqlTableReferenceExtractor.salvage(
                "SELECT * FROM CMS_RESOURCES WHERE id = ${id}");
        assertThat(result.refs()).singleElement().satisfies(ref -> {
            assertThat(ref.identity().qualifiedName()).isEqualTo("CMS_RESOURCES");
            assertThat(ref.confidence()).isEqualTo(Confidence.HEURISTIC);
        });
        // The macro is outside table position: no residue, it is simply a confidence signal.
        assertThat(result.residues()).isEmpty();
    }

    @Test
    void concatenationDynamicShapeSignalBandsHeuristic() {
        Result result = SqlTableReferenceExtractor.salvage(
                "SELECT * FROM CMS_RESOURCES WHERE note = a || b");
        assertThat(result.refs()).singleElement()
                .extracting(SalvagedRef::confidence).isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void neverBandsExact() {
        Result result = SqlTableReferenceExtractor.salvage("SELECT * FROM CMS_RESOURCES");
        assertThat(result.refs()).extracting(SalvagedRef::confidence).doesNotContain(Confidence.EXACT);
    }

    // ---- truncation guard: conservative at the 2000-char cap (FR-009, AC-009) ----

    @Test
    void boundaryTableTokenAtExactCapIsDroppedWithTruncatedResidue() {
        String prefix = "SELECT * FROM ";
        String table = "A".repeat(SqlTableReferenceExtractor.MAX_VALUE_LENGTH - prefix.length());
        String value = prefix + table;
        assertThat(value).hasSize(SqlTableReferenceExtractor.MAX_VALUE_LENGTH);

        Result result = SqlTableReferenceExtractor.salvage(value);

        assertThat(result.refs()).isEmpty();
        assertThat(result.residues()).singleElement().satisfies(residue -> {
            assertThat(residue.code()).isEqualTo(SqlTableReferenceExtractor.RESIDUE_VALUE_TRUNCATED);
            assertThat(residue.token()).isEqualTo(table);
        });
    }

    @Test
    void nonBoundaryReferenceInSameValueIsUnaffectedByTheBoundaryDrop() {
        String prefix = "SELECT * FROM REAL_T, ";
        String table = "B".repeat(SqlTableReferenceExtractor.MAX_VALUE_LENGTH - prefix.length());
        String value = prefix + table;
        assertThat(value).hasSize(SqlTableReferenceExtractor.MAX_VALUE_LENGTH);

        Result result = SqlTableReferenceExtractor.salvage(value);

        assertThat(result.refs()).extracting(r -> r.identity().qualifiedName()).containsExactly("REAL_T");
        assertThat(result.residues()).singleElement().satisfies(residue ->
                assertThat(residue.code()).isEqualTo(SqlTableReferenceExtractor.RESIDUE_VALUE_TRUNCATED));
    }

    @Test
    void subCapValueIsNeverSubjectToTheTruncationGuard() {
        String prefix = "SELECT * FROM ";
        // One character under the cap: the boundary guard must never fire.
        String table = "A".repeat(SqlTableReferenceExtractor.MAX_VALUE_LENGTH - prefix.length() - 1);
        String value = prefix + table;
        assertThat(value).hasSizeLessThan(SqlTableReferenceExtractor.MAX_VALUE_LENGTH);

        Result result = SqlTableReferenceExtractor.salvage(value);

        assertThat(result.refs()).singleElement()
                .satisfies(ref -> assertThat(ref.confidence()).isEqualTo(Confidence.INFERRED));
        assertThat(result.residues()).isEmpty();
    }

    // ---- T003 (AC-014 / SC-005): the shared util references no config-file / markup / corpus string ----

    @Test
    void utilitySourceReferencesNoConfigFormatMarkupOrCorpusToken() throws IOException {
        Path source = utilitySourceFile();
        String content = Files.readString(source);
        String lower = content.toLowerCase(java.util.Locale.ROOT);

        List<String> forbidden = List.of(
                ".properties",
                "<if",
                "<include",
                "mybatis",
                "ofbiz",
                "delegator",
                "entity-name",
                "opencms",
                "cms_resources");
        for (String token : forbidden) {
            assertThat(lower).as("must not reference forbidden token '%s'", token).doesNotContain(token);
        }
    }

    private static Path utilitySourceFile() {
        Path current = Path.of("").toAbsolutePath().normalize();
        Path moduleRoot = current.getFileName() != null
                && current.getFileName().toString().equals("retrieval-core-api")
                ? current
                : current.resolve("retrieval-core-api");
        return moduleRoot.resolve(
                "src/main/java/io/effective/retrieval/core/api/sql/SqlTableReferenceExtractor.java");
    }

    // ---- Feature 290 (T003/FR-004/AC-006) — looksLikeSql: a DDL-inclusive, broader SQL-shape gate
    // than the private DML/CTE-only SQL_LEAD used by salvage/table-minting. Distinct from salvage: it
    // answers "is this a SQL statement" (the role classifier's question), not "does this name a table".

    @Test
    void looksLikeSqlIsTrueForEachDmlAndCteVerb() {
        assertThat(SqlTableReferenceExtractor.looksLikeSql("SELECT id FROM t")).isTrue();
        assertThat(SqlTableReferenceExtractor.looksLikeSql("INSERT INTO t (id) VALUES (1)")).isTrue();
        assertThat(SqlTableReferenceExtractor.looksLikeSql("UPDATE t SET id = 1")).isTrue();
        assertThat(SqlTableReferenceExtractor.looksLikeSql("DELETE FROM t WHERE id = 1")).isTrue();
        assertThat(SqlTableReferenceExtractor.looksLikeSql("MERGE INTO t USING s ON t.id = s.id")).isTrue();
        assertThat(SqlTableReferenceExtractor.looksLikeSql("REPLACE INTO t (id) VALUES (1)")).isTrue();
        assertThat(SqlTableReferenceExtractor.looksLikeSql("WITH c AS (SELECT 1) SELECT * FROM c")).isTrue();
    }

    @Test
    void looksLikeSqlIsTrueForEachDdlVerb() {
        assertThat(SqlTableReferenceExtractor.looksLikeSql("CREATE TABLE t (id INT)")).isTrue();
        assertThat(SqlTableReferenceExtractor.looksLikeSql("ALTER TABLE t ADD COLUMN c INT")).isTrue();
        assertThat(SqlTableReferenceExtractor.looksLikeSql("DROP TABLE t")).isTrue();
        assertThat(SqlTableReferenceExtractor.looksLikeSql("TRUNCATE TABLE t")).isTrue();
        assertThat(SqlTableReferenceExtractor.looksLikeSql("GRANT SELECT ON t TO u")).isTrue();
    }

    @Test
    void looksLikeSqlIsTrueForVerbLeadWithNoTable() {
        assertThat(SqlTableReferenceExtractor.looksLikeSql("SELECT 1")).isTrue();
    }

    @Test
    void looksLikeSqlIsTrueForCommentThenSelect() {
        assertThat(SqlTableReferenceExtractor.looksLikeSql("/* c */ SELECT 1")).isTrue();
    }

    @Test
    void looksLikeSqlIsFalseForProse() {
        assertThat(SqlTableReferenceExtractor.looksLikeSql("The quick brown fox")).isFalse();
    }

    @Test
    void looksLikeSqlIsFalseForWordAnchoredNearMiss() {
        // "SELECT_MODE" is not a word-anchored "SELECT" (\b requires a non-word boundary).
        assertThat(SqlTableReferenceExtractor.looksLikeSql("SELECT_MODE")).isFalse();
    }

    @Test
    void looksLikeSqlIsFalseForPlainEnabledToken() {
        assertThat(SqlTableReferenceExtractor.looksLikeSql("enabled")).isFalse();
    }

    @Test
    void looksLikeSqlIsFalseForPlainNumber() {
        assertThat(SqlTableReferenceExtractor.looksLikeSql("42")).isFalse();
    }

    @Test
    void looksLikeSqlIsFalseForRedactedMarker() {
        assertThat(SqlTableReferenceExtractor.looksLikeSql("[REDACTED]")).isFalse();
    }

    @Test
    void looksLikeSqlIsFalseForBlankAndNull() {
        assertThat(SqlTableReferenceExtractor.looksLikeSql("")).isFalse();
        assertThat(SqlTableReferenceExtractor.looksLikeSql(null)).isFalse();
    }

    // ---------------------------------------------------------------- feature 355 (FR-006): UPDATE

    private static java.util.List<String> tables(String value) {
        return SqlTableReferenceExtractor.salvage(value).refs().stream()
                .map(r -> r.identity().table().normalized())
                .toList();
    }

    private static java.util.List<String> residueCodes(String value) {
        return SqlTableReferenceExtractor.salvage(value).residues().stream()
                .map(SqlTableReferenceExtractor.Residue::code)
                .toList();
    }

    /**
     * Feature 355 D3. Every other verb needs a SECOND keyword before the identifier — {@code FROM},
     * {@code INTO} — so only {@code UPDATE} can be fooled by prose, because in real SQL the table
     * follows the verb directly. On openmrs-core this minted five bogus tables from UI strings, and a
     * sixth (`UPDATE CONCEPT`) attached a UI string's evidence to the REAL `concept` table.
     */
    @Test
    void aUiStringBeginningWithUpdateIsNotATableReference() {
        assertThat(tables("Update the concept index")).isEmpty();
        assertThat(tables("Update proposed concepts")).isEmpty();
        assertThat(tables("Update concept index")).isEmpty();
    }

    /**
     * The case that kills a bare {@code UPDATE <ident> SET} adjacency rule: {@code set} genuinely IS
     * the next token after {@code the}, and the match is case-insensitive. The ASSIGNMENT is what
     * separates a SQL statement from an English sentence.
     */
    @Test
    void aUiStringContainingTheWordSetIsStillNotATableReference() {
        assertThat(tables("Update the set of concepts")).isEmpty();
        assertThat(tables("Update the settings for this user")).isEmpty();
    }

    @Test
    void arealUpdateStatementStillResolves() {
        assertThat(tables("UPDATE patient SET name = 'x'")).containsExactly("PATIENT");
        assertThat(SqlTableReferenceExtractor.salvage("UPDATE patient SET name = 'x'").refs())
                .singleElement()
                .satisfies(ref -> assertThat(ref.linkType()).isEqualTo("writes"));
    }

    @Test
    void arealUpdateSurvivesNewlinesAndIrregularWhitespace() {
        assertThat(tables("UPDATE\n   patient\n   SET  name\n   = 'x'")).containsExactly("PATIENT");
    }

    @Test
    void aQualifiedOrQuotedUpdateTargetStillResolves() {
        assertThat(tables("UPDATE s.t SET t.c=1")).containsExactly("T");
        assertThat(tables("UPDATE \"tbl\" SET c=1")).containsExactly("tbl");
    }

    /**
     * FR-006a. A value cut at the 2,000-character cap whose {@code SET} fell beyond the cut must take
     * the EXISTING truncation path, not become a confident non-reference: tightening the positive rule
     * must not manufacture a negative out of a statement we know we cannot see the end of.
     */
    @Test
    void anUpdateTruncatedBeforeItsSetClauseIsResidueNotSilence() {
        String padding = "x".repeat(SqlTableReferenceExtractor.MAX_VALUE_LENGTH
                - "UPDATE /*".length() - "*/ patient".length());
        String truncated = "UPDATE /*" + padding + "*/ patient";
        assertThat(truncated).hasSize(SqlTableReferenceExtractor.MAX_VALUE_LENGTH);
        assertThat(residueCodes(truncated))
                .as("the boundary case must stay visible as truncation residue")
                .containsExactly(SqlTableReferenceExtractor.RESIDUE_VALUE_TRUNCATED);
        assertThat(tables(truncated)).isEmpty();
    }

    /**
     * FR-006b. {@code looksLikeSql} answers the role classifier's question and is deliberately NOT
     * changed — a `config.property` whose value begins with a SQL verb keeps whatever role it had,
     * whether or not the value also mints a table.
     */
    @Test
    void looksLikeSqlIsUnchangedByTheUpdateTightening() {
        assertThat(SqlTableReferenceExtractor.looksLikeSql("Update the concept index")).isTrue();
        assertThat(SqlTableReferenceExtractor.looksLikeSql("UPDATE patient SET name = 'x'")).isTrue();
        assertThat(SqlTableReferenceExtractor.looksLikeSql("Delete selected rows")).isTrue();
        assertThat(SqlTableReferenceExtractor.looksLikeSql("just some prose")).isFalse();
    }

    /**
     * Feature 355 final review, I4. The first version of FR-006 required {@code SET} to follow the
     * table IMMEDIATELY, which silently rejected four real {@code UPDATE} forms. Kill criterion 3 did
     * not fire only because neither gated corpus contains a real config-SQL {@code UPDATE} at all —
     * an absence of evidence that would have read as evidence of absence.
     */
    @Test
    void realUpdateFormsWithAliasesAndRowAssignmentsStillResolve() {
        assertThat(tables("UPDATE t AS x SET a = 1")).containsExactly("T");
        assertThat(tables("UPDATE t x SET a = 1")).containsExactly("T");
        assertThat(tables("UPDATE patient SET (a, b) = (1, 2)")).containsExactly("PATIENT");
        assertThat(tables("UPDATE t, u SET t.a = u.b")).contains("T");
    }

    /**
     * A declined {@code UPDATE} target must leave a residue, like every other decline branch in the
     * salvager. Prose beginning "Update" and an UPDATE form the pattern does not know are the same
     * branch, and silence would make them indistinguishable to anyone reading diagnostics.
     */
    @Test
    void aDeclinedUpdateTargetSurfacesAResidue() {
        assertThat(residueCodes("Update the concept index"))
                .containsExactly(SqlTableReferenceExtractor.RESIDUE_DYNAMIC_UNRESOLVED);
        assertThat(tables("Update the concept index")).isEmpty();
    }
}
