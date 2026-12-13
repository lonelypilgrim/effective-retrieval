package io.effective.retrieval.graph.snapshot;

import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.link;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LinkFacetFields;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 490 (FR-013a, research R3): the single "counts as a reference by default" predicate. It reads only the
 * reserved {@link LinkFacetFields#DEFAULT_WALK} key, never a link type, so the same rule holds for any plugin that
 * marks a link default-excluded.
 */
class DefaultWalkPolicyTest {

    private static Link withFields(String type, Map<String, Object> fields) {
        return link("a", "b", type, Confidence.EXACT, fields);
    }

    private static Map<String, Object> marked(Object value) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("sites", java.util.List.of("import-unused"));
        fields.put(LinkFacetFields.DEFAULT_WALK, value);
        return fields;
    }

    @Test
    @DisplayName("the reserved keys are the documented literals")
    void reservedKeysAreStable() {
        assertThat(LinkFacetFields.DEFAULT_WALK).isEqualTo("defaultWalk");
        assertThat(LinkFacetFields.DEFAULT_WALK_EXCLUDE).isEqualTo("exclude");
        assertThat(LinkFacetFields.SITES).isEqualTo("sites");
    }

    @Test
    @DisplayName("a link marked defaultWalk=exclude does not count unless default-excluded links are admitted")
    void excludeMarkerIsHonouredAndWidenable() {
        Link excluded = withFields("any_type", marked(LinkFacetFields.DEFAULT_WALK_EXCLUDE));

        assertThat(DefaultWalkPolicy.counts(excluded, false)).isFalse();
        assertThat(DefaultWalkPolicy.counts(excluded, true)).isTrue();
    }

    @Test
    @DisplayName("the marker is read by value: another value, an absent key and empty fields all count")
    void onlyTheExactExcludeValueExcludes() {
        assertThat(DefaultWalkPolicy.counts(withFields("t", marked("include")), false)).isTrue();
        assertThat(DefaultWalkPolicy.counts(withFields("t", marked("EXCLUDE")), false)).isTrue();
        assertThat(DefaultWalkPolicy.counts(withFields("t", marked(Boolean.TRUE)), false)).isTrue();
        assertThat(DefaultWalkPolicy.counts(withFields("t", Map.of("sites", java.util.List.of("field"))), false))
                .isTrue();
        assertThat(DefaultWalkPolicy.counts(withFields("t", Map.of()), false)).isTrue();
    }

    @Test
    @DisplayName("the predicate keys on the field, not the type: the same marker on calls is honoured too")
    void typeIsIrrelevant() {
        assertThat(DefaultWalkPolicy.counts(withFields("calls", marked("exclude")), false)).isFalse();
        assertThat(DefaultWalkPolicy.counts(withFields("lexical.binds_class", marked("exclude")), false)).isFalse();
    }

    @Test
    @DisplayName("a null link fails open, like CallsFacetPolicy.keep")
    void nullLinkCounts() {
        assertThat(DefaultWalkPolicy.counts(null, false)).isTrue();
    }

    @Test
    @DisplayName("hasSites: a non-empty sites list of any link type, and nothing else (493 R12)")
    void hasSitesReadsOnlyANonEmptySitesList() {
        assertThat(DefaultWalkPolicy.hasSites(withFields("any_type", Map.of("sites", java.util.List.of("field")))))
                .isTrue();
        assertThat(DefaultWalkPolicy.hasSites(withFields("t", marked(LinkFacetFields.DEFAULT_WALK_EXCLUDE))))
                .as("exclusion is the caller's decision, not identity's").isTrue();
        assertThat(DefaultWalkPolicy.hasSites(withFields("t", Map.of("sites", java.util.List.of())))).isFalse();
        assertThat(DefaultWalkPolicy.hasSites(withFields("t", Map.of("sites", "field")))).isFalse();
        assertThat(DefaultWalkPolicy.hasSites(withFields("t", Map.of("count", 1)))).isFalse();
        assertThat(DefaultWalkPolicy.hasSites(withFields("t", Map.of()))).isFalse();
        assertThat(DefaultWalkPolicy.hasSites(null)).isFalse();
    }
}
