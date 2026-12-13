package io.effective.retrieval.javaparse.constant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.body.TypeDeclaration;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import io.effective.retrieval.javaparse.constant.FoldResult.Outcome;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 517 plan Tests #2: the run-scoped constant table. */
class JavaConstantTableTest {

    @TempDir
    Path project;

    private void write(String path, String source) throws IOException {
        Path file = project.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
    }

    private ExtractionContext context(Map<String, List<String>> roots) {
        return new ExtractionContext(new ProjectProfile("t", project, List.of(), List.of(), Map.of(), List.of(),
                roots, "h"), null);
    }

    private static TypeDeclaration<?> type(String source) {
        return StaticJavaParser.parse(source).getType(0);
    }

    private static final String SITE_SOURCE = "package p; class Site {}";
    private static final String SITE = "src/main/java/p/Site.java";

    @Test
    void aNameFreeValueNeverBuildsTheTable() throws IOException {
        write(SITE, SITE_SOURCE);
        ExtractionContext context = context(Map.of());
        FoldResult result = JavaConstantTable.folder(project, context)
                .fold(StaticJavaParser.parseExpression("\"/a\" + \"/b\""), type(SITE_SOURCE), project.resolve(SITE));
        assertThat(result.text()).isEqualTo("/a/b");
        assertThat(JavaConstantTable.built(context)).isFalse();
        assertThat(context.projectInputDependenceRecorded()).isFalse();
    }

    @Test
    void theTableIsBuiltOncePerRunOnTheFirstNamedValue() throws IOException {
        write(SITE, SITE_SOURCE);
        write("src/main/java/p/Paths.java", "package p; class Paths { static final String A = \"/a\"; }");
        ExtractionContext context = context(Map.of());
        var folder = JavaConstantTable.folder(project, context);
        FoldResult first = folder.fold(StaticJavaParser.parseExpression("Paths.A"), type(SITE_SOURCE), project.resolve(SITE));
        assertThat(first.text()).isEqualTo("/a");
        assertThat(JavaConstantTable.built(context)).isTrue();
        JavaConstantTable table = JavaConstantTable.forRun(project, context);
        folder.fold(StaticJavaParser.parseExpression("Paths.A + \"/b\""), type(SITE_SOURCE), project.resolve(SITE));
        assertThat(JavaConstantTable.forRun(project, context)).isSameAs(table);
        assertThat(table.files()).isEqualTo(2);
        assertThat(first.crossFile()).isTrue();
        assertThat(context.projectInputDependenceRecorded()).isTrue();
    }

    @Test
    void theFileSetIsTheThreeProfileRootKinds() throws IOException {
        write("main/p/Site.java", SITE_SOURCE);
        write("tests/p/T.java", "package p; class T { static final String X = \"/t\"; }");
        write("gen/p/G.java", "package p; class G { static final String X = \"/g\"; }");
        write("other/p/O.java", "package p; class O { static final String X = \"/o\"; }");
        ExtractionContext context = context(Map.of(
                ProjectProfileRootKinds.JAVA_SOURCE.name(), List.of("main"),
                ProjectProfileRootKinds.JAVA_TEST.name(), List.of("tests"),
                ProjectProfileRootKinds.GENERATED_SOURCE.name(), List.of("gen")));
        var folder = JavaConstantTable.folder(project, context);
        Path site = project.resolve("main/p/Site.java");
        assertThat(folder.fold(StaticJavaParser.parseExpression("T.X"), type(SITE_SOURCE), site).text()).isEqualTo("/t");
        assertThat(folder.fold(StaticJavaParser.parseExpression("G.X"), type(SITE_SOURCE), site).text()).isEqualTo("/g");
        assertThat(folder.fold(StaticJavaParser.parseExpression("O.X"), type(SITE_SOURCE), site).outcome())
                .isEqualTo(Outcome.UNBOUND);
        assertThat(JavaConstantTable.forRun(project, context).files()).isEqualTo(3);
    }

