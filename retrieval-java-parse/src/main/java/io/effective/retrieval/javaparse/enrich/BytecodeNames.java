package io.effective.retrieval.javaparse.enrich;

/**
 * Feature 242 (FR-003, D5b): canonical FQN normalization shared by the call index, the supertype walk,
 * and every index lookup so a name is compared in exactly one form.
 *
 * <p>Bytecode internal names use {@code /} package separators ({@code com/ex/Outer}) and {@code $} for
 * nested classes ({@code Outer$Inner}); source-derived FQNs use {@code .} for both
 * ({@code com.ex.Outer.Inner}). 241's {@code AsmBytecodeEnricher.internalToFqn} only mapped {@code /}→{@code .};
 * this helper ALSO maps {@code $}→{@code .} so a bytecode {@code Outer$Inner} and a source
 * {@code Outer.Inner} canonicalize to the same string before any comparison.
 */
public final class BytecodeNames {

    private BytecodeNames() {
    }

    /**
     * Canonicalize an internal/bytecode/source name to a {@code .}-separated source FQN form: maps both
     * {@code /} (package separator) and {@code $} (nested-class separator) to {@code .}. Returns
     * {@code null} for a {@code null} input and the input unchanged when already canonical.
     */
    public static String canonicalFqn(String name) {
        if (name == null) {
            return null;
        }
        return name.replace('/', '.').replace('$', '.');
    }

    /**
     * Feature 246 (Phase 3b, R2): map a compiler-synthesized lambda method name
     * {@code lambda$<enclosing>$<counter>} to the SOURCE name of its lexically-enclosing member, or
     * {@code null} when there is no real enclosing method to attribute to. The {@code lambda$} naming
     * convention is owned by this ASM/index layer (FR-002) — the plugin never parses it.
     *
     * <p>Rules: strip the {@code lambda$} prefix and the trailing {@code $<digits>} counter; the middle
     * segment is the enclosing member's source name. {@code new} → {@code <init>} (a lambda in a
     * constructor or instance-field initializer); {@code static} → {@code null} (a lambda in a static
     * initializer has no source-method enclosing member — FR-017, silent); any name not matching
     * {@code lambda$<nonEmpty>$<digits>} → {@code null}.
     */
    public static String lambdaEnclosingName(String methodName) {
        if (methodName == null || !methodName.startsWith("lambda$")) {
            return null;
        }
        String rest = methodName.substring("lambda$".length());
        int lastDollar = rest.lastIndexOf('$');
        if (lastDollar <= 0 || lastDollar == rest.length() - 1) {
            return null; // need a non-empty enclosing segment AND a counter segment
        }
        String counter = rest.substring(lastDollar + 1);
        for (int i = 0; i < counter.length(); i++) {
            if (!Character.isDigit(counter.charAt(i))) {
                return null; // trailing segment is not a numeric counter → not a javac lambda name
            }
        }
        String enclosing = rest.substring(0, lastDollar);
        if ("static".equals(enclosing)) {
            return null; // static-initializer lambda — no real enclosing source method (FR-017)
        }
        return "new".equals(enclosing) ? "<init>" : enclosing;
    }
}
