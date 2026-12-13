package io.effective.retrieval.plugin.jaxrs;

import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.JavaParser;
import com.github.javaparser.ast.CompilationUnit;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Feature 350 (FR-001, FR-001a, FR-001b) — the corpus census.
 *
 * <p><b>It calls {@link JaxrsQualification} directly and restates no production rule.</b> Feature
 * 349's census re-implemented one — it scanned pom <em>text</em> with a {@code <module>} regex and
 * matched inside an XML comment — and reported four mispredictions in production code that was right
 * every time. A census that carries its own copy of a rule measures itself, not the system.
 *
 * <p>Three metrics are genuinely NOT derivable from the production model and get explicitly
 * census-only detectors, so the boundary is visible rather than blurred:
 * <ul>
 *   <li>{@link #customDesignatorDeclarations} / {@link #customDesignatorUsages} — deliberately
 *       outside minting per FR-013a. This is the figure that decision rests on, so a successor
 *       re-deciding it has the number rather than the argument.</li>
 *   <li>{@link #crossFileInheritanceCandidates} — roots that would gain a designator method if
 *       inheritance crossed a file boundary. It publishes the cost of the {@code PER_FILE_SAFE}
 *       bound instead of asserting the bound is free.</li>
 *   <li>Sub-resource locators come from {@link JaxrsQualification#qualify} itself
 *       ({@code locators()}), NOT from a census-local rule — production owns that definition.</li>
 * </ul>
 */
public final class JaxrsCensus {

    /** One corpus's measurements. */
    public record CorpusCensus(String corpus, int filesWalked, int filesParsed,
            int classRoots, int interfaceRoots, int designatorMethods, int predictedEndpoints,
            int predictedDistinctIds,
            int derivableTypePaths, int nonDerivableTypePaths,
            int derivableMethodPaths, int nonDerivableMethodPaths,
            int locators, int multiDesignatorMethods, int inheritanceConflicts,
            int applicationPathDeclarations, int nonDerivableApplicationPaths,
            int customDesignatorDeclarations, int customDesignatorUsages,
            int crossFileInheritanceCandidates,
            Map<String, Integer> pathValueShapes) {
    }

    private JaxrsCensus() {
    }

    public static CorpusCensus measure(String corpus, Path root) {
        JavaParser parser = new JavaParser(
                new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17));
        int walked = 0;
        int parsed = 0;
        int classRoots = 0;
        int interfaceRoots = 0;
        int designatorMethods = 0;
        int derivableTypePaths = 0;
        int nonDerivableTypePaths = 0;
        int derivableMethodPaths = 0;
        int nonDerivableMethodPaths = 0;
        int locators = 0;
        int predicted = 0;
        // SC-002 compares the census against MINTED artifacts, and an artifact id is
        // `jaxrs.endpoint:<FQN>#<signature>`. Two files declaring the same FQN therefore produce the
        // same id and the coordinator merges them, so the minted count is the number of DISTINCT
        // ids, not the number of designator methods. On CXF those differ by 68, across **35
        // duplicated ids** arising from **11** repeated root FQNs spread over **30** directories.
        // (13 root FQNs repeat in all, across 32 directories, but two of them declare NO
        // designator methods at all and so produce no duplicated id — 11/30 and 13/32 are the two self-consistent
        // pairings and must not be mixed.) It is not only the demo trees:
        // `demo.jaxrs.server.CustomerService` appears in 5 files, and 3 of the 13 repeat under
        // `systests/`. Two earlier versions of this comment were wrong here — first "35 sample
        // directories" (the id count wearing the wrong noun twice), then "13 FQNs across 30
        // directories" plus two invented facts about `BookStore`, which occurs in 2 files, neither
        // of them a systest. Publishing only the occurrence
        // count made a legitimate identity property look like 68 missing endpoints, and an earlier
        // version of corpus-results.md explained most of them with a mechanism that measurement
        // refuted (unreached source roots — production walks 7,606 of CXF's 7,635 files).
        java.util.Set<String> predictedIds = new java.util.LinkedHashSet<>();
        int multiDesignator = 0;
        int conflicts = 0;
        int appPaths = 0;
        int nonDerivableAppPaths = 0;
        int crossFileCandidates = 0;
        Map<String, Integer> shapes = new TreeMap<>();
        Map<String, String> customDesignators = new LinkedHashMap<>();
        List<CompilationUnit> units = new ArrayList<>();

        for (Path file : javaFiles(root)) {
            walked++;
            CompilationUnit unit;
            try {
                var result = parser.parse(file);
                if (!result.isSuccessful() || result.getResult().isEmpty()) {
                    continue;
                }
                unit = result.getResult().orElseThrow();
            } catch (IOException | RuntimeException ex) {
                continue;
            }
            parsed++;
            units.add(unit);
            customDesignators.putAll(JaxrsCensusDetectors.customDesignatorDeclarations(unit));
            appPaths += JaxrsCensusDetectors.applicationPathCount(unit);
            nonDerivableAppPaths += JaxrsCensusDetectors.nonDerivableApplicationPathCount(unit);

            JaxrsQualification.Qualified qualified = JaxrsQualification.qualify(unit);
            for (JaxrsRoot rootType : qualified.roots()) {
                if (rootType.declaration() == JaxrsRoot.Declaration.INTERFACE) {
                    interfaceRoots++;
                } else {
                    classRoots++;
                }
                if (rootType.pathValue().derivable()) {
                    derivableTypePaths++;
                } else {
                    nonDerivableTypePaths++;
                }
                shapes.merge(shapeOf(rootType.pathValue()), 1, Integer::sum);
                for (JaxrsDesignatorMethod method : rootType.methods()) {
                    designatorMethods++;
                    if (method.pathValue() == null) {
                        shapes.merge("absent", 1, Integer::sum);
                    } else if (method.pathValue().derivable()) {
                        derivableMethodPaths++;
                        shapes.merge(shapeOf(method.pathValue()), 1, Integer::sum);
                    } else {
                        nonDerivableMethodPaths++;
                        shapes.merge(shapeOf(method.pathValue()), 1, Integer::sum);
                    }
                }
            }
            // FR-001b: the predicted count comes from the PRODUCTION accessor, not from a local
            // re-derivation. It is accumulated here, inside the loop that already qualified this
            // unit, so it costs no second parse — an earlier version re-parsed the whole corpus to
            // call it, and the fix for that replaced the call with a local sum, which quietly made
            // the recorded sabotage of `predictedEndpointCount()` stop reproducing.
            predicted += qualified.predictedEndpointCount();
            for (JaxrsRoot rootType : qualified.roots()) {
                for (JaxrsDesignatorMethod method : rootType.methods()) {
                    predictedIds.add(rootType.declaringTypeFqn() + "#" + method.signature());
                }
            }
            locators += qualified.locators().size();
            multiDesignator += qualified.multiDesignatorMethods().size();
            conflicts += qualified.conflicts().size();
            crossFileCandidates += JaxrsCensusDetectors.crossFileInheritanceCandidates(unit);
        }
        int customUsages = JaxrsCensusDetectors.customDesignatorUsages(units, customDesignators.keySet());
        return new CorpusCensus(corpus, walked, parsed, classRoots, interfaceRoots, designatorMethods,
                predicted, predictedIds.size(), derivableTypePaths, nonDerivableTypePaths, derivableMethodPaths,
                nonDerivableMethodPaths, locators, multiDesignator, conflicts, appPaths,
                nonDerivableAppPaths, customDesignators.size(), customUsages, crossFileCandidates,
                shapes);
    }

    private static String shapeOf(JaxrsPathValue value) {
        if (value instanceof JaxrsPathValue.Literal literal) {
            return literal.templates().size() > 1 ? "literal-array" : "literal";
        }
        String written = ((JaxrsPathValue.NotDerivable) value).asWritten();
        if (written.contains("+")) {
            return written.contains("\"") ? "concat-mixed" : "concat-const-only";
        }
        return written.contains(".") ? "qualified-constant" : "bare-constant";
    }

    static List<Path> javaFiles(Path root) {
        // The census walks UNPRUNED (FR-001a permits a different traversal, never a different
        // qualification rule), so a file production's needle gate skips is still measured here and
        // SC-002a can report the difference per file.
        try (var stream = Files.walk(root)) {
            return stream.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.toString().contains("/target/"))
                    .filter(p -> !p.toString().contains("/build/"))
                    .filter(p -> !p.toString().contains("/.git/"))
                    .sorted()
                    .toList();
        } catch (IOException ex) {
            return List.of();
        }
    }
}
