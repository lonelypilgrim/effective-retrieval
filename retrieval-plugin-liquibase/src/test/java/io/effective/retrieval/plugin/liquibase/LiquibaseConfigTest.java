package io.effective.retrieval.plugin.liquibase;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Feature 106 (FR-009): profile-driven changelog entry points with a generic default. */
class LiquibaseConfigTest {

    @Test
    void nullSettingsYieldDefaultWithNoExplicitChangelogs() {
        // ACTION + VERIFY
        LiquibaseConfig config = LiquibaseConfig.fromSettings(null);
        assertThat(config.hasExplicitChangelogs()).isFalse();
        assertThat(config.changelogs()).isEmpty();
    }

    @Test
    void settingsWithoutLiquibaseKeyYieldDefault() {
        // ACTION + VERIFY
        LiquibaseConfig config = LiquibaseConfig.fromSettings(Map.of("other", Map.of("x", "y")));
        assertThat(config.hasExplicitChangelogs()).isFalse();
    }

    @Test
    void explicitChangelogListIsParsedAndNormalized() {
        // SETUP: a nested liquibase.changelogs list, with a backslash path and a blank entry to drop.
        Map<String, Object> settings = Map.of("liquibase",
                Map.of("changelogs", List.of("db\\master.xml", "  ", "db/extra.xml")));

        // ACTION
        LiquibaseConfig config = LiquibaseConfig.fromSettings(settings);

        // VERIFY: blank dropped, backslash normalized to forward slash.
        assertThat(config.hasExplicitChangelogs()).isTrue();
        assertThat(config.changelogs()).containsExactly("db/master.xml", "db/extra.xml");
    }

    @Test
    void malformedChangelogsValueFallsBackToDefault() {
        // SETUP: changelogs is a String, not a List.
        Map<String, Object> settings = Map.of("liquibase", Map.of("changelogs", "db/master.xml"));

        // ACTION + VERIFY
        assertThat(LiquibaseConfig.fromSettings(settings).hasExplicitChangelogs()).isFalse();
    }

    // ---- Feature 108 US2: searchPath list-shape parsing (pure parser, no filesystem) (FR-009) ----

    @Test
    void defaultConfigHasEmptySearchPathAndNotMalformed() {
        // ACTION + VERIFY: absent searchPath → empty list, not flagged malformed.
        LiquibaseConfig config = LiquibaseConfig.fromSettings(null);
        assertThat(config.searchPath()).isEmpty();
        assertThat(config.searchPathMalformed()).isFalse();
    }

    @Test
    void validSearchPathListIsParsedNormalizedAndBlankDropped() {
        // SETUP: a list with a backslash path and a blank entry to drop.
        Map<String, Object> settings = Map.of("liquibase",
                Map.of("searchPath", List.of("api\\src\\main\\resources", "  ", "core/src/main/resources")));

        // ACTION
        LiquibaseConfig config = LiquibaseConfig.fromSettings(settings);

        // VERIFY: blank dropped, backslashes normalized; not malformed.
        assertThat(config.searchPath())
                .containsExactly("api/src/main/resources", "core/src/main/resources");
        assertThat(config.searchPathMalformed()).isFalse();
    }

    @Test
    void absentSearchPathLeavesEmptyAndNotMalformedEvenWithChangelogsPresent() {
        // SETUP: only changelogs present, no searchPath key.
        Map<String, Object> settings = Map.of("liquibase",
                Map.of("changelogs", List.of("db/master.xml")));

        // ACTION
        LiquibaseConfig config = LiquibaseConfig.fromSettings(settings);

        // VERIFY: searchPath empty + not malformed; the changelogs case stays green.
        assertThat(config.searchPath()).isEmpty();
        assertThat(config.searchPathMalformed()).isFalse();
        assertThat(config.changelogs()).containsExactly("db/master.xml");
    }

    @Test
    void nonListSearchPathValueIsEmptyAndFlaggedMalformed() {
        // SETUP: searchPath is a String, not a List (shape-level malformation).
        Map<String, Object> settings = Map.of("liquibase",
                Map.of("searchPath", "api/src/main/resources"));

        // ACTION
        LiquibaseConfig config = LiquibaseConfig.fromSettings(settings);

        // VERIFY: empty searchPath + searchPathMalformed flagged (no diagnostic here — extractor's job).
        assertThat(config.searchPath()).isEmpty();
        assertThat(config.searchPathMalformed()).isTrue();
    }
}
