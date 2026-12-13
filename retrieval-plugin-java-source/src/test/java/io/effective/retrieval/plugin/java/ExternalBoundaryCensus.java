package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Feature 348 (ROADMAP #185) — the external-FQN census.
 *
 * <p><b>Why this exists.</b> The ROADMAP row's sizing figures come from a 2026-08-16 memo that is not
 * on disk and not in git; the board records that rider itself. They are unreproduced, this feature
 * carries none of them, and this class replaces them.
 *
 * <p><b>One predicate, not two.</b> It calls the production {@link ExternalTypeReferences} — which
 * calls the production {@link ExternalTypeQualifier} — rather than re-deriving either. Sharing only
 * the qualifier would not be enough: the census would then agree with production on every outcome it
 * looked at while enumerating a different set of positions, so dropping {@code componentType} from
 * the instrument would leave every published number self-consistent and wrong.
 *
 * <p>Not a test: it carries no assertions and its runner is gated on a system property naming the
 * corpus roots, so a normal build never touches a corpus. Its classifier is pinned to the production
 * cut by {@link ExternalBoundaryCensusTest}, which needs no corpus.
 */
final class ExternalBoundaryCensus {

    /** One corpus's counts. Every field is derived; nothing here is carried in from anywhere. */
    record Report(
            String corpus,
            int typeArtifacts,
            int referencesTotal,
            Map<String, Integer> byPosition,
            Map<String, Integer> byChannel,
            Map<String, Integer> byOutcome,
            int upperCaseInitialRefusals,
            int undecidableResolvableAsJavaLang,
            int undecidableOther,
            int shadowedByInTreeDeclaration,
            int distinctExternalFqns,
            int maxFanIn,
            int medianFanIn,
            int maxEdgeDegree,
            int medianEdgeDegree,
            List<FanIn> topFanIn,
            Map<String, Integer> arityBuckets) {
    }

    /**
     * Two different numbers for one FQN, and confusing them would overstate the hub risk by an order
     * of magnitude: {@code references} is how many written names point at it, {@code edgeDegree} is
     * how many DISTINCT in-tree types do — and the graph carries one edge per distinct type, because
     * both channels deduplicate per (declaring type, FQN).
     */
    record FanIn(String fqn, int references, int edgeDegree) {
    }

    private ExternalBoundaryCensus() {
    }

    /**
     * Extract a corpus and censure it.
     *
     * <p><b>Source roots are discovered, not assumed</b> — every corpus here is a multi-module build,
     * and the extractor's no-profile fallback finds none of their roots. The first run of this census
     * did exactly that and published a 155-line report of zeros with a green exit code, which is the
     * shape of false evidence this project keeps re-learning: an instrument that cannot fail reports
     * "nothing to fix" and "I measured nothing" with the same characters. {@link #requireNonEmpty}
     * closes it.
     */
    static Report over(String corpus, Path root) throws IOException {
        List<String> mainRoots = new ArrayList<>();
        List<String> testRoots = new ArrayList<>();
        try (var walk = Files.walk(root, 12)) {
            walk.filter(Files::isDirectory).forEach(dir -> {
                String relative = root.relativize(dir).toString();
                if (relative.endsWith("src/main/java")) {
                    mainRoots.add(relative);
                } else if (relative.endsWith("src/test/java")) {
                    testRoots.add(relative);
                }
            });
        }
        Map<String, List<String>> sourceRoots = new LinkedHashMap<>();
        sourceRoots.put("java.source", List.copyOf(mainRoots));
        sourceRoots.put("java.test", List.copyOf(testRoots));
        ProjectProfile profile = new ProjectProfile(corpus, root, List.of(), List.of(), Map.of(),
                List.of(), sourceRoots, "census");
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(root, profile, path -> true).artifacts();
        return requireNonEmpty(over(corpus, artifacts), mainRoots.size());
    }

    /**
     * Refuse to be a false zero. Every corpus in the set is a Java project with types and external
     * references, so an empty extraction means root discovery failed — and reporting it as zeros in
     * every bucket looks exactly like a clean result.
     */
    private static Report requireNonEmpty(Report report, int discoveredRoots) {
        if (report.typeArtifacts() == 0 || report.referencesTotal() == 0) {
            throw new IllegalStateException("census extracted " + report.typeArtifacts() + " types and "
                    + report.referencesTotal() + " references from " + report.corpus() + " ("
                    + discoveredRoots + " discovered source roots) — this is a false zero, not a "
                    + "result; fix root discovery before reporting anything");
        }
        return report;
    }

    static Report over(String corpus, List<Artifact> artifacts) {
        ExternalTypeReferences references = ExternalTypeReferences.from(artifacts);
        List<ExternalTypeReferences.Reference> all = references.references();

        Map<String, Integer> byPosition = new TreeMap<>();
        Map<String, Integer> byChannel = new TreeMap<>();
        Map<String, Integer> byOutcome = new TreeMap<>();
        for (ExternalTypeReferences.Reference reference : all) {
            byPosition.merge(reference.position(), 1, Integer::sum);
            byChannel.merge(reference.channel(), 1, Integer::sum);
            byOutcome.merge(reference.outcome(), 1, Integer::sum);
        }

        // The producer mints for every qualifying name without asking what is in the project; the
        // platform removes the ones this repository DOES declare, once, over the union. The census
        // applies the SAME predicate so its "distinct external FQNs" is the number the graph carries
        // and not the number the qualifier proposed.
        // The SAME predicate the platform applies, including its same-producer conjunct: a census
        // that scoped names differently would report an external-FQN count the graph does not carry.
        java.util.Map<String, java.util.Set<String>> declaredNames =
                io.effective.retrieval.core.api.model.PlaceholderArtifactShadowing.declaredNames(artifacts);
        Map<String, List<ExternalTypeReferences.Reference>> proposed = references.mintingByFqn();
        // The records production WOULD emit, so the census can run the platform's own predicate over
        // them rather than re-deriving what "shadowed" means. A second implementation of the rule is
        // a second thing to keep in agreement, which is the failure mode this whole feature keeps
        // walking into.
        Map<String, Artifact> proposedRecords = new LinkedHashMap<>();
        for (Artifact record : ExternalBoundaryArtifactFactory.from(references, "census")) {
            proposedRecords.put(record.qualifiedName(), record);
        }
        Map<String, List<ExternalTypeReferences.Reference>> minting = new LinkedHashMap<>();
        int shadowed = 0;
        for (Map.Entry<String, List<ExternalTypeReferences.Reference>> entry : proposed.entrySet()) {
            if (io.effective.retrieval.core.api.model.PlaceholderArtifactShadowing
                    .isShadowed(proposedRecords.get(entry.getKey()), declaredNames)) {
                shadowed++;
            } else {
                minting.put(entry.getKey(), entry.getValue());
            }
        }
        Map<String, Integer> fanIn = new LinkedHashMap<>();
        Map<String, Integer> edgeDegree = new LinkedHashMap<>();
        minting.forEach((fqn, list) -> {
            fanIn.put(fqn, list.size());
            edgeDegree.put(fqn, (int) list.stream()
                    .map(reference -> reference.declaringType().id()).distinct().count());
        });
        List<Integer> sortedFanIn = fanIn.values().stream().sorted().toList();
        List<Integer> sortedDegree = edgeDegree.values().stream().sorted().toList();

        // Arity: how many DISTINCT in-tree types declare each external FQN as a supertype.
        Map<String, Set<String>> subtypes = new LinkedHashMap<>();
        for (ExternalTypeReferences.Reference reference : all) {
            if (reference.mints()
                    && ExternalTypeReferences.CHANNEL_DECLARATION.equals(reference.channel())) {
                subtypes.computeIfAbsent(reference.fullyQualifiedName(), key -> new LinkedHashSet<>())
                        .add(reference.declaringType().id());
            }
        }
        Map<String, Integer> arity = new TreeMap<>();
        arity.put("0", 0);
        arity.put("1", 0);
        arity.put(">=2", 0);
        for (String fqn : minting.keySet()) {
            int count = subtypes.getOrDefault(fqn, Set.of()).size();
            arity.merge(count == 0 ? "0" : count == 1 ? "1" : ">=2", 1, Integer::sum);
        }

        int upperCase = (int) all.stream()
                .filter(ExternalTypeReferences.Reference::upperCaseInitialRefusal).count();
        // The `bare-name-undecidable` bucket is the largest refusal, and a bucket that large deserves
        // to be looked inside rather than summarised. Most of it should be implicitly-imported
        // platform types (`String`, `Exception`) — which would be excluded as `java.*` even if they
        // WERE decidable — so the split says how much of the refusal is a real loss. Probing the
        // running JDK is exact and is measurement-only; production never does it.
        int javaLang = 0;
        int other = 0;
        for (ExternalTypeReferences.Reference reference : all) {
            if (!JavaExternalBoundaryFields.BARE_NAME_UNDECIDABLE.equals(reference.outcome())) {
                continue;
            }
            if (resolvesInJavaLang(ExternalTypeQualifier.normalise(reference.written()))) {
                javaLang++;
            } else {
                other++;
            }
        }
        List<FanIn> top = fanIn.entrySet().stream()
                .map(entry -> new FanIn(entry.getKey(), entry.getValue(), edgeDegree.get(entry.getKey())))
                .sorted(Comparator.comparingInt(FanIn::edgeDegree).reversed()
                        .thenComparing(Comparator.comparingInt(FanIn::references).reversed())
                        .thenComparing(FanIn::fqn))
                .limit(20)
                .toList();

        int typeArtifacts = (int) artifacts.stream()
                .filter(a -> JavaExternalBoundaryFields.PROJECT_TYPE_KINDS.contains(a.kind()))
                .count();

        return new Report(corpus, typeArtifacts, all.size(),
                byPosition, byChannel, byOutcome, upperCase, javaLang, other, shadowed, fanIn.size(),
                sortedFanIn.isEmpty() ? 0 : sortedFanIn.get(sortedFanIn.size() - 1),
                sortedFanIn.isEmpty() ? 0 : sortedFanIn.get(sortedFanIn.size() / 2),
                sortedDegree.isEmpty() ? 0 : sortedDegree.get(sortedDegree.size() - 1),
                sortedDegree.isEmpty() ? 0 : sortedDegree.get(sortedDegree.size() / 2),
                top, arity);
    }

    private static boolean resolvesInJavaLang(String simpleName) {
        if (simpleName.isEmpty() || simpleName.indexOf('.') >= 0) {
            return false;
        }
        try {
            Class.forName("java.lang." + simpleName, false,
                    ExternalBoundaryCensus.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError notThere) {
            return false;
        }
    }

    /** Render one report as a markdown section. */
    static String render(Report report) {
        StringBuilder out = new StringBuilder();
        out.append("### ").append(report.corpus()).append("\n\n");
        out.append("- type artifacts: ").append(report.typeArtifacts()).append('\n');
        out.append("- references: ").append(report.referencesTotal()).append('\n');
        out.append("- by channel: ").append(report.byChannel()).append('\n');
        out.append("- by position: ").append(report.byPosition()).append('\n');
        out.append("- by outcome: ").append(report.byOutcome()).append('\n');
        out.append("- FR-002c upper-case-initial refusals: ")
                .append(report.upperCaseInitialRefusals()).append('\n');
        out.append("- names minted then shadowed by an in-tree declaration: ")
                .append(report.shadowedByInTreeDeclaration()).append('\n');
        out.append("- bare-name-undecidable split: java.lang=")
                .append(report.undecidableResolvableAsJavaLang())
                .append(", other=").append(report.undecidableOther()).append('\n');
        out.append("- distinct external FQNs: ").append(report.distinctExternalFqns())
                .append(" (references: max ").append(report.maxFanIn())
                .append(", median ").append(report.medianFanIn())
                .append("; EDGE degree: max ").append(report.maxEdgeDegree())
                .append(", median ").append(report.medianEdgeDegree()).append(")\n");
        out.append("- subtype arity over those FQNs: ").append(report.arityBuckets()).append('\n');
        out.append("- top by edge degree:\n");
        for (FanIn entry : report.topFanIn()) {
            out.append("  - `").append(entry.fqn()).append("` — ").append(entry.edgeDegree())
                    .append(" edges from ").append(entry.references()).append(" references\n");
        }
        out.append('\n');
        return out.toString();
    }

    /** Sum the per-corpus maps into a total row, so the report's total is derived, never re-counted. */
    static Map<String, Integer> sum(List<Map<String, Integer>> maps) {
        Map<String, Integer> total = new TreeMap<>();
        for (Map<String, Integer> map : maps) {
            map.forEach((key, value) -> total.merge(key, value, Integer::sum));
        }
        return total;
    }

}
