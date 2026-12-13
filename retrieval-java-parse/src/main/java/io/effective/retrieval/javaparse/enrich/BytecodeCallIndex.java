package io.effective.retrieval.javaparse.enrich;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Feature 242 (D4/D7/D8, contracts/call-resolution.md): the per-run index of bytecode invoke
 * instructions, keyed by CALLER method. Built once in the combined ASM pass alongside the type-fact
 * index and cached in {@code ParseRunState}.
 *
 * <p>Structure: {@code callerKey -> CallerEntry}, where {@code callerKey = canonicalFqn#name#arity} and a
 * {@link CallerEntry} holds the caller's bytecode path + staleness flag and a map
 * {@code calleeKey -> set of resolved targets}, {@code calleeKey = name#arity}. A target is the compiler's
 * resolved {@code (ownerFqn, descriptor)} for the invoke (owner is the static receiver type for
 * INVOKEVIRTUAL/INTERFACE, the declaring class for INVOKESPECIAL/STATIC).
 *
 * <p>Retargeting (D4) fires only when a {@code (callerKey, calleeKey)} bucket has EXACTLY ONE distinct
 * target; more than one distinct target is ambiguous (FR-020) and yields no resolution. All FQNs are
 * canonicalized via {@link BytecodeNames} on insert so callers/owners compare in one form.
 */
public final class BytecodeCallIndex {

    /** A compiler-resolved invoke target: the owner type (canonical FQN) and the JVM descriptor. */
    public record ResolvedTarget(String ownerFqn, String descriptor) {
    }

    /**
     * One caller method's recorded invokes plus the provenance of the class that declares it.
     *
     * <p>Feature 302 (FR-003, D1): {@code byCalleeLine} is a PARALLEL map — {@code calleeKey ->
     * (attributed source line -> targets invoked at that line)} — deliberately kept OUTSIDE
     * {@link #byCallee}. The distinct-target {@code Set} in {@code byCallee} is what
     * {@code resolveCallSite}'s ambiguity gate counts, so a line stored INSIDE it would stop the set
     * deduping a target invoked from several lines: one target called from three lines would look like
     * three targets, and a call that resolves today would start reporting AMBIGUOUS — regressing features
     * 242/243/244 at once, while still compiling and still passing the obvious new tests. Keeping the two
     * structures separate makes that regression unreachable rather than merely unintended.
     *
     * <p>Invokes with no attributed line (e.g. {@code -g:none}) are ABSENT from {@code byCalleeLine} and
     * present in {@code byCallee} as always, so they take the unchanged whole-bucket path.
     */
    public record CallerEntry(String bytecodePath, boolean stale, Map<String, Set<ResolvedTarget>> byCallee,
            Map<String, NavigableMap<Integer, Set<ResolvedTarget>>> byCalleeLine) {
        public CallerEntry {
            byCallee = Map.copyOf(byCallee);
            byCalleeLine = Map.copyOf(byCalleeLine);
        }
    }

    /** A caller→callee bucket: the distinct resolved targets plus the caller class's provenance. */
    public record Bucket(Set<ResolvedTarget> targets, String bytecodePath, boolean stale) {
        public Bucket {
            targets = Set.copyOf(targets);
        }
    }

    /**
     * Feature 244 (FR-001): one enumerated invoke signature from a caller — the callee name and arity. The
     * single-target / ambiguity / staleness decision is left to a follow-up {@code bucket}/{@code resolveCallSite}
     * lookup (the broad pass reuses the existing single-target gate), so this carries only the signature.
     */
    public record CalleeRef(String name, int arity) {
    }

    /**
     * Feature 245 (Phase 3a, FR-001): one decoded method-reference target — the referenced method's
     * canonical owner FQN, bare name, JVM descriptor, and the ASM handle tag (kept for the {@code <init>} /
     * {@code H_NEWINVOKESPECIAL} skip and diagnostics). {@code arity} is the IMPL-descriptor argument count
     * (NOT the SAM arity, which differs for unbound-instance refs). Decoded from the {@code LambdaMetafactory}
     * bootstrap's {@code implMethod} handle and recorded SEPARATELY from {@link #byCallee} regular invokes so
     * the 242/243/244 regular-invoke populations stay byte-identical (FR-002/FR-016).
     */
    public record MethodRefTarget(String name, int arity, String ownerFqn, String descriptor, int kind) {
    }

    /** One caller method's recorded method-reference targets plus the declaring class's provenance. */
    public record MethodRefEntry(String bytecodePath, boolean stale, List<MethodRefTarget> targets) {
        public MethodRefEntry {
            targets = List.copyOf(targets);
        }
    }

    /**
     * Feature 246 (Phase 3b, FR-001): one regular invoke observed INSIDE a {@code lambda$<enc>$<n>}
     * synthetic method — the callee's bare name, descriptor argument arity, canonical owner FQN, and JVM
     * descriptor. Recorded SEPARATELY from {@link #byCallee} (keyed by the lexically-enclosing source
     * member, not the synthetic method) so the regular-invoke + method-ref populations stay byte-identical
     * (FR-012). Carries owner + descriptor so the plugin resolves it DIRECTLY via {@code declaringMethod}
     * (no bucket — the invoke names exactly one target).
     */
    public record LambdaCallTarget(String name, int arity, String ownerFqn, String descriptor) {
    }

    /** One enclosing member's union of lambda-body invokes plus the declaring class's provenance. */
    public record LambdaEnclosingEntry(String bytecodePath, boolean stale, List<LambdaCallTarget> targets) {
        public LambdaEnclosingEntry {
            targets = List.copyOf(targets);
        }
    }

    private final Map<String, CallerEntry> callers;
    private final Map<String, MethodRefEntry> methodRefCallers;
    private final Map<String, LambdaEnclosingEntry> lambdaCallsByEnclosing;

    public BytecodeCallIndex(Map<String, CallerEntry> callers,
            Map<String, MethodRefEntry> methodRefCallers,
            Map<String, LambdaEnclosingEntry> lambdaCallsByEnclosing) {
        this.callers = Map.copyOf(callers);
        this.methodRefCallers = Map.copyOf(methodRefCallers);
        this.lambdaCallsByEnclosing = Map.copyOf(lambdaCallsByEnclosing);
    }

    public static BytecodeCallIndex empty() {
        return new BytecodeCallIndex(Map.of(), Map.of(), Map.of());
    }

    public boolean isEmpty() {
        return callers.isEmpty();
    }

    public static String callerKey(String declaringFqn, String name, int arity) {
        return BytecodeNames.canonicalFqn(declaringFqn) + "#" + name + "#" + arity;
    }

    public static String calleeKey(String name, int arity) {
        return name + "#" + arity;
    }

    /**
     * Feature 246 (FR-002): the enclosing key for the lambda-body invoke map — {@code canonicalFqn#name}
     * (NAME ONLY, no arity, because the {@code lambda$<enc>$<n>} segment carries no arity; overloaded
     * enclosing members share one key and their invokes are over-unioned, disambiguated by the plugin's
     * per-declaration AST anchor gate — FR-016).
     */
    public static String lambdaEnclosingKey(String declaringFqn, String enclosingName) {
        return BytecodeNames.canonicalFqn(declaringFqn) + "#" + enclosingName;
    }

    /**
     * The {@code (calleeName, calleeArity)} bucket for a caller, or empty when the caller has no recorded
     * bytecode (absent / synthetic / not indexed) or never invokes that name/arity. The caller (enricher)
     * decides on the bucket: size 1 ⇒ resolve; size &gt; 1 ⇒ ambiguous (FR-020); {@code stale} ⇒ skip
     * (FR-009). Staleness is reported, not filtered here.
     */
    public Optional<Bucket> bucket(String callerKey, String calleeName, int calleeArity) {
        CallerEntry entry = callers.get(callerKey);
        if (entry == null) {
            return Optional.empty();
        }
        Set<ResolvedTarget> targets = entry.byCallee().get(calleeKey(calleeName, calleeArity));
        if (targets == null || targets.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Bucket(targets, entry.bytecodePath(), entry.stale()));
    }

    /**
     * Feature 302 (FR-005, D1): the {@code (calleeName, calleeArity)} bucket for a caller RESTRICTED to the
     * invokes whose compiler-attributed line falls inside {@code [beginLine, endLine]} (inclusive
     * containment — never equality, because a chained call's node begins on one line and its invoke is
     * attributed to another). The returned {@link Bucket} carries the DISTINCT union of targets over that
     * line window, so the caller applies the SAME {@code size() == 1} idiom it applies to {@link #bucket}.
     *
     * <p>Empty when the caller/callee pair is unknown, when no invoke in it carries a line, or when no
     * attributed line falls inside the window. Emptiness here NEVER means "unresolvable" — the caller must
     * fall back to {@link #bucket} (FR-005a), so supplying a range can only resolve MORE than omitting one.
     *
     * <p>Staleness is carried through unchanged from the same {@link CallerEntry}; the caller decides.
     */
    public Optional<Bucket> bucketInRange(String callerKey, String calleeName, int calleeArity,
            int beginLine, int endLine) {
        if (beginLine < 1 || endLine < beginLine) {
            return Optional.empty(); // malformed window (FR-004): matches nothing, never throws.
        }
        CallerEntry entry = callers.get(callerKey);
        if (entry == null) {
            return Optional.empty();
        }
        NavigableMap<Integer, Set<ResolvedTarget>> byLine =
                entry.byCalleeLine().get(calleeKey(calleeName, calleeArity));
        if (byLine == null || byLine.isEmpty()) {
            return Optional.empty();
        }
        Set<ResolvedTarget> inWindow = new LinkedHashSet<>();
        byLine.subMap(beginLine, true, endLine, true).values().forEach(inWindow::addAll);
        if (inWindow.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Bucket(inWindow, entry.bytecodePath(), entry.stale()));
    }

    /**
     * Feature 302 (FR-007): the compiler-attributed source lines of a caller's invokes of
     * {@code (calleeName, calleeArity)}, ascending and distinct. Feeds the broad lane's anchor-node
     * selection.
     *
     * <p>Empty when the pair is unknown, when no invoke carries a line, or when the caller's bytecode is
     * STALE (source wins over stale bytecode — mirrors {@link #callsFrom}).
     *
     * <p>NON-EMITTING by construction: it is a pure lookup, which is what lets the broad lane probe for an
     * anchor BEFORE deciding to attempt resolution. Resolving first would emit ambiguity diagnostics for a
     * whole population of signatures that are silent today.
     *
     * <p>FR-009 fence: reads only {@code byCalleeLine}, which is populated exclusively from direct invokes
     * — never {@code invokedynamic} (245) and never {@code lambda$}-body invokes (246) — so a fenced lane's
     * line attribution cannot reach a decision even by mistake.
     */
    public List<Integer> linesFor(String callerKey, String calleeName, int calleeArity) {
        CallerEntry entry = callers.get(callerKey);
        if (entry == null || entry.stale()) {
            return List.of();
        }
        NavigableMap<Integer, Set<ResolvedTarget>> byLine =
                entry.byCalleeLine().get(calleeKey(calleeName, calleeArity));
        if (byLine == null || byLine.isEmpty()) {
            return List.of();
        }
        return List.copyOf(byLine.navigableKeySet());
    }

    /**
     * Feature 244 (FR-001/FR-012): enumerate the distinct callee signatures a caller invokes in its
     * FRESH bytecode, in a TOTAL deterministic order (by name, then arity). Empty when the caller has no
     * recorded bytecode (absent / synthetic / not indexed) OR its bytecode is STALE — source wins over
     * stale bytecode (FR-010), and returning empty here means the broad pass skips a stale caller WITHOUT
     * a per-signature {@code resolveCallSite} probe, so the enricher never emits N stale diagnostics for
     * one caller (plan-critique H2). The immutable {@link CallerEntry#byCallee} copy does NOT preserve the
     * builder's insertion order ({@code Map.copyOf} is unordered), so this MUST sort — callers depend on a
     * stable enumeration to keep minted edge ids deterministic across re-indexes.
     */
    public List<CalleeRef> callsFrom(String callerKey) {
        CallerEntry entry = callers.get(callerKey);
        if (entry == null || entry.stale()) {
            return List.of();
        }
        List<CalleeRef> refs = new ArrayList<>(entry.byCallee().size());
        for (String calleeKey : entry.byCallee().keySet()) {
            int hash = calleeKey.lastIndexOf('#');
            refs.add(new CalleeRef(calleeKey.substring(0, hash), Integer.parseInt(calleeKey.substring(hash + 1))));
        }
        refs.sort(Comparator.comparing(CalleeRef::name).thenComparingInt(CalleeRef::arity));
        return List.copyOf(refs);
    }

    /** True when the caller has recorded (non-stale-agnostic) bytecode; the staleness flag is on {@link #bucket}. */
    public boolean hasCaller(String callerKey) {
        return callers.containsKey(callerKey);
    }

    /**
     * Feature 245 (FR-004): enumerate the distinct method-reference targets a caller decodes from its FRESH
     * bytecode, in a TOTAL deterministic order (by name, then descriptor, then handle kind). Empty when the
     * caller has no recorded method references (absent / synthetic / not indexed) OR its bytecode is STALE
     * (source wins over stale bytecode; mirrors {@link #callsFrom}). The accessor imposes the sort itself
     * because the immutable per-caller copy does not preserve insertion order.
     */
    public List<MethodRefTarget> methodReferencesFrom(String callerKey) {
        MethodRefEntry entry = methodRefCallers.get(callerKey);
        if (entry == null || entry.stale()) {
            return List.of();
        }
        List<MethodRefTarget> refs = new ArrayList<>(entry.targets());
        refs.sort(Comparator.comparing(MethodRefTarget::name)
                .thenComparing(MethodRefTarget::descriptor)
                .thenComparingInt(MethodRefTarget::kind));
        return List.copyOf(refs);
    }

    /**
     * Feature 246 (FR-003): enumerate the union of lambda-body invokes for an enclosing member, in a TOTAL
     * deterministic order (by name, arity, owner, descriptor). Empty when the enclosing member has no
     * recorded lambda invokes (absent / not indexed) OR its class bytecode is STALE — source wins over
     * stale bytecode (mirrors {@link #callsFrom}). The accessor sorts because the immutable per-key copy
     * does not preserve insertion order.
     */
    public List<LambdaCallTarget> lambdaCallsFrom(String enclosingKey) {
        LambdaEnclosingEntry entry = lambdaCallsByEnclosing.get(enclosingKey);
        if (entry == null || entry.stale()) {
            return List.of();
        }
        List<LambdaCallTarget> targets = new ArrayList<>(entry.targets());
        targets.sort(Comparator.comparing(LambdaCallTarget::name)
                .thenComparingInt(LambdaCallTarget::arity)
                .thenComparing(LambdaCallTarget::ownerFqn)
                .thenComparing(LambdaCallTarget::descriptor));
        return List.copyOf(targets);
    }

    /**
     * Mutable accumulator used during the single ASM pass; produces an immutable {@link BytecodeCallIndex}.
     * Insertion-ordered maps/sets keep the index deterministic (D11).
     */
    public static final class Builder {
        private final Map<String, Map<String, Set<ResolvedTarget>>> byCaller = new LinkedHashMap<>();
        // Feature 302 (FR-003): PARALLEL to byCaller, never inside it — see CallerEntry's Javadoc.
        private final Map<String, Map<String, NavigableMap<Integer, Set<ResolvedTarget>>>> byCallerLine =
                new LinkedHashMap<>();
        private final Map<String, String> callerBytecodePath = new LinkedHashMap<>();
        private final Map<String, Boolean> callerStale = new LinkedHashMap<>();
        private final Map<String, Set<MethodRefTarget>> methodRefsByCaller = new LinkedHashMap<>();
        // Feature 246: SEPARATE bookkeeping (plan-critique M2) keyed by enclosingKey = canonicalFqn#name —
        // never the byCaller callerKey space — so a lambda entry can never flip a real method's stale/path.
        private final Map<String, Set<LambdaCallTarget>> lambdaCallsByEnclosing = new LinkedHashMap<>();
        private final Map<String, String> lambdaBytecodePath = new LinkedHashMap<>();
        private final Map<String, Boolean> lambdaStale = new LinkedHashMap<>();

        /** Record one invoke instruction observed inside a caller method, with no attributed source line. */
        public void addCall(String callerKey, String bytecodePath, boolean stale, String calleeName,
                int calleeArity, String ownerFqn, String descriptor) {
            addCall(callerKey, bytecodePath, stale, calleeName, calleeArity, ownerFqn, descriptor, null);
        }

        /**
         * Feature 302 (FR-002): record one invoke instruction, optionally carrying the source {@code line}
         * the compiler attributed to it ({@code null} when the class carries no line table, e.g.
         * {@code -g:none}, or when the invoke precedes the first line entry).
         *
         * <p>The line is recorded in the PARALLEL {@code byCallerLine} map only. The distinct-target set in
         * {@code byCaller} is populated identically whether or not a line is present, so the ambiguity gate
         * that counts it is byte-for-byte unaffected (FR-003).
         */
        public void addCall(String callerKey, String bytecodePath, boolean stale, String calleeName,
                int calleeArity, String ownerFqn, String descriptor, Integer line) {
            callerBytecodePath.putIfAbsent(callerKey, bytecodePath);
            callerStale.putIfAbsent(callerKey, stale);
            ResolvedTarget target = new ResolvedTarget(BytecodeNames.canonicalFqn(ownerFqn), descriptor);
            String calleeKey = calleeKey(calleeName, calleeArity);
            byCaller.computeIfAbsent(callerKey, ignored -> new LinkedHashMap<>())
                    .computeIfAbsent(calleeKey, ignored -> new LinkedHashSet<>())
                    .add(target);
            if (line != null && line >= 1) {
                byCallerLine.computeIfAbsent(callerKey, ignored -> new LinkedHashMap<>())
                        .computeIfAbsent(calleeKey, ignored -> new TreeMap<>())
                        .computeIfAbsent(line, ignored -> new LinkedHashSet<>())
                        .add(target);
            }
        }

        /**
         * Feature 245 (FR-002): record one decoded method-reference target inside a caller method, in a map
         * SEPARATE from {@link #byCaller} (never touches the regular-invoke population). The shared
         * caller-presence/stale bookkeeping is seeded via {@code putIfAbsent} ONLY — it never overwrites a
         * value {@link #addCall} set — so a method-ref-only caller (a body with a {@code ::} reference but no
         * regular invoke) still has its provenance recorded (plan-critique M1).
         */
        public void addMethodRef(String callerKey, String bytecodePath, boolean stale, String ownerFqn,
                String name, int arity, String descriptor, int kind) {
            callerBytecodePath.putIfAbsent(callerKey, bytecodePath);
            callerStale.putIfAbsent(callerKey, stale);
            methodRefsByCaller.computeIfAbsent(callerKey, ignored -> new LinkedHashSet<>())
                    .add(new MethodRefTarget(name, arity, BytecodeNames.canonicalFqn(ownerFqn), descriptor, kind));
        }

        /**
         * Feature 246 (FR-001): record one invoke observed inside a {@code lambda$<enc>$<n>} method, keyed by
         * the enclosing source member ({@code enclosingKey}). Uses SEPARATE stale/path bookkeeping (M2) so it
         * never perturbs the {@link #byCaller} / {@link #methodRefsByCaller} populations; all {@code lambda$}
         * methods of one class share that class's per-class {@code stale}/path, so {@code putIfAbsent} is
         * correct.
         */
        public void addLambdaCall(String enclosingKey, String bytecodePath, boolean stale, String calleeName,
                int calleeArity, String ownerFqn, String descriptor) {
            lambdaBytecodePath.putIfAbsent(enclosingKey, bytecodePath);
            lambdaStale.putIfAbsent(enclosingKey, stale);
            lambdaCallsByEnclosing.computeIfAbsent(enclosingKey, ignored -> new LinkedHashSet<>())
                    .add(new LambdaCallTarget(calleeName, calleeArity, BytecodeNames.canonicalFqn(ownerFqn),
                            descriptor));
        }

        public BytecodeCallIndex build() {
            Map<String, CallerEntry> entries = new LinkedHashMap<>();
            byCaller.forEach((callerKey, byCallee) -> entries.put(callerKey,
                    new CallerEntry(callerBytecodePath.get(callerKey),
                            Boolean.TRUE.equals(callerStale.get(callerKey)), byCallee,
                            byCallerLine.getOrDefault(callerKey, Map.of()))));
            Map<String, MethodRefEntry> methodRefEntries = new LinkedHashMap<>();
            methodRefsByCaller.forEach((callerKey, targets) -> methodRefEntries.put(callerKey,
                    new MethodRefEntry(callerBytecodePath.get(callerKey),
                            Boolean.TRUE.equals(callerStale.get(callerKey)), List.copyOf(targets))));
            Map<String, LambdaEnclosingEntry> lambdaEntries = new LinkedHashMap<>();
            lambdaCallsByEnclosing.forEach((enclosingKey, targets) -> lambdaEntries.put(enclosingKey,
                    new LambdaEnclosingEntry(lambdaBytecodePath.get(enclosingKey),
                            Boolean.TRUE.equals(lambdaStale.get(enclosingKey)), List.copyOf(targets))));
            return new BytecodeCallIndex(entries, methodRefEntries, lambdaEntries);
        }
    }
}
