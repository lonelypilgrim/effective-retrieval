package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 178 (T004): the additive {@link PluginDescriptor#edgeTypeDeclarations()} SPI accessor.
 * Asserts (a) the derived default — a descriptor built with only {@code linkTypes()} returns one
 * {@code EdgeTypeDeclaration {name,"","varies",1}} per name; (b) back-compat — the 10-/14-/15-arg
 * constructor shapes still compile and the accessor is non-null; (c) a stored non-empty 16th-component
 * list is returned verbatim.
 */
class PluginDescriptorEdgeTypesTest {

    @Test
    void derivesDefaultDeclarationsFromLinkTypesWhenNoneStored() {
        PluginDescriptor d = new PluginDescriptor(
                "demo", "1", List.of(), List.of(), List.of("demo.kind"),
                List.of("calls", "demo.touches"), List.of(), List.of(), List.of(), List.of());

        List<EdgeTypeDeclaration> declarations = d.edgeTypeDeclarations();
        assertThat(declarations).containsExactly(
                new EdgeTypeDeclaration("calls", "", "varies", 1),
                new EdgeTypeDeclaration("demo.touches", "", "varies", 1));
    }

    @Test
    void derivedDefaultIsEmptyWhenNoLinkTypes() {
        PluginDescriptor d = new PluginDescriptor(
                "demo", "1", List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        assertThat(d.edgeTypeDeclarations()).isEmpty();
    }

    @Test
    void backCompatFourteenArgShapeCompilesAndAccessorIsNonNull() {
        PluginDescriptor d = new PluginDescriptor(
                "demo", "1", List.of(), List.of(), List.of(), List.of("calls"), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of());
        assertThat(d.edgeTypeDeclarations()).isNotNull();
        assertThat(d.edgeTypeDeclarations()).containsExactly(new EdgeTypeDeclaration("calls", "", "varies", 1));
    }

    @Test
    void backCompatFifteenArgShapeCompilesAndAccessorIsNonNull() {
        PluginDescriptor d = new PluginDescriptor(
                "demo", "1", List.of(), List.of(), List.of(), List.of("calls"), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        assertThat(d.edgeTypeDeclarations()).isNotNull();
        assertThat(d.edgeTypeDeclarations()).containsExactly(new EdgeTypeDeclaration("calls", "", "varies", 1));
    }

    @Test
    void storedNonEmptyDeclarationsAreReturnedVerbatim() {
        EdgeTypeDeclaration rich = new EdgeTypeDeclaration("js.calls_endpoint", "a JS fetch", "INFERRED", 1);
        PluginDescriptor d = new PluginDescriptor(
                "demo", "1", List.of(), List.of(), List.of(), List.of("js.calls_endpoint"), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(rich));

        assertThat(d.edgeTypeDeclarations()).containsExactly(rich);
    }
}
