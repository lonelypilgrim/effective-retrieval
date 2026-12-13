package com.example.gt;

import java.util.Collections;
import java.util.List;

/**
 * Exercises the feature-084 honesty diagnostics for callsites whose receiver type the resolver cannot
 * infer (the formerly-silent drop point). These are NOT a separate precision/recall category — they
 * are counted as diagnostic-mix observations.
 */
public class DiagnosticUser {

    /**
     * EXTERNAL_DEPENDENCY_TARGET: the receiver {@code Collections} is a bare name imported from an
     * external package; its type is not project-local, so no link is emitted and the call is recorded
     * as targeting an external dependency.
     */
    public List<String> externalDependency() {
        return Collections.emptyList();
    }

    /**
     * METHOD_CHAIN_RECEIVER (Feature 210): the receiver is a chained call expression
     * {@code make().describe()}. The inner {@code make()} resolves to a unique project-local method
     * returning {@code BaseEntity}, so the resolver types the intermediate result and emits a HEURISTIC
     * {@code method-chain-receiver} edge to {@code BaseEntity#describe()}. (Before Feature 210 this was a
     * silently-unresolved chained receiver recorded as a {@code java.call_receiver_unresolved} diagnostic.)
     */
    public String chainedReceiver() {
        return make().describe();
    }

    private BaseEntity make() {
        return new BaseEntity();
    }
}
