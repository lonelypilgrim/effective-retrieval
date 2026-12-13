package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome.Variant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T016, SC-001) — type-form resolution + twin collapse. */
class ResolveTypeFormTest {

    @TempDir
    Path projectRoot;

    @Test
    void bareTypeNameReturnsUniqueClassId() {
        RetrievalService service = fixture();
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("CmsSqlManager", null, null));
        assertThat(outcome.variant()).isEqualTo(Variant.UNIQUE);
        assertThat(outcome.unique().artifactId()).isEqualTo("java.class:org.opencms.db.CmsSqlManager");
        assertThat(outcome.unique().kind()).isEqualTo("java.class");
        assertThat(outcome.unique().confidence()).isEqualTo(Confidence.EXACT);
        assertThat(outcome.unique().matchedAttributes()).anyMatch(a -> "name".equals(a.key()));
    }

    @Test
    void fqnTypeFormReturnsSameUniqueId() {
        RetrievalService service = fixture();
        var bare = service.resolveSymbol(new ResolveSymbolRequest("CmsSqlManager", null, null));
        var fqn = service.resolveSymbol(new ResolveSymbolRequest("org.opencms.db.CmsSqlManager", null, null));
        assertThat(fqn.unique().artifactId()).isEqualTo(bare.unique().artifactId());
    }

    private static RetrievalService fixture() {
        return ResolveSymbolTestFixtures.service(Path.of("."), List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:org.opencms.db.CmsSqlManager",
                        "CmsSqlManager", "org.opencms.db.CmsSqlManager"),
                ResolveSymbolTestFixtures.javaConstructor("java.constructor:org.opencms.db.CmsSqlManager#<init>",
                        "<init>", "org.opencms.db.CmsSqlManager")));
    }
}
