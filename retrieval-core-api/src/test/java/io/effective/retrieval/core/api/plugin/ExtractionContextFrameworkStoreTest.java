package io.effective.retrieval.core.api.plugin;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.version.ConflictState;
import io.effective.retrieval.core.api.version.FrameworkSelection;
import io.effective.retrieval.core.api.version.FrameworkSelectionStore;
import io.effective.retrieval.core.api.version.SupportLevel;
import io.effective.retrieval.core.api.version.VersionEvidence;
import io.effective.retrieval.core.api.version.VersionScope;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ExtractionContextFrameworkStoreTest {

    private ProjectProfile profile() {
        return new ProjectProfile("default", Path.of("."), List.of(), List.of(), Map.of(), List.of(),
                Map.of(), "gen-1");
    }

    private ExtractionContext context() {
        return new ExtractionContext(profile(), query -> null);
    }

    @Test
    void getterReturnsEmptyDefaultBeforeInjection() {
        ExtractionContext context = context();
        FrameworkSelectionStore store = context.frameworkSelectionStore();
        assertNotNull(store);
        assertTrue(store.snapshot().isEmpty());
    }

    @Test
    void setNullStoreFallsBackToEmpty() {
        ExtractionContext context = context();
        context.setFrameworkSelectionStore(null);
        FrameworkSelectionStore store = context.frameworkSelectionStore();
        assertNotNull(store);
        assertTrue(store.snapshot().isEmpty());
    }

    @Test
    void setStoreInstallsTheGivenInstance() {
        ExtractionContext context = context();
        FrameworkSelectionStore injected = FrameworkSelectionStore.empty();
        VersionScope sc = new VersionScope(VersionScope.ScopeType.FILE, "A.java");
        VersionEvidence ev = new VersionEvidence(VersionEvidence.EvidenceSource.SOURCE, null, "persistence-api",
                null, null, null, "jpa-jakarta", "A.java", sc, Confidence.INFERRED);
        injected.registerConflict("p:f:a:file:A.java", new FrameworkSelection("p:f:a:file:A.java", "p", "f",
                "a", sc, "jpa-jakarta", null, SupportLevel.CURRENT, Confidence.INFERRED, ConflictState.NONE,
                List.of(), List.of(ev)));
        context.setFrameworkSelectionStore(injected);
        assertSame(injected, context.frameworkSelectionStore());
        assertTrue(context.frameworkSelectionStore().get("p:f:a:file:A.java").isPresent());
    }

    @Test
    void linkContextInheritsEmptyStoreDefault() {
        LinkContext linkContext = new LinkContext(profile(), query -> null, List.of(),
                LinkExtractionScope.PROJECT_WIDE);
        assertNotNull(linkContext.frameworkSelectionStore());
        assertTrue(linkContext.frameworkSelectionStore().snapshot().isEmpty());
    }

    @Test
    void linkContextAcceptsInjectedStore() {
        LinkContext linkContext = new LinkContext(profile(), query -> null, List.of(),
                LinkExtractionScope.PROJECT_WIDE);
        FrameworkSelectionStore injected = FrameworkSelectionStore.empty();
        linkContext.setFrameworkSelectionStore(injected);
        assertSame(injected, linkContext.frameworkSelectionStore());
    }
}
