package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.plugin.java.JavaArtifactFields;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 202 — qualify a referencing class's member type references to candidate entity FQCNs.
 *
 * <p>A {@code java.class}/{@code java.method}/{@code java.field} artifact carries member type names as
 * SOURCE-FORM strings ({@code returnType}/{@code parameters[].type}/{@code fieldType}), e.g.
 * {@code "List<PatientIdentifier>"}, {@code "PatientIdentifier[]"}, {@code "Map<String, PatientIdentifier>"}.
 * This resolver UNWRAPS generic arguments / arrays / varargs to the element simple name(s), then qualifies
 * each simple name to candidate fully-qualified names using the referencing class's OWN import/package
 * context (published {@link JavaArtifactFields#IMPORTS} / {@link JavaArtifactFields#PACKAGE_NAME}).
 *
 * <p>Qualification order for a SIMPLE name (mirrors feature 201's {@code SpringSupertypeResolver}, which is
 * package-private to spring-beans and therefore re-implemented here, not imported): an explicit normal import
 * ending {@code .Simple}; the class's own package; each non-static wildcard-import package. An already-dotted
 * name is taken verbatim (it is already an FQN). An unresolvable simple name yields NO candidate — the caller
 * mints no edge rather than guessing (FR-004 precision-over-recall).
 */
final class JpaTypeUsageResolver {

    private final String declaringPackage;
    private final List<String> normalImports;
    private final List<String> wildcardPackages;

    private JpaTypeUsageResolver(String declaringPackage, List<String> normalImports, List<String> wildcardPackages) {
        this.declaringPackage = declaringPackage;
        this.normalImports = normalImports;
        this.wildcardPackages = wildcardPackages;
    }

    /** Build a resolver from the referencing class's OWN {@code packageName}/{@code imports} fields. */
    static JpaTypeUsageResolver forDeclaringClass(Artifact declaringClass) {
        String pkg = stringField(declaringClass, JavaArtifactFields.PACKAGE_NAME);
        List<String> normal = new ArrayList<>();
        List<String> wildcards = new ArrayList<>();
        if (declaringClass != null && declaringClass.fields().get(JavaArtifactFields.IMPORTS) instanceof Map<?, ?> map) {
            for (String normalImport : asStringList(map.get("normal"))) {
                if (!normalImport.isBlank()) {
                    normal.add(normalImport);
                }
            }
            for (String wildcard : asStringList(map.get("wildcard"))) {
                // A static wildcard ("static com.x.*") never imports a type — skip it. A type wildcard
                // "com.x.*" qualifies a simple name to package "com.x".
                if (wildcard.startsWith("static ")) {
                    continue;
                }
                if (wildcard.endsWith(".*")) {
                    wildcards.add(wildcard.substring(0, wildcard.length() - 2));
                }
            }
        }
        return new JpaTypeUsageResolver(pkg, List.copyOf(normal), List.copyOf(wildcards));
    }

    /**
     * The candidate FQCNs a single source-form member type string references. Generics/arrays/varargs are
     * unwrapped to their element simple name(s); each is qualified in the declaring class's context. The
     * result is deduplicated and order-preserving; an unresolvable element contributes nothing.
     */
    List<String> candidateFqcns(String sourceFormType) {
        Set<String> out = new LinkedHashSet<>();
        for (String element : elementSimpleNames(sourceFormType)) {
            out.addAll(qualify(element));
        }
        return List.copyOf(out);
    }

    /**
     * Unwrap a source-form type to its element simple/qualified names. {@code List<X>} -> {@code [X]};
     * {@code Map<K, V>} -> {@code [K, V]}; {@code X[]}/{@code X...} -> {@code [X]}; a non-generic
     * {@code X} -> {@code [X]}. Primitives and {@code void} (lower-case leading char) are dropped — an
     * entity FQCN is never a primitive. Nested generics flatten ({@code List<Map<K,X>>} -> {@code [K, X]}).
     */
    static List<String> elementSimpleNames(String sourceFormType) {
        if (sourceFormType == null || sourceFormType.isBlank()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < sourceFormType.length(); i++) {
            char ch = sourceFormType.charAt(i);
            if (ch == '<' || ch == '>' || ch == ',') {
                flushToken(current, tokens);
            } else {
                current.append(ch);
            }
        }
        flushToken(current, tokens);
        List<String> out = new ArrayList<>();
        for (String token : tokens) {
            String cleaned = stripArrayAndVarargs(token);
            if (cleaned.isEmpty() || cleaned.equals("?")) {
                continue;
            }
            // A wildcard bound "? extends X" / "? super X" — keep the bound type.
            int boundSep = cleaned.lastIndexOf(' ');
            if (boundSep >= 0) {
                cleaned = cleaned.substring(boundSep + 1).trim();
            }
            if (cleaned.isEmpty()) {
                continue;
            }
            char first = simpleLeadingChar(cleaned);
            if (Character.isLowerCase(first)) {
                // a primitive (int, boolean, ...) or void — never an entity reference.
                continue;
            }
            out.add(cleaned);
        }
        return out;
    }

    private static char simpleLeadingChar(String type) {
        int dot = type.lastIndexOf('.');
        String simple = dot >= 0 ? type.substring(dot + 1) : type;
        return simple.isEmpty() ? ' ' : simple.charAt(0);
    }

    private static void flushToken(StringBuilder current, List<String> tokens) {
        String token = current.toString().trim();
        if (!token.isEmpty()) {
            tokens.add(token);
        }
        current.setLength(0);
    }

    private static String stripArrayAndVarargs(String token) {
        return token.replace("[]", "").replace("...", "").trim();
    }

    /**
     * Qualify a single element name (simple or already-dotted) to candidate FQCNs. An already-dotted name
     * is an FQN already and returned verbatim. For a simple name, an explicit single-type {@code import}
     * SHADOWS the same-package type and every wildcard import (JLS §6.5.5/§7.5 — a single-type-import binding
     * is authoritative and is what the compiler resolves to), so when a normal import ending {@code .Simple}
     * exists we return ONLY that, never the same-package/wildcard alternatives the compiler would never pick
     * (FR-004 precision: this is what prevents a shadowing import from forging a false edge to a same-package
     * indexed entity). Only when NO normal import binds the name do we fall back to the declaring package and
     * then each wildcard-import package.
     */
    private List<String> qualify(String element) {
        if (element.contains(".")) {
            return List.of(element);
        }
        List<String> imported = new ArrayList<>();
        for (String normal : normalImports) {
            if (normal.endsWith("." + element)) {
                imported.add(normal);
            }
        }
        if (!imported.isEmpty()) {
            return List.copyOf(imported);
        }
        List<String> result = new ArrayList<>();
        if (!declaringPackage.isBlank()) {
            result.add(declaringPackage + "." + element);
        }
        for (String wildcardPackage : wildcardPackages) {
            result.add(wildcardPackage + "." + element);
        }
        return result;
    }

    private static List<String> asStringList(Object value) {
        return value instanceof List<?> list ? list.stream().map(String::valueOf).toList() : List.of();
    }

    private static String stringField(Artifact artifact, String key) {
        if (artifact == null) {
            return "";
        }
        Object value = artifact.fields().get(key);
        return value == null ? "" : String.valueOf(value).trim();
    }
}
