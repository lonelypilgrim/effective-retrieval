package io.effective.retrieval.plugin.springdata;

import java.util.List;

/**
 * Feature 154 — namespaced {@code springdata.*} diagnostic codes for the Spring Data JPA plugin.
 *
 * <p>Every code is declared in {@link SpringDataJpaRetrievalPlugin}'s descriptor and asserted == the
 * emitted set by the descriptor-conformance guard. Stable, agent-readable, actionable. The two
 * link-resolution codes ({@link #ENTITY_UNRESOLVED}, {@link #REPOSITORY_HIERARCHY_UNRESOLVED}) are the
 * load-bearing honesty codes: a repository whose entity cannot be resolved-and-indexed emits a diagnostic
 * and NO link rather than a guessed/HEURISTIC link.
 */
final class SpringDataDiagnosticCodes {

    static final String PRODUCER = "spring-data-jpa";

    /**
     * The resolved entity FQN is not an indexed {@code jpa.entity}, OR the entity simple name is
     * wildcard-imported only, OR two same-simple-name {@code normal} imports make it ambiguous. No
     * {@code repository_for_entity}/{@code queries_entity} link is emitted.
     */
    static final String ENTITY_UNRESOLVED = "springdata.entity_unresolved";

    /**
     * The marker's type-arg binding could not be resolved over the bounded depth-5 walk: a still-unbound
     * type variable, a wildcard/array, or a nested-generic non-simple-class at marker param 0. The
     * {@code springdata.repository} artifact is still minted; NO link is emitted.
     */
    static final String REPOSITORY_HIERARCHY_UNRESOLVED = "springdata.repository_hierarchy_unresolved";

    /** A {@code *.java} file exceeded the per-file size cap; not parsed (bounded read). */
    static final String FILE_TOO_LARGE = "springdata.file_too_large";

    /** A {@code *.java} source file could not be parsed; it was skipped (never a crash). */
    static final String PARSE_FAILURE = "springdata.parse_failure";

    /**
     * An unknown {@code pluginSettings.spring-data-jpa.*} key was supplied. This code is NOT emitted by the
     * plugin itself — the core {@code PluginConfigValidator} emits it on the plugin's behalf as
     * {@code <pluginId>.unknown_setting}, so the code MUST be namespaced by the plugin id ({@code
     * spring-data-jpa}), NOT the {@code springdata} artifact prefix, or the descriptor would declare a code
     * core never emits (the sibling-plugin convention, e.g. {@code jpa-hibernate.unknown_setting}).
     */
    static final String UNKNOWN_SETTING = "spring-data-jpa.unknown_setting";

    private SpringDataDiagnosticCodes() {
    }

    static List<String> all() {
        return List.of(
                ENTITY_UNRESOLVED,
                REPOSITORY_HIERARCHY_UNRESOLVED,
                FILE_TOO_LARGE,
                PARSE_FAILURE,
                UNKNOWN_SETTING);
    }
}
