package io.effective.retrieval.core.api.model;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ImpactHopTest {
    @Test
    void storesExactImpactEvidenceFields() {
        ImpactHop hop = new ImpactHop("java.class:com.example.orders.OrderServiceImpl", "java.class",
                "OrderServiceImpl", 1, "reads",
                "src/main/java/com/example/orders/OrderServiceImpl.java:L3-L13");

        assertThat(hop.artifactId()).isEqualTo("java.class:com.example.orders.OrderServiceImpl");
        assertThat(hop.artifactKind()).isEqualTo("java.class");
        assertThat(hop.name()).isEqualTo("OrderServiceImpl");
        assertThat(hop.hopDistance()).isEqualTo(1);
        assertThat(hop.linkType()).isEqualTo("reads");
        assertThat(hop.sourceLocation())
                .isEqualTo("src/main/java/com/example/orders/OrderServiceImpl.java:L3-L13");
        assertThat(hop.confidence()).isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void preservesExplicitLinkConfidenceForImpactAggregation() {
        ImpactHop hop = new ImpactHop("java.class:com.example.orders.OrderRepository", "java.class",
                "OrderRepository", 1, "queries", "src/OrderRepository.java:L10-L22", Confidence.INFERRED);

        assertThat(hop.linkType()).isEqualTo("queries");
        assertThat(hop.confidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void allowsMissingSourceLocationAndDefaultsOptionalDisplayFields() {
        ImpactHop hop = new ImpactHop("java.class:MissingFromLucene", null, null, 2, null, null);

        assertThat(hop.artifactId()).isEqualTo("java.class:MissingFromLucene");
        assertThat(hop.artifactKind()).isEqualTo("");
        assertThat(hop.name()).isEqualTo("");
        assertThat(hop.hopDistance()).isEqualTo(2);
        assertThat(hop.linkType()).isEqualTo("unknown");
        assertThat(hop.sourceLocation()).isNull();
        assertThat(hop.confidence()).isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void rejectsNonPositiveHopDistance() {
        assertThatThrownBy(() -> new ImpactHop("java.class:Origin", "java.class", "Origin", 0,
                "calls", "src/Origin.java:L1-L5"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("hopDistance");
    }

    @Test
    void keepsRecordEqualityForSameValues() {
        ImpactHop first = new ImpactHop("spring.bean:orderService", "spring.bean", "orderService",
                2, "configured_as", "src/main/resources/spring/orders.xml:L3-L3");
        ImpactHop second = new ImpactHop("spring.bean:orderService", "spring.bean", "orderService",
                2, "configured_as", "src/main/resources/spring/orders.xml:L3-L3");

        assertThat(first).isEqualTo(second);
        assertThat(first.hashCode()).isEqualTo(second.hashCode());
    }

    // Feature 490 (research R6): the sites of the link a hop crossed. Absent unless the link carried them, so
    // rows that did not cross such a link keep their bytes.

    @Test
    void linkSitesDefaultToNullOnEveryShorterConstructor() {
        ImpactHop six = new ImpactHop("java.class:A", "java.class", "A", 1, "calls", null);
        ImpactHop seven = new ImpactHop("java.class:A", "java.class", "A", 1, "calls", null, Confidence.EXACT);
        ImpactHop eight = new ImpactHop("java.class:A", "java.class", "A", 1, "calls", null, Confidence.EXACT,
                "java.method:A#m()");

        assertThat(six.linkSites()).isNull();
        assertThat(seven.linkSites()).isNull();
        assertThat(eight.linkSites()).isNull();
        assertThat(eight.viaMember()).isEqualTo("java.method:A#m()");
    }

    @Test
    void linkSitesAreCopiedImmutablyInTheGivenOrder() {
        List<String> sites = new ArrayList<>(List.of("field", "import-used", "return"));
        ImpactHop hop = new ImpactHop("java.class:D", "java.class", "D", 1, "references_type", null,
                Confidence.EXACT, "java.field:D#f", sites);
        sites.add("local");

        assertThat(hop.linkSites()).containsExactly("field", "import-used", "return");
        assertThatThrownBy(() -> hop.linkSites().add("cast")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void emptyLinkSitesNormaliseToNull() {
        ImpactHop hop = new ImpactHop("java.class:D", "java.class", "D", 1, "references_type", null,
                Confidence.EXACT, null, List.of());

        assertThat(hop.linkSites()).isNull();
    }

    @Test
    void linkSitesTakePartInEquality() {
        ImpactHop with = new ImpactHop("java.class:D", "", "", 1, "references_type", null, Confidence.EXACT, null,
                List.of("field"));
        ImpactHop without = new ImpactHop("java.class:D", "", "", 1, "references_type", null, Confidence.EXACT,
                null);

        assertThat(with).isNotEqualTo(without);
    }
}
