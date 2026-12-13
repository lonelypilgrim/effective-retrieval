package io.effective.retrieval.plugin.java;

import com.github.javaparser.ast.body.TypeDeclaration;

/**
 * The published rule that spells a Java type's stored qualified name, for plugins that mint or look up a
 * java-source id from their own AST (feature 519). It is the package, then every lexically enclosing type
 * declaration outermost first, then the type: a local class {@code Local} in a method of {@code pkg.Outer} is
 * {@code pkg.Outer.Local}. A plugin that copies the walk instead drifts the next time it changes, and its links
 * then name ids no artifact carries.
 */
public final class JavaTypeNames {

    private JavaTypeNames() {
    }

    /** The qualified name java-source stores for {@code type}, in the compilation unit's {@code packageName}. */
    public static String qualifiedName(TypeDeclaration<?> type, String packageName) {
        return JavaCallLinkExtractor.qualifiedTypeName(type, packageName);
    }
}
