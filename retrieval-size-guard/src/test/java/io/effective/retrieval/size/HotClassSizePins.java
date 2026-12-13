package io.effective.retrieval.size;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Reads and validates the committed pin inventory.
 *
 * <p><strong>The roster is a parameter, not a field.</strong> The expected set of
 * {@code (path, metric)} pairs is supplied by the caller — the production roster lives as a
 * constant in {@link HotClassSizeRatchetTest}, and fixture tests pass their own. A roster
 * hard-wired here would make the mismatch families untestable and would hide the roster from the
 * external shape oracle.
 *
 * <p><strong>The file holds numbers; the code holds shape.</strong> If the roster were read from
 * the inventory, deleting a row would silently un-track a file and leave the build green — the
 * quiet-degradation shape feature 322 measured and 323 was built to resist.
 */
public final class HotClassSizePins {

    private static final int COLUMNS = 4;

    private HotClassSizePins() {}

    /**
     * @param text raw inventory contents
     * @param roster the exact {@code (path, metric)} pairs that must be present, no more and no
     *     fewer
     * @return the parsed pins, or the faults that make the inventory unusable
     */
    public static Parsed parse(String text, List<SizePin> roster) {
        List<String> faults = new ArrayList<>();
        if (text == null) {
            return Parsed.malformed(List.of("inventory is absent"));
        }
        List<SizePin> pins = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String raw = lines[i];
            int lineNumber = i + 1;
            String trimmed = raw.strip();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            String[] columns = raw.split("\t", -1);
            if (columns.length != COLUMNS) {
                faults.add("line " + lineNumber + ": expected " + COLUMNS
                        + " tab-separated columns, found " + columns.length);
                continue;
            }
            String path = columns[0].strip();
            String metricToken = columns[1].strip();
            String pinToken = columns[2].strip();
            String note = columns[3].strip();

            if (path.isEmpty()) {
                faults.add("line " + lineNumber + ": empty path");
                continue;
            }
            if (path.indexOf('*') >= 0 || path.indexOf('?') >= 0) {
                // A wildcard would let the inventory claim to freeze files nobody enumerated,
                // which is the opposite of an exact roster.
                faults.add("line " + lineNumber + ": wildcard in path '" + path + "'");
                continue;
            }
            SizeMetric metric;
            try {
                metric = SizeMetric.valueOf(metricToken);
            } catch (IllegalArgumentException e) {
                // Deliberately a fault rather than a skip: a skipped row is an un-tracked file.
                faults.add("line " + lineNumber + ": unknown metric token '" + metricToken + "'");
                continue;
            }
            int pin;
            try {
                pin = Integer.parseInt(pinToken);
            } catch (NumberFormatException e) {
                faults.add("line " + lineNumber + ": pin '" + pinToken + "' is not an integer");
                continue;
            }
            if (pin < 0) {
                faults.add("line " + lineNumber + ": pin '" + pinToken + "' is negative");
                continue;
            }
            SizePin parsed = new SizePin(path, metric, pin, note);
            if (!seen.add(parsed.key())) {
                faults.add("line " + lineNumber + ": duplicate (path, metric) for " + path
                        + " " + metric);
                continue;
            }
            pins.add(parsed);
        }
        if (pins.isEmpty() && faults.isEmpty()) {
            faults.add("inventory contains no data rows");
        }
        faults.addAll(rosterFaults(pins, roster));
        return faults.isEmpty() ? Parsed.of(pins) : Parsed.malformed(faults);
    }

    private static List<String> rosterFaults(List<SizePin> pins, List<SizePin> roster) {
        List<String> faults = new ArrayList<>();
        Set<String> present = new LinkedHashSet<>();
        for (SizePin pin : pins) {
            present.add(pin.key());
        }
        Set<String> expected = new LinkedHashSet<>();
        for (SizePin required : roster) {
            expected.add(required.key());
            if (!present.contains(required.key())) {
                faults.add("roster mismatch: no row for " + required.path() + " "
                        + required.metric());
            }
        }
        for (SizePin pin : pins) {
            if (!expected.contains(pin.key())) {
                faults.add("roster mismatch: unexpected row for " + pin.path() + " "
                        + pin.metric());
            }
        }
        return faults;
    }

    /** Either the validated pins, or the reasons the inventory cannot be used. */
    public record Parsed(List<SizePin> pins, List<String> faults) {

        static Parsed of(List<SizePin> pins) {
            return new Parsed(List.copyOf(pins), List.of());
        }

        static Parsed malformed(List<String> faults) {
            return new Parsed(List.of(), List.copyOf(faults));
        }

        public boolean valid() {
            return faults.isEmpty();
        }
    }
}
