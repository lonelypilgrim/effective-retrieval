package io.effective.retrieval.plugin.webxml;

import java.util.List;

/**
 * Feature 150 — namespaced {@code web-xml.*} diagnostic codes for the web.xml plugin.
 *
 * <p>Every code is declared in {@link WebXmlRetrievalPlugin}'s descriptor and asserted == emitted
 * by the descriptor-conformance guard. Stable, agent-readable, actionable.
 */
final class WebXmlDiagnosticCodes {

    static final String PRODUCER = "web-xml";

    /** Configured filePatterns matched zero files under the resolved roots. */
    static final String NO_ROOTS_MATCH = "web-xml.no_roots_match";
    /** Malformed XML could not be parsed; the file was skipped. */
    static final String PARSE_FAILURE = "web-xml.parse_failure";
    /** A matched file escaped the project roots (least-privilege); skipped. */
    static final String UNSAFE_PATH = "web-xml.unsafe_path";
    /** File exceeded the per-file size cap; not parsed (bounded read). */
    static final String FILE_TOO_LARGE = "web-xml.file_too_large";
    /** Duplicate {@code <servlet-name>}/{@code <filter-name>} declaration: first wins. */
    static final String DUPLICATE_NAME = "web-xml.duplicate_name";
    /** A {@code <*-mapping>} with empty/missing {@code <url-pattern>}: no artifact. */
    static final String EMPTY_URL_PATTERN = "web-xml.empty_url_pattern";
    /** A mapping name matched no declared servlet/filter: no {@code web.routes_to} link. */
    static final String ROUTES_TO_UNRESOLVED = "web-xml.routes_to_unresolved";
    /** A servlet/filter/listener class is not in the index (external): no link, INFO. */
    static final String HANDLED_BY_UNRESOLVED = "web-xml.handled_by_unresolved";
    /** An unknown {@code pluginSettings.web-xml.*} key was supplied. */
    static final String UNKNOWN_SETTING = "web-xml.unknown_setting";

    private WebXmlDiagnosticCodes() {
    }

    static List<String> all() {
        return List.of(
                NO_ROOTS_MATCH,
                PARSE_FAILURE,
                UNSAFE_PATH,
                FILE_TOO_LARGE,
                DUPLICATE_NAME,
                EMPTY_URL_PATTERN,
                ROUTES_TO_UNRESOLVED,
                HANDLED_BY_UNRESOLVED,
                UNKNOWN_SETTING);
    }
}
