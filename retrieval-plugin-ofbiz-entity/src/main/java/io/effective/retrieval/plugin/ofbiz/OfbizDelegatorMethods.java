package io.effective.retrieval.plugin.ofbiz;

import java.util.Set;

/**
 * Feature 256 — the OFBiz delegator-method classification (single declared place; plan §4).
 */
public final class OfbizDelegatorMethods {

    /** Classification of a delegator-method call by its method name. */
    public enum Kind {
        /** Entity-name first literal → a {@code reads} edge. */
        READS,
        /** Entity-name first literal → a {@code writes} edge. */
        WRITES,
        /** Not a linkable entity-name call (value-taking, getRelated, or unknown) → honest silence. */
        EXCLUDED
    }

    /**
     * Read methods whose FIRST argument is a literal entity-name. {@code EntityQuery.use(d).from("…")}
     * is recognized separately as a fluent-chain read in the scanner.
     */
    static final Set<String> READS = Set.of(
            "findOne", "findByPrimaryKey", "findList", "findAll", "findByAnd", "findByCondition");

    /** Write methods whose FIRST argument is a literal entity-name. */
    static final Set<String> WRITES = Set.of(
            "create", "createOrStore", "makeValue", "makeValidValue", "removeByAnd", "removeByCondition");

    /**
     * Value-taking writes whose first arg is a {@code GenericValue}/collection (NOT an entity-name)
     * → no edge, no diagnostic (FR-006a).
     */
    static final Set<String> VALUE_TAKING = Set.of("store", "storeAll", "removeValue", "removeAll");

    private OfbizDelegatorMethods() {
    }

    /** Classify a method name into reads / writes / excluded. */
    public static Kind classify(String methodName) {
        if (READS.contains(methodName)) {
            return Kind.READS;
        }
        if (WRITES.contains(methodName)) {
            return Kind.WRITES;
        }
        return Kind.EXCLUDED;
    }

    /** Whether a method name is the {@code getRelated*} family (relation name, not entity → excluded). */
    static boolean isGetRelated(String methodName) {
        return methodName.startsWith("getRelated");
    }
}
