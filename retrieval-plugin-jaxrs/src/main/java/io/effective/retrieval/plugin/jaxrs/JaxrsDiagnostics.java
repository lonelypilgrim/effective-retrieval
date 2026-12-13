package io.effective.retrieval.plugin.jaxrs;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 350 (RC-003) — the plugin's complete diagnostic vocabulary. <b>SEVEN</b> codes, and the
 * count is exact: a non-derivable {@code @ApplicationPath} value reuses {@link #PATH_UNRESOLVED}
 * rather than taking a code of its own. (It was six until FR-025 added {@link #FILE_TOO_LARGE}
 * after the corpus run; {@code JaxrsPluginRegistrationTest} asserts the exact set.)
 *
 * <p>Only {@link #PATH_UNRESOLVED} counts toward SC-006, which is this feature's published statement
 * of what ROADMAP #189 (constant folding) is worth. Any other code folded into it would inflate the
 * value attributed to folding, so each refusal keeps its own name.
 */
public final class JaxrsDiagnostics {

    /** FR-008 — an interface root, whose annotations JAX-RS §3.6 does not make portable. */
    public static final String ROOT_INTERFACE_DECLARED = "jaxrs.root.interface_declared";
    /** FR-010a — two same-file interfaces disputed a method's annotations; refused, never picked. */
    public static final String METHOD_AMBIGUOUS_INHERITANCE = "jaxrs.method.ambiguous_inheritance";
    /** FR-011a — two {@code @ApplicationPath} types tied at the longest package prefix. */
    public static final String APPLICATION_PATH_AMBIGUOUS = "jaxrs.application_path.ambiguous";
    /** FR-013 — a method carrying two or more designators, which is a JAX-RS specification error. */
    public static final String METHOD_MULTIPLE_DESIGNATORS = "jaxrs.method.multiple_designators";
    /** FR-014 — a template not derivable from the source as written. ROADMAP #189's work-list. */
    public static final String PATH_UNRESOLVED = "jaxrs.path.unresolved";
    /** FR-015 — a {@code @Path} method with no designator: a sub-resource locator, not minted in v1. */
    public static final String SUBRESOURCE_LOCATOR = "jaxrs.subresource.locator";
    /**
     * FR-025 — a resource file the shared parse seam refused for exceeding
     * {@code java-parse.parseMaxFileBytes} (512 KiB by default since feature 379; 128 KiB before).
     *
     * <p><b>This code exists because the corpus measurement found the hole, not because the spec
     * predicted it.</b> On NiFi, FOUR files — {@code FlowResource} (211 KB),
     * {@code ConnectorResource} (193 KB), {@code ProcessGroupResource} (192 KB) and
     * {@code ControllerResource} (158 KB) — carry <b>194 of NiFi's 481 endpoints, 40.3%</b>, and
     * every one was dropped with no artifact, no link and no diagnostic. A size refusal is not a
     * parse failure and it is not an absence of routes: it is ER declining to read a file that
     * demonstrably has them, and an agent asking "what is NiFi's HTTP surface?" was getting 287 with
     * no indication that the four biggest resource classes were missing.
     */
    public static final String FILE_TOO_LARGE = "jaxrs.file.too_large";

    public static final List<String> ALL = List.of(ROOT_INTERFACE_DECLARED,
            METHOD_AMBIGUOUS_INHERITANCE, APPLICATION_PATH_AMBIGUOUS, METHOD_MULTIPLE_DESIGNATORS,
            PATH_UNRESOLVED, SUBRESOURCE_LOCATOR, FILE_TOO_LARGE);

    /**
     * Killbill alone produces <b>281</b> {@link #PATH_UNRESOLVED} entries — one per endpoint whose
     * template is withheld, which is 281 of its 285. (The census's 243 is a different population:
     * non-derivable <em>template values</em>, 25 type paths + 218 method paths. One non-derivable
     * class-level {@code @Path} withholds the template of every method in that class, so the
     * endpoint count is the larger of the two.) Samples are budgeted so the diagnostics channel is
     * not flooded, while the flushed summary keeps the TOTAL — the figure SC-006 publishes, so
     * budgeting must never cost the count.
     */
    public static final int SAMPLE_LIMIT = 20;

    private JaxrsDiagnostics() {
    }

    static Diagnostic of(String code, String message, String sourceLocation, String generationId,
            Map<String, Object> details) {
        Map<String, Object> ordered = new LinkedHashMap<>(details);
        return new Diagnostic(code, DiagnosticSeverity.INFO, message, List.of(), sourceLocation,
                List.of(), "", generationId, JaxrsRetrievalPlugin.PLUGIN_ID, ordered);
    }
}
