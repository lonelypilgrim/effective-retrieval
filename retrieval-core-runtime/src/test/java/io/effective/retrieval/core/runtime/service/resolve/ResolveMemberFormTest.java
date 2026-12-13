package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T020, SC-002) — member-form containment. */
class ResolveMemberFormTest {

    @TempDir
    Path projectRoot;

    @Test
    void hashFormReturnsOwnedMethod() {
        RetrievalService service = servletFixture(projectRoot);
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("OpenCmsServlet#doGet", null, null));
        assertThat(outcome.unique().artifactId()).isEqualTo("java.method:org.example.OpenCmsServlet#doGet");
        assertThat(outcome.unique().confidence()).isEqualTo(Confidence.EXACT);
        assertThat(outcome.unique().matchedAttributes()).anyMatch(a -> "containingType".equals(a.key()));
    }

    @Test
    void dotFormReturnsSameId() {
        RetrievalService service = servletFixture(projectRoot);
        var hash = service.resolveSymbol(new ResolveSymbolRequest("OpenCmsServlet#doGet", null, null));
        var dot = service.resolveSymbol(new ResolveSymbolRequest("OpenCmsServlet.doGet", null, null));
        assertThat(dot.unique().artifactId()).isEqualTo(hash.unique().artifactId());
    }

    static RetrievalService servletFixture(Path projectRoot) {
        return ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:org.example.OpenCmsServlet",
                        "OpenCmsServlet", "org.example.OpenCmsServlet"),
                ResolveSymbolTestFixtures.javaMethod("java.method:org.example.OpenCmsServlet#doGet",
                        "doGet", "org.example.OpenCmsServlet#doGet", "org.example.OpenCmsServlet"),
                ResolveSymbolTestFixtures.javaMethod("java.method:org.example.Other#doGet",
                        "doGet", "org.example.Other#doGet", "org.example.Other")));
    }
}
