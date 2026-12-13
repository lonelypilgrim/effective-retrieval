package io.effective.retrieval.size;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The comparison itself: inventory → measurement → verdict.
 *
 * <p><strong>Evaluation order is fixed and it matters.</strong> The inventory is validated before
 * any file is measured, and measurability is established before any comparison, because a check
 * that compares before it validates can report a satisfied pin about a roster nobody verified.
 * Feature 323 recorded the same ordering as "membership before size", after measuring that a module
 * absent from the coverage aggregate left every size pin satisfied while shipping entirely ungated.
 */
public final class HotClassSizeRule {

    private HotClassSizeRule() {}

    /**
     * @param root the reactor root that {@code path} entries resolve against
     * @param roster the exact pairs the inventory must carry
     * @param inventoryText raw inventory contents, or {@code null} when it is absent
     */
    public static Report evaluate(Path root, List<SizePin> roster, String inventoryText) {
        List<Violation> violations = new ArrayList<>();

        // 1. Inventory validity. Stop here on failure — everything downstream would be a claim
        //    about a roster that was never established.
        HotClassSizePins.Parsed parsed = HotClassSizePins.parse(inventoryText, roster);
        if (!parsed.valid()) {
            for (String fault : parsed.faults()) {
                violations.add(new Violation(Markers.MALFORMED_INVENTORY, fault));
            }
            return new Report(violations, Map.of());
        }

        // 2. Measurability. Again stop on failure: an unmeasured file has no value to compare, and
        //    substituting zero would satisfy every pin from below.
        Map<String, Integer> measured = new LinkedHashMap<>();
        for (SizePin pin : parsed.pins()) {
            SourceSizeMeasurement.Measurement measurement =
                    SourceSizeMeasurement.measure(root.resolve(pin.path()), pin.metric());
            if (!measurement.measured()) {
                violations.add(new Violation(
                        Markers.CANNOT_MEASURE,
                        pin.path() + " " + pin.metric() + ": " + measurement.failureReason()));
                continue;
            }
            measured.put(pin.key(), measurement.value());
        }
        if (!violations.isEmpty()) {
            return new Report(violations, Map.of());
        }

        // 3. Compare every pair. Reporting only the first would cost a contributor who grew two
        //    files a second full reactor build to discover the second one.
        for (SizePin pin : parsed.pins()) {
            int value = measured.get(pin.key());
            if (value > pin.pin()) {
                violations.add(new Violation(
                        Markers.GROWTH,
                        pin.path() + " " + pin.metric() + ": measured " + value + " exceeds pin "
                                + pin.pin()));
            } else if (value < pin.pin()) {
                violations.add(new Violation(
                        Markers.STALE_PIN,
                        pin.path() + " " + pin.metric() + ": measured " + value
                                + " is below pin " + pin.pin()
                                + " — lower the pin in the same change"));
            }
        }
        return new Report(violations, measured);
    }

    /** One failed expectation, carrying the contract marker that classifies it. */
    public record Violation(String marker, String detail) {

        @Override
        public String toString() {
            return marker + " " + detail;
        }
    }

    /** The outcome of one evaluation. */
    public static final class Report {

        private final List<Violation> violations;
        private final Map<String, Integer> measured;

        Report(List<Violation> violations, Map<String, Integer> measured) {
            this.violations = List.copyOf(violations);
            this.measured = Map.copyOf(measured);
        }

        public boolean clean() {
            return violations.isEmpty();
        }

        public List<Violation> violations() {
            return violations;
        }

        /** Every marker present in this report, in encounter order. */
        public List<String> markers() {
            List<String> markers = new ArrayList<>();
            for (Violation violation : violations) {
                if (!markers.contains(violation.marker())) {
                    markers.add(violation.marker());
                }
            }
            return markers;
        }

        public String failureReport() {
            StringBuilder text = new StringBuilder();
            for (Violation violation : violations) {
                text.append(violation).append(System.lineSeparator());
            }
            return text.toString();
        }

        /**
         * The green line: counts, never a bare boolean.
         *
         * @throws IllegalStateException when the run is not clean. This is structural rather than
         *     defensive — feature 323 shipped a version that could print
         *     {@code CLASS_COVERAGE_OK groups=0} beside a {@code CANNOT_MEASURE} failure, and
         *     making the green path unreachable from a dirty state is the fix for that whole class
         *     of defect.
         */
        public String okLine(List<SizePin> roster) {
            if (!clean()) {
                throw new IllegalStateException(
                        "refusing to render " + Markers.OK + " over " + violations.size()
                                + " violation(s): " + failureReport());
            }
            StringBuilder lines = new StringBuilder();
            StringBuilder methods = new StringBuilder();
            StringBuilder constructors = new StringBuilder();
            int files = 0;
            for (SizePin pin : roster) {
                // An exhaustive SWITCH, not a ternary. Feature 330 added a third metric; the
                // previous `metric == LINES ? lines : methods` compiled unchanged and routed the
                // new value into the publicMethods bucket, publishing a count that was not a
                // public-method count at all — on a green build. A switch expression makes the
                // next metric a compile error here instead of a false number.
                StringBuilder target = switch (pin.metric()) {
                    case LINES -> lines;
                    case PUBLIC_METHODS -> methods;
                    case CONSTRUCTORS -> constructors;
                };
                if (target.length() > 0) {
                    target.append('/');
                }
                target.append(measured.get(pin.key()));
                // files counts tracked FILES, not pins: every tracked file carries exactly one
                // LINES row, so counting that row counts each file once however many other metrics
                // it also carries.
                if (pin.metric() == SizeMetric.LINES) {
                    files++;
                }
            }
            return Markers.OK + " files=" + files + " pins=" + roster.size()
                    + " lines=" + lines + " publicMethods=" + methods
                    + " constructors=" + constructors;
        }
    }
}
