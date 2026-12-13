package io.effective.retrieval.core.api.plugin.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 116 — the GENERIC type-metadata role-resolution SDK helper. Carries no framework knowledge;
 * tests its field-reading + import-resolution contract used by every framework plugin's classifier.
 */
class TypeMetadataRoleResolverTest {

    @Test
    void stringListToleratesNullNonListAndNonStringEntries() {
        assertThat(TypeMetadataRoleResolver.stringList(null)).isEmpty();
        assertThat(TypeMetadataRoleResolver.stringList("not-a-list")).isEmpty();
        assertThat(TypeMetadataRoleResolver.stringList(List.of("a", "b"))).containsExactly("a", "b");
        assertThat(TypeMetadataRoleResolver.stringList(java.util.Arrays.asList("a", 1, null, "b")))
                .containsExactly("a", "b");
    }

    @Test
    void importListReadsTheRequestedBucket() {
        Map<String, Object> imports = Map.of("normal", List.of("a.B"), "wildcard", List.of("c"));
        assertThat(TypeMetadataRoleResolver.importList(imports, "normal")).containsExactly("a.B");
        assertThat(TypeMetadataRoleResolver.importList(imports, "wildcard")).containsExactly("c");
        assertThat(TypeMetadataRoleResolver.importList(imports, "static")).isEmpty();
        assertThat(TypeMetadataRoleResolver.importList("not-a-map", "normal")).isEmpty();
    }

    @Test
    void simpleNameStripsPackageAndGenerics() {
        assertThat(TypeMetadataRoleResolver.simpleName("org.springframework.stereotype.Service"))
                .isEqualTo("Service");
        assertThat(TypeMetadataRoleResolver.simpleName("List<String>")).isEqualTo("List");
        assertThat(TypeMetadataRoleResolver.simpleName("RestController")).isEqualTo("RestController");
        assertThat(TypeMetadataRoleResolver.simpleName(null)).isEmpty();
    }

    @Test
    void resolvesToFrameworkMatchesExplicitAndWildcardImportsOnly() {
        // Explicit import of the exact FQN.
        assertThat(TypeMetadataRoleResolver.resolvesToFramework("Service",
                "org.springframework.stereotype.Service",
                List.of("org.springframework.stereotype.Service"), List.of())).isTrue();
        // Wildcard import of the declaring package.
        assertThat(TypeMetadataRoleResolver.resolvesToFramework("Service",
                "org.springframework.stereotype.Service", List.of(),
                List.of("org.springframework.stereotype"))).isTrue();
        // ws.rs.Path fragment matches both javax and jakarta.
        assertThat(TypeMetadataRoleResolver.resolvesToFramework("Path", "ws.rs.Path",
                List.of("javax.ws.rs.Path"), List.of())).isTrue();
        assertThat(TypeMetadataRoleResolver.resolvesToFramework("Path", "ws.rs.Path",
                List.of("jakarta.ws.rs.Path"), List.of())).isTrue();
    }

    @Test
    void resolvesToFrameworkRejectsWrongPackageImports() {
        assertThat(TypeMetadataRoleResolver.resolvesToFramework("Service",
                "org.springframework.stereotype.Service",
                List.of("com.acme.annotations.Service"), List.of())).isFalse();
        assertThat(TypeMetadataRoleResolver.resolvesToFramework("Path", "ws.rs.Path",
                List.of("java.nio.file.Path"), List.of())).isFalse();
        assertThat(TypeMetadataRoleResolver.resolvesToFramework("Service",
                "org.springframework.stereotype.Service", List.of(), List.of())).isFalse();
    }
}
