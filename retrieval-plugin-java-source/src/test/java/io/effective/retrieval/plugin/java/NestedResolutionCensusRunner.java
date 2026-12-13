package io.effective.retrieval.plugin.java;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Feature 346 — the corpus runner for {@link NestedResolutionCensus}.
 *
 * <p>Gated on a system property, so a normal build never runs it and never needs a corpus. The
 * classifier it drives is unit-tested without a corpus by {@link NestedResolutionCensusTest}.
 *
 * <pre>{@code
 * JAVA_HOME=<temurin-25> ./mvnw -o -pl retrieval-plugin-java-source test \
 *   -Dtest=NestedResolutionCensusRunner -DfailIfNoSpecifiedTests=false \
 *   -Djacoco.skip=true -Dcheckstyle.skip=true \
 *   -Dcensus.corpusRoots="$HOME/projects/samples/cxf,$HOME/projects/samples/karaf" \
 *   -Dcensus.out=specs/346-nested-type-resolution/census-raw.md
 * }</pre>
 *
 * <p>It emits raw per-corpus tallies and the full retarget list. The committed narrative report is
 * written from this output, and records the corpus revisions, which only the operator knows.
 */
class NestedResolutionCensusRunner {

    @Test
    @EnabledIfSystemProperty(named = "census.corpusRoots", matches = ".+")
    void runCensus() throws IOException {
        List<String> roots = List.of(System.getProperty("census.corpusRoots").split(","));
        Path out = Path.of(System.getProperty("census.out", "census-raw.md"));

        Map<String, Map<String, Integer>> perCorpus = new LinkedHashMap<>();
        Map<String, Integer> totals = new LinkedHashMap<>();
        List<NestedResolutionCensus.Reference> retargets = new ArrayList<>();
        Map<String, List<NestedResolutionCensus.Reference>> freshByCorpus = new LinkedHashMap<>();
        Map<String, String> meta = new LinkedHashMap<>();

        for (String root : roots) {
            Path path = Path.of(root.trim());
            String name = path.getFileName().toString();
            long started = System.nanoTime();
            NestedResolutionCensus census = NestedResolutionCensus.over(name, path);
            List<NestedResolutionCensus.Reference> references = census.classify();
            Map<String, Integer> tally = NestedResolutionCensus.tally(references);
            perCorpus.put(name, tally);
            tally.forEach((bucket, count) -> totals.merge(bucket, count, Integer::sum));
            references.stream().filter(NestedResolutionCensus.Reference::isRetarget).forEach(retargets::add);
            freshByCorpus.put(name, references.stream()
                    .filter(NestedResolutionCensus.Reference::isNewResolution)
                    .sorted(java.util.Comparator
                            .comparing(NestedResolutionCensus.Reference::file, java.util.Comparator.nullsFirst(String::compareTo))
                            .thenComparing(r -> r.line() == null ? -1 : r.line()))
                    .toList());
            meta.put(name, "types=" + census.typeCount()
                    + " refs=" + references.size()
                    + " enrichedSupertypes=" + census.typesWithEnrichedSupertypes()
                    + " seconds=" + ((System.nanoTime() - started) / 1_000_000_000L));
            System.out.println("CENSUS " + name + " " + meta.get(name) + " " + tally);
        }

        StringBuilder report = new StringBuilder();
        report.append("# Nested-resolution census — raw output\n\n");
        report.append("Roots: `").append(String.join("`, `", roots)).append("`\n\n");
        report.append("Java: `").append(System.getProperty("java.version")).append("`\n\n");
        report.append("## Per corpus\n\n");
        meta.forEach((name, line) -> report.append("- **").append(name).append("** — ")
                .append(line).append('\n'));
        report.append("\n| bucket | ")
                .append(String.join(" | ", perCorpus.keySet())).append(" | total |\n");
        report.append("|---|").append("---|".repeat(perCorpus.size() + 1)).append('\n');
        for (String bucket : totals.keySet()) {
            report.append("| `").append(bucket).append("` | ");
            for (Map<String, Integer> tally : perCorpus.values()) {
                report.append(tally.getOrDefault(bucket, 0)).append(" | ");
            }
            report.append(totals.get(bucket)).append(" |\n");
        }
        // New resolutions: no old target, so isRetarget() can never see them. Sampled deterministically
        // (every Nth by a stable ordering) so the sample is reproducible rather than convenient.
        List<NestedResolutionCensus.Reference> fresh = new ArrayList<>();
        for (Map.Entry<String, List<NestedResolutionCensus.Reference>> e : freshByCorpus.entrySet()) {
            fresh.addAll(e.getValue());
        }
        report.append("\n## New resolutions (no baseline target — invisible to the retarget diff)\n\n");
        report.append("Count: **").append(fresh.size()).append("**\n\n");
        int stride = Math.max(1, fresh.size() / 40);
        report.append("Deterministic sample, every ").append(stride)
                .append("th by corpus then file then line:\n\n");
        report.append("| corpus | file | line | declaring | written | new target |\n");
        report.append("|---|---|---|---|---|---|\n");
        for (int i = 0; i < fresh.size(); i += stride) {
            NestedResolutionCensus.Reference r = fresh.get(i);
            report.append("| ").append(r.corpus())
                    .append(" | `").append(r.file())
                    .append("` | ").append(r.line())
                    .append(" | `").append(r.declaringFqn())
                    .append("` | `").append(r.written())
                    .append("` | `").append(r.newTargetId()).append("` |\n");
        }
        report.append("\n## Retargets (full old-versus-new diff)\n\n");
        report.append("Count: **").append(retargets.size()).append("**\n\n");
        if (!retargets.isEmpty()) {
            report.append("| corpus | file | line | declaring | written | old target | new target |\n");
            report.append("|---|---|---|---|---|---|---|\n");
            for (NestedResolutionCensus.Reference r : retargets) {
                report.append("| ").append(r.corpus())
                        .append(" | `").append(r.file())
                        .append("` | ").append(r.line())
                        .append(" | `").append(r.declaringFqn())
                        .append("` | `").append(r.written())
                        .append("` | `").append(r.oldTargetId())
                        .append("` | `").append(r.newTargetId() == null ? "(refused)" : r.newTargetId())
                        .append("` |\n");
            }
        }
        Files.createDirectories(out.toAbsolutePath().getParent());
        Files.writeString(out, report.toString());
        System.out.println("CENSUS wrote " + out.toAbsolutePath());
    }
}
