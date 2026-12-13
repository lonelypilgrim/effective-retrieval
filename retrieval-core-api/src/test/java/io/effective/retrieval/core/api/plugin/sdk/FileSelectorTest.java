package io.effective.retrieval.core.api.plugin.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 098 — pure include/exclude file-selection semantics. The matcher is
 * {@link AntPathMatcher}; patterns are project-root-relative (no leading slash).
 * Contract: a path is accepted iff {@code (include empty OR matches any include)
 * AND NOT matches any exclude} — exclude wins; empty include = everything.
 */
class FileSelectorTest {

    @Test
    void acceptAllAcceptsEveryRelativePath() {
        FileSelector selector = FileSelector.acceptAll();

        assertThat(selector.accepts("src/main/java/Foo.java")).isTrue();
        assertThat(selector.accepts("anything/at/all.txt")).isTrue();
        assertThat(selector.accepts("")).isTrue();
    }

    @Test
    void emptyIncludeAndExcludeAcceptsEverything() {
        FileSelector selector = FileSelector.of(List.of(), List.of());

        assertThat(selector.accepts("src/main/java/Foo.java")).isTrue();
        assertThat(selector.accepts("src/generated/Foo.java")).isTrue();
    }

    @Test
    void excludeSkipsMatchingPathsAndKeepsOthers() {
        FileSelector selector = FileSelector.of(List.of(), List.of("**/generated/**"));

        assertThat(selector.accepts("src/generated/Foo.java")).isFalse();
        assertThat(selector.accepts("module/generated/sub/Bar.java")).isFalse();
        assertThat(selector.accepts("src/main/java/Foo.java")).isTrue();
    }

    @Test
    void nonEmptyIncludeRejectsPathsMatchingNoIncludeGlob() {
        FileSelector selector = FileSelector.of(List.of("**/*.xml"), List.of());

        assertThat(selector.accepts("src/main/resources/struts.xml")).isTrue();
        assertThat(selector.accepts("src/main/java/Foo.java")).isFalse();
    }

    @Test
    void excludeWinsOverIncludeForTheSameFile() {
        FileSelector selector = FileSelector.of(List.of("**/*.java"), List.of("**/generated/**"));

        // matches include (*.java) AND exclude (generated) → exclude wins.
        assertThat(selector.accepts("src/generated/Foo.java")).isFalse();
        // matches include, not exclude → accepted.
        assertThat(selector.accepts("src/main/java/Foo.java")).isTrue();
    }

    @Test
    void patternsAreProjectRootRelativeWithNoLeadingSlash() {
        // A leading-slash pattern does not match a project-root-relative path:
        // the relative path has no leading slash, so "/generated/**" silently never
        // matches. The loader diagnoses this; the selector simply does not match it.
        FileSelector selector = FileSelector.of(List.of(), List.of("/generated/**"));

        assertThat(selector.accepts("generated/Foo.java")).isTrue();
        assertThat(selector.accepts("src/generated/Foo.java")).isTrue();
    }

    @Test
    void topLevelDoubleStarPrefixRequiresNestedSegment() {
        // Documents the AntPathMatcher semantics: "**/generated/**" requires at least
        // one segment before "generated" (a leading slash), so a top-level generated dir
        // needs "generated/**" instead. Pinned so callers/fixtures choose the right glob.
        FileSelector nested = FileSelector.of(List.of(), List.of("**/generated/**"));
        assertThat(nested.accepts("generated/Foo.java")).isTrue(); // NOT excluded (top-level)

        FileSelector topLevel = FileSelector.of(List.of(), List.of("generated/**"));
        assertThat(topLevel.accepts("generated/Foo.java")).isFalse();
    }

    @Test
    void selectionIsDeterministicAcrossRepeatedCalls() {
        FileSelector selector = FileSelector.of(List.of("src/**"), List.of("**/generated/**"));

        for (int i = 0; i < 3; i++) {
            assertThat(selector.accepts("src/main/java/Foo.java")).isTrue();
            assertThat(selector.accepts("src/generated/Foo.java")).isFalse();
            assertThat(selector.accepts("other/Baz.java")).isFalse();
        }
    }

    @Test
    void nullRelativePathIsRejected() {
        assertThat(FileSelector.of(List.of(), List.of()).accepts(null)).isFalse();
        assertThat(FileSelector.acceptAll().accepts(null)).isFalse();
    }

    @Test
    void refinedByRequiresBothSelectorsToAcceptPath() {
        FileSelector global = FileSelector.of(List.of("src/**"), List.of());
        FileSelector plugin = FileSelector.of(List.of("src/main/**"), List.of());

        FileSelector refined = global.refinedBy(plugin);

        assertThat(refined.accepts("src/main/java/Foo.java")).isTrue();
        assertThat(refined.accepts("src/test/java/FooTest.java")).isFalse();
        assertThat(refined.accepts("other/Foo.java")).isFalse();
    }

    @Test
    void refinedByKeepsGlobalExcludeAuthoritativeOverPluginInclude() {
        FileSelector global = FileSelector.of(List.of(), List.of("src/generated/**"));
        FileSelector plugin = FileSelector.of(List.of("src/generated/**"), List.of());

        FileSelector refined = global.refinedBy(plugin);

        assertThat(refined.accepts("src/generated/Foo.java")).isFalse();
        assertThat(refined.accepts("src/main/Foo.java")).isFalse();
    }

    @Test
    void refinedByIdentityFastPathsAvoidWrapperAllocation() {
        FileSelector global = FileSelector.of(List.of("src/**"), List.of());
        FileSelector plugin = FileSelector.of(List.of("src/main/**"), List.of());

        // accept-all on either side returns the other selector unchanged.
        assertThat(FileSelector.acceptAll().refinedBy(plugin)).isSameAs(plugin);
        assertThat(global.refinedBy(FileSelector.acceptAll())).isSameAs(global);
        // Null plugin selector means "no refinement".
        assertThat(global.refinedBy(null)).isSameAs(global);
        assertThat(FileSelector.acceptAll().refinedBy(null)).isSameAs(FileSelector.acceptAll());
    }

    @Test
    void refinedSelectorStillRejectsNullPath() {
        FileSelector refined = FileSelector.of(List.of("src/**"), List.of())
                .refinedBy(FileSelector.of(List.of("src/main/**"), List.of()));

        assertThat(refined.accepts(null)).isFalse();
    }
}
