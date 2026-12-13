package io.effective.retrieval.cli.sexpr;

import java.util.HashSet;
import java.util.Set;

/**
 * Feature 184: validates a parsed {@link SExprForm} against the frozen vocabulary (FR-003..005,
 * FR-013). Deterministic precedence (data-model.md): op known → target presence (for ops that always
 * require one) → each key known → each key allowed-for-op → no duplicate key. Op-specific routing
 * ({@code ambiguous_trace}, {@code unsupported_in_cli}, and the trace/risk/explain target rules) is the
 * {@link SExprCompiler}'s job. First failure wins.
 */
public final class SExprValidator {

    // Ops that ALWAYS require a positional target (no boundary/projectRoot-only exception).
    private static final Set<String> ALWAYS_REQUIRE_TARGET =
            Set.of("find", "related", "change-packet", "validate", "tests-for");

    // The ONLY ops whose CLI command accepts a 2nd bare positional (the `to` endpoint). For every
    // other op a 2nd positional is structurally invalid → trailing_input (it would otherwise be
    // silently dropped by the compiler).
    private static final Set<String> ALLOW_SECOND_TARGET = Set.of("trace", "explain");

    private SExprValidator() {
    }

    /** Validates {@code form}; throws {@link SExprParseException} on the first failure. */
    public static void validate(SExprForm form) {
        if (!Layer1OpMap.OPS.contains(form.op())) {
            throw new SExprParseException(ErrorCode.UNKNOWN_OP, form.opCol(),
                    Suggestions.nearestOrList(form.op(), Layer1OpMap.OPS, "valid ops"));
        }
        if (ALWAYS_REQUIRE_TARGET.contains(form.op()) && form.target() == null) {
            throw new SExprParseException(ErrorCode.MISSING_TARGET, form.opCol(),
                    "supply a target, e.g. `(" + form.op() + " PatientService …)`");
        }
        if (form.secondTarget() != null && !ALLOW_SECOND_TARGET.contains(form.op())) {
            throw new SExprParseException(ErrorCode.TRAILING_INPUT, form.secondTargetCol(),
                    "`" + form.op() + "` takes a single target; expected a `:key value` pair or `)`");
        }
        Set<String> allowed = Layer1OpMap.allowedKeys(form.op());
        Set<String> seen = new HashSet<>();
        for (SExprForm.KeyValue kv : form.keyValues()) {
            String key = kv.key();
            if (!Layer1OpMap.KEYS.contains(key)) {
                throw new SExprParseException(ErrorCode.UNKNOWN_KEY, kv.keyCol(),
                        Suggestions.nearestOrList(key, Layer1OpMap.KEYS, "valid keys"));
            }
            if (!allowed.contains(key)) {
                throw new SExprParseException(ErrorCode.KEY_NOT_ALLOWED_FOR_OP, kv.keyCol(),
                        "`" + form.op() + "` accepts: " + Suggestions.sortedList(allowed));
            }
            if (!seen.add(key)) {
                throw new SExprParseException(ErrorCode.DUPLICATE_KEY, kv.keyCol(),
                        "`:" + key + "` appears twice; keep one");
            }
        }
    }
}
