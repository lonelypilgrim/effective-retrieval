package io.effective.retrieval.plugin.java;

import java.util.List;
import java.util.Set;

/**
 * Feature 471 (FR-003): the simple names Java imports implicitly with {@code java.lang.*} (JLS §7.3).
 *
 * <p>The list is the union of the public top-level {@code java.lang} types of JDK 8 to 25, as a frozen
 * literal, so the graph never depends on the JDK that runs ER. It was generated from JDK 25.0.4.1 by
 * {@code specs/471-java-lang-shadowing/measurements/JavaLangNames.java} (108 names), plus the two types
 * removed since JDK 8: {@code Compiler} (removed in 21) and {@code StringTemplate} (a preview type in 21
 * and 22). {@code JavaLangNamesTest} fails on a JDK that adds a type, until the list is regenerated.
 */
final class JavaLangNames {

    /** Sorted, no duplicates; every entry is a Java identifier. */
    static final List<String> SORTED = List.of(
            "AbstractMethodError", "Appendable", "ArithmeticException", "ArrayIndexOutOfBoundsException",
            "ArrayStoreException", "AssertionError", "AutoCloseable", "Boolean", "BootstrapMethodError",
            "Byte", "CharSequence", "Character", "Class", "ClassCastException", "ClassCircularityError",
            "ClassFormatError", "ClassLoader", "ClassNotFoundException", "ClassValue",
            "CloneNotSupportedException", "Cloneable", "Comparable", "Compiler", "Deprecated", "Double",
            "Enum", "EnumConstantNotPresentException", "Error", "Exception", "ExceptionInInitializerError",
            "Float", "FunctionalInterface", "IO", "IllegalAccessError", "IllegalAccessException",
            "IllegalArgumentException", "IllegalCallerException", "IllegalMonitorStateException",
            "IllegalStateException", "IllegalThreadStateException", "IncompatibleClassChangeError",
            "IndexOutOfBoundsException", "InheritableThreadLocal", "InstantiationError",
            "InstantiationException", "Integer", "InternalError", "InterruptedException", "Iterable",
            "LayerInstantiationException", "LinkageError", "Long", "MatchException", "Math", "Module",
            "ModuleLayer", "NegativeArraySizeException", "NoClassDefFoundError", "NoSuchFieldError",
            "NoSuchFieldException", "NoSuchMethodError", "NoSuchMethodException", "NullPointerException",
            "Number", "NumberFormatException", "Object", "OutOfMemoryError", "Override", "Package", "Process",
            "ProcessBuilder", "ProcessHandle", "Readable", "Record", "ReflectiveOperationException",
            "Runnable", "Runtime", "RuntimeException", "RuntimePermission", "SafeVarargs", "ScopedValue",
            "SecurityException", "SecurityManager", "Short", "StableValue", "StackOverflowError",
            "StackTraceElement", "StackWalker", "StrictMath", "String", "StringBuffer", "StringBuilder",
            "StringIndexOutOfBoundsException", "StringTemplate", "SuppressWarnings", "System", "Thread",
            "ThreadDeath", "ThreadGroup", "ThreadLocal", "Throwable", "TypeNotPresentException",
            "UnknownError", "UnsatisfiedLinkError", "UnsupportedClassVersionError",
            "UnsupportedOperationException", "VerifyError", "VirtualMachineError", "Void",
            "WrongThreadException"
    );

    private static final Set<String> NAMES = Set.copyOf(SORTED);

    private JavaLangNames() {
    }

    /** Whether {@code simpleName} is a public top-level {@code java.lang} type in some JDK from 8 to 25. */
    static boolean contains(String simpleName) {
        return simpleName != null && NAMES.contains(simpleName);
    }
}
