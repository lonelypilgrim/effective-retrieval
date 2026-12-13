package io.effective.retrieval.plugin.springdata;

import java.util.ArrayList;
import java.util.List;

/**
 * Feature 154 (C-1) — a NESTING-AWARE top-level-comma splitter for the {@code interfaces}-field type
 * strings. The actual entity binding lives in the {@code extends}-clause type STRING (e.g.
 * {@code JpaRepository<Map<String,Foo>, Long>}); resolving the entity requires splitting the generic
 * args at TOP-LEVEL commas only, respecting {@code <...>} depth. A naive {@code String.split(",")}
 * would mis-split the nested {@code Map<String,Foo>} into two args.
 *
 * <p>All operations are pure, bounded, and crash-free: a malformed/unbalanced type string yields a
 * deterministic best-effort result, never an exception.
 */
final class GenericTypeArgSplitter {

    private GenericTypeArgSplitter() {
    }

    /**
     * The top-level generic arguments of a type string. {@code JpaRepository<Order,Long>} →
     * {@code [Order, Long]}; {@code JpaRepository<Map<String,Foo>,Long>} → {@code [Map<String,Foo>, Long]};
     * a type with no generics → empty. Args are trimmed; blank args are dropped.
     */
    static List<String> typeArguments(String typeString) {
        List<String> args = new ArrayList<>();
        if (typeString == null) {
            return args;
        }
        int open = typeString.indexOf('<');
        if (open < 0) {
            return args;
        }
        int depth = 0;
        StringBuilder current = new StringBuilder();
        for (int i = open; i < typeString.length(); i++) {
            char c = typeString.charAt(i);
            if (c == '<') {
                depth++;
                if (depth == 1) {
                    // Skip the outermost opening bracket itself.
                    continue;
                }
                current.append(c);
            } else if (c == '>') {
                depth--;
                if (depth == 0) {
                    // Outermost close: flush the final arg and stop.
                    break;
                }
                current.append(c);
            } else if (c == ',' && depth == 1) {
                addIfPresent(args, current);
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        // Flush a trailing arg (covers an unbalanced/unterminated type string deterministically).
        addIfPresent(args, current);
        return args;
    }

    /** The raw type head (everything before the first top-level {@code '<'}), trimmed. */
    static String rawTypeName(String typeString) {
        if (typeString == null) {
            return "";
        }
        int open = typeString.indexOf('<');
        return (open < 0 ? typeString : typeString.substring(0, open)).trim();
    }

    /** The simple name of a type string: strip generics, then strip any package qualifier. */
    static String simpleName(String typeString) {
        String raw = rawTypeName(typeString);
        int dot = raw.lastIndexOf('.');
        return dot < 0 ? raw : raw.substring(dot + 1);
    }

    private static void addIfPresent(List<String> args, StringBuilder current) {
        String value = current.toString().trim();
        if (!value.isEmpty()) {
            args.add(value);
        }
    }
}
