package io.effective.retrieval.javaparse.constant;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Feature 517: member names of JDK types, read from the running JDK. A JDK supertype is outside the project
 * source tree, yet unlike a third-party library it is knowable: when neither it nor any of its supertypes
 * declares a field (or member type) of a name, that supertype cannot shadow the name (JLS 6.4.1). Only types
 * the platform class loader defines count, so a library on Effective Retrieval's own class path is never
 * mistaken for the JDK; classes are never initialized. Any failure to read a type answers "not proven".
 *
 * <p>The proof is made against the running JDK. A project compiled against an older JDK sees a subset of these
 * members, except a member the JDK has since removed, which this cannot see.
 */
final class JdkMembers {

    private static final int MAX_TYPES = 64;
    private static final Map<String, Boolean> LACKS = new ConcurrentHashMap<>();

    private JdkMembers() {
    }

    /** True when the JDK type {@code canonicalName} provably declares and inherits no such member. */
    static boolean lacks(String canonicalName, String simple, boolean field) {
        return LACKS.computeIfAbsent(canonicalName + (field ? "#" : "$") + simple,
                ignored -> computeLacks(canonicalName, simple, field));
    }

    private static boolean computeLacks(String canonicalName, String simple, boolean field) {
        Class<?> start = load(canonicalName);
        if (start == null) {
            return false;
        }
        var pending = new ArrayDeque<Class<?>>();
        Set<Class<?>> seen = new HashSet<>();
        pending.push(start);
        try {
            while (!pending.isEmpty()) {
                Class<?> type = pending.pop();
                if (!seen.add(type)) {
                    continue;
                }
                if (seen.size() > MAX_TYPES || declares(type, simple, field)) {
                    return false;
                }
                if (type.getSuperclass() != null) {
                    pending.push(type.getSuperclass());
                }
                for (Class<?> parent : type.getInterfaces()) {
                    pending.push(parent);
                }
            }
            return true;
        } catch (LinkageError | RuntimeException unreadable) {
            return false;
        }
    }

    private static boolean declares(Class<?> type, String simple, boolean field) {
        if (field) {
            for (var declared : type.getDeclaredFields()) {
                if (declared.getName().equals(simple)) {
                    return true;
                }
            }
            return false;
        }
        for (Class<?> member : type.getDeclaredClasses()) {
            if (member.getSimpleName().equals(simple)) {
                return true;
            }
        }
        return false;
    }

    /** The platform-defined class for a canonical name; a nested type is tried with {@code $} separators. */
    private static Class<?> load(String canonicalName) {
        String binary = canonicalName;
        for (int attempt = 0; attempt < 4; attempt++) {
            try {
                Class<?> type = Class.forName(binary, false, ClassLoader.getPlatformClassLoader());
                return type.getCanonicalName() != null && type.getCanonicalName().equals(canonicalName) ? type : null;
            } catch (ClassNotFoundException | LinkageError missing) {
                int dot = binary.lastIndexOf('.');
                if (dot < 0) {
                    return null;
                }
                binary = binary.substring(0, dot) + "$" + binary.substring(dot + 1);
            }
        }
        return null;
    }
}
