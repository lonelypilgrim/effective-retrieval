package smoke;

import fixtures.SampleEnterpriseSmokeFixtures;
import fixtures.SampleEnterpriseSmokeFixtures.SampleEvidenceRef;
import fixtures.SampleEnterpriseSmokeFixtures.SampleGap;
import fixtures.SampleEnterpriseSmokeFixtures.SampleWorkflowCheck;
import java.nio.file.Files;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SampleEnterpriseWorkflowSmokeTest {
    @Test
    void routeToTableSmokeFindsExactSourceEvidence() {
        // setup
        SampleWorkflowCheck check = SampleEnterpriseSmokeFixtures.routeToTableCheck();

        // action
        var evidence = check.evidence();

        // verification
        assertThat(evidence).extracting(SampleEvidenceRef::sourcePath).containsExactly(
                "samples/sample-enterprise-app/src/main/java/com/example/orders/OrderRoute.java",
                "samples/sample-enterprise-app/src/main/java/com/example/orders/OrderService.java",
                "samples/sample-enterprise-app/src/main/java/com/example/orders/OrderDao.java",
                "samples/sample-enterprise-app/src/main/resources/mappers/OrderMapper.xml",
                "samples/sample-enterprise-app/src/main/java/com/example/orders/OrderEntity.java",
                "samples/sample-enterprise-app/db/schema.sql");
        assertThat(evidence).extracting(SampleEvidenceRef::startLine).containsExactly(3, 3, 3, 3, 3, 1);
        assertThat(evidence).extracting(SampleEvidenceRef::endLine).containsExactly(8, 12, 5, 4, 4, 4);
        assertThat(evidence).extracting(SampleEvidenceRef::confidence).containsExactly("EXACT", "EXACT", "EXACT",
                "EXACT", "EXACT", "EXACT");
    }

    @Test
    void sourceEvidenceFilesExistInsideSampleApp() {
        // setup
        var root = SampleEnterpriseSmokeFixtures.repoRoot();

        // action
        var paths = SampleEnterpriseSmokeFixtures.routeToTableCheck().evidence().stream()
                .map(SampleEvidenceRef::sourcePath)
                .map(root::resolve)
                .toList();

        // verification
        assertThat(paths).extracting(Files::exists).containsExactly(true, true, true, true, true, true);
    }

    @Test
    void degradedDownstreamKeepsRouteAndServiceEvidenceVisible() {
        // setup
        SampleWorkflowCheck route = SampleEnterpriseSmokeFixtures.routeToTableCheck();
        SampleWorkflowCheck ambiguous = SampleEnterpriseSmokeFixtures.ambiguousDaoCheck();

        // action
        var routeEvidence = route.evidence().stream().map(SampleEvidenceRef::sourcePath).toList();
        var ambiguousDiagnostics = ambiguous.diagnostics();

        // verification
        assertThat(ambiguous.status()).isEqualTo("degraded");
        assertThat(ambiguousDiagnostics).containsExactly("sample.ambiguous_dao_evidence");
        assertThat(routeEvidence).contains(
                "samples/sample-enterprise-app/src/main/java/com/example/orders/OrderRoute.java",
                "samples/sample-enterprise-app/src/main/java/com/example/orders/OrderService.java");
    }

    @Test
    void routeToTableEvidenceExcludesGeneratedTargetOutput() {
        // setup
        SampleWorkflowCheck check = SampleEnterpriseSmokeFixtures.routeToTableCheck();

        // action
        var targetPaths = check.evidence().stream()
                .map(SampleEvidenceRef::sourcePath)
                .filter(path -> path.contains("/target/") || path.startsWith("target/"))
                .toList();

        // verification
        assertThat(targetPaths).containsExactly();
    }

    @Test
    void missingUiTemplateIsDeclaredNonFatal() {
        // setup
        SampleWorkflowCheck ui = SampleEnterpriseSmokeFixtures.uiMissingCheck();
        SampleGap gap = SampleEnterpriseSmokeFixtures.uiMissingGap();

        // action
        var surfaces = SampleEnterpriseSmokeFixtures.sampleRun().bounds().intentionalMissingSurfaces();

        // verification
        assertThat(surfaces).containsExactly("ui.template");
        assertThat(ui.status()).isEqualTo("missing_sample_coverage");
        assertThat(ui.diagnostics()).containsExactly("sample.ui_surface_missing");
        assertThat(gap.code()).isEqualTo("sample.ui_surface_missing");
        assertThat(gap.severity()).isEqualTo("INFO");
        assertThat(SampleEnterpriseSmokeFixtures.sampleRun().summary().failed()).isEqualTo(0);
    }

    @Test
    void missingRequiredEvidenceFailsByDefault() {
        // setup
        SampleWorkflowCheck failed = SampleEnterpriseSmokeFixtures.failedRequiredEvidenceCheck();
        SampleSmokeGapView gap = SampleSmokeGapView.from(SampleEnterpriseSmokeFixtures.failedRequiredEvidenceGap());

        // action
        var diagnostics = failed.diagnostics();

        // verification
        assertThat(failed.status()).isEqualTo("failed");
        assertThat(diagnostics).containsExactly("sample.required_evidence_missing");
        assertThat(gap.code()).isEqualTo("sample.required_evidence_missing");
        assertThat(gap.severity()).isEqualTo("ERROR");
    }

    @Test
    void dynamicSqlProducesWeakEvidence() {
        // setup
        SampleWorkflowCheck dynamic = SampleEnterpriseSmokeFixtures.dynamicSqlCheck();
        SampleGap gap = SampleEnterpriseSmokeFixtures.dynamicSqlGap();

        // action
        SampleEvidenceRef evidence = dynamic.evidence().getFirst();

        // verification
        assertThat(dynamic.status()).isEqualTo("weak_evidence");
        assertThat(dynamic.diagnostics()).containsExactly("sample.dynamic_sql_weak_evidence");
        assertThat(evidence.sourcePath()).isEqualTo(
                "samples/sample-enterprise-app/src/main/resources/mappers/DynamicOrderMapper.xml");
        assertThat(evidence.startLine()).isEqualTo(4);
        assertThat(evidence.endLine()).isEqualTo(4);
        assertThat(evidence.confidence()).isEqualTo("HEURISTIC");
        assertThat(dynamic.observed()).containsEntry("resolvedTable", "UNKNOWN_DYNAMIC_TABLE");
        assertThat(gap.code()).isEqualTo("sample.dynamic_sql_weak_evidence");
    }

    @Test
    void ambiguousDaoProducesExactGapWithoutDroppingUpstreamEvidence() {
        // setup
        SampleWorkflowCheck ambiguous = SampleEnterpriseSmokeFixtures.ambiguousDaoCheck();
        SampleGap gap = SampleEnterpriseSmokeFixtures.ambiguousDaoGap();

        // action
        var ambiguousPaths = ambiguous.evidence().stream().map(SampleEvidenceRef::sourcePath).toList();
        var routePaths = SampleEnterpriseSmokeFixtures.routeToTableCheck().evidence().stream()
                .map(SampleEvidenceRef::sourcePath).toList();

        // verification
        assertThat(ambiguous.status()).isEqualTo("degraded");
        assertThat(ambiguousPaths).containsExactly(
                "samples/sample-enterprise-app/src/main/java/com/example/orders/ambiguous/PrimaryOrderDao.java",
                "samples/sample-enterprise-app/src/main/java/com/example/orders/ambiguous/SecondaryOrderDao.java");
        assertThat(gap.code()).isEqualTo("sample.ambiguous_dao_evidence");
        assertThat(routePaths).contains(
                "samples/sample-enterprise-app/src/main/java/com/example/orders/OrderRoute.java",
                "samples/sample-enterprise-app/src/main/java/com/example/orders/OrderService.java");
    }

    @Test
    void propertiesAndTestSourceCoverageUseExactSamplePaths() {
        // setup
        SampleWorkflowCheck properties = SampleEnterpriseSmokeFixtures.propertiesCheck();
        SampleWorkflowCheck testSource = SampleEnterpriseSmokeFixtures.testSourceCheck();

        // action
        SampleEvidenceRef propertyEvidence = properties.evidence().getFirst();
        SampleEvidenceRef testEvidence = testSource.evidence().getFirst();

        // verification
        assertThat(properties.status()).isEqualTo("passed");
        assertThat(propertyEvidence.sourcePath()).isEqualTo(
                "samples/sample-enterprise-app/src/main/resources/application.properties");
        assertThat(propertyEvidence.startLine()).isEqualTo(1);
        assertThat(propertyEvidence.endLine()).isEqualTo(2);
        assertThat(testSource.status()).isEqualTo("passed");
        assertThat(testEvidence.sourcePath()).isEqualTo(
                "samples/sample-enterprise-app/src/test/java/com/example/orders/OrderServiceTest.java");
        assertThat(testEvidence.startLine()).isEqualTo(3);
        assertThat(testEvidence.endLine()).isEqualTo(6);
    }

    private record SampleSmokeGapView(String code, String severity) {
        private static SampleSmokeGapView from(SampleGap gap) {
            return new SampleSmokeGapView(gap.code(), gap.severity());
        }
    }
}
