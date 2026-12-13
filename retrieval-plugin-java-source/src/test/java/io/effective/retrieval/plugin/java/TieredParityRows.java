package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 490 (T010): the shape table behind {@code JavaCallResolverTieredParityTest}. Kept free of the 490
 * tier API so the same rows can be resolved through {@code resolveType} on the merge-base build, which is how
 * the parity test's candidate and key literals were captured (before {@code resolveTypeTiered} existed).
 */
final class TieredParityRows {

    private TieredParityRows() {
    }

    record Scope(String pkg, List<String> imports, List<String> wildcards, String enclosing) {
    }

    /** {@code tier} is the expected {@code JavaCallResolver.Tier} name; {@code header} selects header mode. */
    record Row(String label, Scope scope, String name, boolean header, String tier) {
        @Override
        public String toString() {
            return label;
        }
    }

    /** One project: every row resolves against the same index. */
    static final List<String> PROJECT_TYPES = List.of(
            "com.acme.a.Target", "com.acme.a.Outer", "com.acme.a.Outer.Inner", "com.acme.a.Outer.Sibling",
            "com.acme.b.Dup", "com.acme.c.Dup", "com.acme.z.String", "com.acme.z.List", "com.acme.z.Lonely",
            "com.acme.a.Base", "com.acme.a.Base.Nested", "com.acme.a.Child", "com.acme.a.Child.Own");

    private static Scope in(String pkg) {
        return new Scope(pkg, List.of(), List.of(), pkg + ".Caller");
    }

    private static Scope importing(String pkg, String... imports) {
        return new Scope(pkg, List.of(imports), List.of(), pkg + ".Caller");
    }

    private static Scope onDemand(String pkg, String... wildcards) {
        return new Scope(pkg, List.of(), List.of(wildcards), pkg + ".Caller");
    }

    private static Scope enclosedBy(String type) {
        return new Scope("com.acme.a", List.of(), List.of(), type);
    }

    static List<Row> rows() {
        return List.of(
                new Row("FQN", in("com.acme.q"), "com.acme.a.Target", false, "QUALIFIED"),
                new Row("partial through a single import", importing("com.acme.q", "com.acme.a.Outer"),
                        "Outer.Inner", false, "PARTIAL"),
                new Row("qualified miss keeps the erased name", in("com.acme.q"), "acme.q.Missing", false, "NONE"),
                new Row("partial with an unknown holder keeps the erased name", in("com.acme.q"), "Missing.Inner",
                        false, "NONE"),
                new Row("external-looking FQN", in("com.acme.q"), "java.util.Map", false, "EXTERNAL"),
                new Row("enclosing member type", enclosedBy("com.acme.a.Outer"), "Inner", false, "ENCLOSING"),
                new Row("inherited member type", enclosedBy("com.acme.a.Child"), "Nested", false, "ENCLOSING"),
                new Row("single import", importing("com.acme.q", "com.acme.a.Target"), "Target", false,
                        "SINGLE_IMPORT"),
                new Row("external single import shadows a project homonym",
                        importing("com.acme.q", "java.util.List"), "List", false, "EXTERNAL"),
                new Row("same package", in("com.acme.a"), "Target", false, "PACKAGE"),
                new Row("on-demand x1", onDemand("com.acme.q", "com.acme.a"), "Target", false, "ON_DEMAND"),
                new Row("on-demand x2", onDemand("com.acme.q", "com.acme.b", "com.acme.c"), "Dup", false,
                        "ON_DEMAND"),
                new Row("java.lang shadows a project homonym", in("com.acme.q"), "String", false, "JAVA_LANG"),
                new Row("fallback by simple name", in("com.acme.q"), "Lonely", false, "FALLBACK"),
                new Row("fallback with two homonyms", in("com.acme.q"), "Dup", false, "FALLBACK"),
                new Row("nothing", in("com.acme.q"), "Nowhere", false, "NONE"),
                new Row("primitive", in("com.acme.q"), "int", false, "NONE"),
                new Row("generic arguments are erased", importing("com.acme.q", "com.acme.a.Target"),
                        "Target<String>", false, "SINGLE_IMPORT"),
                // Header mode: a type's own and inherited member types are not in scope in its header.
                new Row("header: own member type is not in scope", enclosedBy("com.acme.a.Child"), "Own", true,
                        "FALLBACK"),
                new Row("body: own member type is in scope", enclosedBy("com.acme.a.Child"), "Own", false,
                        "ENCLOSING"),
                new Row("header: inherited member type is not in scope", enclosedBy("com.acme.a.Child"), "Nested",
                        true, "FALLBACK"),
                new Row("header: an enclosing type's member stays in scope", enclosedBy("com.acme.a.Outer.Inner"),
                        "Sibling", true, "ENCLOSING"),
                new Row("header: the package tier is unaffected", enclosedBy("com.acme.a.Child"), "Target", true,
                        "PACKAGE"));
    }

    static JavaCallResolver resolver() {
        return new JavaCallResolver(JavaCallProjectIndex.from(PROJECT_TYPES.stream().map(TieredParityRows::type)
                .toList()));
    }

    static JavaCallResolver.FileContext context(Scope scope) {
        Map<String, String> imports = new LinkedHashMap<>();
        scope.imports().forEach(fqn -> imports.put(JavaCallProjectIndex.simpleName(fqn), fqn));
        return new JavaCallResolver.FileContext(scope.pkg(), imports, scope.wildcards())
                .withEnclosingType(scope.enclosing());
    }

    private static Artifact type(String fqn) {
        String pkg = fqn.substring(0, fqn.indexOf('.', fqn.indexOf('.', fqn.indexOf('.') + 1) + 1));
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(JavaArtifactFields.PACKAGE_NAME, pkg);
        fields.put(JavaArtifactFields.VISIBILITY, "public");
        if (fqn.equals("com.acme.a.Child")) {
            fields.put(JavaArtifactFields.SUPERCLASS, "com.acme.a.Base");
        }
        return JavaCallLinkTestFixtures.artifact("java.class:" + fqn, "java.class",
                JavaCallProjectIndex.simpleName(fqn), fqn, fields);
    }
}
