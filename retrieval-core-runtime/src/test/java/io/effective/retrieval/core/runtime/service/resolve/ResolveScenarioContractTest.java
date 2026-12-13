package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/**
 * Feature 292 (T044) — end-to-end scenarios mirroring spec acceptance stories (opencms-style fixtures).
 */
class ResolveScenarioContractTest {

    @TempDir
    Path projectRoot;

    @Test
    void cmsSqlManagerBareAndFqnCollapseToSameClassId() {
        RetrievalService service = opencmsDbFixture(projectRoot);
        var bare = service.resolveSymbol(new ResolveSymbolRequest("CmsSqlManager", null, null));
        var fqn = service.resolveSymbol(new ResolveSymbolRequest("org.opencms.db.CmsSqlManager", null, null));
        assertThat(bare.variant()).isEqualTo(ResolveSymbolOutcome.Variant.UNIQUE);
        assertThat(fqn.unique().artifactId()).isEqualTo(bare.unique().artifactId());
        assertThat(bare.unique().kind()).isEqualTo("java.class");
    }

    @Test
    void openCmsServletDoGetHashAndDotFormsAgree() {
        RetrievalService service = servletFixture(projectRoot);
        var hash = service.resolveSymbol(new ResolveSymbolRequest("OpenCmsServlet#doGet", null, null));
        var dot = service.resolveSymbol(new ResolveSymbolRequest("OpenCmsServlet.doGet", null, null));
        assertThat(hash.unique().artifactId()).isEqualTo("java.method:org.example.OpenCmsServlet#doGet");
        assertThat(dot.unique().artifactId()).isEqualTo(hash.unique().artifactId());
        assertThat(hash.unique().matchedAttributes()).anyMatch(a -> "containingType".equals(a.key()));
    }

