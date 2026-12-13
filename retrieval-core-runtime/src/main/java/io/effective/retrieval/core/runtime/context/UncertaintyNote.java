package io.effective.retrieval.core.runtime.context;

/**
 * Feature 180 — an honest uncertainty entry (e.g. source-only-backed packet, low signal). {@code code} is a
 * stable token; {@code message} is human-readable.
 */
@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
public record UncertaintyNote(
        String code,
        String message,
        String detail
) {
}
