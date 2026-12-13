package io.effective.retrieval.plugin.maven;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * T019 (US1, SC-003/004/FR-006/007/008/009/G3/G4/G7) — the reactor link extractor mints EXACT
 * {@code aggregates}/{@code parent_of}/{@code declares_dependency} edges, deduped per F5/G3 (merged
 * ascending-lex scopes), with G4 link-id grammar (no scope segment), the F6/G1 depMgmt/exclusion exclusion,
 * the G7 self-dep/no-self-loop, and budgeted honesty diagnostics for external deps/parents.
 */
class MavenReactorLinkExtractorTest {

    private final MavenReactorReader reader = new MavenReactorReader();
    private final MavenReactorLinkExtractor extractor = new MavenReactorLinkExtractor();

    private MavenReactorLinkExtractor.Result run(String fixture) {
        ReactorModel model = reader.read(Path.of("src/test/resources", fixture));
        return extractor.extract(model);
    }

    private static List<String> ids(List<Link> links, String type) {
        return links.stream().filter(l -> l.type().equals(type)).map(Link::id).sorted().toList();
    }

    @Test
    void reactor3EmitsExactAggregatesParentOfAndDeclaresDependency() {
        MavenReactorLinkExtractor.Result result = run("reactor3");
        List<Link> links = result.links();

        String root = "build.maven.module:org.example:example";
        String api = "build.maven.module:org.example:example-api";
        String web = "build.maven.module:org.example:example-web";

        assertThat(ids(links, "aggregates")).containsExactly(
                root + ":aggregates:" + api,
                root + ":aggregates:" + web);
        // parent_of: both children parent the root reactor module.
        assertThat(ids(links, "parent_of")).containsExactly(
                root + ":parent_of:" + web); // only web declares <parent>; api does not
        // declares_dependency: web -> api, scopes=[compile], G4 link id (no scope segment).
        List<Link> deps = links.stream().filter(l -> l.type().equals("declares_dependency")).toList();
        assertThat(deps).hasSize(1);
        Link dep = deps.get(0);
        assertThat(dep.id()).isEqualTo(web + ":declares_dependency:" + api);
        assertThat(dep.sourceId()).isEqualTo(web);
        assertThat(dep.targetId()).isEqualTo(api);
        assertThat(dep.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(dep.fields().get("scopes")).isEqualTo(List.of("compile"));
        assertThat(dep.evidence()).isNotEmpty();
        assertThat(dep.evidence().get(0).producer()).isEqualTo("maven");
    }

    @Test
    void scopeDupCollapsesToOneLinkWithMergedAscendingScopes() {
        MavenReactorLinkExtractor.Result result = run("scopedup");
        List<Link> deps = result.links().stream()
                .filter(l -> l.type().equals("declares_dependency")).toList();
        assertThat(deps).hasSize(1);
        Link dep = deps.get(0);
        assertThat(dep.fields().get("scopes")).isEqualTo(List.of("compile", "test"));
        assertThat(dep.fields().get("type")).isEqualTo("test-jar"); // classifier/type recorded (F5)
        assertThat(dep.fields().get("optional")).isEqualTo(false);
        // G4: ONE id, no scope/type segment.
        assertThat(dep.id()).isEqualTo(
                "build.maven.module:org.sd:sd-web:declares_dependency:build.maven.module:org.sd:sd-api");
    }

    @Test
    void dependencyManagementBomAndExclusionYieldNoDeclaresDependency() {
        MavenReactorLinkExtractor.Result result = run("depmgmt");
        assertThat(result.links().stream().filter(l -> l.type().equals("declares_dependency")))
                .as("depMgmt/BOM/exclusion GAs must NOT mint declares_dependency (F6/G1)")
                .isEmpty();
    }

    @Test
    void selfDependencyMintsNoSelfLoop() {
        MavenReactorLinkExtractor.Result result = run("selfdep");
        assertThat(result.links().stream().filter(l -> l.type().equals("declares_dependency")))
                .isEmpty();
    }

    @Test
    void optionalIsTrueIffAnyContributorAndAllScopesArePreservedThroughTheMerge() {
        // Gate-3 finding B — the SAME (web -> api) GA pair declared twice: once optional=true/provided,
        // once (optional absent → false)/runtime. The merge MUST OR the optional flag (true) and union the
        // scopes (ascending-lex distinct [provided, runtime]) — neither scope dropped, optional not reset.
        MavenReactorLinkExtractor.Result result = run("optmerge");
        List<Link> deps = result.links().stream()
                .filter(l -> l.type().equals("declares_dependency")).toList();
        assertThat(deps).hasSize(1);
        Link dep = deps.get(0);
        assertThat(dep.fields().get("optional")).as("optional = OR over contributors").isEqualTo(true);
        assertThat(dep.fields().get("scopes")).isEqualTo(List.of("provided", "runtime"));
    }

    @Test
    void aggregatesLinkSetIsDistinctFromParentOfLinkSetOnReactor3() {
        // Gate-3 finding D (O-4) — both edge types are emitted but they are DISTINCT relationships: on
        // reactor3 root aggregates {api, web} (from <modules>) while only web declares <parent> → parent_of
        // is {web}. The two id-sets must not be equal (no collapse of aggregates into parent_of).
        MavenReactorLinkExtractor.Result result = run("reactor3");
        List<String> aggregates = ids(result.links(), "aggregates");
        List<String> parentOf = ids(result.links(), "parent_of");
        assertThat(aggregates).isNotEmpty();
        assertThat(parentOf).isNotEmpty();
        assertThat(aggregates).isNotEqualTo(parentOf);
        // No link id appears in BOTH sets (the relationship namespaces are disjoint by id grammar).
        assertThat(aggregates).doesNotContainAnyElementsOf(parentOf);
    }

    @Test
    void ghostModuleEmitsPomMissingDiagnosticAndNoAggregatesEdge() {
        MavenReactorLinkExtractor.Result result = run("ghostmodule");
        String root = "build.maven.module:org.ghost:ghost-root";
        String present = "build.maven.module:org.ghost:ghost-present";
        assertThat(ids(result.links(), "aggregates")).containsExactly(root + ":aggregates:" + present);
        assertThat(codes(result.diagnostics())).contains("maven.module_pom_missing");
    }

    @Test
    void externalParentAndExternalDependencyYieldDiagnosticsAndNoEdges() {
        MavenReactorLinkExtractor.Result result = run("external");
        assertThat(result.links().stream().filter(l -> l.type().equals("parent_of"))).isEmpty();
        assertThat(result.links().stream().filter(l -> l.type().equals("declares_dependency"))).isEmpty();
        assertThat(codes(result.diagnostics())).contains("maven.parent_unresolved", "maven.dependency_external");
    }

    @Test
    void everyLinkCarriesEvidenceAndExactConfidence() {
        MavenReactorLinkExtractor.Result result = run("reactor3");
        assertThat(result.links()).allSatisfy(link -> {
            assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
            assertThat(link.evidence()).isNotEmpty();
            assertThat(link.evidence().get(0).sourcePath()).isNotBlank();
        });
    }

    /**
     * Feature 338 (FR-005a) — every reactor link hardcodes (1, 1): the extractor knows WHICH pom
     * declared the edge but never located the {@code <module>}/{@code <parent>}/{@code <dependency>}
     * element's line. That must read FILE_LEVEL, not a one-line span.
     */
    @Test
    void everyReactorLinkEvidenceDeclaresFileLevelForItsFabricatedLine() {
        MavenReactorLinkExtractor.Result result = run("reactor3");
        assertThat(result.links()).isNotEmpty();
        assertThat(result.links()).allSatisfy(link -> {
            var evidence = link.evidence().get(0);
            assertThat(evidence.lineStart()).isEqualTo(1);
            assertThat(evidence.lineEnd()).isEqualTo(1);
            assertThat(evidence.precision()).isEqualTo(EvidencePrecision.FILE_LEVEL);
            assertThat(evidence.precision()).isNotEqualTo(EvidencePrecision.EXACT_RANGE);
            assertThat(evidence.precision()).isNotEqualTo(EvidencePrecision.EXACT_LINE);
        });
        // All three edge types go through the same fabricating construction.
        assertThat(result.links()).extracting(Link::type)
                .contains("aggregates", "parent_of", "declares_dependency");
    }

    @Test
    void determinismIdenticalLinkIdsAndScopesAcrossTwoRuns() {
        var first = run("scopedup").links().stream()
                .collect(Collectors.toMap(Link::id, l -> String.valueOf(l.fields().get("scopes"))));
        var second = run("scopedup").links().stream()
                .collect(Collectors.toMap(Link::id, l -> String.valueOf(l.fields().get("scopes"))));
        assertThat(second).isEqualTo(first);
    }

    private static List<String> codes(List<Diagnostic> diagnostics) {
        return diagnostics.stream().map(Diagnostic::code).toList();
    }
}
