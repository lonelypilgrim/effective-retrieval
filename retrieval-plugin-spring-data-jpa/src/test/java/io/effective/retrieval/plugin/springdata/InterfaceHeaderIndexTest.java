package io.effective.retrieval.plugin.springdata;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 3 (L-3) — the in-memory interface-header index: FQN lookup, deterministic first-wins on duplicate
 * FQNs, and {@code resolveExtends} (resolve a possibly-simple {@code extends} reference to an indexed header
 * via normal-import / same-package / fully-qualified, returning empty for a framework/non-indexed base).
 */
class InterfaceHeaderIndexTest {

    private static Map<String, List<String>> imports(String... normal) {
        return Map.of("normal", List.of(normal), "static", List.of(), "wildcard", List.of());
    }

    private static InterfaceHeader header(String fqn, List<String> extendsTypes,
            Map<String, List<String>> imports, String pkg) {
        return new InterfaceHeader(fqn, extendsTypes, imports, List.of(), Map.of(), List.of(), pkg, false);
    }

    @Test
    void byFqnReturnsAddedHeaderAndEmptyForMissing() {
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(header("com.x.A", List.of(), imports(), "com.x"));
        assertThat(index.byFqn("com.x.A")).isPresent();
        assertThat(index.byFqn("com.x.Missing")).isEmpty();
    }

    @Test
    void duplicateFqnIsFirstWinsDeterministically() {
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(header("com.x.A", List.of("First<Foo>"), imports(), "com.x"));
        index.add(header("com.x.A", List.of("Second<Foo>"), imports(), "com.x"));
        assertThat(index.byFqn("com.x.A").orElseThrow().extendsTypes()).containsExactly("First<Foo>");
    }

    @Test
    void resolveExtendsViaNormalImport() {
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        InterfaceHeader child = header("com.x.Child", List.of("Base<Foo,Long>"),
                imports("com.y.Base"), "com.x");
        index.add(child);
        index.add(header("com.y.Base", List.of(), imports(), "com.y"));
        assertThat(index.resolveExtends("Base<Foo,Long>", child))
                .hasValueSatisfying(h -> assertThat(h.fqn()).isEqualTo("com.y.Base"));
    }

    @Test
    void resolveExtendsViaSamePackageFallback() {
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        InterfaceHeader child = header("com.x.Child", List.of("Base<Foo>"), imports(), "com.x");
        index.add(child);
        index.add(header("com.x.Base", List.of(), imports(), "com.x"));
        assertThat(index.resolveExtends("Base<Foo>", child))
                .hasValueSatisfying(h -> assertThat(h.fqn()).isEqualTo("com.x.Base"));
    }

    @Test
    void resolveExtendsViaFullyQualifiedReference() {
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        InterfaceHeader child = header("com.x.Child", List.of("com.y.Base<Foo>"), imports(), "com.x");
        index.add(child);
        index.add(header("com.y.Base", List.of(), imports(), "com.y"));
        assertThat(index.resolveExtends("com.y.Base<Foo>", child))
                .hasValueSatisfying(h -> assertThat(h.fqn()).isEqualTo("com.y.Base"));
    }

    @Test
    void resolveExtendsReturnsEmptyForANonIndexedFrameworkBase() {
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        InterfaceHeader child = header("com.x.Child",
                List.of("JpaRepository<Foo,Long>"),
                imports("org.springframework.data.jpa.repository.JpaRepository"), "com.x");
        index.add(child);
        // JpaRepository is a framework interface — not in the project index.
        assertThat(index.resolveExtends("JpaRepository<Foo,Long>", child)).isEmpty();
    }

    @Test
    void headersReturnsAllAddedInInsertionOrder() {
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(header("com.x.A", List.of(), imports(), "com.x"));
        index.add(header("com.x.B", List.of(), imports(), "com.x"));
        assertThat(index.headers()).extracting(InterfaceHeader::fqn).containsExactly("com.x.A", "com.x.B");
    }

    @Test
    void nullOrBlankFqnHeaderIsIgnored() {
        InterfaceHeaderIndex index = new InterfaceHeaderIndex();
        index.add(null);
        assertThat(index.headers()).isEmpty();
    }
}
