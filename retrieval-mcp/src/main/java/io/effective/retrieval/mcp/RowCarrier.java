package io.effective.retrieval.mcp;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Feature 407 (FR-012): the rows of a row-carrying page, whatever shape carries them.
 *
 * <p>Feature 387 bounds a page by rows rather than by shedding envelope keys, and it found the rows
 * under {@code data}. A {@code groupBy=file} search page carries the same rows as members of
 * {@code files[].artifacts}, with their page-wide constants in {@code artifactDefaults}. The truncator
 * asks this type how many rows there are and what the page keys look like with only K of them; it
 * never learns which shape it is bounding.
 *
 * <p>The shape is recognised, not the tool: {@code data} as a collection wins (every pre-407 page),
 * then {@code files} as a non-empty-or-empty collection of maps each carrying an {@code artifacts}
 * collection of maps, then {@code impacted} with an {@code originArtifactId}. Impact's offset and
 * delivery summaries are reconciled by {@link ImpactRows} before each candidate is sized.
 */
sealed interface RowCarrier permits RowCarrier.DataRows, RowCarrier.GroupedRows, ImpactRows {

    /** The number of rows (members, on a grouped page). */
    int size();

    /**
     * The page keys this carrier owns, re-valued for the first {@code keep} rows. A key mapped to
     * {@code null} is ABSENT from the served page. The keys are put in the page's own position by the
     * caller; a key this carrier owns but the page lacks is never added.
     */
    Map<String, Object> keepFirst(int keep);

    static Optional<RowCarrier> of(Map<?, ?> page) {
        if (page.get("data") instanceof Collection<?> rows) {
            return Optional.of(new DataRows(new ArrayList<>(rows)));
        }
        if (page.get("files") instanceof Collection<?> files && GroupedRows.isGrouped(files)) {
            return Optional.of(GroupedRows.of(files, page.get(GroupedRows.ARTIFACT_DEFAULTS)));
        }
        // Feature 531: a multi-origin page names its origins in `origins` instead of `originArtifactId`.
        if ((page.containsKey("originArtifactId") || page.containsKey("origins"))
                && page.get("impacted") instanceof Collection<?> rows) {
            return Optional.of(new ImpactRows(page, new ArrayList<>(rows)));
        }
        return Optional.empty();
    }

    /** A flat page: the first K of {@code data}, in page order (feature 387, unchanged). */
    record DataRows(List<?> rows) implements RowCarrier {
        @Override
        public int size() {
            return rows.size();
        }

        @Override
        public Map<String, Object> keepFirst(int keep) {
            Map<String, Object> owned = new HashMap<>();
            owned.put("data", List.copyOf(rows.subList(0, keep)));
            return owned;
        }
    }

