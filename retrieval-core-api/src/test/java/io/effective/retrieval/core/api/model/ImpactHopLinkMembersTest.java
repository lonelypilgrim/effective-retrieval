package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Feature 492 (research R5): {@code linkMembers}, the dependent's members holding the crossed link's sites. */
class ImpactHopLinkMembersTest {

    @Test
    @DisplayName("linkMembers is copied, immutable, and null when empty or absent")
    void normalised() {
        List<String> raw = new ArrayList<>(List.of("java:S#a", "java:S#m()"));
        ImpactHop hop = new ImpactHop("java:S", "java.class", "S", 1, "references_type", null, Confidence.EXACT,
                null, List.of("field"), raw);
        raw.add("java:S#late");

        assertThat(hop.linkMembers()).containsExactly("java:S#a", "java:S#m()");
        assertThatThrownBy(() -> hop.linkMembers().add("x")).isInstanceOf(UnsupportedOperationException.class);
        assertThat(new ImpactHop("a", "k", "n", 1, "t", null, null, null, null, List.of()).linkMembers()).isNull();
        assertThat(new ImpactHop("a", "k", "n", 1, "t", null, null, null, null, null).linkMembers()).isNull();
    }

    @Test
    @DisplayName("the 9-argument constructor delegates with linkMembers = null and keeps linkSites")
    void nineArgumentConstructor() {
        ImpactHop hop = new ImpactHop("a", "k", "n", 2, "t", "p:1", Confidence.INFERRED, "via", List.of("field"));

        assertThat(hop.linkMembers()).isNull();
        assertThat(hop.linkSites()).containsExactly("field");
        assertThat(hop).isEqualTo(new ImpactHop("a", "k", "n", 2, "t", "p:1", Confidence.INFERRED, "via",
                List.of("field"), null));
    }
}