    @Test
    void vfsDriverInsertAliasNestedMemberResolves() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:org.opencms.db.CmsVfsDriver",
                        "CmsVfsDriver", "org.opencms.db.CmsVfsDriver"),
                ResolveSymbolTestFixtures.javaMethod("java.method:org.opencms.db.CmsVfsDriver#insertAlias",
                        "insertAlias", "org.opencms.db.CmsVfsDriver#insertAlias", "org.opencms.db.CmsVfsDriver")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("CmsVfsDriver#insertAlias", null, null));
        assertThat(outcome.unique().artifactId()).isEqualTo("java.method:org.opencms.db.CmsVfsDriver#insertAlias");
    }

    @Test
    void saveOnThreeTypesNeverCollapsesToUnique() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaMethod("java.method:com.a.A#save", "save", "com.a.A#save", "com.a.A"),
                ResolveSymbolTestFixtures.javaMethod("java.method:com.b.B#save", "save", "com.b.B#save", "com.b.B"),
                ResolveSymbolTestFixtures.javaMethod("java.method:com.c.C#save", "save", "com.c.C#save", "com.c.C")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("save", null, 50));
        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.CANDIDATES);
        assertThat(outcome.candidates()).hasSize(3);
        assertThat(outcome.candidates()).allMatch(r -> r.confidence() == Confidence.EXACT);
    }

    @Test
    void kindHintNarrowsBareMemberAmbiguityWhenKindUnique() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.T", "T", "com.example.T"),
                ResolveSymbolTestFixtures.javaMethod("java.method:com.example.T#T", "T", "com.example.T#T",
                        "com.example.T")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("T", "java.class", null));
        assertThat(outcome.unique().kind()).isEqualTo("java.class");
    }

    @Test
    void constantCaseSymbolUnionsBranchesWithoutDroppingEither() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.SAVE_DATA", "SAVE_DATA",
                        "com.example.SAVE_DATA"),
                ResolveSymbolTestFixtures.javaMethod("java.method:com.example.Handler#SAVE_DATA", "SAVE_DATA",
                        "com.example.Handler#SAVE_DATA", "com.example.Handler")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("SAVE_DATA", null, 10));
        assertThat(outcome.candidates()).extracting(r -> r.kind())
                .contains("java.class", "java.method");
    }

    @Test
    void overloadSameSimpleNameReturnsCandidateSet() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaMethod("java.method:com.a.A#process(int)", "process",
                        "com.a.A#process(int)", "com.a.A"),
                ResolveSymbolTestFixtures.javaMethod("java.method:com.a.A#process(String)", "process",
                        "com.a.A#process(String)", "com.a.A")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("A.process", null, null));
        assertThat(outcome.variant()).isEqualTo(ResolveSymbolOutcome.Variant.CANDIDATES);
        assertThat(outcome.candidates()).hasSize(2);
        assertThat(outcome.candidates()).extracting(r -> r.qualifiedName())
                .containsExactlyInAnyOrder("com.a.A#process(int)", "com.a.A#process(String)");
    }

    @Test
    void caseVariantAmbiguityReturnsDistinctArtifactIds() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.Foo", "Foo", "com.example.Foo"),
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.foo", "foo", "com.example.foo")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("Foo", null, 10));
        assertThat(outcome.candidates()).extracting(r -> r.artifactId())
                .containsExactlyInAnyOrder("java.class:com.example.Foo", "java.class:com.example.foo");
    }

    @Test
    void pluginAgnosticWidgetActionResolvesAgainstWidgetOwner() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.demoWidget("demo.widget:ui.Panel", "Panel", "ui.Panel"),
                ResolveSymbolTestFixtures.demoWidgetAction("demo.widget_action:ui.Panel#refresh", "refresh",
                        "ui.Panel#refresh", "ui.Panel")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("Panel#refresh", null, null));
        assertThat(outcome.unique().kind()).isEqualTo("demo.widget_action");
        assertThat(outcome.unique().artifactId()).isEqualTo("demo.widget_action:ui.Panel#refresh");
    }

    @Test
    void defaultLimitIsTenForLargeCandidateSets() {
        var methods = new java.util.ArrayList<io.effective.retrieval.core.api.model.Artifact>();
        for (int i = 0; i < 15; i++) {
            methods.add(ResolveSymbolTestFixtures.javaMethod("java.method:n" + i + "#run", "run",
                    "n" + i + "#run", "n" + i));
        }
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, methods);
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("run", null, null));
        assertThat(outcome.candidates()).hasSize(10);
        assertThat(outcome.omittedCount()).isEqualTo(5);
        assertThat(outcome.truncated()).isTrue();
    }

    @Test
    void maxLimitFiftyAllowsLargerPage() {
        var methods = new java.util.ArrayList<io.effective.retrieval.core.api.model.Artifact>();
        for (int i = 0; i < 40; i++) {
            methods.add(ResolveSymbolTestFixtures.javaMethod("java.method:n" + i + "#m", "m",
                    "n" + i + "#m", "n" + i));
        }
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, methods);
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("m", null, 50));
        assertThat(outcome.candidates()).hasSize(40);
        assertThat(outcome.omittedCount()).isZero();
    }

    @Test
    void resolvedIdRoundTripsViaGetArtifact() {
        RetrievalService service = opencmsDbFixture(projectRoot);
        String id = service.resolveSymbol(new ResolveSymbolRequest("CmsSqlManager", null, null))
                .unique().artifactId();
        assertThat(service.getArtifact(id)).isPresent();
        assertThat(service.getArtifact(id).orElseThrow().name()).isEqualTo("CmsSqlManager");
    }

    private static RetrievalService opencmsDbFixture(Path root) {
        return ResolveSymbolTestFixtures.service(root, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:org.opencms.db.CmsSqlManager",
                        "CmsSqlManager", "org.opencms.db.CmsSqlManager"),
                ResolveSymbolTestFixtures.javaConstructor("java.constructor:org.opencms.db.CmsSqlManager#<init>",
                        "<init>", "org.opencms.db.CmsSqlManager")));
    }

    private static RetrievalService servletFixture(Path root) {
        return ResolveMemberFormTest.servletFixture(root);
    }
}
