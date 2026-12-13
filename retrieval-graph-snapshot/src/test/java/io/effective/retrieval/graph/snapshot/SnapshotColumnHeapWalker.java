package io.effective.retrieval.graph.snapshot;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.openjdk.jol.vm.VM;
import org.openjdk.jol.vm.VirtualMachine;

/**
 * Feature 342 (ROADMAP #172) — the feature-owned exclusive retained-size walker for
 * {@link InMemoryGraphSnapshot}. <strong>Test-scoped.</strong> Production Java LOC added by this
 * feature is 0 (FR-010 / SC-005); this class lives in {@code src/test/java} and exists only
 * because {@code InMemoryGraphSnapshot} is package-private ({@code InMemoryGraphSnapshot.java:48}),
 * so no other package can read its 26 columns.
 *
 * <h2>What JOL is and is not</h2>
 *
 * JOL is the <strong>shallow-size oracle only</strong> ({@code VirtualMachine.sizeOf}). The walk,
 * the FR-013 cut, first-visit ownership, the closed residual and the fail-loud closure check are
 * all feature-owned. {@code GraphLayout.parseInstance(...).totalSize()} is deliberately NOT used
 * as SC-002's right-hand side (research Decision 1 / 3).
 *
 * <h2>Two walks, two accumulators (SC-002, research Decision 3)</h2>
 *
 * <ul>
 *   <li>{@link #censusPerBucket} — <em>left</em>. Fresh visited set. Charges the instance header,
 *       then the 26 column referents in source declaration order, then the four residual field
 *       roots. Produces 26 column rows + 6 named residual line-items.
 *   <li>{@link #censusWholeInstance} — <em>right</em>. A <strong>second</strong> invocation with a
 *       <strong>new</strong> visited set, rooted at the snapshot, following every instance field
 *       into <strong>one</strong> running total. It never reads the per-bucket accumulator.
 * </ul>
 *
 * Neither side is arithmetic on the other: {@code right = left}, {@code residual = right − Σcolumns}
 * and residual-as-set-complement are all forbidden. The two walks differ only in
 * <em>bookkeeping</em>, never in <em>which objects they reach</em> — which is what makes
 * {@code left == right} a falsifiable identity rather than a tautology.
 *
 * <p><b>What the identity does NOT catch</b> (fresh-Opus final review, 2026-08-15). Because both
 * walks share one referent enumeration, a defect in that enumeration — for instance no longer
 * descending into {@code String} payloads — drops the same objects from BOTH sides, and
 * {@code left == right} still holds. "Independently measured" therefore means the two totals are
 * <em>accumulated</em> independently, NOT that they are two independent views of the heap. That
 * blind spot is covered by the exact byte oracles in T018/T019, which assert equality against a
 * computed expected size rather than an inequality; sabotage S8 confirms they fail when the
 * enumeration stops descending.
 *
 * <h2>Reachability is Java instance fields only — settled here, applied to both sides</h2>
 *
 * The plan left "klass words or instance fields?" open. This walker settles it: <strong>instance
 * fields only</strong> (plus array elements). Object headers, klass words and mirror {@code Class}
 * objects are not traversed. {@link #referentsOf} is the single enumeration both walks call, so
 * the choice cannot drift between them.
 *
 * <h2>Fail-loud, never fail-quiet</h2>
 *
 * <ul>
 *   <li>An object reachable from the instance but charged to no column and no named residual
 *       line-item throws, naming its class and identity hash (FR-005). Residual is a
 *       <strong>closed</strong> enumeration and never absorbs it.
 *   <li>A field this walker cannot read reflectively throws rather than being skipped. A skipped
 *       field is a silent under-count, which is the exact defect class this feature exists to end.
 *   <li>The static initialiser re-runs the exact-mode gate, so no byte can be produced by this
 *       class on a JVM where {@code SnapshotColumnHeapJolProbeTest} would fail.
 * </ul>
 */
final class SnapshotColumnHeapWalker {

    /** The bucket that owns everything not owned by a column (FR-005). Name is load-bearing. */
    static final String RESIDUAL_BUCKET = "unattributed residual";

