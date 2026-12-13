package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.runtime.output.CompactJsonSizer;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Packs canonical, count-capped findings without turning delivery loss into a safety verdict. */
final class ValidationResponsePacker {
    private static final List<String> OPTIONAL = List.of("subject", "artifactGenerationId", "graphGenerationId", "note");
    private static final String HINT = "No complete finding or its required honesty envelope could be delivered within the shared "
            + "262144-byte limit. knownSummary and knownOverall describe materialized findings after domain count caps; "
            + "they do not cover cap-omitted findings. Inspect identified artifacts with get_artifact/traverse. "
            + "This does not promise complete recovery: CLI shares the limit, and diagnostic locators are not resumable cursors.";
    private final int limit;
    private final Measurer measurer;

    @FunctionalInterface
    interface Measurer {
        CompactJsonSizer.Measurement measure(Object payload, int limit) throws IOException;
    }

    ValidationResponsePacker() { this(ValidateRefactoringReadModel.RESPONSE_SIZE_CEILING, CompactJsonSizer::measure); }

    /** Test bounds must leave room for the independently verified mandatory disclosure frame. */
    ValidationResponsePacker(int limit, Measurer measurer) {
        if (limit < 4096) throw new IllegalArgumentException("Bound must allow mandatory delivery disclosure");
        this.limit = limit;
        this.measurer = measurer;
    }

    ValidationResult pack(ValidationResult original) {
        if (!original.ok()) return original;
        try {
            if (fits(original)) return original;
            int count = original.findings().size();
            // Defaults can make size nonmonotone: enumerate complete prefixes by finding count.
            for (int keep = count; keep > 0; keep--) {
                ValidationResult candidate = prefix(original, keep);
                if (fits(candidate)) return candidate;
            }
            boolean envelopeFits = fits(prefix(original, 0));
            String reason = count > 0 && envelopeFits ? "first_finding_too_large" : "envelope_too_large";
            int included = 0;
            ValidationResult best = refusal(original, reason, included);
            if (!fits(best)) throw new IllegalStateException("Mandatory delivery disclosure did not fit");
            for (int field = 0; field < OPTIONAL.size(); field++) {
                if (!present(optional(original, field))) continue;
                int next = included | (1 << field);
                ValidationResult candidate = refusal(original, reason, next);
                if (fits(candidate)) {
                    best = candidate;
                    included = next;
                }
            }
            return best;
        } catch (IOException | RuntimeException ex) {
            // Fixed, independently bounded values only. Never reuse a failed measurer here.
            return refusal(original, "measurement_failed", 0);
        }
    }

    private boolean fits(ValidationResult result) throws IOException {
        var measured = measurer.measure(ValidationPayload.toPayload(result), limit);
        return !measured.exceededLimit() && measured.bytes() <= limit;
    }

    private static ValidationResult prefix(ValidationResult original, int keep) {
        List<Finding> rows = original.findings().subList(0, keep);
        Map<String, Integer> domains = new TreeMap<>();
        Map<String, Integer> severities = new TreeMap<>();
        for (Finding row : rows) {
            domains.merge(row.domain(), 1, Integer::sum);
            severities.merge(row.severity().name(), 1, Integer::sum);
        }
        int dropped = original.findings().size() - keep;
        var delivery = new ValidationResult.Delivery("response_too_large", original.findings().size(), keep,
                dropped, original.omittedCount(), null, Map.of(), Map.of(), 0, List.of());
        // keep=0 is only the internal envelope probe; it is never returned as successful delivery.
        return new ValidationResult(original.status(), original.recoveryHint(), original.subject(), original.changeType(),
                original.overall(), rows, true, original.omittedCount() + dropped, original.followupHandle(),
                domains, severities, original.uncheckedDomains(), original.missingEvidence(), original.note(),
                original.artifactGenerationId(), original.graphGenerationId(), delivery);
    }

    private static ValidationResult refusal(ValidationResult original, String reason, int included) {
        int count = original.findings().size();
        List<String> omitted = new ArrayList<>();
        for (int field = 0; field < OPTIONAL.size(); field++) {
            if ((included & (1 << field)) == 0 && present(optional(original, field))) omitted.add(OPTIONAL.get(field));
        }
        if (!original.missingEvidence().isEmpty()) omitted.add("missingEvidence");
        Map<String, Integer> severities = new TreeMap<>();
        for (Severity severity : Severity.values()) severities.put(severity.name(), original.bySeverity().getOrDefault(severity.name(), 0));
        var delivery = new ValidationResult.Delivery(reason, count, 0, count, original.omittedCount(),
                count == 0 ? null : original.overall(), original.byDomain(), severities, original.missingEvidence().size(), omitted);
        return new ValidationResult(ValidationResult.STATUS_DELIVERY_REFUSED, HINT,
                (included & 1) == 0 ? null : original.subject(), original.changeType(), null, List.of(), true,
                original.omittedCount() + count, null, Map.of(), Map.of(), original.uncheckedDomains(), List.of(),
                (included & 8) == 0 ? null : original.note(), (included & 2) == 0 ? null : original.artifactGenerationId(),
                (included & 4) == 0 ? null : original.graphGenerationId(), delivery);
    }

    private static Object optional(ValidationResult original, int field) {
        return switch (field) {
            case 0 -> original.subject();
            case 1 -> original.artifactGenerationId();
            case 2 -> original.graphGenerationId();
            default -> original.note();
        };
    }

    private static boolean present(Object value) { return value != null && !(value instanceof String s && s.isEmpty()); }
}
