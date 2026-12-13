package contract;

import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PluginRuntimeActivationContractTest {
    @Test
    void runtimeProvidersIncludeAllActiveFeaturePlugins() {
        List<String> providerNames = providerNames();

        // Feature 067 activated the properties + tests-junit plugins (previously deferred).
        assertThat(providerNames)
                .contains("io.effective.retrieval.plugin.sql.SqlSchemaRetrievalPlugin",
                        "io.effective.retrieval.plugin.freemarker.FreeMarkerRetrievalPlugin",
                        "io.effective.retrieval.plugin.security.SpringSecurityRetrievalPlugin",
                        "io.effective.retrieval.plugin.struts.StrutsXmlRetrievalPlugin",
                        "io.effective.retrieval.plugin.properties.PropertiesRetrievalPlugin",
                        "io.effective.retrieval.plugin.junit.JUnitRetrievalPlugin",
                        // Feature 249 (C-1): the new annotation-entrypoint plugin must be ServiceLoader-active.
                        "io.effective.retrieval.plugin.annotationentrypoint.AnnotationEntrypointRetrievalPlugin");
    }

    /**
     * Feature 249 (C-1; post-impl H1) — REAL classpath activation proof for the annotation-entrypoint
     * plugin: load via ServiceLoader, find the INSTANCE, and assert its {@code entrypointKinds()} registers
     * exactly {@code entrypoint.annotated} with the single-hop {@code [entrypoint.annotated.handled_by]}
     * handler chain (the dedicated plugin-owned bridge link; SELF was replaced to stop reverse-calls
     * pollution). A disk SPI-file read is NOT activation proof.
     */
    @Test
    void annotationEntrypointPluginIsServiceLoaderActiveAndRegistersHandledByEntrypointKind() {
        RetrievalPlugin plugin = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(p -> "io.effective.retrieval.plugin.annotationentrypoint.AnnotationEntrypointRetrievalPlugin"
                        .equals(p.getClass().getName()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("annotation-entrypoint plugin not ServiceLoader-active"));
        assertThat(plugin.entrypointKinds())
                .containsExactly(new EntrypointKindDeclaration("entrypoint.annotated",
                        List.of("entrypoint.annotated.handled_by")));
    }

    @Test
    void activatedPluginModulesDeclareExactlyOneServiceLoaderProvider() throws IOException {
        assertThat(Files.readString(projectPath(
                "retrieval-plugin-properties/src/main/resources/META-INF/services/io.effective.retrieval.core.api.plugin.RetrievalPlugin")))
                .isEqualTo("io.effective.retrieval.plugin.properties.PropertiesRetrievalPlugin\n");
        assertThat(Files.readString(projectPath(
                "retrieval-plugin-tests-junit/src/main/resources/META-INF/services/io.effective.retrieval.core.api.plugin.RetrievalPlugin")))
                .isEqualTo("io.effective.retrieval.plugin.junit.JUnitRetrievalPlugin\n");
    }

    @Test
    void sqlSchemaServiceRegistrationContainsExactlyOneProvider() throws IOException {
        assertThat(Files.readString(projectPath(
                "retrieval-plugin-sql-schema/src/main/resources/META-INF/services/io.effective.retrieval.core.api.plugin.RetrievalPlugin")))
                .isEqualTo("io.effective.retrieval.plugin.sql.SqlSchemaRetrievalPlugin\n");
    }

    @Test
    void myBatisServiceRegistrationContainsExactlyOneProvider() throws IOException {
        assertThat(Files.readString(projectPath(
                "retrieval-plugin-mybatis/src/main/resources/META-INF/services/io.effective.retrieval.core.api.plugin.RetrievalPlugin")))
                .isEqualTo("io.effective.retrieval.plugin.mybatis.MyBatisRetrievalPlugin\n");
    }

    @Test
    void freeMarkerServiceRegistrationContainsExactlyOneProvider() throws IOException {
        assertThat(Files.readString(projectPath(
                "retrieval-plugin-freemarker/src/main/resources/META-INF/services/io.effective.retrieval.core.api.plugin.RetrievalPlugin")))
                .isEqualTo("io.effective.retrieval.plugin.freemarker.FreeMarkerRetrievalPlugin\n");
    }

    @Test
    void springSecurityServiceRegistrationContainsExactlyOneProvider() throws IOException {
        assertThat(Files.readString(projectPath(
                "retrieval-plugin-spring-security/src/main/resources/META-INF/services/io.effective.retrieval.core.api.plugin.RetrievalPlugin")))
                .isEqualTo("io.effective.retrieval.plugin.security.SpringSecurityRetrievalPlugin\n");
    }

    @Test
    void strutsXmlServiceRegistrationContainsExactlyOneProvider() throws IOException {
        assertThat(Files.readString(projectPath(
                "retrieval-plugin-struts-xml/src/main/resources/META-INF/services/io.effective.retrieval.core.api.plugin.RetrievalPlugin")))
                .isEqualTo("io.effective.retrieval.plugin.struts.StrutsXmlRetrievalPlugin\n");
    }

    private List<String> providerNames() {
        return ServiceLoader.load(RetrievalPlugin.class)
                .stream()
                .map(ServiceLoader.Provider::type)
                .map(Class::getName)
                .toList();
    }

    private Path projectPath(String relativePath) {
        Path fromRoot = Path.of(relativePath);
        if (Files.exists(fromRoot)) {
            return fromRoot;
        }
        return Path.of("..").resolve(relativePath).normalize();
    }
}
