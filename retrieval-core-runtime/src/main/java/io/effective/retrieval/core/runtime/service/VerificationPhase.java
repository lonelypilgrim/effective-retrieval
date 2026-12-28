package io.effective.retrieval.core.runtime.service;

/** Private attribution only. A phase identifies a check, never the underlying cause. */
enum VerificationPhase {
    SELECTOR, GUARD, PUBLICATION, GENERATION, INVENTORY, MISMATCH,
    READ, PROOF, SEAL, FINAL_GUARD, BUDGET, COMPLETION;

    static final class Attempt {
        VerificationPhase current=GUARD;
        // A rejected read poisons SelectedSources even if the producer swallows it.
        private volatile boolean readFailed;
        void rejectRead() { readFailed=true; }
        VerificationPhase failure() { return readFailed ? READ : current; }
    }
}
