package io.effective.retrieval.plugin.jaxrs;

import java.util.ArrayList;
import java.util.List;

/**
 * Feature 350 (FR-006, FR-006a, FR-006b, FR-006c, FR-007) — composes a class-level template with a
 * method-level template by the JAX-RS rule, and by no other.
 *
 * <p><b>Three composition rules were candidates and two are wrong.</b>
 *
 * <ul>
 *   <li><b>Spring's {@code PathPattern.combine}</b> merges a trailing wildcard into the following
 *       segment: {@code /projects/*} + {@code /spring-framework} yields
 *       {@code /projects/spring-framework}. JAX-RS yields {@code /projects/*&#47;spring-framework}.
 *       The two frameworks disagree on a real input, so the rules must not be shared.</li>
 *   <li><b>Strip-trailing-then-concat</b> is a named historical anti-pattern (swagger-jaxrs 1.5):
 *       {@code /users/} + {@code list} yields {@code userslist}, silently welding two segments into
 *       one. It produces a plausible-looking wrong route for the corpus's commonest shape.</li>
 *   <li><b>The JAX-RS rule</b> ({@code @Path} javadoc, §3.6): concatenate, ensuring exactly one
 *       {@code /} between the two. That is what this class implements.</li>
 * </ul>
 *
 * <p><b>Why the leading-slash normaliser is NOT shared with Spring (FR-006b).</b>
 * {@code SpringEndpointArtifactExtractor.normalizeLeading} suppresses the leading slash when a path
 * starts with {@code $}, because a Spring template may begin with a {@code ${...}} property
 * placeholder. JAX-RS has no such construct: a JAX-RS template beginning with {@code $} is an
 * ordinary path segment and MUST receive its leading slash. Promoting three lines to the SDK to
 * "share" them would export a rule that is wrong for one of its two callers. These are two
 * independently correct normalisers, not a duplicated rule, and {@code JaxrsPathCompositionTest}
 * pins the one input where they legitimately differ.
 */
public final class JaxrsPathComposition {

    private JaxrsPathComposition() {
    }

    /**
     * Composes the cross-product of class templates and method templates (FR-007 — never the first
     * element only).
     *
     * <p>Callers must have established that both values are derivable; FR-014 forbids composing a
     * partial template, because a truncated absolute path is a wrong answer rather than a partial
     * one. {@link #compose(JaxrsPathValue, JaxrsPathValue)} enforces that.
     */
    public static List<String> compose(List<String> classTemplates, List<String> methodTemplates) {
        if (classTemplates.isEmpty() && methodTemplates.isEmpty()) {
            return List.of();
        }
        // FR-006c: a designator method with no @Path of its own IS routed at the class template.
        if (methodTemplates.isEmpty()) {
            return classTemplates.stream().map(JaxrsPathComposition::normalize).distinct().toList();
        }
        if (classTemplates.isEmpty()) {
            return methodTemplates.stream().map(JaxrsPathComposition::normalize).distinct().toList();
        }
        List<String> composed = new ArrayList<>();
        for (String classTemplate : classTemplates) {
            for (String methodTemplate : methodTemplates) {
                composed.add(join(normalize(classTemplate), normalize(methodTemplate)));
            }
        }
        return composed.stream().distinct().toList();
    }

    /**
     * FR-014: composes only when BOTH values are derivable. When either is not, the whole composed
     * pattern is withheld — never the class prefix alone, which would publish a wrong absolute path.
     *
     * @return the composed templates, or an EMPTY list when any component is not derivable
     */
    public static List<String> compose(JaxrsPathValue classValue, JaxrsPathValue methodValue) {
        List<String> classTemplates = templatesOf(classValue);
        List<String> methodTemplates = templatesOf(methodValue);
        if (classTemplates == null || methodTemplates == null) {
            return List.of();
        }
        return compose(classTemplates, methodTemplates);
    }

    /** @return the templates, or {@code null} when the value is not derivable. */
    private static List<String> templatesOf(JaxrsPathValue value) {
        if (value == null) {
            return List.of();
        }
        return value instanceof JaxrsPathValue.Literal literal ? literal.templates() : null;
    }

    /**
     * Ensures exactly one {@code /} between the two already-normalised halves — the JAX-RS rule.
     *
     * <p>The class half keeps its wildcard: {@code /projects/*} + {@code /spring-framework} is
     * {@code /projects/*&#47;spring-framework}. Only a redundant separator is removed, never a
     * segment.
     */
    private static String join(String classTemplate, String methodTemplate) {
        String left = classTemplate.endsWith("/") && classTemplate.length() > 1
                ? classTemplate.substring(0, classTemplate.length() - 1)
                : classTemplate;
        if ("/".equals(left)) {
            // FR-006c: a root template of "/" must not produce "//".
            return methodTemplate;
        }
        return left + methodTemplate;
    }

    /**
     * Adds the leading slash JAX-RS requires. Text inside {@code {...}} is untouched (FR-006a):
     * embedded regex and whitespace, as in {@code /{paymentId: [0-9a-f-]+}}, are part of the
     * template.
     *
     * <p>Unlike the Spring normaliser this deliberately has no {@code $} exemption — see the class
     * javadoc.
     */
    static String normalize(String template) {
        if (template.isEmpty()) {
            return template;
        }
        return template.startsWith("/") ? template : "/" + template;
    }
}
