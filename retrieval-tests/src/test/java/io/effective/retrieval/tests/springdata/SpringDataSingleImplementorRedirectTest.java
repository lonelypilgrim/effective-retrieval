package io.effective.retrieval.tests.springdata;

import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CG2 (Feature 274) — the 064 single-implementor redirect is RETIRED (spec.md FR-001/FR-004, US1 AC1).
 * When a project hand-writes a {@code FooRepositoryImpl}, the service {@code calls} edge no longer
 * redirects to the IMPL method; it attaches to the statically-typed receiver target — the INTERFACE method
 * {@code FooRepository#findByName} (the receiver {@code repository} is declared {@code FooRepository}).
 * This matches Moderne static semantics; polymorphic reach to the impl is a QUERY-time concern (the union
 * over CG1 {@code overrides} edges), not an extraction-time redirect.
 *
 * <p>This test pins the STATIC-EDGE half of the CG2 golden move: (a) the {@code calls} edge from
 * {@code FooService#load()} now targets {@code FooRepository#findByName} (interface) — NOT the impl; and
 * (b) the CG1 {@code overrides} bridge {@code FooRepositoryImpl#findByName} → {@code FooRepository#findByName}
 * EXISTS. The public {@code explainFlow} walk uses the DEFAULT empty {@code allowedLinkTypes} (a generic
 * multi-link data-flow walk that follows {@code queries_entity}/{@code maps_to}); because the {@code calls}
 * edge now lands directly on the interface method, the interface's {@code queries_entity} →
 * {@code maps_to} persistence chain re-enters this flow without needing the {@code overrides} bridge.
 * (The union-reach half — a callers/impact query for the interface method reaching the impl's chain VIA
 * the {@code overrides} bridge — is asserted separately post-wiring; see {@code unionReachesImplChain...}.)
 */
class SpringDataSingleImplementorRedirectTest {

    @TempDir
    Path projectRoot;

    @Test
    void handWrittenImplCallsEdgeAttachesToInterfaceMethodWithOverridesBridge() throws Exception {
        writeFixture();
        index();

        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.loadStoredIndex(projectRoot);

        FlowExplanationResult flow = service.explainFlow(new FlowExplanationQuery(
                "java.method:com.fixture.svc.FooService#load()"));
        List<String> reached = flow.steps().stream().map(FlowStep::artifactId).toList();

        // CG2: the calls redirect is RETIRED. The calls edge now lands on the INTERFACE method
        // (statically-typed receiver target) — NOT the impl. Pin both the target and the calls link-type.
        assertThat(reached).anyMatch(id -> id.contains("FooRepository#findByName")
                && !id.contains("FooRepositoryImpl#findByName"));
        assertThat(flow.steps())
                .filteredOn(s -> s.artifactId().contains("FooRepository#findByName")
                        && !s.artifactId().contains("FooRepositoryImpl#findByName")
                        && "calls".equals(s.linkType()))
                .singleElement()
                .satisfies(s -> assertThat(s.sourceArtifactId()).contains("FooService#load()"));

        // The calls edge now lands on the interface method directly, so its queries_entity chain re-enters
        // the flow from the interface method (no impl redirect needed). (The CG1 overrides bridge
        // impl->interface still exists and is read by the union at query time; the FORWARD explainFlow walk
        // does not traverse it because it points FROM the impl, not toward it — the union reach is asserted
        // by unionReachesImplOverrideViaOverridesBridge below.)
        assertThat(flow.steps())
                .as("the interface method's queries_entity chain is reachable from the static calls target")
                .anyMatch(s -> "queries_entity".equals(s.linkType())
                        && s.sourceArtifactId().contains("FooRepository#findByName"));
    }

    @Test
    void unionReachesImplOverrideViaOverridesBridge() throws Exception {
        // T034a (US1 AC3, D1/D2): with the union wired, an impact query for the INTERFACE method
        // FooRepository#findByName reaches the impl's overriding method FooRepositoryImpl#findByName by
        // expanding the CG1 `overrides` bridge (the polymorphic union, NOT the retired extraction redirect).
        writeFixture();
        index();

        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.loadStoredIndex(projectRoot);

        io.effective.retrieval.core.api.model.ImpactResult impact =
                service.impact("java.method:com.fixture.repo.FooRepository#findByName(String)");

        // The impl's overriding method is in the blast radius (reached via the overrides hierarchy).
        assertThat(impact.impacted())
                .anyMatch(h -> h.artifactId().contains("FooRepositoryImpl#findByName")
                        && "overrides".equals(h.linkType()));
    }

    private void index() {
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins()).index(projectRoot);
    }

    private List<RetrievalPlugin> plugins() {
        return ServiceLoader.load(RetrievalPlugin.class).stream().map(ServiceLoader.Provider::get).toList();
    }

    private void writeFixture() throws Exception {
        write("src/main/java/com/fixture/model/Foo.java",
                "package com.fixture.model;\n"
                        + "import jakarta.persistence.Entity;\n"
                        + "import jakarta.persistence.Table;\n"
                        + "@Entity @Table(name = \"foos\")\n"
                        + "public class Foo { private Long id; }\n");
        write("src/main/java/com/fixture/repo/FooRepository.java",
                "package com.fixture.repo;\n"
                        + "import com.fixture.model.Foo;\n"
                        + "import org.springframework.data.jpa.repository.JpaRepository;\n"
                        + "public interface FooRepository extends JpaRepository<Foo, Long> {\n"
                        + "  Foo findByName(String name);\n"
                        + "}\n");
        // Hand-written impl — the single concrete implementor that triggers the 064 redirect.
        write("src/main/java/com/fixture/repo/FooRepositoryImpl.java",
                "package com.fixture.repo;\n"
                        + "import com.fixture.model.Foo;\n"
                        + "public class FooRepositoryImpl implements FooRepository {\n"
                        + "  public Foo findByName(String name) { return null; }\n"
                        + "}\n");
        write("src/main/java/com/fixture/svc/FooService.java",
                "package com.fixture.svc;\n"
                        + "import com.fixture.repo.FooRepository;\n"
                        + "import com.fixture.model.Foo;\n"
                        + "public class FooService {\n"
                        + "  private final FooRepository repository;\n"
                        + "  public FooService(FooRepository repository) { this.repository = repository; }\n"
                        + "  public Foo load() { return repository.findByName(\"x\"); }\n"
                        + "}\n");
    }

    private void write(String relative, String content) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
