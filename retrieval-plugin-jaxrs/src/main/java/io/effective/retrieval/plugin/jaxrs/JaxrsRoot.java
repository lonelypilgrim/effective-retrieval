package io.effective.retrieval.plugin.jaxrs;

import java.util.List;

/**
 * Feature 350 (FR-003) — a JAX-RS root resource: a class <em>or interface</em> carrying a type-level
 * {@code @Path}.
 *
 * <p>Interfaces are roots here, and that is a measured decision rather than a liberal reading.
 * Syncope declares <b>61</b> annotated interfaces against <b>3</b> annotated classes; both shipped
 * extractors ({@code SpringEndpointArtifactExtractor}, {@code AnnotationEntrypointArtifactExtractor})
 * {@code continue} on {@code isInterface()}, which would lose 95% of that corpus. JAX-RS §3.6 does
 * not make interface annotations portable ("inheritance of class or interface annotations is not
 * supported"), so an interface root is INFERRED and carries the
 * {@code jaxrs.root.interface_declared} diagnostic (FR-008) — CXF, which Syncope runs on, binds them.
 *
 * @param declaringTypeFqn fully-qualified name of the declaring type
 * @param pathValue        the type-level {@code @Path} value, derivable or not (FR-014)
 * @param declaration      {@code class} or {@code interface} — published as {@code rootDeclaration}
 * @param beginLine        1-based first line of the type declaration
 * @param endLine          1-based last line of the type declaration
 */
public record JaxrsRoot(String declaringTypeFqn, JaxrsPathValue pathValue, Declaration declaration,
        Integer beginLine, Integer endLine, List<JaxrsDesignatorMethod> methods) {

    public enum Declaration {
        CLASS("class"),
        INTERFACE("interface");

        private final String field;

        Declaration(String field) {
            this.field = field;
        }

        /** The value published in the {@code rootDeclaration} artifact field. */
        public String fieldValue() {
            return field;
        }
    }

    public JaxrsRoot {
        methods = List.copyOf(methods);
    }

    /** True when this root's own annotations are not portable per JAX-RS §3.6 (FR-008). */
    public boolean interfaceDeclared() {
        return declaration == Declaration.INTERFACE;
    }
}