    static final String LI_SCHEMA_VERSION = "schemaVersion";
    static final String LI_ARTIFACT_GENERATION_ID = "artifactGenerationId";
    static final String LI_GRAPH_GENERATION_ID = "graphGenerationId";
    static final String LI_DROPPED_LINKS = "droppedLinks";
    static final String LI_INSTANCE_HEADER = "instance header";
    static final String LI_JVM_SHARED = "jvm-shared (excluded)";

    /**
     * The four non-column instance fields (`InMemoryGraphSnapshot.java:50-52`, `:101`). They are
     * residual line-items, never columns — and this list is also what the column derivation
     * subtracts, so a rename on either side fails loudly instead of silently reclassifying.
     */
    static final List<String> RESIDUAL_FIELD_NAMES =
            List.of(LI_SCHEMA_VERSION, LI_ARTIFACT_GENERATION_ID, LI_GRAPH_GENERATION_ID, LI_DROPPED_LINKS);

    /** The closed residual enumeration (FR-005). Exactly six, no seventh leftover. */
    static final List<String> RESIDUAL_LINE_ITEM_NAMES =
            List.of(LI_SCHEMA_VERSION, LI_ARTIFACT_GENERATION_ID, LI_GRAPH_GENERATION_ID,
                    LI_DROPPED_LINKS, LI_INSTANCE_HEADER, LI_JVM_SHARED);

    /** FR-013 exclusion categories, reported with per-category counts. */
    enum ExcludedCategory {
        ENUM("enumCount"),
        CLASS("classCount"),
        EMPTY_LIST("emptyListCount"),
        EMPTY_MAP("emptyMapCount"),
        EMPTY_SET("emptySetCount");

        final String countName;

        ExcludedCategory(String countName) {
            this.countName = countName;
        }
    }

    private static final VirtualMachine ORACLE;

    /**
     * The 26 census columns, derived by reflection over {@code InMemoryGraphSnapshot}'s declared
     * instance fields in declaration order, MINUS exactly the four {@link #RESIDUAL_FIELD_NAMES}.
     *
     * <p>Deliberately not a hardcoded name list and deliberately not a <em>visibility</em> filter.
     * Filtering by visibility would be wrong twice over: it would pull the four private residual
     * fields in as columns, and a later-added <em>private</em> field would vanish into
     * {@code instance header} instead of failing the census loudly. Subtracting four known names
     * means a 27th field of any visibility lands here and breaks the count assertion.
     */
    static final List<Field> COLUMN_FIELDS;

    static final List<String> COLUMN_NAMES;

    /** The four residual-field {@link Field}s, in {@link #RESIDUAL_FIELD_NAMES} order. */
    private static final List<Field> RESIDUAL_FIELDS;

    /** All 30 instance fields (26 columns + 4 residual), used as the whole-instance walk's roots. */
    private static final List<Field> ALL_INSTANCE_FIELDS;

    private static final Map<Class<?>, Field[]> REFERENT_FIELD_CACHE = new HashMap<>();

    static {
        // FAIL-CLOSED: this class cannot produce a byte figure on a JVM where the exact-mode probe
        // would fail (contracts/jol-exact-mode-probe.md item 4).
        VirtualMachine vm = VM.current();
        SnapshotColumnHeapJolProbeTest.requireExactMode(vm);
        ORACLE = vm;

        List<Field> all = new ArrayList<>();
        for (Field f : InMemoryGraphSnapshot.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()) {
                continue; // e.g. JaCoCo's static synthetic $jacocoData
            }
            f.setAccessible(true);
            all.add(f);
        }
        ALL_INSTANCE_FIELDS = List.copyOf(all);

