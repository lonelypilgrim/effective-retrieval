package io.effective.retrieval.mcp.trace;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collection;
import java.util.Map;
import java.util.TreeMap;

/**
 * A one-way digest over the canonicalized arguments (FR-002b).
 *
 * <p>Exists so repeat-call identity is computable without writing any argument value. Two calls
 * that differ only in JSON key order MUST collide — that is what makes the repeat-call count
 * meaningful rather than an artifact of client serialization order.
 *
 * <p><strong>This is not anonymization.</strong> It supports equality, and that is all it claims.
 * A reader who can enumerate candidate queries could confirm a guess. The privacy control is that
 * the record never leaves the machine (FR-012).
 *
 * <p>128 bits keeps collision probability negligible at this feature's thousands-of-entries scale.
 * The truncation length is pinned in the spec's data model, not chosen here.
 */
public final class ArgumentDigest {

    static final int HEX_LENGTH = 32;

    /**
     * Hard ceiling on the canonical form. Depth and breadth caps alone do not bound TOTAL work:
     * one enormous string value slips through every structural cap, and so does a wide spread of
     * mid-size values that trips no per-value cap at all. Reaching this ceiling stops the walk, and
     * {@link #boundedOf} reports it so the entry can carry a truncation marker -- a silent bound is
     * what FR-002d forbids, and here it would also make two different argument sets share a digest
     * and be counted as a repeat call.
     */
    static final int MAX_CANONICAL_CHARS = 64 * 1024;
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private ArgumentDigest() {
    }

    /** A digest plus whether the canonical walk hit its size ceiling. */
    public record Result(String digest, boolean bounded) {
    }

    public static String of(Map<String, Object> arguments) {
        return boundedOf(arguments).digest();
    }

    public static Result boundedOf(Map<String, Object> arguments) {
        StringBuilder canonical = new StringBuilder();
        append(canonical, arguments == null ? Map.of() : arguments, 0);
        boolean bounded = canonical.length() >= MAX_CANONICAL_CHARS;
        // Defensive: the per-step checks below stop growth, and this pins the post-condition.
        if (canonical.length() > MAX_CANONICAL_CHARS) {
            canonical.setLength(MAX_CANONICAL_CHARS);
        }
        try {
            byte[] full = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            char[] hex = new char[HEX_LENGTH];
            for (int i = 0; i < HEX_LENGTH / 2; i++) {
                hex[i * 2] = HEX[(full[i] >> 4) & 0xF];
                hex[i * 2 + 1] = HEX[full[i] & 0xF];
            }
            return new Result(new String(hex), bounded);
        } catch (Exception ex) {
            // Never propagate onto the tool-call path (FR-010).
            return new Result("0".repeat(HEX_LENGTH), bounded);
        }
    }

    /**
     * Canonical serialization: maps in sorted key order, explicit type tags so {@code "1"} and
     * {@code 1} cannot collide, and the same depth/breadth bound the shaper uses (FR-002d).
     */
    private static void append(StringBuilder out, Object value, int depth) {
        if (depth > ArgumentShaper.MAX_DEPTH || out.length() >= MAX_CANONICAL_CHARS) {
            out.append("~");
            return;
        }
        if (value == null) {
            out.append("n;");
        } else if (value instanceof Map<?, ?> map) {
            out.append("o{");
            Map<String, Object> sorted = new TreeMap<>();
            int seen = 0;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (seen++ >= ArgumentShaper.MAX_BREADTH) {
                    break;
                }
                sorted.put(String.valueOf(e.getKey()), e.getValue());
            }
            for (Map.Entry<String, Object> e : sorted.entrySet()) {
                out.append(e.getKey().length()).append(':').append(e.getKey()).append('=');
                append(out, e.getValue(), depth + 1);
            }
            out.append('}');
        } else if (value instanceof Collection<?> collection) {
            out.append("a[");
            int seen = 0;
            for (Object item : collection) {
                if (seen++ >= ArgumentShaper.MAX_BREADTH) {
                    break;
                }
                append(out, item, depth + 1);
            }
            out.append(']');
        } else if (value instanceof Boolean b) {
            out.append("b").append(b).append(';');
        } else if (value instanceof Number n) {
            out.append("#").append(n).append(';');
        } else {
            String raw = String.valueOf(value);
            if (raw.length() <= ArgumentShaper.MAX_VALUE_CHARS) {
                out.append("s").append(raw.length()).append(':').append(raw).append(';');
                return;
            }
            // An oversize value contributes its length, a bounded prefix, AND a hash of the WHOLE
            // string. The length prefix alone is not enough: two values of EQUAL length sharing an
            // 8192-character prefix -- two stack traces with the same framework preamble, say --
            // would otherwise produce identical digests and be counted as a repeat call, inflating
            // the very number Empryo rank 7 will size single-flight from. String.hashCode scans the
            // whole value in one linear pass, which is bounded by input the transport already
            // accepted; it is a discriminator, not a cryptographic claim.
            out.append("S").append(raw.length()).append(':')
                    .append(raw, 0, ArgumentShaper.MAX_VALUE_CHARS).append(':')
                    .append(Integer.toHexString(raw.hashCode())).append(';');
        }
    }
}
