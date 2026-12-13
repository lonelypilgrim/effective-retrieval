package contract;

import fixtures.SampleEnterpriseSmokeFixtures;
import fixtures.SampleEnterpriseSmokeFixtures.SampleEvidenceRef;
import fixtures.SampleEnterpriseSmokeFixtures.SampleGap;
import fixtures.SampleEnterpriseSmokeFixtures.SampleSmokeRun;
import fixtures.SampleEnterpriseSmokeFixtures.SampleWorkflowCheck;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SampleSmokeReportContractTest {
    @Test
    void fixtureContractDefinesRootBoundsAndIds() {
        // setup
        SampleSmokeRun run = SampleEnterpriseSmokeFixtures.sampleRun();

        // action
        var bounds = run.bounds();

        // verification
        assertThat(run.runId()).isEqualTo("sample-enterprise-app:workflow-smoke:v1");
        assertThat(run.sampleRoot()).isEqualTo("samples/sample-enterprise-app");
        assertThat(run.generationId()).isEqualTo("workflow-sample-smoke-001");
        assertThat(run.freshnessState()).isEqualTo("LOCAL_SAMPLE_FIXED");
        assertThat(bounds.maxResults()).isEqualTo(10);
        assertThat(bounds.maxResponseSize()).isEqualTo(32768);
        assertThat(bounds.minScore()).isEqualTo(0.25);
        assertThat(bounds.maxDepth()).isEqualTo(3);
        assertThat(bounds.maxHops()).isEqualTo(4);
        assertThat(bounds.pathFilters()).containsExactly("samples/sample-enterprise-app/**");
        assertThat(bounds.intentionalMissingSurfaces()).containsExactly("ui.template");
        assertThat(run.checks()).extracting(SampleWorkflowCheck::checkId).containsExactly(
                "check.route_to_table.order",
                "check.dynamic_sql.order",
                "check.ambiguous_dao.order",
                "check.ui_template.order",
                "check.properties.order",
                "check.test_source.order");
    }

    @Test
    void localOfflineIsolationRejectsOutsideRootsTargetAndRemoteInputs() {
        // setup
        SampleSmokeRun run = SampleEnterpriseSmokeFixtures.sampleRun();

        // action
        boolean sampleOnly = run.checks().stream()
                .flatMap(check -> check.evidence().stream())
                .map(SampleEvidenceRef::sourcePath)
                .allMatch(path -> path.startsWith("samples/sample-enterprise-app/"));
        boolean targetExcluded = run.checks().stream()
                .flatMap(check -> check.evidence().stream())
                .map(SampleEvidenceRef::sourcePath)
                .noneMatch(path -> path.contains("/target/") || path.startsWith("target/"));

        // verification
        assertThat(sampleOnly).isEqualTo(true);
        assertThat(targetExcluded).isEqualTo(true);
        assertThat(run.diagnostics()).containsExactly("sample.offline_only", "sample.source_only_paths");
        assertThat(SampleEnterpriseSmokeFixtures.externalProjectRoots(run)).containsExactly();
        assertThat(SampleEnterpriseSmokeFixtures.remoteFixtureUris(run)).containsExactly();
    }

    @Test
    void statusAndGapCodeContractIsExact() {
        // setup
        SampleSmokeRun run = SampleEnterpriseSmokeFixtures.sampleRun();

        // action
        var statuses = SampleEnterpriseSmokeFixtures.allowedStatuses();
        var gapCodes = SampleEnterpriseSmokeFixtures.allowedGapCodes();

        // verification
        assertThat(statuses).containsExactly("passed", "degraded", "missing_sample_coverage", "weak_evidence",
                "truncated", "failed");
        assertThat(gapCodes).containsExactly("sample.ui_surface_missing", "sample.dynamic_sql_weak_evidence",
                "sample.ambiguous_dao_evidence", "sample.response_truncated", "sample.path_isolation_violation",
                "sample.generated_output_evidence", "sample.mcp_cli_parity_mismatch",
                "sample.required_evidence_missing");
        assertThat(run.gaps()).extracting(SampleGap::code).containsExactly("sample.dynamic_sql_weak_evidence",
                "sample.ambiguous_dao_evidence", "sample.ui_surface_missing");
    }

    @Test
    void summaryCountsAndOrderingAreDeterministic() {
        // setup
        SampleSmokeRun first = SampleEnterpriseSmokeFixtures.sampleRun();
        SampleSmokeRun second = SampleEnterpriseSmokeFixtures.sampleRun();

        // action
        var firstSummary = first.summary();
        var secondSummary = second.summary();

        // verification
        assertThat(firstSummary).isEqualTo(secondSummary);
        assertThat(firstSummary.totalChecks()).isEqualTo(6);
        assertThat(firstSummary.passed()).isEqualTo(3);
        assertThat(firstSummary.degraded()).isEqualTo(1);
        assertThat(firstSummary.missingSampleCoverage()).isEqualTo(1);
        assertThat(firstSummary.weakEvidence()).isEqualTo(1);
        assertThat(firstSummary.truncated()).isEqualTo(0);
        assertThat(firstSummary.failed()).isEqualTo(0);
        assertThat(first.checks()).extracting(SampleWorkflowCheck::checkId)
                .containsExactlyElementsOf(second.checks().stream().map(SampleWorkflowCheck::checkId).toList());
        assertThat(first.gaps()).extracting(SampleGap::gapId)
                .containsExactlyElementsOf(second.gaps().stream().map(SampleGap::gapId).toList());
        assertThat(firstSummary.nextActions()).containsExactly("Add explicit mapper/table metadata for dynamic SQL.",
                "Disambiguate duplicate DAO bean names in sample metadata.",
                "UI template is intentionally absent from the sample; keep it declared as missing coverage.");
    }

    @Test
    void routeToTableReportFieldsAreExactAndRanked() {
        // setup
        SampleWorkflowCheck check = SampleEnterpriseSmokeFixtures.routeToTableCheck();

        // action
        var observed = check.observed();

        // verification
        assertThat(check.checkId()).isEqualTo("check.route_to_table.order");
        assertThat(check.workflowId()).isEqualTo("workflow.route_to_table");
        assertThat(check.surface()).isEqualTo("route-to-table");
        assertThat(check.status()).isEqualTo("passed");
        assertThat(observed).containsEntry("rank", 1);
        assertThat(observed).containsEntry("score", 1.0);
        assertThat(observed).containsEntry("table", "ORDERS");
        assertThat(check.responseSizeBytes()).isEqualTo(2140);
        assertThat(check.truncated()).isEqualTo(false);
        assertThat(check.diagnostics()).containsExactly("sample.route_to_table.complete");
    }

    @Test
    void reportSchemaContainsRequiredFields() {
        // setup
        SampleSmokeRun run = SampleEnterpriseSmokeFixtures.sampleRun();

        // action
        String json = SampleEnterpriseSmokeFixtures.toJson(run);

        // verification
        assertThat(json).contains("\"runId\"", "\"sampleRoot\"", "\"generationId\"", "\"freshnessState\"",
                "\"bounds\"", "\"checks\"", "\"gaps\"", "\"summary\"", "\"diagnostics\"");
        assertThat(json).contains("\"checkId\"", "\"workflowId\"", "\"surface\"", "\"status\"",
                "\"expected\"", "\"observed\"", "\"evidence\"", "\"graphPath\"", "\"responseSizeBytes\"",
                "\"truncated\"");
        assertThat(json).contains("\"producer\"", "\"sourcePath\"", "\"startLine\"", "\"endLine\"",
                "\"confidence\"", "\"reason\"", "\"approximate\"");
        assertThat(json).contains("\"gapId\"", "\"code\"", "\"severity\"", "\"recommendedNextAction\"");
    }

    @Test
    void serializedReportContainsExactStableValues() {
        // setup
        SampleSmokeRun run = SampleEnterpriseSmokeFixtures.sampleRun();

        // action
        String json = SampleEnterpriseSmokeFixtures.toJson(run);

        // verification
        assertThat(json).contains("\"runId\":\"sample-enterprise-app:workflow-smoke:v1\"");
        assertThat(json).contains("\"sampleRoot\":\"samples/sample-enterprise-app\"");
        assertThat(json).contains("\"maxResponseSize\":32768");
        assertThat(json).contains("\"checkId\":\"check.route_to_table.order\"");
        assertThat(json).contains("\"sourcePath\":\"samples/sample-enterprise-app/src/main/java/com/example/orders/OrderRoute.java\"");
        assertThat(json).contains("\"startLine\":3,\"endLine\":8");
        assertThat(json).contains("\"summary\":{\"totalChecks\":6,\"passed\":3,\"degraded\":1");
        assertThat(json).contains("\"failed\":0");
    }

    @Test
    void reportIdsAndOrderingStayStableAcrossRuns() {
        // setup
        SampleSmokeRun first = SampleEnterpriseSmokeFixtures.sampleRun();
        SampleSmokeRun second = SampleEnterpriseSmokeFixtures.sampleRun();

        // action
        var firstCheckIds = first.checks().stream().map(SampleWorkflowCheck::checkId).toList();
        var secondCheckIds = second.checks().stream().map(SampleWorkflowCheck::checkId).toList();
        var firstGapIds = first.gaps().stream().map(SampleGap::gapId).toList();
        var secondGapIds = second.gaps().stream().map(SampleGap::gapId).toList();

        // verification
        assertThat(firstCheckIds).containsExactly("check.route_to_table.order", "check.dynamic_sql.order",
                "check.ambiguous_dao.order", "check.ui_template.order", "check.properties.order",
                "check.test_source.order");
        assertThat(secondCheckIds).containsExactlyElementsOf(firstCheckIds);
        assertThat(firstGapIds).containsExactly("gap.dynamic_sql.order", "gap.ambiguous_dao.order",
                "gap.ui_template.order");
        assertThat(secondGapIds).containsExactlyElementsOf(firstGapIds);
    }

    @Test
    void reportFitsDefaultBoundAndTruncationMetadataIsExplicit() {
        // setup
        SampleSmokeRun fullRun = SampleEnterpriseSmokeFixtures.sampleRun();
        SampleSmokeRun truncatedRun = SampleEnterpriseSmokeFixtures.truncatedRun(512);

        // action
        int fullReportBytes = SampleEnterpriseSmokeFixtures.serializedSize(fullRun);
        SampleWorkflowCheck truncatedCheck = truncatedRun.checks().getFirst();

        // verification
        assertThat(fullReportBytes).isEqualTo(7800);
        assertThat(fullReportBytes <= fullRun.bounds().maxResponseSize()).isEqualTo(true);
        assertThat(truncatedRun.bounds().maxResponseSize()).isEqualTo(512);
        assertThat(truncatedCheck.status()).isEqualTo("truncated");
        assertThat(truncatedCheck.responseSizeBytes()).isEqualTo(512);
        assertThat(truncatedRun.gaps()).extracting(SampleGap::code).containsExactly("sample.response_truncated");
        assertThat(truncatedRun.summary().nextActions()).containsExactly("Rerun with narrower path filters or higher max_response_size.");
    }
}