        List<Field> columns = new ArrayList<>();
        Map<String, Field> residualByName = new LinkedHashMap<>();
        for (Field f : all) {
            if (RESIDUAL_FIELD_NAMES.contains(f.getName())) {
                residualByName.put(f.getName(), f);
            } else {
                columns.add(f);
            }
        }
        if (residualByName.size() != RESIDUAL_FIELD_NAMES.size()) {
            throw new IllegalStateException("342 census: expected residual fields "
                    + RESIDUAL_FIELD_NAMES + " on InMemoryGraphSnapshot, found "
                    + residualByName.keySet() + ". A rename must fail the census, not reclassify.");
        }
        COLUMN_FIELDS = List.copyOf(columns);
        COLUMN_NAMES = COLUMN_FIELDS.stream().map(Field::getName).toList();
        RESIDUAL_FIELDS = RESIDUAL_FIELD_NAMES.stream().map(residualByName::get).toList();
    }

    private SnapshotColumnHeapWalker() {
    }

    // =======================================================================================
    // Result model
    // =======================================================================================

    /** FR-006 cardinality. Present iff the column is a {@code String[]}. {@code c <= d <= n}. */
    record Cardinality(int n, int d, int c) {
    }

    /** One of the 26 SC-001 column rows. */
    record ColumnRow(String name, long exclusiveBytes, Cardinality cardinality) {
    }

    /** One of the six closed FR-005 residual line-items. */
    record LineItem(String name, long exclusiveBytes) {
    }

    /** The left side: 26 column rows + the closed residual bucket. */
    static final class Census {
        private final List<ColumnRow> columns;
        private final List<LineItem> residual;
        private final Map<String, Long> excludedCategoryCounts;
        private final long unmatchedBytes;
        private final int unmatchedCount;
        private final List<String> unmatchedSamples;
        private final Map<Object, Integer> charged;
        private final String[] bucketNames;

        private Census(List<ColumnRow> columns,
                       List<LineItem> residual,
                       Map<String, Long> excludedCategoryCounts,
                       long unmatchedBytes,
                       int unmatchedCount,
                       List<String> unmatchedSamples,
                       Map<Object, Integer> charged,
                       String[] bucketNames) {
            this.columns = List.copyOf(columns);
            this.residual = List.copyOf(residual);
            this.excludedCategoryCounts = Map.copyOf(excludedCategoryCounts);
            this.unmatchedBytes = unmatchedBytes;
            this.unmatchedCount = unmatchedCount;
            this.unmatchedSamples = List.copyOf(unmatchedSamples);
            this.charged = charged;
            this.bucketNames = bucketNames;
        }

        /**
         * The bucket (column name or residual line-item name) that first-visit ownership charged
         * {@code o} to, or {@code null} if the walk never charged it. Identity-based.
         */
        String ownerOf(Object o) {
            Integer bucket = charged.get(o);
            return bucket == null ? null : bucketNames[bucket];
        }

        List<ColumnRow> columns() {
            return columns;
        }

        List<LineItem> residualLineItems() {
            return residual;
        }

        String residualBucketName() {
            return RESIDUAL_BUCKET;
        }

        Map<String, Long> excludedCategoryCounts() {
            return excludedCategoryCounts;
        }

        /**
         * Bytes of objects that were reachable from the instance but charged nowhere. Non-zero only
         * under the {@link Options#recordUnmatchedInsteadOfFailing} test hook — production behaviour
         * throws instead (FR-005).
         */
        long unmatchedBytes() {
            return unmatchedBytes;
        }

        int unmatchedCount() {
            return unmatchedCount;
        }

        List<String> unmatchedSamples() {
            return unmatchedSamples;
        }

        ColumnRow column(String name) {
            return columns.stream().filter(r -> r.name().equals(name)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("no column row named " + name));
        }

        LineItem lineItem(String name) {
            return residual.stream().filter(r -> r.name().equals(name)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("no residual line-item named " + name));
        }

        long columnTotal() {
            return columns.stream().mapToLong(ColumnRow::exclusiveBytes).sum();
        }

        long residualTotal() {
            return residual.stream().mapToLong(LineItem::exclusiveBytes).sum();
        }

        /** SC-002 left side: Σ(26 columns) + Σ(6 closed residual line-items). Nothing subtracted. */
        long leftTotal() {
            return columnTotal() + residualTotal();
        }
    }

    /** The right side: a single total plus the identity set of objects the walk reached. */
    static final class WholeInstanceWalk {
        private final long total;
        private final Map<Object, Boolean> reached;

        private WholeInstanceWalk(long total, Map<Object, Boolean> reached) {
            this.total = total;
            this.reached = reached;
        }

        long total() {
            return total;
        }

        int reachedObjectCount() {
            return reached.size();
        }
    }

    /** One full run: both walks plus the FR-005 closure check between them. */
    record CensusRun(Census census, long rightTotal, int reachedObjectCount) {
        long leftTotal() {
            return census.leftTotal();
        }

        boolean identityHolds() {
            return leftTotal() == rightTotal;
        }
    }

    // =======================================================================================
    // Options — the sabotage hooks. Production census enables none of them.
    // =======================================================================================

    static final class Options {
        /** Sabotage (b): columns removed from the per-bucket visit list. */
        Set<String> omittedColumns = Set.of();

        /**
         * Sabotage (a): objects to charge again, in full, to every column that reaches them —
         * i.e. deliberately breaking first-visit ownership.
         */
        final Set<Object> doubleCharged = Collections.newSetFromMap(new IdentityHashMap<>());

        /**
         * T016 hook: record reachable-but-uncharged bytes instead of throwing, so the arithmetic
         * half of sabotage (b) ({@code left &lt; right} and {@code left + unmatched == right}) is
         * observable separately from the fail-loud half.
         */
        boolean recordUnmatchedInsteadOfFailing = false;

        static Options production() {
            return new Options();
        }

        Options omitting(String column) {
            this.omittedColumns = Set.of(column);
            return this;
        }

        Options doubleCharging(Object shared) {
            this.doubleCharged.add(shared);
            return this;
        }

        Options recordingUnmatched() {
            this.recordUnmatchedInsteadOfFailing = true;
            return this;
        }
    }

    // =======================================================================================
    // Entry points
    // =======================================================================================

    /** Convenience: production run of both walks plus the closure check. */
    static CensusRun run(InMemoryGraphSnapshot snapshot) {
        return run(snapshot, Options.production());
    }

    /**
     * Runs the per-bucket walk, then — as a genuinely separate measurement with its own visited set
     * and its own accumulator — the whole-instance walk, then the FR-005 closure check between the
     * two object sets. The two totals are never derived from each other.
     */
    static CensusRun run(InMemoryGraphSnapshot snapshot, Options options) {
        PerBucketWalk left = new PerBucketWalk(snapshot, options);
        left.execute();
        WholeInstanceWalk right = censusWholeInstance(snapshot);
        Census census = left.finish(right, options);
        return new CensusRun(census, right.total(), right.reachedObjectCount());
    }

    /** SC-002 left side only (no closure check). Exposed for tests that want the walk in isolation. */
    static Census censusPerBucket(InMemoryGraphSnapshot snapshot, Options options) {
        PerBucketWalk walk = new PerBucketWalk(snapshot, options);
        walk.execute();
        return walk.finishWithoutClosureCheck();
    }

    /**
     * SC-002 right side: a second walk, fresh visited set, single root, one running total. It does
     * not name columns and does not read the per-bucket accumulator.
     */
    static WholeInstanceWalk censusWholeInstance(InMemoryGraphSnapshot snapshot) {
        Map<Object, Boolean> reached = new IdentityHashMap<>();
        Stack stack = new Stack();
        long total = 0L;

        reached.put(snapshot, Boolean.TRUE);
        total += ORACLE.sizeOf(snapshot);
        for (Field f : ALL_INSTANCE_FIELDS) {
            stack.push(readField(f, snapshot), 0);
        }

        while (!stack.isEmpty()) {
            Object o = stack.popObject();
            if (reached.put(o, Boolean.TRUE) != null) {
                continue;
            }
            total += ORACLE.sizeOf(o);
            // The right side INCLUDES FR-013 objects (contracts/census-table.md): the cut changes
            // bookkeeping on the left, never which objects are reached, so nothing special here.
            for (Object r : referentsOf(o)) {
                stack.push(r, 0);
            }
        }
        return new WholeInstanceWalk(total, reached);
    }

    // =======================================================================================
    // The per-bucket walk
    // =======================================================================================

    private static final class PerBucketWalk {
        private final InMemoryGraphSnapshot snapshot;
        private final Options options;

        private final int columnCount = COLUMN_FIELDS.size();
        private final String[] bucketNames;
        private final long[] bucketBytes;
        private final int jvmSharedBucket;
        private final long[] categoryCounts = new long[ExcludedCategory.values().length];

        /** object -> bucket index it was charged to. Also the "charged" set for the closure check. */
        private final Map<Object, Integer> charged = new IdentityHashMap<>();

        private final Stack stack = new Stack();

        PerBucketWalk(InMemoryGraphSnapshot snapshot, Options options) {
            this.snapshot = snapshot;
            this.options = options;
            int n = columnCount + RESIDUAL_LINE_ITEM_NAMES.size();
            this.bucketNames = new String[n];
            this.bucketBytes = new long[n];
            for (int i = 0; i < columnCount; i++) {
                bucketNames[i] = COLUMN_NAMES.get(i);
            }
            for (int i = 0; i < RESIDUAL_LINE_ITEM_NAMES.size(); i++) {
                bucketNames[columnCount + i] = RESIDUAL_LINE_ITEM_NAMES.get(i);
            }
            this.jvmSharedBucket = bucketNames.length - 1; // "jvm-shared (excluded)" is last
        }

        void execute() {
            // `instance header` first so the snapshot object itself is visited exactly once. Nothing
            // in the graph points back at it, so the total is order-independent; doing it up front
            // just removes the question.
            charged.put(snapshot, indexOf(LI_INSTANCE_HEADER));
            bucketBytes[indexOf(LI_INSTANCE_HEADER)] += ORACLE.sizeOf(snapshot);

            // The 26 columns, in source declaration order. Each root is drained to completion before
            // the next begins, which is what makes first-visit ownership follow declaration order
            // exactly rather than depending on DFS interleaving (FR-003 / FR-004).
            for (int i = 0; i < columnCount; i++) {
                if (options.omittedColumns.contains(COLUMN_NAMES.get(i))) {
                    continue; // sabotage (b)
                }
                stack.push(readField(COLUMN_FIELDS.get(i), snapshot), i);
                drain();
            }

            // Then the four residual field roots, SAME visited set.
            for (int i = 0; i < RESIDUAL_FIELDS.size(); i++) {
                stack.push(readField(RESIDUAL_FIELDS.get(i), snapshot), indexOf(RESIDUAL_FIELD_NAMES.get(i)));
                drain();
            }
        }

        private int indexOf(String bucketName) {
            for (int i = 0; i < bucketNames.length; i++) {
                if (bucketNames[i].equals(bucketName)) {
                    return i;
                }
            }
            throw new IllegalArgumentException("unknown bucket " + bucketName);
        }

        private void drain() {
            while (!stack.isEmpty()) {
                int bucket = stack.peekBucket();
                Object o = stack.popObject();
                if (charged.containsKey(o)) {
                    if (options.doubleCharged.contains(o)) {
                        // Sabotage (a): charge this object's whole retained subgraph AGAIN to the
                        // column now reaching it, i.e. break first-visit ownership on purpose.
                        bucketBytes[bucket] += rechargeSubgraph(o);
                    }
                    continue;
                }
                int target = bucket;
                ExcludedCategory category = classify(o);
                if (category != null) {
                    // FR-013 walk cut: the excluded object AND its remaining exclusive subgraph are
                    // charged to `jvm-shared (excluded)`, never to a column. Cutting without
                    // descending would leave an enum's `name` string reachable-but-unmatched and
                    // fail every snapshot that carries linkConfidences.
                    target = jvmSharedBucket;
                    categoryCounts[category.ordinal()]++;
                }
                charged.put(o, target);
                bucketBytes[target] += ORACLE.sizeOf(o);
                for (Object r : referentsOf(o)) {
                    stack.push(r, target);
                }
            }
        }

        /** Re-walks {@code root}'s subgraph with a private visited set; returns the bytes. */
        private long rechargeSubgraph(Object root) {
            Map<Object, Boolean> seen = new IdentityHashMap<>();
            Stack local = new Stack();
            local.push(root, 0);
            long bytes = 0L;
            while (!local.isEmpty()) {
                Object o = local.popObject();
                if (seen.put(o, Boolean.TRUE) != null) {
                    continue;
                }
                bytes += ORACLE.sizeOf(o);
                for (Object r : referentsOf(o)) {
                    local.push(r, 0);
                }
            }
            return bytes;
        }

        Census finishWithoutClosureCheck() {
            return buildCensus(0L, 0, List.of());
        }

        /**
         * FR-005 closure check. The per-bucket walk cannot see an omitted column's objects at all —
         * it simply never reaches them — so the only way omission is observable is by diffing
         * <em>instance-reachable</em> (the right-hand walk's object set) against <em>charged</em>.
         * That diff is this method, and asserting the identity of what it names is what stops a
         * "size == 26" or bare "it threw" test from standing in for it.
         */
        Census finish(WholeInstanceWalk right, Options options) {
            List<String> unmatched = new ArrayList<>();
            long unmatchedBytes = 0L;
            int unmatchedCount = 0;
            for (Object o : right.reached.keySet()) {
                if (charged.containsKey(o)) {
                    continue;
                }
                unmatchedCount++;
                unmatchedBytes += ORACLE.sizeOf(o);
                if (unmatched.size() < 8) {
                    unmatched.add(describe(o));
                }
            }
            if (unmatchedCount > 0 && !options.recordUnmatchedInsteadOfFailing) {
                throw new IllegalStateException("342 census defect (FR-005): " + unmatchedCount
                        + " object(s) reachable from InMemoryGraphSnapshot were charged to no column"
                        + " and no named residual line-item, totalling " + unmatchedBytes + " bytes."
                        + " Residual is a CLOSED enumeration and MUST NOT absorb them. First "
                        + unmatched.size() + ": " + unmatched);
            }
            return buildCensus(unmatchedBytes, unmatchedCount, unmatched);
        }

        private Census buildCensus(long unmatchedBytes, int unmatchedCount, List<String> samples) {
            List<ColumnRow> columns = new ArrayList<>(columnCount);
            for (int i = 0; i < columnCount; i++) {
                Field f = COLUMN_FIELDS.get(i);
                Cardinality cardinality = null;
                if (f.getType() == String[].class) {
                    cardinality = cardinalityOf((String[]) readField(f, snapshot));
                }
                columns.add(new ColumnRow(bucketNames[i], bucketBytes[i], cardinality));
            }
            List<LineItem> residual = new ArrayList<>(RESIDUAL_LINE_ITEM_NAMES.size());
            for (int i = columnCount; i < bucketNames.length; i++) {
                residual.add(new LineItem(bucketNames[i], bucketBytes[i]));
            }
            Map<String, Long> counts = new LinkedHashMap<>();
            for (ExcludedCategory c : ExcludedCategory.values()) {
                counts.put(c.countName, categoryCounts[c.ordinal()]);
            }
            return new Census(columns, residual, counts, unmatchedBytes, unmatchedCount, samples,
                    charged, bucketNames);
        }
    }

    // =======================================================================================
    // FR-006 cardinality (N / D / C)
    // =======================================================================================

    /**
     * N = array length (nulls included). D = identity-distinct non-null referents ({@code ==}).
     * C = content-distinct non-null values ({@code equals}). Nulls count toward N but toward
     * neither D nor C, so {@code c <= d <= n} holds by construction.
     *
     * <p>These are separate integers from {@code exclusiveBytes} and are never substituted for it,
     * in either direction (FR-006). They are also layout-independent, which is why FR-011's
     * provenance block is required for bytes but not for these.
     */
    static Cardinality cardinalityOf(String[] column) {
        if (column == null) {
            return new Cardinality(0, 0, 0);
        }
        Map<String, Boolean> identity = new IdentityHashMap<>();
        Map<String, Boolean> content = new HashMap<>();
        for (String s : column) {
            if (s == null) {
                continue;
            }
            identity.put(s, Boolean.TRUE);
            content.put(s, Boolean.TRUE);
        }
        return new Cardinality(column.length, identity.size(), content.size());
    }

    // =======================================================================================
    // Shared referent enumeration + FR-013 classification
    // =======================================================================================

    /** FR-013's closed exclusion list. Ordinary {@code String}s are deliberately NOT on it. */
    static ExcludedCategory classify(Object o) {
        if (o instanceof Enum<?>) {
            return ExcludedCategory.ENUM;
        }
        if (o instanceof Class<?>) {
            return ExcludedCategory.CLASS;
        }
        if (o == List.of()) {
            return ExcludedCategory.EMPTY_LIST;
        }
        if (o == Map.of()) {
            return ExcludedCategory.EMPTY_MAP;
        }
        if (o == Set.of()) {
            return ExcludedCategory.EMPTY_SET;
        }
        return null;
    }

    /**
     * The ONE referent enumeration both walks use: array elements for reference arrays, declared
     * non-static reference instance fields otherwise. Primitive arrays and primitive fields have no
     * referents. Object headers / klass words are not followed.
     */
    static List<Object> referentsOf(Object o) {
        Class<?> type = o.getClass();
        if (type.isArray()) {
            if (type.getComponentType().isPrimitive()) {
                return List.of();
            }
            Object[] array = (Object[]) o;
            List<Object> out = new ArrayList<>(array.length);
            for (Object e : array) {
                if (e != null) {
                    out.add(e);
                }
            }
            return out;
        }
        Field[] fields = referentFields(type);
        if (fields.length == 0) {
            return List.of();
        }
        List<Object> out = new ArrayList<>(fields.length);
        for (Field f : fields) {
            Object v = readField(f, o);
            if (v != null) {
                out.add(v);
            }
        }
        return out;
    }

    private static Field[] referentFields(Class<?> type) {
        Field[] cached = REFERENT_FIELD_CACHE.get(type);
        if (cached != null) {
            return cached;
        }
        List<Field> fields = new ArrayList<>();
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                } catch (RuntimeException e) {
                    // A skipped field is a SILENT UNDER-COUNT. Refuse to guess.
                    throw new IllegalStateException("342 census cannot read field "
                            + c.getName() + "." + f.getName() + " (" + f.getType().getName()
                            + "). Skipping it would silently under-count the census. Open the"
                            + " owning package to the unnamed module in"
                            + " retrieval-graph-snapshot/pom.xml's Surefire <argLine>, e.g."
                            + " --add-opens " + moduleOf(c) + "/" + c.getPackageName()
                            + "=ALL-UNNAMED", e);
                }
                fields.add(f);
            }
        }
        Field[] result = fields.toArray(new Field[0]);
        REFERENT_FIELD_CACHE.put(type, result);
        return result;
    }

    private static String moduleOf(Class<?> c) {
        return c.getModule() != null && c.getModule().isNamed() ? c.getModule().getName() : "ALL-UNNAMED";
    }

    private static Object readField(Field f, Object owner) {
        try {
            return f.get(owner);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("342 census cannot read " + f, e);
        }
    }

    static String describe(Object o) {
        return o.getClass().getName() + "@" + Integer.toHexString(System.identityHashCode(o));
    }

    static long shallowSizeOf(Object o) {
        return ORACLE.sizeOf(o);
    }

    // =======================================================================================
    // Rendering (the published product's body)
    // =======================================================================================

    static String renderTable(CensusRun run) {
        Census c = run.census();
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("%-26s %14s %12s %12s %12s%n", "row", "exclusiveBytes", "N", "D", "C"));
        for (ColumnRow row : c.columns()) {
            Cardinality k = row.cardinality();
            sb.append(String.format("%-26s %14d %12s %12s %12s%n", row.name(), row.exclusiveBytes(),
                    k == null ? "-" : String.valueOf(k.n()),
                    k == null ? "-" : String.valueOf(k.d()),
                    k == null ? "-" : String.valueOf(k.c())));
        }
        sb.append(String.format("%-26s %14d%n", c.residualBucketName(), c.residualTotal()));
        for (LineItem li : c.residualLineItems()) {
            sb.append(String.format("  %-24s %14d%n", li.name(), li.exclusiveBytes()));
        }
        sb.append("  excludedCategoryCounts: ").append(c.excludedCategoryCounts()).append('\n');
        sb.append(String.format("%-26s %14d%n", "LEFT  (26 cols + residual)", run.leftTotal()));
        sb.append(String.format("%-26s %14d%n", "RIGHT (whole-instance walk)", run.rightTotal()));
        sb.append(String.format("%-26s %14s%n", "SC-002 left == right", run.identityHolds()));
        sb.append(String.format("%-26s %14d%n", "reached objects", run.reachedObjectCount()));
        return sb.toString();
    }

    // =======================================================================================
    // A tiny growable (object, bucket) stack — millions of frames, so no boxing.
    // =======================================================================================

    private static final class Stack {
        private Object[] objects = new Object[64];
        private int[] buckets = new int[64];
        private int size;

        void push(Object o, int bucket) {
            if (o == null) {
                return;
            }
            if (size == objects.length) {
                objects = Arrays.copyOf(objects, size * 2);
                buckets = Arrays.copyOf(buckets, size * 2);
            }
            objects[size] = o;
            buckets[size] = bucket;
            size++;
        }

        boolean isEmpty() {
            return size == 0;
        }

        int peekBucket() {
            return buckets[size - 1];
        }

        Object popObject() {
            size--;
            Object o = objects[size];
            objects[size] = null;
            return o;
        }
    }
}
