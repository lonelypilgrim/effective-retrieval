package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 241 T007 (FR-003/SC-003, D3): a single per-run ParseRunState holder injected on an
 * ExtractionContext is INHERITED by a LinkContext (one accessor, not two), and the same parse cache is
 * shared so a file consumed by two extractors parses once.
 */
class ParseRunStateWiringTest {

    private static ProjectProfile profile() {
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "gen-1");
    }

    @Test
    void linkContextInheritsTheSingleSharedHolder() {
        ParseRunState shared = ParseRunState.create();
        ExtractionContext artifactContext = new ExtractionContext(profile(), query -> null);
        artifactContext.setParseRunState(shared);
        LinkContext linkContext =
                new LinkContext(profile(), query -> null, List.of(), LinkExtractionScope.PROJECT_WIDE);
        linkContext.setParseRunState(shared);

        // The accessor is declared once on ExtractionContext; LinkContext extends it.
        assertThat(linkContext.parseRunState()).isSameAs(artifactContext.parseRunState());
    }

    @Test
    void parseCacheIsSharedAcrossContextsBackedByOneHolder() throws Exception {
        ParseRunState shared = ParseRunState.create();
        ExtractionContext artifactContext = new ExtractionContext(profile(), query -> null);
        artifactContext.setParseRunState(shared);
        LinkContext linkContext =
                new LinkContext(profile(), query -> null, List.of(), LinkExtractionScope.PROJECT_WIDE);
        linkContext.setParseRunState(shared);

        var dir = java.nio.file.Files.createTempDirectory("parse-run-state");
        Path file = dir.resolve("Shared.java");
        java.nio.file.Files.writeString(file, "class Shared {}");

        ParseService viaArtifact = ParseService.forRun(artifactContext);
        ParseService viaLink = ParseService.forRun(linkContext);
        ParsedUnit fromArtifact = viaArtifact.parse(file);
        ParsedUnit fromLink = viaLink.parse(file);

        assertThat(fromLink).isSameAs(fromArtifact);
    }

    @Test
    void defaultHolderIsEmptyButUsable() {
        // Contexts not wired by the coordinator (plugin unit tests) still get a working holder.
        ExtractionContext context = new ExtractionContext(profile(), query -> null);
        assertThat(context.parseRunState()).isNotNull();
        assertThat(context.parseRunState().<Object>get("absent")).isNull();
    }
}
