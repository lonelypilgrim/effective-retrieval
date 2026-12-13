package io.effective.retrieval.plugin.maven;

import java.util.List;

/**
 * Feature 155 — namespaced {@code maven.*} diagnostic codes for the Maven module-graph plugin.
 *
 * <p>Every code is declared in {@link MavenRetrievalPlugin}'s descriptor and asserted == the emitted set by
 * the descriptor-conformance guard. These are the load-bearing honesty codes: an external dep/parent, a
 * {@code ${property}} version, a missing/escaping module, a duplicate GA, or an unresolvable own-GA emits a
 * stable, agent-readable, actionable diagnostic and NEVER a guessed edge/artifact (FR-011/FR-012).
 */
final class MavenDiagnosticCodes {

    static final String PRODUCER = "maven";

    /** A {@code <dependency>} GA is not a reactor module (external): no {@code declares_dependency}, INFO. */
    static final String DEPENDENCY_EXTERNAL = "maven.dependency_external";
    /** A {@code <parent>} GA is not a reactor module (external): no {@code parent_of}, INFO. */
    static final String PARENT_UNRESOLVED = "maven.parent_unresolved";
    /** A {@code <version>} is {@code ${...}} or inherited: stored raw, {@code versionLiteral=false}, INFO. */
    static final String VERSION_PROPERTY = "maven.version_property";
    /** A declared {@code <module>} directory/pom is missing: no artifact, no {@code aggregates}, WARN. */
    static final String MODULE_POM_MISSING = "maven.module_pom_missing";
    /** A {@code pom.xml} could not be parsed (XXE/DOCTYPE/malformed): skipped, indexing continues, WARN. */
    static final String POM_PARSE_FAILED = "maven.pom_parse_failed";
    /** Two reactor poms resolve to the same module GA: first-wins (sorted modulePath), WARN. */
    static final String DUPLICATE_MODULE_GA = "maven.duplicate_module_ga";
    /** A pom's own GA cannot be resolved even via {@code <parent>} fallback: no artifact, WARN. */
    static final String MODULE_GA_UNRESOLVED = "maven.module_ga_unresolved";

    /**
     * An unknown {@code pluginSettings.maven.*} key was supplied. NOT plugin-emitted — the core
     * {@code PluginConfigValidator} emits it on the plugin's behalf as {@code <pluginId>.unknown_setting}
     * (the sibling-plugin convention, e.g. {@code spring-data-jpa.unknown_setting}), so it MUST be declared
     * in the descriptor or it would be a code the plugin's surface emits without declaring.
     */
    static final String UNKNOWN_SETTING = "maven.unknown_setting";

    private MavenDiagnosticCodes() {
    }

    static List<String> all() {
        return List.of(
                DEPENDENCY_EXTERNAL,
                PARENT_UNRESOLVED,
                VERSION_PROPERTY,
                MODULE_POM_MISSING,
                POM_PARSE_FAILED,
                DUPLICATE_MODULE_GA,
                MODULE_GA_UNRESOLVED,
                UNKNOWN_SETTING);
    }
}
