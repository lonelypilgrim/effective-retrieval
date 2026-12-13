package io.effective.retrieval.coverage;

import io.effective.retrieval.coverage.AggregateCoverageReport.Counter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The committed, closed exclusion list: the (class, counter) pairs that are allowed to sit below
 * the class coverage floor, each with a reason.
 *
 * <p>Parsing is <b>fail-closed and total</b>. Every structural defect is reported; nothing is
 * skipped. Silently dropping an unparseable line is banned in both directions — it can false-green
 * (a pair meant to be checked disappears) and false-fail (a pair meant to be exempt disappears).
 *
 * <p>The malformed/stale split is deliberate and pinned by spec FR-008a. <b>Malformed is about the
 * shape of the entry; stale is about the world having moved on.</b> A syntactically valid name that
 * is simply not in the report is stale, and is decided by {@link ClassCoverageFloorRule}, not here.
 *
 * @see <a href="../../../../../../specs/323-class-element-coverage/contracts/exclusion-list-format.md">the format contract</a>
 */
public final class ClassCoverageExclusions {

    /** The one accepted header. Bumping the suffix is how the format would ever change shape. */
    static final String HEADER = "#format\tclass-coverage-exclusions/1";

    /**
     * The VM-name grammar the aggregate report itself emits: slash-separated segments, {@code $}
     * for nested types. No dots, no wildcards, no whitespace — which is also what makes TAB an
     * unambiguous field separator.
     */
    private static final Pattern VM_CLASS_NAME =
            Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*(/[A-Za-z_$][A-Za-z0-9_$]*)*");

    /** One entry: the pair it exempts and why. */
    public record Entry(String className, Counter counter, String reason) {}

    private final Map<String, Entry> byKey;
    private final List<String> defects;

    private ClassCoverageExclusions(Map<String, Entry> byKey, List<String> defects) {
        // LinkedHashMap, not Map.copyOf: entries must stay in FILE order so a stale-entry report
        // reads in the same order as the file the reader has to edit. Map.copyOf does not promise
        // that, and its order is not even stable between runs.
        this.byKey = Collections.unmodifiableMap(new LinkedHashMap<>(byKey));
        this.defects = List.copyOf(defects);
    }

    private static String key(String className, Counter counter) {
        return className + "\t" + counter;
    }

    /** Reads and validates the list at {@code path}. A missing or unreadable file is a defect, not an empty list. */
    public static ClassCoverageExclusions load(Path path) {
        List<String> lines;
        try {
            lines = Files.readAllLines(path, StandardCharsets.UTF_8);
        } catch (IOException unreadable) {
            return new ClassCoverageExclusions(
                    Map.of(),
                    List.of("exclusion list is absent or unreadable at " + path + ": " + unreadable));
        } catch (UncheckedIOException unreadable) {
            return new ClassCoverageExclusions(
                    Map.of(), List.of("exclusion list is absent or unreadable at " + path));
        }
        return parse(lines);
    }

    /** Validates an already-read list. */
    public static ClassCoverageExclusions parse(List<String> lines) {
        List<String> defects = new ArrayList<>();
        Map<String, Entry> entries = new LinkedHashMap<>();

        if (lines.isEmpty() || !HEADER.equals(lines.get(0))) {
            defects.add("line 1: expected the exact header `" + HEADER.replace("\t", "\\t")
                    + "`, found " + (lines.isEmpty() ? "an empty file" : "`" + lines.get(0).replace("\t", "\\t") + "`"));
        }

        for (int i = 1; i < lines.size(); i++) {
            String raw = lines.get(i);
            int lineNumber = i + 1;
            if (raw.isBlank() || raw.startsWith("#")) {
                continue;
            }
            String[] fields = raw.split("\t", -1);
            if (fields.length != 3) {
                defects.add("line " + lineNumber + ": expected 3 tab-separated fields "
                        + "(class, counter, reason), found " + fields.length + ": `" + raw + "`");
                continue;
            }
            String className = fields[0];
            String counterText = fields[1];
            String reason = fields[2];

            boolean lineIsSound = true;
            if (!VM_CLASS_NAME.matcher(className).matches()) {
                defects.add("line " + lineNumber + ": `" + className + "` is not a VM class name. "
                        + "Use the exact slash-separated form the report emits "
                        + "(io/effective/retrieval/mcp/tools/IndexStatusTool), not a dotted binary "
                        + "name and never a wildcard");
                lineIsSound = false;
            }
            Counter counter = null;
            try {
                counter = Counter.valueOf(counterText);
            } catch (IllegalArgumentException notACounter) {
                defects.add("line " + lineNumber + ": counter must be LINE or BRANCH, found `"
                        + counterText + "`");
                lineIsSound = false;
            }
            if (reason.isBlank()) {
                defects.add("line " + lineNumber + ": every exclusion needs a reason. An entry "
                        + "nobody had to justify is how an exemption becomes permanent");
                lineIsSound = false;
            }
            if (!lineIsSound) {
                continue;
            }

            Entry entry = new Entry(className, counter, reason);
            Entry previous = entries.putIfAbsent(key(className, counter), entry);
            if (previous != null) {
                defects.add("line " + lineNumber + ": duplicate entry for (" + className + ", "
                        + counter + "). The key is the pair, so a class may appear once per counter "
                        + "and no more");
            }
        }
        return new ClassCoverageExclusions(entries, defects);
    }

    /** Structural defects, in file order. Empty means the list is well formed — not that it is current. */
    public List<String> defects() {
        return defects;
    }

    /** The entry exempting this pair, if any. */
    public Optional<Entry> find(String className, Counter counter) {
        return Optional.ofNullable(byKey.get(key(className, counter)));
    }

    /** Every entry, in file order. */
    public Set<Entry> entries() {
        return new LinkedHashSet<>(byKey.values());
    }

    public int size() {
        return byKey.size();
    }
}
