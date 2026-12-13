package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.core.api.plugin.RebindingContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class MyBatisWithdrawalsTest {
    private static final String STATEMENT = "mybatis.statement:p.Mapper.read";
    private static final String OTHER_STATEMENT = "mybatis.statement:p.Other.read";
    private static final String PHANTOM = "db.table:catalog=@missing;schema=@missing;table=u:PHANTOM";
    private static final String ORDERS = "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS";
    private static final String XML = "src/main/resources/p/Mapper.xml";
    private static final String JAVA = "src/main/java/p/Mapper.java";
    private static final String SHADOW = "src/main/java/p/Select.java";
    private static final String CONSTANT = "src/main/java/p/Sql.java";
    private static final String FRAGMENT = "src/main/resources/shared/Fragments.xml";
    private static final String COMPETITOR = "src/main/resources/candidate/Fragments.xml";
    private static final String INCLUDE_KEY = "shared.Fragments.orders";
    private static final String LITERAL_SQL = "SELECT 'FROM PHANTOM' AS label FROM sales.orders";
    private static final String MYBATIS = "mybatis";
    private static final String PRIOR = "serving-prior";

    @Test
    void attestsOnlyTheLegacyQuotedTextFalsePositiveWhileKeepingRealTable() {
        Fixture fixture = legacy(LITERAL_SQL, PHANTOM, "reads");
        fixture.prior(table(ORDERS, MYBATIS, evidence(XML, 7)));
        fixture.current.add(table(ORDERS, MYBATIS, evidence(XML, 7)));
        Link real = edge(STATEMENT, ORDERS, "reads", MYBATIS, evidence(XML, 7), Map.of());
        fixture.oldLinks.put(STATEMENT, List.of(fixture.oldLinks.get(STATEMENT).iterator().next(), real));
        fixture.currentLinks.add(real);

        Set<String> withdrawals = fixture.verify();

        assertThat(withdrawals).containsExactly(PHANTOM);
        assertThat(withdrawals).doesNotContain(STATEMENT, ORDERS);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM PHANTOM",
            "SELECT 'FROM PHANTOM' FROM sales.orders WHERE PHANTOM = 1",
            "SELECT 'FROM PHANTOM' FROM ${table}",
            "SELECT 'FROM PHANTOM",
            "SELECT 1 /* FROM PHANTOM */",
            "SELECT 'FROM PHANTOM' FROM sales.orders; SELECT 2"
    })
    void legacyWithActualReferenceUnsafeTextOrNoLiteralAnchorCannotClaimWithdrawal(String sql) {
        Fixture fixture = legacy(sql, PHANTOM, "reads");

        Set<String> withdrawals = fixture.verify();

        assertThat(withdrawals).isEmpty();
    }

    static Stream<Arguments> unsupportedLegacyTargets() {
        return Stream.of(
                Arguments.of(PHANTOM, "writes"),
                Arguments.of("db.table:catalog=@missing;schema=u:APP;table=u:PHANTOM", "reads"),
                Arguments.of("db.table:catalog=@missing;schema=@missing;table=q:PHANTOM", "reads"),
                Arguments.of("db.table:PHANTOM", "reads"));
    }

    @ParameterizedTest
    @MethodSource("unsupportedLegacyTargets")
    void legacyProofRequiresAnUnqualifiedUnquotedReadWithCanonicalIdentity(String target, String direction) {
        Fixture fixture = legacy(LITERAL_SQL, target, direction);

        Set<String> withdrawals = fixture.verify();

        assertThat(withdrawals).isEmpty();
    }

    @Test
    void legacyLiteralFromOtherSourceOrWithoutReplacementIsUnproved() {
        Fixture fixture = legacy(LITERAL_SQL, PHANTOM, "reads");
        fixture.current.set(0, analyzed(STATEMENT, "src/main/resources/moved/Mapper.xml", "COMPLETE"));

        assertThat(fixture.verify()).isEmpty();

        fixture.current.clear();

        assertThat(fixture.verify()).isEmpty();
    }

    @Test
    void missingPublishedRunOrAttestationCannotWithdrawAnything() {
        Fixture fixture = legacy(LITERAL_SQL, PHANTOM, "reads");
        fixture.publishRun = false;

        assertThat(fixture.verify()).isEmpty();

        fixture.publishRun = true;
        fixture.attested = false;

        assertThat(fixture.verify()).isEmpty();
    }

    @Test
    void aCurrentFactVetoesWithdrawalEvenIfItsTargetIsMissingFromTheArtifactUnion() {
        Fixture fixture = legacy(LITERAL_SQL, PHANTOM, "reads");
        assertThat(fixture.verify()).containsExactly(PHANTOM);
        Link old = fixture.oldLinks.get(STATEMENT).iterator().next();
        fixture.currentLinks.add(new Link(old.id(), old.sourceId(), old.targetId(), old.type(),
                Confidence.INFERRED, "Retained current SQL table", Map.of(), MYBATIS,
                "candidate", List.of(evidence(XML, 9))));

        assertThat(fixture.verify()).isEmpty();
    }

    @Test
    void anyUnprovedPriorMyBatisSupportVetoesAProvedSupportForTheSameTable() {
        Fixture fixture = legacy(LITERAL_SQL, PHANTOM, "reads");
        String other = "src/main/resources/p/Other.xml";
        fixture.prior(statement(OTHER_STATEMENT, other, Map.of("sql", "SELECT * FROM PHANTOM")));
        fixture.oldLinks.put(OTHER_STATEMENT, List.of(edge(OTHER_STATEMENT, PHANTOM, "reads",
                MYBATIS, evidence(other, 11), Map.of())));
        fixture.current.add(analyzed(OTHER_STATEMENT, other, "COMPLETE"));

        assertThat(fixture.verify()).isEmpty();

        fixture.oldLinks.put(OTHER_STATEMENT, List.of());

        assertThat(fixture.verify()).containsExactly(PHANTOM);
    }

    @Test
    void retainedDdlOrAnAttestedForeignTableOwnerPreventsClaimingMyBatisWithdrawal() {
        Fixture fixture = legacy(LITERAL_SQL, PHANTOM, "reads");
        Evidence ddl = evidence("sql", "src/main/resources/schema.sql", 1, 1);
        Artifact ddlTable = table(PHANTOM, "sql", ddl);
        fixture.current.add(ddlTable);

        assertThat(fixture.verify()).isEmpty();

        fixture.current.remove(ddlTable);
        fixture.prior(ddlTable);

        assertThat(fixture.verify()).isEmpty();

        fixture.prior(table(PHANTOM, MYBATIS, evidence(XML, 7), ddl));

        assertThat(fixture.verify()).isEmpty();
    }

    @Test
    void aPriorTableIdWithoutItsAttestedArtifactCannotBeWithdrawn() {
        Fixture fixture = legacy(LITERAL_SQL, PHANTOM, "reads");
        fixture.priorArtifacts.remove(PHANTOM);

        assertThat(fixture.verify()).isEmpty();
    }

    @Test
    void aNonMyBatisEdgeOrNondirectionalEdgeDoesNotProveAnyTable() {
        Fixture fixture = legacy(LITERAL_SQL, PHANTOM, "reads");
        fixture.oldLinks.put(STATEMENT, List.of(
                edge(STATEMENT, PHANTOM, "reads", "sql", evidence("sql", XML, 7, 7), Map.of()),
                edge(STATEMENT, PHANTOM, "mentions", MYBATIS, evidence(XML, 7), Map.of())));

        assertThat(fixture.verify()).isEmpty();
    }

    @Test
    void onlyAnAttestedJavaOwnerWithAnExactlyChangedProvenShadowCanWithdrawStatementAndTable() {
        Fixture fixture = shadow();
        fixture.changed.add(SHADOW);
        fixture.shadows.put(STATEMENT, Set.of(SHADOW));

        assertThat(fixture.verify()).containsExactlyInAnyOrder(STATEMENT, PHANTOM);

        fixture.changed.clear();
        fixture.changed.add("src/test/java/p/Select.java");

        assertThat(fixture.verify()).isEmpty();

        fixture.changed.add(SHADOW);
        fixture.shadows.clear();

        assertThat(fixture.verify()).isEmpty();

        fixture.shadows.put(STATEMENT, Set.of(SHADOW));
        fixture.attested = false;

        assertThat(fixture.verify()).isEmpty();
    }

    @Test
    void proofForAJavaShadowDoesNotEraseAnXmlStatementOrALiveReplacement() {
        Fixture fixture = shadow();
        fixture.changed.add(SHADOW);
        fixture.shadows.put(STATEMENT, Set.of(SHADOW));
        fixture.prior(analyzed(STATEMENT, XML, "COMPLETE"));

        assertThat(fixture.verify()).isEmpty();

        fixture.prior(javaOwner());
        fixture.current.add(analyzed(STATEMENT, JAVA, "INCOMPLETE"));

        assertThat(fixture.verify()).isEmpty();
    }

    @Test
    void exactShadowMayWithdrawJustTheStatementWhenItsTableIsStillPresent() {
        Fixture fixture = shadow();
        fixture.changed.add(SHADOW);
        fixture.shadows.put(STATEMENT, Set.of(SHADOW));
        fixture.current.add(table(PHANTOM, "sql", evidence("sql", "db/migration.sql", 2, 2)));

        Set<String> withdrawals = fixture.verify();

        assertThat(withdrawals).containsExactly(STATEMENT);
    }

    @Test
    void foreignOrSharedPriorStatementOwnershipCannotReceiveShadowCredit() {
        Fixture fixture = shadow();
        fixture.changed.add(SHADOW);
        fixture.shadows.put(STATEMENT, Set.of(SHADOW));
        fixture.prior(artifact(STATEMENT, "mybatis.statement", JAVA, "another",
                Map.of("mybatis.declaringType", "p.Mapper"), evidence("another", JAVA, 5, 6)));

        assertThat(fixture.verify()).isEmpty();

        fixture.prior(artifact(STATEMENT, "mybatis.statement", JAVA, MYBATIS,
                Map.of("mybatis.declaringType", "p.Mapper"),
                evidence(JAVA, 5), evidence("another", JAVA, 5, 6)));

        assertThat(fixture.verify()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {CONSTANT, FRAGMENT})
    void aChangedExactConstantOrIncludeEdgeOriginAndCompleteReplacementProveWithdrawal(String supportingPath) {
        Fixture fixture = analyzedWithSupport(JAVA, supportingPath);
        fixture.changed.add(supportingPath);

        Set<String> withdrawals = fixture.verify();

        assertThat(withdrawals).containsExactly(PHANTOM);
        assertThat(withdrawals).doesNotContain(STATEMENT);

        fixture.changed.clear();
        fixture.changed.add("unrelated/" + supportingPath);

        assertThat(fixture.verify()).isEmpty();
    }

    @Test
    void sourceProofRequiresThePriorAnalyzerContractAndACompleteReplacement() {
        Fixture fixture = analyzedWithSupport(JAVA, CONSTANT);
        fixture.changed.add(CONSTANT);
        fixture.current.set(0, analyzed(STATEMENT, JAVA, "INCOMPLETE"));

        assertThat(fixture.verify()).isEmpty();

        fixture.current.set(0, statement(STATEMENT, JAVA, Map.of("sql", "SELECT 1")));

        assertThat(fixture.verify()).isEmpty();

        fixture.current.set(0, analyzed(STATEMENT, JAVA, "COMPLETE"));
        fixture.prior(statement(STATEMENT, JAVA, Map.of("sql", "SELECT * FROM PHANTOM")));

        assertThat(fixture.verify()).isEmpty();
    }

    @Test
    void composedInputPathProvesWithdrawalOnlyWhenExactlyChangedAndReplacementIsComplete() {
        Fixture fixture = analyzedWithSupport(JAVA, JAVA);
        Map<String, Object> dependency = Map.of(MyBatisAnalysis.FIELD, Map.of("sourceInputs", List.of(CONSTANT)));
        fixture.oldLinks.put(STATEMENT, List.of(edge(STATEMENT, PHANTOM, "reads", MYBATIS, evidence(JAVA, 5), dependency)));
        fixture.changed.add(CONSTANT);

        assertThat(fixture.verify()).containsExactly(PHANTOM);

        fixture.changed.clear();
        fixture.changed.add("src/test/java/p/Sql.java");

        assertThat(fixture.verify()).isEmpty();

        fixture.changed.add(CONSTANT);
        fixture.current.set(0, analyzed(STATEMENT, JAVA, "INCOMPLETE"));

        assertThat(fixture.verify()).isEmpty();
    }

    @Test
    void malformedComposedInputMetadataCannotProveWithdrawal() {
        Fixture fixture = analyzedWithSupport(JAVA, JAVA);
        fixture.changed.add(CONSTANT);
        fixture.oldLinks.put(STATEMENT, List.of(edge(STATEMENT, PHANTOM, "reads", MYBATIS, evidence(JAVA, 5),
                Map.of(MyBatisAnalysis.FIELD, Map.of("sourceInputs", CONSTANT)))));

        assertThat(fixture.verify()).isEmpty();

        fixture.oldLinks.put(STATEMENT, List.of(edge(STATEMENT, PHANTOM, "reads", MYBATIS, evidence(JAVA, 5),
                Map.of(MyBatisAnalysis.FIELD, Map.of("sourceInputs", List.of(42))))));

        assertThat(fixture.verify()).isEmpty();
    }

    @Test
    void changedAttestedDeclarationEvidenceCanProveWithdrawalWhenEdgeEvidenceWasElsewhere() {
        Fixture fixture = analyzedWithSupport(XML, FRAGMENT);
        fixture.changed.add(XML);

        Set<String> withdrawals = fixture.verify();

        assertThat(withdrawals).containsExactly(PHANTOM);

        fixture.current.clear();

        assertThat(fixture.verify()).isEmpty();
    }

    @Test
    void unverifiedPriorStatementRosterPreventsACompleteTableSupportCensus() {
        Fixture fixture = analyzedWithSupport(JAVA, CONSTANT);
        fixture.changed.add(CONSTANT);
        fixture.priorIds.add(OTHER_STATEMENT);

        assertThat(fixture.verify()).isEmpty();

        fixture.prior(analyzed(OTHER_STATEMENT, XML, "COMPLETE"));

        assertThat(fixture.verify()).containsExactly(PHANTOM);
    }

    @Test
    void adjacencyFromTheWrongSourceCannotEstablishCompleteLookup() {
        Fixture fixture = analyzedWithSupport(JAVA, CONSTANT);
        fixture.changed.add(CONSTANT);
        fixture.prior(analyzed(OTHER_STATEMENT, XML, "COMPLETE"));
        fixture.oldLinks.put(OTHER_STATEMENT, List.of(edge(STATEMENT, ORDERS, "reads",
                MYBATIS, evidence(XML, 7), Map.of())));

        assertThat(fixture.verify()).isEmpty();
    }

    @Test
    void adjacencyAtTheExactBoundCanProveSupportButOneMoreCannot() {
        Fixture fixture = analyzedWithSupport(JAVA, CONSTANT);
        fixture.changed.add(CONSTANT);
        List<Link> oldEdges = new ArrayList<>();
        oldEdges.add(fixture.oldLinks.get(STATEMENT).iterator().next());
        IntStream.range(1, 1024).mapToObj(i -> unrelatedAdjacency(i)).forEach(oldEdges::add);
        fixture.oldLinks.put(STATEMENT, oldEdges);

        assertThat(fixture.verify()).containsExactly(PHANTOM);

        oldEdges.add(unrelatedAdjacency(1024));

        assertThat(fixture.verify()).isEmpty();
    }

    @Test
    void incompleteAdjacencyStillAllowsAProvedShadowButNotItsUnprovedTable() {
        Fixture fixture = shadow();
        fixture.changed.add(SHADOW);
        fixture.shadows.put(STATEMENT, Set.of(SHADOW));
        fixture.oldLinks.put(STATEMENT, IntStream.range(0, 1025).mapToObj(i -> unrelatedAdjacency(i)).toList());

        Set<String> withdrawals = fixture.verify();

        assertThat(withdrawals).containsExactly(STATEMENT);
    }

    @Test
    void aNewCompetitorCanInvalidatePreciselyAttestedIncludeSupportEvenWithAnIncompleteReplacement() {
        Map<String, Object> fragment = include(INCLUDE_KEY, FRAGMENT, 6, 10);
        Map<String, Object> sample = support("JSQLPARSER", FRAGMENT, 6, 10, fragment);
        Fixture fixture = includeFixture(List.of(sample), 0, List.of(issue(
                "ambiguous", INCLUDE_KEY, List.of(FRAGMENT, COMPETITOR), false)));
        fixture.changed.add(COMPETITOR);

        assertThat(fixture.verify()).containsExactly(PHANTOM);

        fixture.changed.clear();
        fixture.changed.add(FRAGMENT);

        assertThat(fixture.verify()).isEmpty();
    }

    static Stream<Arguments> unsafeIncludeIssues() {
        return Stream.of(
                Arguments.of("different key", issue("ambiguous", "shared.Fragments.other",
                        List.of(FRAGMENT, COMPETITOR), false)),
                Arguments.of("old fragment absent", issue("ambiguous", INCLUDE_KEY,
                        List.of("other/Fragments.xml", COMPETITOR), false)),
                Arguments.of("not actually ambiguous", issue("missing", INCLUDE_KEY,
                        List.of(FRAGMENT, COMPETITOR), false)),
                Arguments.of("candidate list truncated", issue("ambiguous", INCLUDE_KEY,
                        List.of(FRAGMENT, COMPETITOR), true)),
                Arguments.of("changed candidate absent", issue("ambiguous", INCLUDE_KEY,
                        List.of(FRAGMENT, "unchanged/Fragments.xml"), false)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unsafeIncludeIssues")
    void anIncludeIssueNeedsTheExactKeyAndBothUntruncatedCandidatePaths(String failure, Map<String, Object> issue) {
        Map<String, Object> sample = support("JSQLPARSER", FRAGMENT, 7, 9, include(INCLUDE_KEY, FRAGMENT, 6, 10));
        Fixture fixture = includeFixture(List.of(sample), 0, List.of(issue));
        fixture.changed.add(COMPETITOR);

        assertThat(fixture.verify()).as(failure).isEmpty();
    }

    static Stream<Arguments> unsafeIncludeSamples() {
        Map<String, Object> exact = include(INCLUDE_KEY, FRAGMENT, 6, 10);
        return Stream.of(
                Arguments.of("starts before fragment", support("JSQLPARSER", FRAGMENT, 5, 9, exact)),
                Arguments.of("ends after fragment", support("JSQLPARSER", FRAGMENT, 7, 11, exact)),
                Arguments.of("different evidence file", support("JSQLPARSER", XML, 7, 9, exact)),
                Arguments.of("fallback provenance", support("REGEX_FALLBACK", FRAGMENT, 7, 9, exact)),
                Arguments.of("no include condition", support("JSQLPARSER", FRAGMENT, 7, 9, Map.of("kind", "branch"))),
                Arguments.of("missing fragment bounds", support("JSQLPARSER", FRAGMENT, 7, 9,
                        Map.of("kind", "include", "includeKey", INCLUDE_KEY, "fragmentPath", FRAGMENT))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unsafeIncludeSamples")
    void everyIncludeSupportSampleMustBeParserBackedAndWithinTheClaimedFragment(
            String failure, Map<String, Object> unsupportedSample) {
        Map<String, Object> provenSample = support("JSQLPARSER", FRAGMENT, 7, 9,
                include(INCLUDE_KEY, FRAGMENT, 6, 10));
        Fixture fixture = includeFixture(List.of(provenSample, unsupportedSample), 0,
                List.of(issue("ambiguous", INCLUDE_KEY, List.of(FRAGMENT, COMPETITOR), false)));
        fixture.changed.add(COMPETITOR);

        assertThat(fixture.verify()).as(failure).isEmpty();
    }

    @Test
    void omittedOrAbsentIncludeSupportCannotEstablishAllPriorSupport() {
        Map<String, Object> sample = support("JSQLPARSER", FRAGMENT, 7, 9,
                include(INCLUDE_KEY, FRAGMENT, 6, 10));
        var issues = List.of(issue("ambiguous", INCLUDE_KEY, List.of(FRAGMENT, COMPETITOR), false));
        Fixture omitted = includeFixture(List.of(sample), 1, issues);
        Fixture absent = includeFixture(List.of(), 0, issues);
        Fixture noCount = includeFixture(List.of(sample), null, issues);
        omitted.changed.add(COMPETITOR);
        absent.changed.add(COMPETITOR);
        noCount.changed.add(COMPETITOR);

        assertThat(omitted.verify()).isEmpty();
        assertThat(absent.verify()).isEmpty();
        assertThat(noCount.verify()).isEmpty();
    }

    private static final String IGNORED_ARM = "<script><choose>"
            + "<x:when xmlns:x='urn:test' test='true'>SELECT id FROM phantom</x:when>"
            + "<otherwise>SELECT id FROM real_table</otherwise></choose></script>";
    private static final String REJECTED_SCRIPT =
            "<script>SELECT id FROM phantom <include refid='other.Fragments.target'/></script>";
    private static final String TRIM_SCRIPT =
            "<script>SELECT id FROM <trim xmlns:x='urn:test' x:prefixOverrides='sales.'>sales.phantom</trim></script>";
    private static final String QUALIFIED_PHANTOM = "db.table:catalog=@missing;schema=u:SALES;table=u:PHANTOM";

    @Test
    void exactIgnoredArmAndDefiniteScriptRejectionCanWithdrawOnUnchangedSource() {
        var ignored = correctedScript(IGNORED_ARM, IGNORED_ARM, "COMPLETE", defaultOrigins(), scriptSupport());
        var rejected = correctedScript(REJECTED_SCRIPT, REJECTED_SCRIPT, "INCOMPLETE", defaultOrigins(), scriptSupport());

        assertThat(ignored.verify()).containsExactly(PHANTOM);
        assertThat(rejected.verify()).containsExactly(PHANTOM);
        assertThat(ignored.changed).isEmpty();
        assertThat(rejected.changed).isEmpty();
    }

    @Test
    void qualifierProofRequiresTheSameDirectionAndExactSurvivingQualifiedRole() {
        var fixture = correctedScript(TRIM_SCRIPT, TRIM_SCRIPT, "COMPLETE", defaultOrigins(), scriptSupport());

        assertThat(fixture.verify()).isEmpty();

        fixture.currentLinks.add(edge(STATEMENT, QUALIFIED_PHANTOM, "writes", MYBATIS, evidence(JAVA, 5), Map.of()));
        assertThat(fixture.verify()).isEmpty();

        var key = new LinkedHashMap<>(scriptSupport());
        key.put("keyOrder", "BEFORE");
        fixture.currentLinks.add(edge(STATEMENT, QUALIFIED_PHANTOM, "reads", MYBATIS, evidence(JAVA, 5),
                Map.of(MyBatisAnalysis.FIELD, Map.of("support", List.of(key)))));
        assertThat(fixture.verify()).isEmpty();

        fixture.currentLinks.add(edge(STATEMENT, QUALIFIED_PHANTOM, "reads", MYBATIS, evidence(JAVA, 5),
                Map.of(MyBatisAnalysis.FIELD, Map.of("support", List.of(scriptSupport())))));
        assertThat(fixture.verify()).containsExactly(PHANTOM);
    }

    @Test
    void priorOrCurrentOwnershipStillVetoesAnOtherwiseProvableWithdrawal() {
        var fixture = correctedScript(IGNORED_ARM, IGNORED_ARM, "COMPLETE", defaultOrigins(), scriptSupport());
        var current = table(PHANTOM, "sql", evidence("sql", XML, 1, 1));
        fixture.current.add(current);

        assertThat(fixture.verify()).isEmpty();

        fixture.current.remove(current);
        fixture.prior(table(PHANTOM, MYBATIS, evidence(JAVA, 5), evidence("sql", XML, 1, 1)));

        assertThat(fixture.verify()).isEmpty();
    }

    static Stream<Arguments> unprovedScripts() {
        return Stream.of(
                Arguments.of("no witness", "<script>SELECT id FROM real_table</script>", "COMPLETE"),
                Arguments.of("ignored-arm name can reappear after a live trim",
                        IGNORED_ARM.replace("real_table", "<trim prefixOverrides='x'>xphantom</trim>"), "COMPLETE"),
                Arguments.of("qualifier witness cannot hide another live trim", TRIM_SCRIPT.replace("</script>",
                        " JOIN <trim prefixOverrides='x'>xphantom</trim> ON 1=1</script>"), "COMPLETE"),
                Arguments.of("same identifier in live SQL", IGNORED_ARM.replace("real_table", "phantom"), "COMPLETE"),
                Arguments.of("more than one relation", IGNORED_ARM.replace("FROM phantom",
                        "FROM phantom JOIN other ON 1=1"), "COMPLETE"),
                Arguments.of("second qualifier override", TRIM_SCRIPT.replace("x:prefixOverrides='sales.'",
                        "x:prefixOverrides='sales.' prefixOverrides='staging.'"), "COMPLETE"),
                Arguments.of("independent trim suffix", TRIM_SCRIPT.replace("x:prefixOverrides='sales.'",
                        "x:prefixOverrides='sales.' suffix='JOIN phantom ON 1=1'"), "COMPLETE"),
                Arguments.of("qualified replacement also reads the old name", TRIM_SCRIPT.replace("</script>",
                        " JOIN phantom ON 1=1</script>"), "COMPLETE"),
                Arguments.of("profile-dependent identifier", IGNORED_ARM.replace("real_table", "${live}"), "COMPLETE"),
                Arguments.of("profile identifier encoded in XML", IGNORED_ARM.replace("real_table", "&#36;{live}"), "COMPLETE"),
                Arguments.of("unexhausted corrected analysis", IGNORED_ARM, "INCOMPLETE"),
                Arguments.of("unknown element ignored inside choose",
                        "<script><choose><notAnArm><bad/></notAnArm><otherwise>SELECT 1</otherwise></choose></script>",
                        "INCOMPLETE"),
                Arguments.of("missing runtime test attribute",
                        "<script><if x:test='true'>SELECT id FROM phantom</if></script>", "INCOMPLETE"),
                Arguments.of("malformed script", "<script>SELECT id FROM phantom <include>", "INCOMPLETE"),
                Arguments.of("parse depth limit", "<script>" + "<if test='true'>".repeat(80)
                        + "SELECT id FROM phantom <bad/>" + "</if>".repeat(80) + "</script>", "INCOMPLETE"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unprovedScripts")
    void unrelatedOrUncertainAbsenceCannotStandInForAWitness(String label, String script, String coverage) {
        var fixture = correctedScript(script, script, coverage, defaultOrigins(), scriptSupport());
        fixture.currentLinks.add(edge(STATEMENT, QUALIFIED_PHANTOM, "reads", MYBATIS, evidence(JAVA, 5),
                Map.of(MyBatisAnalysis.FIELD, Map.of("support", List.of(scriptSupport())))));

        assertThat(fixture.verify()).isEmpty();
    }

    @Test
    void changedDecodedTextAmbiguousOriginsOrUnattestedPriorCannotProveCorrection() {
        var differentSql = correctedScript(IGNORED_ARM, IGNORED_ARM.replace("real_table", "new_table"),
                "COMPLETE", defaultOrigins(), scriptSupport());
        var multipleOrigins = List.<Map<String, Object>>of(defaultOrigins().getFirst(),
                Map.of("path", JAVA, "lineStart", 6, "lineEnd", 6, "databaseSelector", "oracle"));
        var ambiguous = correctedScript(IGNORED_ARM, IGNORED_ARM, "COMPLETE", multipleOrigins, scriptSupport());
        var unattested = correctedScript(REJECTED_SCRIPT, REJECTED_SCRIPT, "INCOMPLETE",
                defaultOrigins(), scriptSupport());
        unattested.attested = false;

        assertThat(differentSql.verify()).isEmpty();
        assertThat(ambiguous.verify()).isEmpty();
        assertThat(unattested.verify()).isEmpty();
    }

    @Test
    void rejectedMainCannotWithdrawTruncatedHeuristicOrKeySupport() {
        var key = new LinkedHashMap<>(scriptSupport());
        key.put("keyOrder", "BEFORE");
        List<Map<String, Object>> witnesses = List.of(scriptSupport(), key);
        List<Map<String, Object>> records = List.of(
                Map.of("support", witnesses, "omittedSupportCount", 0),
                Map.of("support", List.of(scriptSupport()), "omittedSupportCount", 1),
                Map.of("support", List.of(Map.of("provenance", "REGEX_FALLBACK")), "omittedSupportCount", 0),
                Map.of("support", List.of(), "omittedSupportCount", 0));
        for (var dependency : records) {
            var fixture = correctedScript(REJECTED_SCRIPT, REJECTED_SCRIPT, "INCOMPLETE",
                    defaultOrigins(), scriptSupport());
            fixture.oldLinks.put(STATEMENT, List.of(edge(STATEMENT, PHANTOM, "reads", MYBATIS, evidence(JAVA, 5),
                    Map.of(MyBatisAnalysis.FIELD, dependency))));

            assertThat(fixture.verify()).as("prior support %s", dependency).isEmpty();
        }
    }

    @Test
    void rejectedScriptNeedsDeclarationOrAttestedExternalSourceAttribution() {
        var external = new LinkedHashMap<>(scriptSupport());
        external.put("evidence", Map.of("path", CONSTANT, "lineStart", 12, "lineEnd", 12));
        var fixture = correctedScript(REJECTED_SCRIPT, REJECTED_SCRIPT, "INCOMPLETE", defaultOrigins(), external);

        assertThat(fixture.verify()).isEmpty();

        fixture.oldLinks.put(STATEMENT, List.of(edge(STATEMENT, PHANTOM, "reads", MYBATIS, evidence(CONSTANT, 12),
                Map.of(MyBatisAnalysis.FIELD, Map.of("support", List.of(external), "omittedSupportCount", 0,
                        "sourceInputs", List.of(JAVA))))));

        assertThat(fixture.verify()).containsExactly(PHANTOM);
    }

    @Test
    void dependencyLevelDeclarationInputAttributesMixedMainSupportsForTheSameRejectedScript() {
        var external = new LinkedHashMap<>(scriptSupport());
        external.put("evidence", Map.of("path", CONSTANT, "lineStart", 12, "lineEnd", 12));
        var fixture = correctedScript(REJECTED_SCRIPT, REJECTED_SCRIPT, "INCOMPLETE",
                defaultOrigins(), scriptSupport());
        var dependency = new LinkedHashMap<String, Object>();
        dependency.put("omittedSupportCount", 0);
        dependency.put("support", List.of(scriptSupport(), external));
        fixture.oldLinks.put(STATEMENT, List.of(edge(STATEMENT, PHANTOM, "reads", MYBATIS, evidence(JAVA, 5),
                Map.of(MyBatisAnalysis.FIELD, dependency))));

        assertThat(fixture.verify()).isEmpty();

        dependency.put("sourceInputs", List.of(JAVA));

        assertThat(fixture.verify()).containsExactly(PHANTOM);
    }

    @Test
    void aMatchingStatementIdentityWithoutMatchingDeclaringOriginCannotAuthorizeRemoval() {
        var fixture = correctedScript(IGNORED_ARM, IGNORED_ARM, "COMPLETE", defaultOrigins(), scriptSupport());
        var movedOrigin = List.<Map<String, Object>>of(Map.of("path", JAVA, "lineStart", 7, "lineEnd", 7));
        fixture.current.set(0, annotationScript(IGNORED_ARM, "COMPLETE", movedOrigin));

        assertThat(fixture.verify()).isEmpty();

        fixture.current.set(0, statement(STATEMENT, JAVA, Map.of(
                "sql", IGNORED_ARM, "mybatis.declaringPath", JAVA,
                MyBatisAnalysis.FIELD, Map.of("coverage", "COMPLETE", "origins", defaultOrigins(),
                        "omittedOriginCount", 1))));
        assertThat(fixture.verify()).isEmpty();
    }

    // Feature 457 (FR-006): the dialect-token proof withdraws a 0.2.4 fallback phantom on unchanged text only.
    private static final String ROWS = "db.table:catalog=@missing;schema=@missing;table=u:ROWS";
    private static final String IGNORE = "db.table:catalog=@missing;schema=@missing;table=u:IGNORE";
    private static final String ROWS_FROM = "SELECT x FROM ROWS FROM (generate_series(1, 3)) AS t(x)";
    private static final String UPDATE_IGNORE = "UPDATE IGNORE orders SET status = 1 WHERE details IS JSON OBJECT";

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            ROWS_FROM + "|db.table:catalog=@missing;schema=@missing;table=u:ROWS|reads",
            "SELECT id FROM NEW TABLE (INSERT INTO audit (id) VALUES (1))|db.table:catalog=@missing;schema=@missing;table=u:NEW|reads",
            "SELECT o.id FROM orders o JOIN final table (SELECT 1) f ON true|db.table:catalog=@missing;schema=@missing;table=u:FINAL|reads",
            UPDATE_IGNORE + "|db.table:catalog=@missing;schema=@missing;table=u:IGNORE|writes",
            "SELECT x FROM ROWS FROM (unnest(#{tags})) AS t(x) WHERE id = #{id, jdbcType=INTEGER}|db.table:catalog=@missing;schema=@missing;table=u:ROWS|reads",
            "UPDATE IGNORE orders SET status = #{status} WHERE details IS JSON OBJECT|db.table:catalog=@missing;schema=@missing;table=u:IGNORE|writes",
            "UPDATE low_priority \"orders\" SET status = 1|db.table:catalog=@missing;schema=@missing;table=u:LOW_PRIORITY|writes"
    })
    void aFallbackOnlyDialectPhantomOnUnchangedTextIsWithdrawn(String sql, String target, String direction) {
        assertThat(dialect(sql, sql, target, direction).verify()).containsExactly(target);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            ROWS_FROM + "|db.table:catalog=@missing;schema=@missing;table=q:ROWS|reads",
            ROWS_FROM + "|db.table:catalog=@missing;schema=u:SALES;table=u:ROWS|reads",
            ROWS_FROM + "|db.table:catalog=@missing;schema=@missing;table=u:ROWS|writes",
            UPDATE_IGNORE + "|db.table:catalog=@missing;schema=@missing;table=u:IGNORE|reads",
            ROWS_FROM + "|db.table:catalog=@missing;schema=@missing;table=u:NEW|reads",
            "SELECT x FROM ROWS FROM (f()) AS t(x) JOIN rows r ON true|db.table:catalog=@missing;schema=@missing;table=u:ROWS|reads",
            "SELECT x FROM t WHERE x IN (SELECT y FROM ROWS FROM (f()) AS r(y))|db.table:catalog=@missing;schema=@missing;table=u:ROWS|reads",
            "SELECT x FROM ROWS FROM (f()) AS t(x) WHERE (SELECT 1 FROM ROWS FROM (g()) AS u(y)) = 1|db.table:catalog=@missing;schema=@missing;table=u:ROWS|reads",
            "SELECT x FROM orders|db.table:catalog=@missing;schema=@missing;table=u:ROWS|reads",
            "SELECT x FROM ROWS FROM (f(#{id})) AS t(x) ${tail}|db.table:catalog=@missing;schema=@missing;table=u:ROWS|reads",
            "SELECT x FROM rows|db.table:catalog=@missing;schema=@missing;table=u:ROWS|reads",
            "SELECT rows FROM (SELECT 1 AS r) t|db.table:catalog=@missing;schema=@missing;table=u:ROWS|reads",
            "UPDATE IGNORE AS o SET status = 1|db.table:catalog=@missing;schema=@missing;table=u:IGNORE|writes",
            "UPDATE ignore SET status = 1|db.table:catalog=@missing;schema=@missing;table=u:IGNORE|writes",
            "INSERT IGNORE audit SET id = 1|db.table:catalog=@missing;schema=@missing;table=u:IGNORE|writes",
            "SELECT x FROM ROWS FROM (f()) AS t(x) JOIN ${t} r ON true|db.table:catalog=@missing;schema=@missing;table=u:ROWS|reads",
            "SELECT x FROM ROWS FROM (f()) AS t(x) WHERE a = \\#{id}|db.table:catalog=@missing;schema=@missing;table=u:ROWS|reads",
            "SELECT x FROM ROWS FROM (f(#{a)) AS t(x)|db.table:catalog=@missing;schema=@missing;table=u:ROWS|reads"
    })
    void aTargetOrTextOutsideTheDialectWitnessIsNotWithdrawn(String sql, String target, String direction) {
        assertThat(dialect(sql, sql, target, direction).verify()).isEmpty();
    }

    @Test
    void changedStatementTextIsNotWithdrawnByTheDialectProof() {
        assertThat(dialect(ROWS_FROM, ROWS_FROM + " ", ROWS, "reads").verify()).isEmpty();
        assertThat(dialect(UPDATE_IGNORE, UPDATE_IGNORE.replace("orders", "items"), IGNORE, "writes").verify())
                .isEmpty();
    }

    @Test
    void parserSupportOmittedSupportOrNoSupportIsNotWithdrawnByTheDialectProof() {
        Map<String, Object> fallback = dialectSupport("REGEX_FALLBACK");
        assertThat(dialect(ROWS_FROM, ROWS, List.of(fallback, dialectSupport("JSQLPARSER")), 0).verify()).isEmpty();
        assertThat(dialect(ROWS_FROM, ROWS, List.of(dialectSupport("JSQLPARSER")), 0).verify()).isEmpty();
        assertThat(dialect(ROWS_FROM, ROWS, List.of(fallback), 1).verify()).isEmpty();
        assertThat(dialect(ROWS_FROM, ROWS, List.of(), 0).verify()).isEmpty();
        assertThat(dialect(ROWS_FROM, ROWS, List.of(fallback), 0).verify()).containsExactly(ROWS);
    }

    @Test
    void aCompleteMovedOrMissingReplacementIsNotWithdrawnByTheDialectProof() {
        Fixture complete = dialect(ROWS_FROM, ROWS_FROM, ROWS, "reads");
        complete.current.set(0, statement(STATEMENT, XML, Map.of("sql", ROWS_FROM,
                MyBatisAnalysis.FIELD, Map.of("coverage", "COMPLETE"))));
        assertThat(complete.verify()).isEmpty();

        Fixture moved = dialect(ROWS_FROM, ROWS_FROM, ROWS, "reads");
        moved.current.set(0, statement(STATEMENT, "src/main/resources/p/Moved.xml", Map.of("sql", ROWS_FROM,
                MyBatisAnalysis.FIELD, Map.of("coverage", "INCOMPLETE"))));
        assertThat(moved.verify()).isEmpty();

        Fixture missing = dialect(ROWS_FROM, ROWS_FROM, ROWS, "reads");
        missing.current.clear();
        assertThat(missing.verify()).isEmpty();
    }

    @Test
    void aSecondUnprovedProducerOfTheSameTableVetoesTheDialectProof() {
        Fixture fixture = dialect(ROWS_FROM, ROWS_FROM, ROWS, "reads");
        fixture.prior(statement(OTHER_STATEMENT, XML, Map.of("sql", "SELECT id FROM rows",
                MyBatisAnalysis.FIELD, Map.of("coverage", "INCOMPLETE"))));
        fixture.oldLinks.put(OTHER_STATEMENT, List.of(edge(OTHER_STATEMENT, ROWS, "reads", MYBATIS, evidence(XML, 9),
                Map.of(MyBatisAnalysis.FIELD, Map.of("omittedSupportCount", 0,
                        "support", List.of(dialectSupport("REGEX_FALLBACK")))))));
        fixture.current.add(statement(OTHER_STATEMENT, XML, Map.of("sql", "SELECT id FROM rows",
                MyBatisAnalysis.FIELD, Map.of("coverage", "INCOMPLETE"))));

        assertThat(fixture.verify()).isEmpty();
    }

    @Test
    void aRoleThatDrewOnAnotherFileIsNotWithdrawnByTheDialectProof() {
        // Diff gate (Opus, Important): a cross-file <include> is dropped from the stored text, so a ROWS that came
        // through it is invisible to the text witness even when the visible ROWS FROM ( construct passes.
        Fixture fixture = dialect(ROWS_FROM, ROWS_FROM, ROWS, "reads");
        fixture.oldLinks.put(STATEMENT, List.of(edge(STATEMENT, ROWS, "reads", MYBATIS, evidence(XML, 5),
                Map.of(MyBatisAnalysis.FIELD, Map.of("omittedSupportCount", 0, "sourceInputs",
                        List.of("src/main/resources/p/Other.xml"), "support", List.of(dialectSupport("REGEX_FALLBACK")))))));

        assertThat(fixture.verify()).isEmpty();
        assertThat(dialect(ROWS_FROM, ROWS_FROM, ROWS, "reads").verify()).containsExactly(ROWS);
    }

    private static final String GUARD_SQL = "SELECT id FROM <if test=\"_databaseId == 'oracle'\">ora_t</if> my_t";
    private static final String ORA_T = "db.table:catalog=@missing;schema=@missing;table=u:ORA_T";

    @Test
    void aLinkTheUnprunedAnalysisStillProducesOnUnchangedTextIsWithdrawn() {
        Fixture fixture = guarded();
        assertThat(fixture.verify()).containsExactly(ORA_T);
        assertThat(MyBatisGuardWithdrawal.proves(fixture.priorArtifacts.get(STATEMENT), fixture.current.getFirst(),
                guardLink(), List.of(guardLink()))).isTrue();
    }

    @Test
    void changedTextMovedOrMissingReplacementCannotProveAGuardWithdrawal() {
        Fixture changed = guarded();
        changed.current.set(0, guardStatement(XML, GUARD_SQL + " "));
        assertThat(changed.verify()).isEmpty();

        Fixture incomplete = guarded();
        incomplete.current.set(0, statement(STATEMENT, XML, Map.of("sql", GUARD_SQL,
                MyBatisAnalysis.FIELD, Map.of("coverage", "INCOMPLETE"))));
        assertThat(incomplete.verify()).as("an exhausted budget, not pruning, may have lost the role").isEmpty();

        Fixture moved = guarded();
        moved.current.set(0, guardStatement("src/main/resources/p/Moved.xml", GUARD_SQL));
        assertThat(moved.verify()).isEmpty();

        Fixture missing = guarded();
        missing.current.clear();
        assertThat(missing.verify()).isEmpty();
        assertThat(MyBatisGuardWithdrawal.proves(missing.priorArtifacts.get(STATEMENT), null, guardLink(),
                List.of(guardLink()))).isFalse();
    }

    @Test
    void theCounterfactualMustReproduceTheExactPriorLink() {
        Fixture absent = guarded();
        absent.legacy = id -> List.of();
        assertThat(absent.verify()).isEmpty();

        Fixture otherFields = guarded();
        otherFields.legacy = id -> List.of(edge(STATEMENT, ORA_T, "reads", MYBATIS, evidence(XML, 5),
                Map.of(MyBatisAnalysis.FIELD, Map.of("omittedSupportCount", 1, "support", List.of(guardSupport())))));
        assertThat(otherFields.verify()).isEmpty();

        Fixture otherDirection = guarded();
        otherDirection.legacy = id -> List.of(new Link(guardLink().id(), STATEMENT, ORA_T, "writes",
                Confidence.INFERRED, "Attested table dependency", guardLink().fields(), MYBATIS, PRIOR,
                guardLink().evidence()));
        assertThat(otherDirection.verify()).isEmpty();

        Fixture otherStatement = guarded();
        otherStatement.legacy = id -> STATEMENT.equals(id) ? List.of() : List.of(guardLink());
        assertThat(otherStatement.verify()).isEmpty();
    }

    @Test
    void aRunWithoutItsInputsProvesNothingAndDoesNotThrow() {
        Fixture fixture = guarded();
        fixture.legacy = null;
        assertThat(fixture.verify()).isEmpty();
        assertThat(new MyBatisLineage.Run(List.of(), List.of(), List.of()).legacyLinks().apply(STATEMENT)).isEmpty();
    }

    @Test
    void aSecondUnprovedProducerOfTheSameTableVetoesTheGuardProof() {
        Fixture fixture = guarded();
        fixture.prior(statement(OTHER_STATEMENT, XML, Map.of("sql", "SELECT id FROM ora_t",
                MyBatisAnalysis.FIELD, Map.of("coverage", "COMPLETE"))));
        fixture.oldLinks.put(OTHER_STATEMENT, List.of(edge(OTHER_STATEMENT, ORA_T, "reads", MYBATIS, evidence(XML, 9),
                Map.of(MyBatisAnalysis.FIELD, Map.of("omittedSupportCount", 0, "support", List.of(guardSupport()))))));
        fixture.current.add(statement(OTHER_STATEMENT, XML, Map.of("sql", "SELECT id FROM ora_t",
                MyBatisAnalysis.FIELD, Map.of("coverage", "COMPLETE"))));

        assertThat(fixture.verify()).isEmpty();
    }

    private static Fixture guarded() {
        Fixture fixture = new Fixture();
        fixture.prior(guardStatement(XML, GUARD_SQL));
        fixture.prior(table(ORA_T, MYBATIS, evidence(XML, 5)));
        fixture.oldLinks.put(STATEMENT, List.of(guardLink()));
        fixture.current.add(guardStatement(XML, GUARD_SQL));
        fixture.legacy = id -> STATEMENT.equals(id) ? List.of(guardLink()) : List.of();
        return fixture;
    }

    private static Artifact guardStatement(String path, String sql) {
        return statement(STATEMENT, path, Map.of("sql", sql, MyBatisAnalysis.FIELD, Map.of("coverage", "COMPLETE")));
    }

    private static Link guardLink() {
        return edge(STATEMENT, ORA_T, "reads", MYBATIS, evidence(XML, 5),
                Map.of(MyBatisAnalysis.FIELD, Map.of("omittedSupportCount", 0, "support", List.of(guardSupport()))));
    }

    private static Map<String, Object> guardSupport() {
        return Map.of("provenance", "JSQLPARSER", "evidence", Map.of("path", XML, "lineStart", 5, "lineEnd", 5),
                "conditions", List.of(Map.of("kind", "if", "outcome", true)));
    }

    private static Fixture dialect(String oldSql, String currentSql, String target, String direction) {
        return dialect(oldSql, currentSql, target, direction, List.of(dialectSupport("REGEX_FALLBACK")), 0);
    }

    private static Fixture dialect(String sql, String target, List<Map<String, Object>> support, int omitted) {
        return dialect(sql, sql, target, "reads", support, omitted);
    }

    private static Fixture dialect(String oldSql, String currentSql, String target, String direction,
            List<Map<String, Object>> support, int omitted) {
        Fixture fixture = new Fixture();
        fixture.prior(statement(STATEMENT, XML, Map.of("sql", oldSql,
                MyBatisAnalysis.FIELD, Map.of("coverage", "INCOMPLETE"))));
        fixture.prior(table(target, MYBATIS, evidence(XML, 5)));
        fixture.oldLinks.put(STATEMENT, List.of(edge(STATEMENT, target, direction, MYBATIS, evidence(XML, 5),
                Map.of(MyBatisAnalysis.FIELD, Map.of("omittedSupportCount", omitted, "support", support)))));
        fixture.current.add(statement(STATEMENT, XML, Map.of("sql", currentSql,
                MyBatisAnalysis.FIELD, Map.of("coverage", "INCOMPLETE"))));
        return fixture;
    }

    private static Map<String, Object> dialectSupport(String provenance) {
        return Map.of("provenance", provenance, "fallbackReason", "parse_error",
                "evidence", Map.of("path", XML, "lineStart", 5, "lineEnd", 5));
    }

    private static List<Map<String, Object>> defaultOrigins() {
        return List.of(Map.of("path", JAVA, "lineStart", 5, "lineEnd", 5));
    }

    private static Map<String, Object> scriptSupport() {
        return Map.of("provenance", "JSQLPARSER", "evidence", Map.of("path", JAVA, "lineStart", 5, "lineEnd", 5),
                "conditions", List.of(Map.of("kind", "when", "outcome", true)));
    }

    private static Fixture correctedScript(String oldSql, String currentSql, String coverage,
            List<Map<String, Object>> origins, Map<String, Object> support) {
        var fixture = new Fixture();
        fixture.prior(annotationScript(oldSql, "COMPLETE", origins));
        fixture.prior(table(PHANTOM, MYBATIS, evidence(JAVA, 5)));
        fixture.oldLinks.put(STATEMENT, List.of(edge(STATEMENT, PHANTOM, "reads", MYBATIS, evidence(JAVA, 5),
                Map.of(MyBatisAnalysis.FIELD, Map.of("omittedSupportCount", 0, "support", List.of(support))))));
        fixture.current.add(annotationScript(currentSql, coverage, origins));
        return fixture;
    }

    private static Artifact annotationScript(String script, String coverage, List<Map<String, Object>> origins) {
        return statement(STATEMENT, JAVA, Map.of("sql", script, "mybatis.declaringPath", JAVA,
                "mybatis.declaringType", "p.Mapper",
                MyBatisAnalysis.FIELD, Map.of("coverage", coverage, "origins", origins)));
    }

    private static Fixture legacy(String sql, String target, String direction) {
        Fixture fixture = new Fixture();
        fixture.prior(statement(STATEMENT, XML, Map.of("sql", sql)));
        fixture.prior(table(target, MYBATIS, evidence(XML, 7)));
        fixture.oldLinks.put(STATEMENT, List.of(edge(STATEMENT, target, direction, MYBATIS, evidence(XML, 7), Map.of())));
        fixture.current.add(analyzed(STATEMENT, XML, "COMPLETE"));
        return fixture;
    }

    private static Fixture shadow() {
        Fixture fixture = new Fixture();
        fixture.prior(javaOwner());
        fixture.prior(table(PHANTOM, MYBATIS, evidence(JAVA, 5)));
        fixture.oldLinks.put(STATEMENT, List.of(edge(STATEMENT, PHANTOM, "reads",
                MYBATIS, evidence(JAVA, 5), Map.of())));
        return fixture;
    }

    private static Fixture analyzedWithSupport(String mapperPath, String supportingPath) {
        Fixture fixture = new Fixture();
        fixture.prior(analyzed(STATEMENT, mapperPath, "COMPLETE"));
        fixture.prior(table(PHANTOM, MYBATIS, evidence(supportingPath, 7)));
        fixture.oldLinks.put(STATEMENT, List.of(edge(STATEMENT, PHANTOM, "reads",
                MYBATIS, evidence(supportingPath, 7), Map.of())));
        fixture.current.add(analyzed(STATEMENT, mapperPath, "COMPLETE"));
        return fixture;
    }

    private static Fixture includeFixture(List<Map<String, Object>> support, Integer omitted,
            List<Map<String, Object>> issues) {
        Fixture fixture = analyzedWithSupport(XML, FRAGMENT);
        Map<String, Object> oldDetails = new LinkedHashMap<>();
        oldDetails.put("support", support);
        if (omitted != null) {
            oldDetails.put("omittedSupportCount", omitted);
        }
        fixture.oldLinks.put(STATEMENT, List.of(edge(STATEMENT, PHANTOM, "reads", MYBATIS,
                evidence(FRAGMENT, 7), Map.of(MyBatisAnalysis.FIELD, oldDetails))));
        fixture.current.set(0, statement(STATEMENT, XML,
                Map.of(MyBatisAnalysis.FIELD, Map.of("coverage", "INCOMPLETE", "issues", issues))));
        return fixture;
    }

    private static Map<String, Object> include(String key, String path, int start, int end) {
        return Map.of("kind", "include", "includeKey", key, "fragmentPath", path,
                "fragmentLineStart", start, "fragmentLineEnd", end);
    }

    private static Map<String, Object> support(String provenance, String path, int start, int end,
            Map<String, Object> condition) {
        return Map.of("provenance", provenance, "evidence", Map.of("path", path, "lineStart", start, "lineEnd", end),
                "conditions", List.of(condition));
    }

    private static Map<String, Object> issue(String detail, String key, List<String> paths, boolean truncated) {
        return Map.of("reason", "include_unresolved", "detail", detail, "includeKey", key,
                "candidatePaths", paths, "candidatePathsTruncated", truncated);
    }

    private static Link unrelatedAdjacency(int index) {
        String target = "db.table:catalog=@missing;schema=@missing;table=u:OTHER_" + index;
        return edge(STATEMENT, target, "reads", MYBATIS, evidence(XML, 9), Map.of());
    }

    private static Artifact javaOwner() {
        return statement(STATEMENT, JAVA,
                Map.of("mybatis.declaringType", "p.Mapper", MyBatisAnalysis.FIELD, Map.of("coverage", "COMPLETE")));
    }

    private static Artifact analyzed(String id, String path, String coverage) {
        return statement(id, path, Map.of(MyBatisAnalysis.FIELD, Map.of("coverage", coverage)));
    }

    private static Artifact statement(String id, String path, Map<String, Object> fields) {
        return artifact(id, "mybatis.statement", path, MYBATIS, fields, evidence(path, 5));
    }

    private static Artifact table(String id, String producer, Evidence... evidence) {
        return artifact(id, "db.table", evidence[0].sourcePath(), producer, Map.of(), evidence);
    }

    private static Artifact artifact(String id, String kind, String path, String producer,
            Map<String, Object> fields, Evidence... evidence) {
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "root", name, name, "Attested " + kind, "", path, fields,
                producer, PRIOR, List.of(evidence));
    }

    private static Evidence evidence(String path, int line) {
        return evidence(MYBATIS, path, line, line);
    }

    private static Evidence evidence(String producer, String path, int start, int end) {
        return new Evidence(producer, path, start, end, "", "Attested source evidence", Confidence.INFERRED,
                start == end ? EvidencePrecision.EXACT_LINE : EvidencePrecision.EXACT_RANGE);
    }

    private static Link edge(String source, String target, String direction, String producer, Evidence evidence,
            Map<String, Object> fields) {
        return new Link(source + ":" + direction + ":" + target, source, target, direction, Confidence.INFERRED,
                "Attested table dependency", fields, producer, PRIOR, List.of(evidence));
    }

    private static final class Fixture {
        private final Set<String> priorIds = new LinkedHashSet<>();
        private final Map<String, Artifact> priorArtifacts = new LinkedHashMap<>();
        private final Map<String, Iterable<Link>> oldLinks = new LinkedHashMap<>();
        private final Set<String> changed = new LinkedHashSet<>();
        private final List<Artifact> current = new ArrayList<>();
        private final List<Link> currentLinks = new ArrayList<>();
        private final Map<String, Set<String>> shadows = new LinkedHashMap<>();
        private boolean publishRun = true;
        private boolean attested = true;
        private java.util.function.Function<String, List<Link>> legacy;

        private void prior(Artifact artifact) {
            priorIds.add(artifact.id());
            priorArtifacts.put(artifact.id(), artifact);
        }

        private Set<String> verify() {
            ParseRunState run = ParseRunState.create();
            if (publishRun) {
                run.computeIfAbsentTransient(MyBatisAnalysis.RUN_SLOT,
                        () -> new MyBatisLineage.Run(current, currentLinks, List.of(), legacy));
            }
            if (!shadows.isEmpty()) {
                run.computeIfAbsentTransient(MyBatisAnalysis.JAVA_SHADOWS, () -> shadows);
            }
            RebindingContext.PriorFacts prior = attested ? new RebindingContext.PriorFacts() {
                @Override
                public String generation() {
                    return PRIOR;
                }

                @Override
                public Optional<Artifact> artifact(String id) {
                    return Optional.ofNullable(priorArtifacts.get(id));
                }

                @Override
                public Iterable<Link> linksFrom(String id) {
                    return oldLinks.getOrDefault(id, List.of());
                }
            } : null;
            return MyBatisWithdrawals.verify(current, new RebindingContext(priorIds, changed, run, prior));
        }
    }
}
