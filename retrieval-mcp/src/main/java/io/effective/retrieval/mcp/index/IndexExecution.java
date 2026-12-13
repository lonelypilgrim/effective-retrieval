package io.effective.retrieval.mcp.index;

/**
 * Feature 532 (plan D1): where an MCP {@code manage_project_index action=reindex} runs its index work.
 * {@link #IN_PROCESS} is the pre-532 path, unchanged; {@link #CHILD} runs it in a child JVM.
 */
public enum IndexExecution {
    IN_PROCESS,
    CHILD
}
