package io.effective.retrieval.graph.snapshot;

import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.link;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LinkFacetFields;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 492 (research R3/R5): the two reserved facets core learns for type-level links, {@code defaultWalk: leaf}
 * and {@code members}. Both are read by value from {@code Link.fields}, never by link type.
 */
class DefaultWalkPolicyLeafTest {

    private static Link with(Map<String, Object> fields) {
        return link("a", "b", "any_type", Confidence.EXACT, fields);
    }

    private static Map<String, Object> walk(Object value) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(LinkFacetFields.DEFAULT_WALK, value);
        return fields;
    }

    @Test
    @DisplayName("the new reserved literals are 'leaf' and 'members'")
    void reservedLiterals() {
        assertThat(LinkFacetFields.DEFAULT_WALK_LEAF).isEqualTo("leaf");
        assertThat(LinkFacetFields.MEMBERS).isEqualTo("members");
    }

    @Test
    @DisplayName("leaf is true only for the exact value 'leaf'; a leaf link still counts")
    void leafByExactValue() {
        Link leaf = with(walk("leaf"));
        assertThat(DefaultWalkPolicy.leaf(leaf)).isTrue();
        assertThat(DefaultWalkPolicy.counts(leaf, false)).isTrue();

        assertThat(DefaultWalkPolicy.leaf(with(walk("LEAF")))).isFalse();
        assertThat(DefaultWalkPolicy.leaf(with(walk("exclude")))).isFalse();
        assertThat(DefaultWalkPolicy.leaf(with(walk(Boolean.TRUE)))).isFalse();
        assertThat(DefaultWalkPolicy.leaf(with(Map.of()))).isFalse();
        assertThat(DefaultWalkPolicy.leaf(null)).isFalse();
    }

    @Test
    @DisplayName("membersOf: null when absent, empty or not a list; otherwise an immutable string copy in order")
    void membersOf() {
        assertThat(DefaultWalkPolicy.membersOf(null)).isNull();
        assertThat(DefaultWalkPolicy.membersOf(with(Map.of()))).isNull();
        assertThat(DefaultWalkPolicy.membersOf(with(Map.of(LinkFacetFields.MEMBERS, List.of())))).isNull();
        assertThat(DefaultWalkPolicy.membersOf(with(Map.of(LinkFacetFields.MEMBERS, "m1")))).isNull();

        List<Object> raw = new ArrayList<>(List.of("java:S#m()", "java:S#f"));
        List<String> members = DefaultWalkPolicy.membersOf(with(Map.of(LinkFacetFields.MEMBERS, raw)));
        assertThat(members).containsExactly("java:S#m()", "java:S#f");

        raw.add("java:S#late");
        assertThat(members).containsExactly("java:S#m()", "java:S#f");
        assertThatThrownBy(() -> members.add("x")).isInstanceOf(UnsupportedOperationException.class);
    }
}
