package io.effective.retrieval.coverage;

import io.effective.retrieval.coverage.ClassCoverageFloorRule.ReactorModule;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the reactor's module list as the membership check needs to see it: for each module, its
 * artifactId, whether it has main sources, and whether it opts out of JaCoCo.
 *
 * <p>Separate from the reactor test so it can be tested against synthetic POMs. It cannot be
 * exercised through the real reactor, because the real reactor is exactly one shape — and the bug
 * this class was extracted to fix only appears in a shape the real reactor does not currently have.
 */
final class ReactorModules {

    private static final Pattern MODULE = Pattern.compile("<module>(.*?)</module>", Pattern.DOTALL);
    private static final Pattern PARENT_BLOCK = Pattern.compile("<parent>.*?</parent>", Pattern.DOTALL);
    private static final Pattern ARTIFACT_ID = Pattern.compile("<artifactId>(.*?)</artifactId>", Pattern.DOTALL);

    private static final Pattern COMMENT = Pattern.compile("<!--.*?-->", Pattern.DOTALL);

    /** Everything that can legally contain an {@code <artifactId>} belonging to somebody else. */
    private static final List<Pattern> FOREIGN_ARTIFACT_ID_BLOCKS = List.of(
            COMMENT,
            Pattern.compile("<dependencyManagement>.*?</dependencyManagement>", Pattern.DOTALL),
            Pattern.compile("<dependencies>.*?</dependencies>", Pattern.DOTALL),
            Pattern.compile("<build>.*?</build>", Pattern.DOTALL),
            Pattern.compile("<reporting>.*?</reporting>", Pattern.DOTALL),
            Pattern.compile("<profiles>.*?</profiles>", Pattern.DOTALL));
    /** Tolerant of whitespace: `<jacoco.skip> true </jacoco.skip>` opts out just as effectively. */
    private static final Pattern JACOCO_SKIP =
            Pattern.compile("<jacoco\\.skip>\\s*true\\s*</jacoco\\.skip>", Pattern.CASE_INSENSITIVE);

    private ReactorModules() {}

    /** Reads every module declared by the root POM at {@code rootPom}. */
    static List<ReactorModule> of(Path rootPom) {
        Path root = rootPom.toAbsolutePath().getParent();
        // The ROOT pom too, for consistency with the module reads below. A commented-out
        // <module> entry errs fail-closed here (a phantom module the aggregate cannot
        // contain), but "stripped in one reader, raw in its neighbour" is exactly how the
        // five earlier instances of this defect survived.
        Matcher modules = MODULE.matcher(
                COMMENT.matcher(readFile(rootPom.toAbsolutePath())).replaceAll(""));
        List<ReactorModule> found = new ArrayList<>();
        while (modules.find()) {
            String directory = modules.group(1).trim();
            Path moduleDirectory = root.resolve(directory);
            Path modulePom = moduleDirectory.resolve("pom.xml");
            if (!Files.exists(modulePom)) {
                throw new IllegalStateException(
                        ClassCoverageFloorRule.CANNOT_MEASURE + ": the root POM declares <module>"
                                + directory + "</module> but " + modulePom + " does not exist. The "
                                + "reactor cannot be enumerated, so membership cannot be checked.");
            }
            // Comments stripped for both reads of the module POM. Round 2 stripped them for the artifactId
            // and left the jacoco.skip predicate reading raw text, so a commented-out
            // `<!-- <jacoco.skip>true</jacoco.skip> -->` — the natural way to RE-ENABLE coverage on
            // a module — read as an active opt-out, dropped the module from the gated set, and left
            // its classes ungated behind a green build. Third instance of the same silent-drop
            // family, and the most likely of the three.
            String moduleXml = COMMENT.matcher(readFile(modulePom)).replaceAll("");
            found.add(new ReactorModule(
                    ownArtifactId(moduleXml, modulePom),
                    Files.isDirectory(moduleDirectory.resolve("src/main/java")),
                    JACOCO_SKIP.matcher(moduleXml).find()));
        }
        return found;
    }

    /**
     * The module's <b>own</b> artifactId — the first one outside any {@code <parent>} block.
     *
     * <p>The first version took the *second* {@code <artifactId>} in the file, on the reasoning that
     * the first belongs to {@code <parent>}. That works for every module in this reactor and fails
     * silently for a module with no parent block: there is no second match, so the module was
     * skipped entirely, its absence from the aggregate was never checked, and a whole ungated module
     * could have sat behind a green build. Removing the parent block first is correct for both
     * shapes, and a missing artifactId is now an error rather than a quiet omission.
     */
    private static String ownArtifactId(String modulePom, Path source) {
        // Strip comments and every block that can legally carry a foreign <artifactId>. Maven's
        // model is order-insensitive, so a POM listing <dependencies> before its own <artifactId>
        // would otherwise be named after its first dependency — and if that dependency is itself a
        // reactor module, the misread name IS in the aggregate's groups, so the real module is
        // silently never membership-checked. No POM in this reactor has that shape today; the
        // round-2 review found it as a latent repeat of the very defect this class was extracted to
        // fix, which is reason enough to close it rather than rely on convention.
        String withoutForeignIds = modulePom;
        for (Pattern block : FOREIGN_ARTIFACT_ID_BLOCKS) {
            withoutForeignIds = block.matcher(withoutForeignIds).replaceAll("");
        }
        Matcher artifactId = ARTIFACT_ID.matcher(PARENT_BLOCK.matcher(withoutForeignIds).replaceAll(""));
        if (!artifactId.find()) {
            throw new IllegalStateException(
                    ClassCoverageFloorRule.CANNOT_MEASURE + ": no <artifactId> outside <parent> in "
                            + source + ". A module the guard cannot name is a module it cannot check.");
        }
        return artifactId.group(1).trim();
    }

    private static String readFile(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
