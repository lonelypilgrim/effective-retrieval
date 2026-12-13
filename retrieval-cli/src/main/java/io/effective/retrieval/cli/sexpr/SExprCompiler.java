package io.effective.retrieval.cli.sexpr;

import java.util.ArrayList;
import java.util.List;

/**
 * Feature 184: compiles a validated {@link SExprForm} to a {@link CompiledInvocation}
 * {@code {command, String[] argv}} per the FINAL op→command→argv mapping (contract
 * {@code op-map-compilation.md}, VERIFIED against {@code JavaRetrievalCli}). {@code argv[0]} is the CLI
 * command name so the {@code q} command re-invokes {@code JavaRetrievalCli.execute} exactly as a
 * top-level call — DSL≡CLI byte-identity holds by construction. Each value is ONE argv element (no shell
 * re-split). Flag order is fixed per op (independent of source {@code :key} order); only present keys emit.
 *
 * <p>Frozen keys with no real CLI flag → {@link ErrorCode#UNSUPPORTED_IN_CLI} (research D2 CONFLICT-1/2/3);
 * a {@code trace} with both {@code :entrypoint} and {@code :table} → {@link ErrorCode#AMBIGUOUS_TRACE}.
 * Feature 189: {@code validate}'s {@code :intent} maps to the REQUIRED {@code --change-type} flag
 * (absent → {@link ErrorCode#MISSING_KEY}; blank → {@link ErrorCode#MISSING_VALUE}; no dispatch on either).
 */
public final class SExprCompiler {

    /**
     * The compiled CLI invocation.
     *
     * @param command the CLI subcommand (also {@code argv[0]})
     * @param argv     the full argv passed to {@code JavaRetrievalCli.execute}, including {@code argv[0]}
     */
    public record CompiledInvocation(String command, String[] argv) {
    }

    private SExprCompiler() {
    }

    /** Compiles {@code form} (assumed already validated) to a {@link CompiledInvocation}. */
    public static CompiledInvocation compile(SExprForm form) {
        return switch (form.op()) {
            case "find" -> simple(form, "search", new String[][]{
                    {"kind", "--kind"}, {"producer", "--producer"}, {"path", "--path"},
                    {"module", "--module"}, {"cursor", "--cursor"}, {"format", "--format"}});
            case "related" -> simple(form, "impact", new String[][]{
                    {"depth", "--max-depth"}, {"format", "--format"}});
            case "change-packet" -> simple(form, "fix-context", new String[][]{
                    {"budget", "--token-budget"}, {"intent", "--intent"}});
            case "validate" -> compileValidate(form);
            case "tests-for" -> simple(form, "recommend-tests", new String[][]{});
            case "trace" -> compileTrace(form);
            case "risk" -> compileRisk(form);
            case "explain" -> compileExplain(form);
            default -> throw new SExprParseException(ErrorCode.UNKNOWN_OP, form.opCol(),
                    Suggestions.nearestOrList(form.op(), Layer1OpMap.OPS, "valid ops"));
        };
    }

    /** A target-positional command whose keys map 1:1 to value-bearing flags in a fixed order. */
    private static CompiledInvocation simple(SExprForm form, String command, String[][] keyToFlag) {
        List<String> argv = new ArrayList<>();
        argv.add(command);
        argv.add(form.target());
        for (String[] mapping : keyToFlag) {
            String value = valueOf(form, mapping[0]);
            if (value != null) {
                argv.add(mapping[1]);
                argv.add(value);
            }
        }
        return invocation(command, argv);
    }

    // Feature 189 (FR-001..004): validate's frozen `:intent` key carries the REQUIRED --change-type flag.
    // Missing/blank values are compile-time structured errors (the CLI's runtime "Missing required option"
    // USAGE path is unreachable via the DSL — SC-002); NON-BLANK value validation is delegated to the core
    // (`validation.unsupported_change_type` envelope), so the value passes VERBATIM (no trim/case-fold).
    private static CompiledInvocation compileValidate(SExprForm form) {
        String changeType = valueOf(form, "intent");
        if (changeType == null) {
            throw new SExprParseException(ErrorCode.MISSING_KEY, form.opCol(),
                    "add `:intent <rename|delete|signature-change|move>` — required for `validate`");
        }
        if (changeType.isBlank()) {
            throw new SExprParseException(ErrorCode.MISSING_VALUE, valueCol(form, "intent"),
                    "supply a non-blank value after `:intent`: rename|delete|signature-change|move");
        }
        return invocation("validate-refactoring", new ArrayList<>(
                List.of("validate-refactoring", form.target(), "--change-type", changeType)));
    }

