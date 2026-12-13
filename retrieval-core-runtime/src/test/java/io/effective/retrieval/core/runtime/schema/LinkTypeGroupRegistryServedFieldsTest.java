package io.effective.retrieval.core.runtime.schema;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 529 (FR-002, US3 AS1–AS4, RC-004): resolution of the plugins' served-field declarations. Only a type the
 * declaring plugin owns is accepted (the ownership oracle of 526's appendix follows); a reserved or blank key is
 * refused alone; a duplicate collapses to its first occurrence; every refusal is a coded line and none fails startup.
 */
class LinkTypeGroupRegistryServedFieldsTest {

    private static final String FEIGN = "acme.feign.invokes";
    private static final String REST = "acme.rest.invokes";

    private static LinkTypeSemanticContribution contribution(String pluginId, Map<String, List<String>> fields,
            Set<String> follows) {
        return new LinkTypeSemanticContribution() {
            @Override
            public String pluginId() {
                return pluginId;
            }

            @Override
            public Map<String, LinkTypeTier> linkTypeTiers() {
                return Map.of();
            }

            @Override
            public Set<String> ownedArtifactKinds() {
                return Set.of();
            }

            @Override
            public Set<String> appendixFollows() {
                return follows;
            }

            @Override
            public Map<String, List<String>> servedLinkFields() {
                return fields;
            }
        };
    }

    private static LinkTypeSemanticContribution contribution(String pluginId, Map<String, List<String>> fields) {
        return contribution(pluginId, fields, Set.of());
    }

    private static LinkTypeGroupRegistry registry(Map<String, Set<String>> owned,
            LinkTypeSemanticContribution... contributions) {
        return new LinkTypeGroupRegistry(List.of(contributions), LinkTypeGroupRegistry.OwnershipOracle.of(owned));
    }

    @Test
    void anOwnedDeclarationIsAcceptedInDeclaredOrderWithTypesSorted() {
        Map<String, List<String>> declared = new LinkedHashMap<>();
        declared.put(REST, List.of("clientPath", "matchedPattern"));
        declared.put(FEIGN, List.of("verb", "clientPath", "matchedPattern"));

        LinkTypeGroupRegistry registry = registry(Map.of("acme-http", Set.of(FEIGN, REST)),
                contribution("acme-http", declared));

        assertThat(registry.acceptedServedLinkFields()).containsExactly(
                Map.entry(FEIGN, List.of("verb", "clientPath", "matchedPattern")),
                Map.entry(REST, List.of("clientPath", "matchedPattern")));
        assertThat(registry.diagnostics()).isEmpty();
    }

    @Test
    void anUnownedTypeIsRefusedWholeWithOneLinePerKey() {
        LinkTypeGroupRegistry registry = registry(Map.of("acme-http", Set.of(FEIGN)),
                contribution("acme-http", Map.of(FEIGN, List.of("verb"), "calls", List.of("verb", "callee"))));

        assertThat(registry.acceptedServedLinkFields()).containsExactly(Map.entry(FEIGN, List.of("verb")));
        assertThat(registry.diagnostics()).containsExactly(
                "linktype.fields.unowned: plugin 'acme-http' declared served field 'verb' for link type 'calls' "
                        + "it does not own; ignored",
                "linktype.fields.unowned: plugin 'acme-http' declared served field 'callee' for link type 'calls' "
                        + "it does not own; ignored");
    }

    @Test
    void eachReservedKeyIsRefusedAndTheOtherKeysAreKept() {
        LinkTypeGroupRegistry registry = registry(Map.of("acme-http", Set.of(FEIGN)),
                contribution("acme-http", Map.of(FEIGN, List.of("sites", "verb", "members", "defaultWalk",
                        "clientPath"))));

        assertThat(registry.acceptedServedLinkFields()).containsExactly(
                Map.entry(FEIGN, List.of("verb", "clientPath")));
        assertThat(registry.diagnostics()).containsExactly(
                "linktype.fields.reserved_key: plugin 'acme-http' declared served field 'sites' for link type '"
                        + FEIGN + "', which core reserves; ignored",
                "linktype.fields.reserved_key: plugin 'acme-http' declared served field 'members' for link type '"
                        + FEIGN + "', which core reserves; ignored",
                "linktype.fields.reserved_key: plugin 'acme-http' declared served field 'defaultWalk' for link type '"
                        + FEIGN + "', which core reserves; ignored");
    }

    @Test
    void aBlankKeyIsRefusedAndTheOtherKeysAreKept() {
        LinkTypeGroupRegistry registry = registry(Map.of("acme-http", Set.of(FEIGN)),
                contribution("acme-http", Map.of(FEIGN, Arrays.asList("verb", " ", null, "clientPath"))));

        assertThat(registry.acceptedServedLinkFields()).containsExactly(
                Map.entry(FEIGN, List.of("verb", "clientPath")));
        assertThat(registry.diagnostics()).containsExactly(
                "linktype.fields.blank_key: plugin 'acme-http' declared a blank served field for link type '"
                        + FEIGN + "'; ignored",
                "linktype.fields.blank_key: plugin 'acme-http' declared a blank served field for link type '"
                        + FEIGN + "'; ignored");
    }

    @Test
    void aTypeWhoseEveryKeyIsRefusedIsNotAccepted() {
        LinkTypeGroupRegistry registry = registry(Map.of("acme-http", Set.of(FEIGN)),
                contribution("acme-http", Map.of(FEIGN, List.of("sites", ""))));

        assertThat(registry.acceptedServedLinkFields()).isEmpty();
        assertThat(registry.diagnostics()).hasSize(2);
        assertThat(registry.diagnostics().get(0)).startsWith("linktype.fields.reserved_key: ");
        assertThat(registry.diagnostics().get(1)).startsWith("linktype.fields.blank_key: ");
    }

    @Test
    void aDuplicateKeyCollapsesToItsFirstOccurrenceWithoutALine() {
        LinkTypeGroupRegistry registry = registry(Map.of("acme-http", Set.of(FEIGN)),
                contribution("acme-http", Map.of(FEIGN, List.of("verb", "clientPath", "verb", " verb"))));

        // " verb" is trimmed to "verb" before the duplicate check: a key is matched against Link.fields verbatim
        // once trimmed, so the trimmed spelling is the same key.
        assertThat(registry.acceptedServedLinkFields()).containsExactly(
                Map.entry(FEIGN, List.of("verb", "clientPath")));
        assertThat(registry.diagnostics()).isEmpty();
    }

    @Test
    void noDeclarationLeavesTheAcceptedMapEmpty() {
        LinkTypeGroupRegistry registry = registry(Map.of("acme-http", Set.of(FEIGN)),
                contribution("acme-http", Map.of()));

        assertThat(registry.acceptedServedLinkFields()).isEmpty();
        assertThat(registry.diagnostics()).isEmpty();
    }

    @Test
    void twoOwnersRecordTheFirstByPluginIdWhateverTheInputOrder() {
        Map<String, Set<String>> owned = Map.of("a-plugin", Set.of(FEIGN), "b-plugin", Set.of(FEIGN));
        LinkTypeSemanticContribution a = contribution("a-plugin", Map.of(FEIGN, List.of("verb")));
        LinkTypeSemanticContribution b = contribution("b-plugin", Map.of(FEIGN, List.of("clientPath")));

        assertThat(registry(owned, a, b).acceptedServedLinkFields()).containsExactly(
                Map.entry(FEIGN, List.of("verb")));
        assertThat(registry(owned, b, a).acceptedServedLinkFields()).containsExactly(
                Map.entry(FEIGN, List.of("verb")));
    }

    @Test
    void aFieldsDeclarationLeavesTheAcceptedFollowsAndTheirDiagnosticsUnchanged() {
        Map<String, Set<String>> owned = Map.of("acme-http", Set.of(FEIGN, REST));
        LinkTypeGroupRegistry followsOnly = registry(owned,
                contribution("acme-http", Map.of(), Set.of(FEIGN, "calls")));
        LinkTypeGroupRegistry both = registry(owned,
                contribution("acme-http", Map.of(REST, List.of("clientPath")), Set.of(FEIGN, "calls")));

        assertThat(both.acceptedAppendixFollows()).isEqualTo(followsOnly.acceptedAppendixFollows())
                .containsExactly(Map.entry(FEIGN, "acme-http"));
        assertThat(both.diagnostics()).isEqualTo(followsOnly.diagnostics()).singleElement()
                .satisfies(line -> assertThat(line).startsWith("linktype.appendix.unowned: "));
        assertThat(both.acceptedServedLinkFields()).containsExactly(Map.entry(REST, List.of("clientPath")));
    }

    @Test
    void theAcceptedMapIsUnmodifiable() {
        LinkTypeGroupRegistry registry = registry(Map.of("acme-http", Set.of(FEIGN)),
                contribution("acme-http", Map.of(FEIGN, List.of("verb"))));

        assertThat(registry.acceptedServedLinkFields()).containsExactly(Map.entry(FEIGN, List.of("verb")));
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> registry.acceptedServedLinkFields().get(FEIGN).add("clientPath"))
                .isInstanceOf(UnsupportedOperationException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> registry.acceptedServedLinkFields().put(REST, List.of()))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
