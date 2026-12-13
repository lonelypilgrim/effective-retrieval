package io.effective.retrieval.core.api.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 529 (FR-004, FR-006): the projection serves exactly the declared keys a link carries, in declared order.
 * {@code Link} copies its fields with {@code Map.copyOf}, so the stored map's iteration order is unspecified and a
 * stored value is never null; blank strings are the absent values a link can actually hold.
 */
class LinkFieldProjectionTest {

    private static final String HTTP = "acme.http.invokes";
    private static final LinkFieldProjection PROJECTION = LinkFieldProjection.of(
            Map.of(HTTP, List.of("verb", "clientPath", "matchedPattern")));

    private static Link link(String type, Map<String, Object> fields) {
        Evidence evidence = new Evidence("fixture", "src/A.java", 1, 1, type, "fixture", Confidence.INFERRED);
        return new Link("a:" + type + ":b", "a", "b", type, Confidence.INFERRED, "fixture", fields, "fixture",
                "generation-1", List.of(evidence));
    }

    @Test
    void theDeclaredKeysAreServedInDeclaredOrderWhateverTheStoredOrder() {
        // Many undeclared keys, so the stored map's iteration order is very unlikely to match the declared one.
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("zeta", "z");
        fields.put("matchedPattern", "/loans/{id}");
        fields.put("architecturalRole", "client");
        fields.put("clientPath", "/loans/7");
        fields.put("alpha", "a");
        fields.put("verb", "GET");

        Map<String, Object> served = PROJECTION.project(link(HTTP, fields));

        assertThat(served).isNotNull();
        assertThat(new ArrayList<>(served.keySet())).containsExactly("verb", "clientPath", "matchedPattern");
        assertThat(served).isEqualTo(Map.of("verb", "GET", "clientPath", "/loans/7",
                "matchedPattern", "/loans/{id}"));
    }

    @Test
    void anAbsentDeclaredKeyIsOmittedAndTheRestKeepTheirOrder() {
        Map<String, Object> served = PROJECTION.project(link(HTTP,
                Map.of("matchedPattern", "/loans/{id}", "verb", "POST", "architecturalRole", "client")));

        assertThat(served).isNotNull();
        assertThat(new ArrayList<>(served.entrySet())).containsExactly(Map.entry("verb", "POST"),
                Map.entry("matchedPattern", "/loans/{id}"));
    }

    @Test
    void aBlankValueIsAbsent() {
        Map<String, Object> served = PROJECTION.project(link(HTTP,
                Map.of("verb", " ", "clientPath", "", "matchedPattern", "/p")));

        assertThat(served).isEqualTo(Map.of("matchedPattern", "/p"));
    }

    @Test
    void aLinkWithNoDeclaredKeyPresentProjectsToNull() {
        assertThat(PROJECTION.project(link(HTTP, Map.of("architecturalRole", "client", "verb", "")))).isNull();
        // Anti-vacuity: the same type with one declared key present does project.
        assertThat(PROJECTION.project(link(HTTP, Map.of("verb", "GET")))).isEqualTo(Map.of("verb", "GET"));
    }

    @Test
    void anUndeclaredTypeProjectsToNullWhateverItCarries() {
        assertThat(PROJECTION.project(link("calls", Map.of("verb", "GET", "clientPath", "/x")))).isNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    void aListValueIsServedAsACopyAndOtherScalarsPassThrough() {
        LinkFieldProjection projection = LinkFieldProjection.of(Map.of(HTTP, List.of("verbs", "count", "exact")));

        Map<String, Object> served = projection.project(link(HTTP,
                Map.of("verbs", List.of("GET", "HEAD"), "count", 2, "exact", true)));

        assertThat(served).isEqualTo(Map.of("verbs", List.of("GET", "HEAD"), "count", 2, "exact", true));
        assertThat(new ArrayList<>(served.keySet())).containsExactly("verbs", "count", "exact");
        assertThatThrownBy(() -> ((List<Object>) served.get("verbs")).add("PUT"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> served.put("other", "x")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void noneAndAnEmptyDeclarationProjectEveryLinkToNull() {
        Link declared = link(HTTP, Map.of("verb", "GET"));

        assertThat(LinkFieldProjection.NONE.project(declared)).isNull();
        assertThat(LinkFieldProjection.of(Map.of()).project(declared)).isNull();
        assertThat(LinkFieldProjection.of(null).project(declared)).isNull();
        // Anti-vacuity: the declared projection serves this very link.
        assertThat(PROJECTION.project(declared)).isEqualTo(Map.of("verb", "GET"));
    }

    @Test
    void theDeclarationIsCopiedSoALaterChangeToTheCallersMapChangesNothing() {
        Map<String, List<String>> declared = new LinkedHashMap<>();
        List<String> keys = new ArrayList<>(List.of("verb"));
        declared.put(HTTP, keys);
        LinkFieldProjection projection = LinkFieldProjection.of(declared);

        keys.add("clientPath");
        declared.put("calls", List.of("verb"));

        assertThat(projection.project(link(HTTP, Map.of("verb", "GET", "clientPath", "/x"))))
                .isEqualTo(Map.of("verb", "GET"));
        assertThat(projection.project(link("calls", Map.of("verb", "GET")))).isNull();
    }
}
