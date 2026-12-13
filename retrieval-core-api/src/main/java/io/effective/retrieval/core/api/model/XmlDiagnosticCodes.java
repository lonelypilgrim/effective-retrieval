package io.effective.retrieval.core.api.model;

/**
 * Closed shared diagnostic-code namespace for core-owned XML structural failures.
 * Plugins may not introduce new {@code xml.*} codes without amending core API.
 */
public final class XmlDiagnosticCodes {
    public static final String MISSING_REQUIRED_ATTRIBUTE = "xml.missing_required_attribute";

    private XmlDiagnosticCodes() {
    }
}