    /**
     * A grouped page. "The first K" is the K members with the smallest {@code rank} ACROSS files — not
     * a prefix of {@code files[]}: files are ordered by their best member, so the page's second-best
     * row can sit in the second file while the first file still holds the tenth. Survivors keep the
     * file-major layout, a file the cut empties is removed, and {@code artifactDefaults} — computed
     * over all N, still a correct merge base for any subset — is kept except at K = 0, where nothing is
     * left to merge into.
     *
     * <p><b>Fail-closed guard.</b> Selection by rank is only well-defined when ranks are unique
     * page-wide, and a file's members only keep their meaning in order when they ascend. A page that
     * violates either was not built by the projection; bounding it would silently serve a different
     * row set than its flat twin, so {@link #of} throws {@link IllegalStateException} instead. A page
     * whose FILES are out of rank order is still accepted: files are ordered by first member, and a
     * producer that orders them otherwise loses nothing the rank selection does not restore.
     */
    record GroupedRows(List<Map<?, ?>> files, Object artifactDefaults, List<List<Double>> ranks, int size)
            implements RowCarrier {

        static final String ARTIFACT_DEFAULTS = "artifactDefaults";
        private static final String ARTIFACTS = "artifacts";

        static boolean isGrouped(Collection<?> files) {
            for (Object file : files) {
                if (!(file instanceof Map<?, ?> map) || !(map.get(ARTIFACTS) instanceof Collection<?>)) {
                    return false;
                }
            }
            return true;
        }

        static GroupedRows of(Collection<?> rawFiles, Object artifactDefaults) {
            Object defaultRank = artifactDefaults instanceof Map<?, ?> d ? d.get("rank") : null;
            List<Map<?, ?>> files = new ArrayList<>(rawFiles.size());
            List<List<Double>> ranks = new ArrayList<>(rawFiles.size());
            Map<Double, Integer> seen = new HashMap<>();
            int total = 0;
            for (Object raw : rawFiles) {
                Map<?, ?> file = (Map<?, ?>) raw;
                List<Double> fileRanks = new ArrayList<>();
                for (Object member : (Collection<?>) file.get(ARTIFACTS)) {
                    double rank = rankOf(member, defaultRank);
                    if (!fileRanks.isEmpty() && rank <= fileRanks.get(fileRanks.size() - 1)) {
                        throw new IllegalStateException("grouped page: members of file " + file.get("path")
                                + " do not strictly ascend by rank (" + fileRanks.get(fileRanks.size() - 1)
                                + " then " + rank + ")");
                    }
                    Integer previous = seen.put(rank, files.size());
                    if (previous != null) {
                        throw new IllegalStateException("grouped page: rank " + rank
                                + " is carried by more than one member");
                    }
                    fileRanks.add(rank);
                    total++;
                }
                files.add(file);
                ranks.add(fileRanks);
            }
            return new GroupedRows(files, artifactDefaults, ranks, total);
        }

        private static double rankOf(Object member, Object defaultRank) {
            if (!(member instanceof Map<?, ?> m)) {
                // Checked before the defaults fallback, which would otherwise lend a scalar a rank.
                throw new IllegalStateException("grouped page: a member is not an object (" + member + ")");
            }
            Object rank = m.containsKey("rank") ? m.get("rank") : defaultRank;
            if (rank instanceof Number number) {
                double value = number.doubleValue();
                if (!Double.isFinite(value)) {
                    // `rank <= NaN` is false, so a NaN rank would keep zero members at K = n (Opus r3 O1).
                    throw new IllegalStateException("grouped page: a member carries a non-finite rank (" + rank + ")");
                }
                // -0.0 and 0.0 are distinct map keys but equal under <=; one key lets the guard see both.
                return value + 0.0;
            }
            throw new IllegalStateException("grouped page: a member carries no numeric rank (" + rank + ")");
        }

        @Override
        public Map<String, Object> keepFirst(int keep) {
            double cutoff = cutoff(keep);
            List<Map<String, Object>> kept = new ArrayList<>();
            for (int i = 0; i < files.size(); i++) {
                List<Double> fileRanks = ranks.get(i);
                List<Object> members = new ArrayList<>((Collection<?>) files.get(i).get(ARTIFACTS));
                List<Object> survivors = new ArrayList<>();
                for (int j = 0; j < members.size(); j++) {
                    if (fileRanks.get(j) <= cutoff) {
                        survivors.add(members.get(j));
                    }
                }
                if (survivors.isEmpty()) {
                    continue;
                }
                Map<String, Object> file = new LinkedHashMap<>();
                for (Map.Entry<?, ?> entry : files.get(i).entrySet()) {
                    String key = String.valueOf(entry.getKey());
                    file.put(key, ARTIFACTS.equals(key) ? List.copyOf(survivors) : entry.getValue());
                }
                kept.add(file);
            }
            Map<String, Object> owned = new HashMap<>();
            owned.put("files", List.copyOf(kept));
            owned.put(ARTIFACT_DEFAULTS, keep == 0 ? null : artifactDefaults);
            if (keep == 0) {
                // A compacted (cached) page may carry filesDefaults; with no files it is an orphan.
                owned.put("filesDefaults", null);
            }
            return owned;
        }

        /** A member, the file it belongs to, and whether it is that file's first member in rank order. */
        record RankedMember(Object member, Map<?, ?> file, boolean opensFile) {
        }

        /**
         * The members in ascending rank order across files — the order {@link #keepFirst} admits them in.
         * Feature 407: the gateway prices them one by one, with the header bytes a file always brings, as a
         * lower bound on any K-member page.
         */
        List<RankedMember> membersByRank() {
            List<RankedMember> members = new ArrayList<>(size);
            List<Double> order = new ArrayList<>(size);
            for (int i = 0; i < files.size(); i++) {
                int j = 0;
                for (Object member : (Collection<?>) files.get(i).get(ARTIFACTS)) {
                    members.add(new RankedMember(member, files.get(i), j == 0));
                    order.add(ranks.get(i).get(j++));
                }
            }
            Integer[] index = new Integer[members.size()];
            for (int i = 0; i < index.length; i++) {
                index[i] = i;
            }
            java.util.Arrays.sort(index, (a, b) -> Double.compare(order.get(a), order.get(b)));
            List<RankedMember> sorted = new ArrayList<>(index.length);
            for (Integer i : index) {
                sorted.add(members.get(i));
            }
            return sorted;
        }

        /**
         * Per file, the header entries the file-header hoist can never remove: non-blank string values of
         * a key (other than {@code artifacts}) that no other file on the page shares. A hoisted value must
         * be carried by all but {@code floor(N/10)} of N ≥ 8 elements, so a value carried once is always a
         * dissenter, and it stays unique in every subset {@link #keepFirst} keeps.
         */
        Map<Map<?, ?>, Map<String, String>> uniqueHeaderStrings() {
            Map<String, Map<String, Integer>> counts = new HashMap<>();
            for (Map<?, ?> file : files) {
                for (Map.Entry<?, ?> e : file.entrySet()) {
                    if (e.getValue() instanceof String v && !v.isBlank() && !ARTIFACTS.equals(e.getKey())) {
                        counts.computeIfAbsent(String.valueOf(e.getKey()), k -> new HashMap<>()).merge(v, 1, Integer::sum);
                    }
                }
            }
            Map<Map<?, ?>, Map<String, String>> unique = new java.util.IdentityHashMap<>();
            for (Map<?, ?> file : files) {
                Map<String, String> entries = new LinkedHashMap<>();
                for (Map.Entry<?, ?> e : file.entrySet()) {
                    String key = String.valueOf(e.getKey());
                    if (e.getValue() instanceof String v && !v.isBlank() && !ARTIFACTS.equals(key)
                            && counts.get(key).get(v) == 1) {
                        entries.put(key, v);
                    }
                }
                unique.put(file, entries);
            }
            return unique;
        }

        /**
         * The K values, ascending, at which a file's first member enters the K smallest ranks (the first
         * is 1). Between two consecutive entry points the kept FILE set is fixed, so only the member lists
         * grow — and {@code artifacts} arrays are exempt from the hoist — which makes the served size
         * monotone in K inside each segment. Only at an entry point can the file-header hoist change.
         */
        List<Integer> fileEntryPoints() {
            List<Double> all = new ArrayList<>(size);
            ranks.forEach(all::addAll);
            all.sort(Double::compare);
            List<Integer> entries = new ArrayList<>(files.size());
            for (List<Double> fileRanks : ranks) {
                if (!fileRanks.isEmpty()) {
                    entries.add(java.util.Collections.binarySearch(all, fileRanks.get(0)) + 1);
                }
            }
            entries.sort(Integer::compare);
            return entries;
        }

        /** The K-th smallest rank (ranks are unique, so exactly K members are ≤ it); -∞ at K = 0. */
        private double cutoff(int keep) {
            if (keep <= 0) {
                return Double.NEGATIVE_INFINITY;
            }
            List<Double> all = new ArrayList<>(size);
            ranks.forEach(all::addAll);
            all.sort(Double::compare);
            return all.get(Math.min(keep, all.size()) - 1);
        }
    }
}
