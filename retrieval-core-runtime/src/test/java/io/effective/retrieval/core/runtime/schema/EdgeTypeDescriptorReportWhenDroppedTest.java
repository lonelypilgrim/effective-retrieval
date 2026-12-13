package io.effective.retrieval.core.runtime.schema;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.EdgeTypeDeclaration;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 268 (T004 / FR-011): {@link EdgeTypeDescriptor} surfaces {@code reportWhenDropped} from the
 * declaring plugin's {@link EdgeTypeDeclaration} through the {@link EdgeTypeRegistry}, OR-merged across
 * co-declarers, defaulting to {@code false} for an unmarked type.
 */
class EdgeTypeDescriptorReportWhenDroppedTest {

    @Test
    void registrySurfacesTheOptInFromTheDeclaration() {
        EdgeTypeRegistry registry = EdgeTypeRegistry.build(List.of(
                descriptor("alpha", List.of(
                        new EdgeTypeDeclaration("mybatis.statement", "stmt -> table", "INFERRED", 1, true),
                        new EdgeTypeDeclaration("calls", "A invokes B", "EXACT", 1, false)))), null);

        assertThat(registry.lookup("mybatis.statement").orElseThrow().reportWhenDropped()).isTrue();
        assertThat(registry.lookup("calls").orElseThrow().reportWhenDropped()).isFalse();
    }

    @Test
    void unmarkedTypeDefaultsToNotReported() {
        EdgeTypeRegistry registry = EdgeTypeRegistry.build(List.of(
                descriptor("alpha", List.of(new EdgeTypeDeclaration("reads", "", "varies", 1)))), null);
        assertThat(registry.lookup("reads").orElseThrow().reportWhenDropped()).isFalse();
    }

    @Test
    void optInIsOrMergedAcrossCoDeclarers() {
        // Same type co-declared with identical conflict-checked metadata but DIFFERENT opt-in: any true wins.
        EdgeTypeRegistry registry = EdgeTypeRegistry.build(List.of(
                descriptor("alpha", List.of(new EdgeTypeDeclaration("shared", "x", "EXACT", 1, false))),
                descriptor("beta", List.of(new EdgeTypeDeclaration("shared", "x", "EXACT", 1, true)))), null);
        assertThat(registry.lookup("shared").orElseThrow().reportWhenDropped()).isTrue();
    }

    private static PluginDescriptor descriptor(String id, List<EdgeTypeDeclaration> declarations) {
        List<String> linkTypes = declarations.stream().map(EdgeTypeDeclaration::name).toList();
        return new PluginDescriptor(id, "1", List.of(), List.of(), List.of(), linkTypes, List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                declarations);
    }
}