    @Test
    void anUnchangedFileTheChangeSelectorRejectsIsStillAnInputButSecretSkipIsNot() throws IOException {
        write(SITE, SITE_SOURCE);
        write("src/main/java/p/Paths.java", "package p; class Paths { static final String A = \"/a\"; }");
        write("src/main/java/p/Secret.java", "package p; class Secret { static final String S = \"/s\"; }");
        ExtractionContext context = context(Map.of());
        context.setFileSelector(FileSelector.matchingExactly(Set.of(SITE)));  // an incremental run's change selector
        context.setPluginFileSelector(FileSelector.matchingExactly(Set.of(SITE)));
        context.setSecretSkip(path -> path.endsWith("Secret.java"));
        var folder = JavaConstantTable.folder(project, context);
        assertThat(folder.fold(StaticJavaParser.parseExpression("Paths.A"), type(SITE_SOURCE), project.resolve(SITE)).text())
                .isEqualTo("/a");
        assertThat(folder.fold(StaticJavaParser.parseExpression("Secret.S"), type(SITE_SOURCE), project.resolve(SITE))
                .outcome()).isEqualTo(Outcome.UNBOUND);
        assertThat(context.excludedFileCount()).as("reading inputs is not counted as a selection rejection").isZero();
    }

    @Test
    void aLibraryOnDemandImportCannotAlsoSupplyANameJavaLangOrTheProjectSuppliesOnce() throws IOException {
        String site = "package p; import jakarta.persistence.*; import static org.lib.Consts.*; import static p.Names.*;"
                + " class Site { static final String OWN = \"/own\"; }";
        write(SITE, site);
        write("src/main/java/p/Names.java", "package p; class Names { static final String ORDERS = \"orders\"; }");
        var folder = JavaConstantTable.folder(project, context(Map.of()));
        Path file = project.resolve(SITE);
        assertThat(folder.fold(StaticJavaParser.parseExpression("OWN"), type(site), file).text())
                .as("String is java.lang's: jakarta.persistence cannot also supply it in compiling source")
                .isEqualTo("/own");
        assertThat(folder.fold(StaticJavaParser.parseExpression("ORDERS"), type(site), file).text())
                .as("the one static on-demand import that supplies ORDERS").isEqualTo("orders");
        FoldResult library = folder.fold(StaticJavaParser.parseExpression("Missing.X"), type(site), file);
        assertThat(library.outcome()).as("Missing may be jakarta.persistence's").isEqualTo(Outcome.EXTERNAL);
        assertThat(library.crossFile()).as("final diff gate I4: a top-level type p.Missing added to an existing "
                + "file would shadow the on-demand import, so the miss is a dependence").isTrue();
    }

    @Test
    void aMissReachedOnlyThroughALibraryOnDemandImportIsADependenceThoughNoOtherFileWasRead() throws IOException {
        String site = "package p; import jakarta.persistence.*; class Site {}";
        write(SITE, site);
        var folder = JavaConstantTable.folder(project, context(Map.of()));

        FoldResult library = folder.fold(StaticJavaParser.parseExpression("Missing.X"), type(site), project.resolve(SITE));

        assertThat(library.outcome()).isEqualTo(Outcome.EXTERNAL);
        assertThat(library.consultedPaths()).as("nothing but the site was read").containsExactly(SITE);
        assertThat(library.crossFile()).as("a later top-level p.Missing would shadow jakarta.persistence.*").isTrue();
    }

    @Test
    void twoProjectOnDemandImportsSupplyingOneNameRefuseAsAmbiguous() throws IOException {
        String twoProject = "package p; import q.*; import r.*; class Site { static final String S = Dup.X; }";
        write(SITE, twoProject);
        Path file = project.resolve(SITE);
        write("src/main/java/q/Dup.java", "package q; public class Dup { public static final String X = \"q\"; }");
        write("src/main/java/r/Dup.java", "package r; public class Dup { public static final String X = \"r\"; }");
        FoldResult ambiguous = JavaConstantTable.folder(project, context(Map.of()))
                .fold(StaticJavaParser.parseExpression("Dup.X"), type(twoProject), file);
        assertThat(ambiguous.outcome()).as("two project candidates still refuse").isEqualTo(Outcome.AMBIGUOUS);
    }

