package io.effective.retrieval.core.api.model;

public enum PluginLifecycleState {
    DISCOVERED,
    DESCRIPTOR_VALIDATED,
    DEPENDENCIES_VALIDATED,
    INITIALIZED,
    EXTRACTING,
    DOCUMENTATION_REGISTERED,
    FAILED,
    DISABLED
}
