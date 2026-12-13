package io.effective.retrieval.core.api.model;

/**
 * The single Core-reachable remediation wording for an index that cannot answer.
 *
 * <p>Feature 316 introduced these strings for the MCP connect-time instructions, where they were
 * package-private in {@code io.effective.retrieval.mcp}. Feature 317 needs the identical wording on
 * two query-time surfaces reached through {@code retrieval-core-runtime} and the CLI — and the
 * dependency runs {@code retrieval-mcp → retrieval-core-runtime → retrieval-core-api} with no back
 * edge, so neither could read them.
 *
 * <p><b>The string was moved, not copied.</b> {@code AgentInstructions} now references these
 * constants. Two independently-editable copies of a remediation string is precisely the duplicate
 * vocabulary this project has paid for before, and an equality test written today would not stop
 * them diverging tomorrow.
 *
 * @since 317 (wording unchanged from 316)
 */
public final class IndexRemediation {

    /** The remediation for "there is no usable index here". */
    public static final String INDEX = "er index <project-root>";

    /**
     * For an index that exists but is unusable. A plain re-index can no-op when the profile-input
     * hash is unchanged, which would leave the agent repeating a command that changes nothing.
     */
    public static final String INDEX_FORCE = INDEX + " --force";

    private IndexRemediation() {
    }
}