    @Test
    void aDeclaringFileThatFailsToParseLeavesTheNameUnbound() throws IOException {
        write(SITE, SITE_SOURCE);
        write("src/main/java/p/Broken.java", "package p; class Broken { static final String B = \"/b\" ");
        ExtractionContext context = context(Map.of());
        FoldResult result = JavaConstantTable.folder(project, context)
                .fold(StaticJavaParser.parseExpression("Broken.B"), type(SITE_SOURCE), project.resolve(SITE));
        assertThat(result.outcome()).isEqualTo(Outcome.UNBOUND);
        assertThat(result.operand()).isEqualTo("Broken.B");
    }

    /**
     * Final diff gate I1: an explicitly imported qualifier whose declaring file does not parse refuses as
     * external, and fixing that file is a modify, so while the table is incomplete every refusal is a
     * dependence; a value that folds is unaffected.
     */
    @Test
    void whileAnInputDoesNotParseEveryRefusalIsADependence() throws IOException {
        String site = "package p; import q.Tables; class Site { static final String OWN = \"/own\"; }";
        write(SITE, site);
        write("src/main/java/q/Tables.java", "package q; public class Tables { public static final String U = \"u\" ");
        ExtractionContext context = context(Map.of());
        var folder = JavaConstantTable.folder(project, context);
        FoldResult own = folder.fold(StaticJavaParser.parseExpression("OWN"), type(site), project.resolve(SITE));
        assertThat(own.text()).isEqualTo("/own");
        assertThat(own.crossFile()).isFalse();
        assertThat(context.projectInputDependenceRecorded()).isFalse();
        FoldResult lost = folder.fold(StaticJavaParser.parseExpression("Tables.U"), type(site), project.resolve(SITE));
        assertThat(lost.outcome()).isEqualTo(Outcome.EXTERNAL);
        assertThat(lost.crossFile()).isTrue();
        assertThat(context.projectInputDependenceRecorded()).isTrue();
        assertThat(JavaConstantTable.forRun(project, context).incomplete()).isTrue();
        FoldResult call = folder.fold(StaticJavaParser.parseExpression("OWN.trim()"), type(site), project.resolve(SITE));
        assertThat(call.outcome()).isEqualTo(Outcome.UNSUPPORTED_FORM);
        assertThat(call.crossFile()).as("no missing declaration can change an unsupported form").isFalse();
    }

    @Test
    void aCompleteTableKeepsAnExplicitlyImportedLibraryRefusalLocal() throws IOException {
        String site = "package p; import org.lib.Tables; class Site {}";
        write(SITE, site);
        ExtractionContext context = context(Map.of());
        FoldResult result = JavaConstantTable.folder(project, context)
                .fold(StaticJavaParser.parseExpression("Tables.U"), type(site), project.resolve(SITE));
        assertThat(result.outcome()).isEqualTo(Outcome.EXTERNAL);
        assertThat(result.crossFile()).isFalse();
        assertThat(JavaConstantTable.forRun(project, context).incomplete()).isFalse();
    }

    /** Final diff gate I2: roots that cannot be walked leave one empty, incomplete table; nothing throws. */
    @Test
    void anUnwalkableRootLeavesOneIncompleteTableAndNoConsumerSeesAFailure() throws IOException {
        write(SITE, SITE_SOURCE);
        Path locked = Files.createDirectories(project.resolve("src/main/java/locked"));
        Files.writeString(locked.resolve("L.java"), "package locked; class L {}");
        try {
            assumeTrue(locked.toFile().setReadable(false, false) && !Files.isReadable(locked),
                    "the file system honours permissions");
            ExtractionContext context = context(Map.of());
            var folder = JavaConstantTable.folder(project, context);
            FoldResult first = folder.fold(StaticJavaParser.parseExpression("Paths.A"), type(SITE_SOURCE),
                    project.resolve(SITE));
            JavaConstantTable table = JavaConstantTable.forRun(project, context);
            FoldResult second = folder.fold(StaticJavaParser.parseExpression("Paths.B"), type(SITE_SOURCE),
                    project.resolve(SITE));
            assertThat(JavaConstantTable.forRun(project, context)).as("built once, not per site").isSameAs(table);
            assertThat(table.incomplete()).isTrue();
            assertThat(table.files()).isZero();
            assertThat(List.of(first, second)).allSatisfy(result -> {
                assertThat(result.folded()).isFalse();
                assertThat(result.crossFile()).isTrue();
            });
        } finally {
            locked.toFile().setReadable(true, false);
        }
    }
}
