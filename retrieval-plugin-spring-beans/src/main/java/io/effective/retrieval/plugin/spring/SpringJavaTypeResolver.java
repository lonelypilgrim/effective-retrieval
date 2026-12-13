package io.effective.retrieval.plugin.spring;

import com.github.javaparser.ast.CompilationUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

final class SpringJavaTypeResolver {
    private static final List<String> PRIMITIVES = List.of(
            "boolean", "byte", "short", "int", "long", "char", "float", "double", "void");
    private static final List<String> EXTERNAL_PREFIXES = List.of(
            "java.", "javax.", "jakarta.", "org.slf4j.", "org.apache.", "com.fasterxml.");
    private static final List<String> IMPLICIT_JAVA_LANG_TYPES = List.of(
            "String", "Object", "Boolean", "Byte", "Short", "Integer", "Long", "Float", "Double", "Character",
            "Class", "Enum", "Number", "Exception", "RuntimeException", "Throwable");

    private SpringJavaTypeResolver() {
    }

    static FileContext from(CompilationUnit unit) {
        String packageName = unit.getPackageDeclaration().map(declaration -> declaration.getName().asString()).orElse("");
        List<String> imports = new ArrayList<>();
        List<String> wildcardImports = new ArrayList<>();
        unit.getImports().stream().filter(declaration -> !declaration.isStatic()).forEach(declaration -> {
            if (declaration.isAsterisk()) {
                wildcardImports.add(declaration.getNameAsString());
            } else {
                imports.add(declaration.getNameAsString());
            }
        });
        return new FileContext(packageName, imports, wildcardImports);
    }

    static String qualifyLocalSourceType(String sourceType, FileContext fileContext) {
        String normalized = normalizeSourceType(sourceType);
        if (normalized.isBlank() || isPrimitive(normalized) || isExternalType(normalized, fileContext)) {
            return "";
        }
        if (normalized.contains(".")) {
            return normalized;
        }
        Optional<String> imported = fileContext.explicitImport(normalized);
        return imported.orElseGet(() -> fileContext.packageName().isBlank()
                ? normalized
                : fileContext.packageName() + "." + normalized);
    }

    static String normalizeSourceType(String sourceType) {
        if (sourceType == null) {
            return "";
        }
        String value = sourceType.trim();
        while (value.endsWith("[]")) {
            value = value.substring(0, value.length() - 2).trim();
        }
        if (value.endsWith("...")) {
            value = value.substring(0, value.length() - 3).trim();
        }
        int generic = value.indexOf('<');
        if (generic >= 0) {
            value = value.substring(0, generic).trim();
        }
        int space = value.lastIndexOf(' ');
        if (space >= 0) {
            value = value.substring(space + 1).trim();
        }
        return value;
    }

    static boolean isPrimitive(String type) {
        return PRIMITIVES.contains(type);
    }

    static boolean isExternalType(String sourceType, FileContext fileContext) {
        String normalized = normalizeSourceType(sourceType);
        if (normalized.isBlank() || isPrimitive(normalized)) {
            return true;
        }
        if (!normalized.contains(".") && IMPLICIT_JAVA_LANG_TYPES.contains(normalized)) {
            return true;
        }
        if (EXTERNAL_PREFIXES.stream().anyMatch(normalized::startsWith)) {
            return true;
        }
        if (!normalized.contains(".")) {
            Optional<String> imported = fileContext.explicitImport(normalized);
            return imported.filter(value -> EXTERNAL_PREFIXES.stream().anyMatch(value::startsWith)).isPresent();
        }
        return false;
    }

    record FileContext(String packageName, List<String> imports, List<String> wildcardImports) {
        FileContext {
            packageName = packageName == null ? "" : packageName;
            imports = List.copyOf(imports == null ? List.of() : imports);
            wildcardImports = List.copyOf(wildcardImports == null ? List.of() : wildcardImports);
        }

        Optional<String> explicitImport(String simpleName) {
            return imports.stream()
                    .filter(value -> value.endsWith("." + simpleName))
                    .findFirst();
        }
    }
}