    private static CompiledInvocation compileTrace(SExprForm form) {
        String entrypoint = valueOf(form, "entrypoint");
        String table = valueOf(form, "table");
        if (entrypoint != null && table != null) {
            throw new SExprParseException(ErrorCode.AMBIGUOUS_TRACE, keyCol(form, "table"),
                    "use exactly one of `:entrypoint` or `:table`");
        }
        if (entrypoint != null || table != null) {
            // Boundary-anchored navigation: trace-boundary-flow --entrypoint|--table [--max-depth].
            List<String> argv = new ArrayList<>();
            argv.add("trace-boundary-flow");
            if (entrypoint != null) {
                argv.add("--entrypoint");
                argv.add(entrypoint);
            } else {
                argv.add("--table");
                argv.add(table);
            }
            String depth = valueOf(form, "depth");
            if (depth != null) {
                argv.add("--max-depth");
                argv.add(depth);
            }
            return invocation("trace-boundary-flow", argv);
        }
        // Pairwise navigation: traverse <from> [<to>] [flags].
        if (form.target() == null) {
            throw new SExprParseException(ErrorCode.MISSING_TARGET, form.opCol(),
                    "supply a target, e.g. `(trace PatientService :to obs_table)`");
        }
        List<String> argv = new ArrayList<>();
        argv.add("traverse");
        argv.add(form.target());
        // `to` from the `:to` key (worked example) or the 2nd bare positional.
        String to = valueOf(form, "to");
        if (to == null) {
            to = form.secondTarget();
        }
        if (to != null) {
            argv.add(to); // 2nd positional
        }
        appendFlag(argv, form, "depth", "--max-depth");
        appendFlag(argv, form, "paths", "--max-paths");
        appendFlag(argv, form, "direction", "--direction");
        appendFlag(argv, form, "links", "--link-types");
        appendFlag(argv, form, "format", "--format");
        return invocation("traverse", argv);
    }

    private static CompiledInvocation compileRisk(SExprForm form) {
        String projectRoot = valueOf(form, "projectRoot");
        if (form.target() == null) {
            if (projectRoot != null) {
                throw new SExprParseException(ErrorCode.UNSUPPORTED_IN_CLI, keyCol(form, "projectRoot"),
                        "target-less `risk` is not supported; supply a target");
            }
            throw new SExprParseException(ErrorCode.MISSING_TARGET, form.opCol(),
                    "supply a target, e.g. `(risk PatientServiceImpl#savePatient)`");
        }
        List<String> argv = new ArrayList<>();
        argv.add("risk");
        argv.add(form.target());
        if (projectRoot != null) {
            argv.add("--project-root");
            argv.add(projectRoot);
        }
        return invocation("risk", argv);
    }

    private static CompiledInvocation compileExplain(SExprForm form) {
        for (String unsupported : new String[]{"action", "projectRoot", "force", "verbose"}) {
            if (valueOf(form, unsupported) != null) {
                throw new SExprParseException(ErrorCode.UNSUPPORTED_IN_CLI, keyCol(form, unsupported),
                        "`:" + unsupported + "` is not supported by the `explain` CLI command"
                                + ("action".equals(unsupported) ? " (the `(explain :action …)` form is deferred)" : ""));
            }
        }
        if (form.target() == null) {
            throw new SExprParseException(ErrorCode.MISSING_TARGET, form.opCol(),
                    "supply a target, e.g. `(explain PatientService)`");
        }
        List<String> argv = new ArrayList<>();
        argv.add("explain");
        argv.add(form.target());
        if (form.secondTarget() != null) {
            argv.add(form.secondTarget()); // 2nd positional `to`
        }
        appendFlag(argv, form, "format", "--format");
        return invocation("explain", argv);
    }

    private static void appendFlag(List<String> argv, SExprForm form, String key, String flag) {
        String value = valueOf(form, key);
        if (value != null) {
            argv.add(flag);
            argv.add(value);
        }
    }

    private static CompiledInvocation invocation(String command, List<String> argv) {
        return new CompiledInvocation(command, argv.toArray(new String[0]));
    }

    private static String valueOf(SExprForm form, String key) {
        for (SExprForm.KeyValue kv : form.keyValues()) {
            if (kv.key().equals(key)) {
                return kv.value();
            }
        }
        return null;
    }

    private static int keyCol(SExprForm form, String key) {
        for (SExprForm.KeyValue kv : form.keyValues()) {
            if (kv.key().equals(key)) {
                return kv.keyCol();
            }
        }
        return form.opCol();
    }

    private static int valueCol(SExprForm form, String key) {
        for (SExprForm.KeyValue kv : form.keyValues()) {
            if (kv.key().equals(key)) {
                return kv.valueCol();
            }
        }
        return form.opCol();
    }
}
