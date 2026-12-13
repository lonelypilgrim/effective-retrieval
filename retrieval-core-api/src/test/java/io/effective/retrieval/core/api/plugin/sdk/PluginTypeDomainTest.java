package io.effective.retrieval.core.api.plugin.sdk;

import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 164 (T017/FR-005/FR-013): unit coverage for the generic type-domain resolver — the ownership
 * predicate for the unsafe-plugin extraction skip. Verifies the descriptor default, the whole-override
 * REPLACE semantics, the undeterminable (empty) cases, and that matching is on the bare FILE NAME.
 */
class PluginTypeDomainTest {

    private PluginDescriptor descriptorWith(String id, List<PluginConfigKey> configSchema) {
        return new PluginDescriptor(id, "1.0.0", List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), configSchema);
    }

    private PluginDescriptor descriptorWithFilePatterns(String id, List<String> defaults) {
        return descriptorWith(id, List.of(new PluginConfigKey("filePatterns", "list<string>", defaults,
                "globs")));
    }

    private PluginDescriptor descriptorNoFilePatterns(String id) {
        return descriptorWith(id, List.of(new PluginConfigKey("roots", "list<string>", List.of("."),
                "roots")));
    }

    private ProjectProfile profileWithOverride(String pluginId, Object filePatterns) {
        Map<String, Object> pluginSettings = Map.of(pluginId, Map.of("filePatterns", filePatterns));
        return new ProjectProfile(pluginId, java.nio.file.Path.of("/root"), List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), "hash");
    }

    @Test
    void descriptorDefaultMatchesFileNameOnly() {
        Optional<FileSelector> domain = PluginTypeDomain.resolve(
                descriptorWithFilePatterns("liquibase", List.of("*.xml")), null, "liquibase");
        assertThat(domain).isPresent();
        assertThat(domain.get().accepts("app/src/main/resources/db/master.xml")).isTrue();
        // *.xml matches pom.xml by name too (conservatively correct: a pom edit re-extracts liquibase).
        assertThat(domain.get().accepts("pom.xml")).isTrue();
        assertThat(domain.get().accepts("src/Foo.java")).isFalse();
    }

    @Test
    void pomXmlDomainIsExactName() {
        Optional<FileSelector> domain = PluginTypeDomain.resolve(
                descriptorWithFilePatterns("maven", List.of("pom.xml")), null, "maven");
        assertThat(domain).isPresent();
        assertThat(domain.get().accepts("app/pom.xml")).isTrue();
        assertThat(domain.get().accepts("app/src/main/resources/db/master.xml")).isFalse();
    }

    @Test
    void javaDomainMatchesJavaFiles() {
        Optional<FileSelector> domain = PluginTypeDomain.resolve(
                descriptorWithFilePatterns("spring-data-jpa", List.of("*.java")), null, "spring-data-jpa");
        assertThat(domain).isPresent();
        assertThat(domain.get().accepts("app/src/main/java/com/example/Widget.java")).isTrue();
        assertThat(domain.get().accepts("app/src/main/resources/db/master.xml")).isFalse();
    }

    @Test
    void validOverrideReplacesDefault() {
        // The override is *.yml; the default *.xml is REPLACED (not unioned), so *.xml no longer matches.
        Optional<FileSelector> domain = PluginTypeDomain.resolve(
                descriptorWithFilePatterns("liquibase", List.of("*.xml")),
                profileWithOverride("liquibase", List.of("*.yml")), "liquibase");
        assertThat(domain).isPresent();
        assertThat(domain.get().accepts("db/changes.yml")).isTrue();
        assertThat(domain.get().accepts("db/master.xml"))
                .as("whole-override REPLACE: the default *.xml is gone").isFalse();
    }

    @Test
    void invalidOverrideFallsBackToDescriptorDefault() {
        // An override with an unsafe entry (leading '/') is rejected → fall back to the descriptor default.
        Optional<FileSelector> domain = PluginTypeDomain.resolve(
                descriptorWithFilePatterns("liquibase", List.of("*.xml")),
                profileWithOverride("liquibase", List.of("/etc/passwd")), "liquibase");
        assertThat(domain).isPresent();
        assertThat(domain.get().accepts("db/master.xml")).isTrue();
    }

    @Test
    void noFilePatternsKeyIsUndeterminable() {
        assertThat(PluginTypeDomain.resolve(descriptorNoFilePatterns("spring-beans"), null, "spring-beans"))
                .as("a plugin declaring no filePatterns has an undeterminable type domain (FR-013)")
                .isEmpty();
    }

    @Test
    void nullDescriptorIsEmpty() {
        assertThat(PluginTypeDomain.resolve(null, null, "x")).isEmpty();
    }

    @Test
    void emptyDefaultListIsUndeterminable() {
        assertThat(PluginTypeDomain.resolve(
                descriptorWithFilePatterns("p", List.of()), null, "p")).isEmpty();
    }

    /**
     * Feature 345 (final-review C3). Two SHIPPED default extractors declare their single glob as a bare
     * string rather than a one-element list. Before this, the scalar fell through to "undeterminable",
     * those extractors dropped out of the coverage census, and a tree made entirely of files they
     * declare they read reported a completeness denominator of ZERO and called itself a valid, empty
     * index — the confident-empty this feature exists to remove, live on the shipped plugin set.
     */
    @Test
    void aScalarDefaultIsReadAsAOneElementPatternList() {
        Optional<FileSelector> domain = PluginTypeDomain.resolve(
                descriptorWith("java-source", List.of(
                        new PluginConfigKey("filePatterns", "list<string>", "*.java", "globs"))),
                null, "java-source");

        assertThat(domain)
                .as("a declared single glob is a determinable type domain whichever shape it is written in")
                .isPresent();
        assertThat(domain.get().accepts("app/src/main/java/com/example/Widget.java")).isTrue();
        assertThat(domain.get().accepts("conf/app.properties")).isFalse();
    }

    @Test
    void aBlankScalarDefaultIsStillUndeterminable() {
        assertThat(PluginTypeDomain.resolve(
                descriptorWith("p", List.of(new PluginConfigKey("filePatterns", "list<string>", "   ",
                        "globs"))), null, "p"))
                .as("a blank declaration declares nothing; it must not resolve to a domain that matches "
                        + "everything or nothing silently")
                .isEmpty();
    }

    @Test
    void aScalarOverrideAlsoReplacesTheDefault() {
        // The same tolerance on the profile side: retrieval-profile.yml may write the single-pattern
        // override as a scalar, and it REPLACES the default exactly as a one-element list would.
        Optional<FileSelector> domain = PluginTypeDomain.resolve(
                descriptorWithFilePatterns("liquibase", List.of("*.xml")),
                profileWithOverride("liquibase", "*.yml"), "liquibase");

        assertThat(domain).isPresent();
        assertThat(domain.get().accepts("db/changes.yml")).isTrue();
        assertThat(domain.get().accepts("db/master.xml")).isFalse();
    }
}
