package io.effective.retrieval.plugin.jaxrs;

import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithAnnotations;
import java.util.Optional;
import java.util.Set;

/**
 * Feature 350 — the JAX-RS annotation vocabulary, recognised by simple name.
 *
 * <p>Both {@code jakarta.ws.rs} (JAX-RS 2.1+) and {@code javax.ws.rs} (JSR-311) are covered by the
 * same simple names, so no classpath is resolved — matching how {@code SpringEndpointArtifactExtractor}
 * recognises its own annotations.
 *
 * <p>Recognition is by the annotation's LAST name segment, so a fully-qualified usage
 * ({@code @jakarta.ws.rs.GET}) is recognised identically to a simple one.
 */
final class JaxrsAnnotations {

    static final String PATH = "Path";
    static final String APPLICATION_PATH = "ApplicationPath";

    /**
     * The seven standard designators (JAX-RS §3.3). Custom {@code @HttpMethod}-meta-annotated
     * designators are OUT of v1 (FR-013a): recognising them means deciding whether to mint file X's
     * endpoint from file Y's {@code @interface}, which is exactly what
     * {@code IncrementalCapabilities.PER_FILE_SAFE} forbids, and a plugin that does not declare that
     * token forces a full rebuild on every incremental re-index of every project. Measured, they buy
     * 11 usage sites, all in CXF; killbill, fineract, syncope and nifi have zero. (Feature 517's
     * constant folding is the one cross-file read the plugin makes; the coordinator narrows its
     * per-file safety per generation for it, FR-011. Designators stay out.)
     */
    static final Set<String> DESIGNATORS = Set.of("GET", "POST", "PUT", "DELETE", "HEAD", "OPTIONS", "PATCH");

    /**
     * FR-016 — a MicroProfile REST Client interface is an HTTP <em>consumer</em>, not a server route.
     * It satisfies "root + designator method" exactly, so excluding it must happen inside the
     * qualification predicate; a downstream filter would let the census and the extractor disagree
     * while SC-002's totals still matched.
     */
    static final String REGISTER_REST_CLIENT = "RegisterRestClient";

    private JaxrsAnnotations() {
    }

    /** The annotation's last name segment — handles simple, qualified and fully-qualified forms. */
    static String simpleName(AnnotationExpr annotation) {
        return annotation.getName().getIdentifier();
    }

    static boolean has(NodeWithAnnotations<?> node, String simpleName) {
        return node.getAnnotations().stream().anyMatch(a -> simpleName.equals(simpleName(a)));
    }

    static Optional<AnnotationExpr> find(NodeWithAnnotations<?> node, String simpleName) {
        return node.getAnnotations().stream().filter(a -> simpleName.equals(simpleName(a))).findFirst();
    }

    /** True when the node carries ANY JAX-RS annotation — the FR-010 inheritance precondition. */
    static boolean hasAnyJaxrs(NodeWithAnnotations<?> node) {
        return node.getAnnotations().stream().anyMatch(a -> {
            String name = simpleName(a);
            return PATH.equals(name) || DESIGNATORS.contains(name)
                    || "Produces".equals(name) || "Consumes".equals(name)
                    || "PathParam".equals(name) || "QueryParam".equals(name)
                    || "HeaderParam".equals(name) || "FormParam".equals(name)
                    || "CookieParam".equals(name) || "MatrixParam".equals(name)
                    || "BeanParam".equals(name) || "Context".equals(name)
                    || "DefaultValue".equals(name) || "Encoded".equals(name);
        });
    }

    /**
     * The {@code value}/{@code path} member of an annotation, classified by {@link JaxrsPathValue}.
     * A marker annotation with no member declares no template and yields an empty {@code Literal}.
     */
    static JaxrsPathValue valueOf(AnnotationExpr annotation) {
        return valueOf(annotation, JaxrsPathValue.Folder.withoutTable());
    }

    static JaxrsPathValue valueOf(AnnotationExpr annotation, JaxrsPathValue.Folder folder) {
        if (annotation instanceof SingleMemberAnnotationExpr single) {
            return JaxrsPathValue.classify(single.getMemberValue(), folder);
        }
        if (annotation instanceof NormalAnnotationExpr normal) {
            for (MemberValuePair pair : normal.getPairs()) {
                String key = pair.getNameAsString();
                if ("value".equals(key) || "path".equals(key)) {
                    Expression value = pair.getValue();
                    return JaxrsPathValue.classify(value, folder);
                }
            }
        }
        return new JaxrsPathValue.Literal(java.util.List.of());
    }
}
