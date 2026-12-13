package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.NamespacedName;
import java.util.Optional;
import java.util.function.Consumer;

public final class DiagnosticBudget {
    /**
     * Feature 533 (research D13): a MEASUREMENT-ONLY switch. With {@code -Der.diagnostics.unbudgeted=true} every
     * budget emits every diagnostic it records (nothing is omitted), so a host run can count what an index run
     * really emitted, independently of the skip-receipt code it is checking. It is off unless set, and when off
     * the budget behaves exactly as before. Never set it in production.
     */
    public static final String UNBUDGETED_PROPERTY = "er.diagnostics.unbudgeted";

    private final String code;
    private final int sampleLimit;
    private final boolean unbudgeted;
    private int sampledCount;
    private int omittedCount;

    public DiagnosticBudget(String code, int sampleLimit) {
        this(code, sampleLimit, unbudgetedSwitch(System::getProperty));
    }

    DiagnosticBudget(String code, int sampleLimit, boolean unbudgeted) {
        this.code = NamespacedName.requireValid(code, "diagnostic budget code");
        if (sampleLimit < 0) {
            throw new IllegalArgumentException("sampleLimit must be >= 0");
        }
        this.sampleLimit = sampleLimit;
        this.unbudgeted = unbudgeted;
    }

    /** Reads the measurement switch from a property source; {@code true} only for the literal "true", any case. */
    static boolean unbudgetedSwitch(java.util.function.Function<String, String> properties) {
        return Boolean.parseBoolean(properties.apply(UNBUDGETED_PROPERTY));
    }

    public int sampleLimit() {
        return sampleLimit;
    }

    public void record(Diagnostic diagnostic, Consumer<Diagnostic> sampleSink) {
        if (!code.equals(diagnostic.code())) {
            throw new IllegalArgumentException("diagnostic code " + diagnostic.code()
                    + " does not match budget code " + code);
        }
        if (unbudgeted || sampledCount < sampleLimit) {
            sampleSink.accept(diagnostic);
            sampledCount++;
            return;
        }
        omittedCount++;
    }

    public Optional<DiagnosticSummary> summary() {
        int totalCount = sampledCount + omittedCount;
        if (totalCount == 0) {
            return Optional.empty();
        }
        return Optional.of(new DiagnosticSummary(code, sampledCount, omittedCount, totalCount));
    }
}
