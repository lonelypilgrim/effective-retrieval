package io.effective.retrieval.plugin.mybatis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Position;
import com.github.javaparser.Range;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.observer.AstObserverAdapter;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.javaparse.ParseService;
import io.effective.retrieval.javaparse.constant.JavaConstantEvaluator;
import io.effective.retrieval.javaparse.constant.JavaSourceBindings;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 486 (TQ-008, MyBatis clause): MyBatis constant evaluation reads trees from the parse
 * service, which are now compacted, and its snapshot clones initializers and sets ranges on the copies.
 * On a compacted tree the values and origins must equal those from a fresh, uncompacted parse, the
 * copies must be ordinary (growable) trees, and the original must be left untouched.
 *
 * <p>The test first proves its input really is compacted, through public API only: a compacted leaf
 * refuses an observer (its shared observer list refuses growth before anything is written), while the
 * same call on the fresh parse succeeds (plan gate r1).
 */
class MyBatisSnapshotOnCompactedTreeTest {

    private static final String SOURCE = """
            package p;
            interface Sql {
                String TABLE = "users";
                String SELECT = "select * from " + TABLE + " where id = #{id}";
                boolean CACHED = true;
            }
            """;

    @Test
    void constantsOnACompactedTreeEqualThoseOnAFreshParse(@TempDir Path project) throws Exception {
        Path file = project.resolve("src/main/java/p/Sql.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, SOURCE);
        var profile = new ProjectProfile("p486", project, List.of(), List.of(), Map.of(), List.of(),
                Map.of("java.source", List.of("src/main/java")), "fixture");
        var context = new ExtractionContext(profile, ignored -> null);
        ParseService service = ParseService.forRun(context.parseRunState(), profile, Optional.empty(),
                Runtime.version().feature(), profile.profileHash());
        CompilationUnit cached = service.parse(file).compilationUnit().orElseThrow();
        CompilationUnit fresh = new JavaParser(new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)).parse(file).getResult().orElseThrow();

        StringLiteralExpr cachedLeaf = cached.findFirst(StringLiteralExpr.class).orElseThrow();
        assertThatThrownBy(() -> cachedLeaf.register(new AstObserverAdapter() { }))
                .as("the parse service's tree is compacted").isInstanceOf(UnsupportedOperationException.class);
        fresh.findFirst(StringLiteralExpr.class).orElseThrow().register(new AstObserverAdapter() { });
        List<Range> rangesBefore = cached.findAll(Expression.class).stream().map(e -> e.getRange().orElseThrow()).toList();

        Evaluation onCached = evaluate(cached, "src/main/java/p/Sql.java");
        Evaluation onFresh = evaluate(fresh, "src/main/java/p/Sql.java");

        assertThat(onCached.select()).isNotNull();
        assertThat(onCached.select().value()).isEqualTo("select * from users where id = #{id}");
        assertThat(onCached.select()).isEqualTo(onFresh.select());
        assertThat(onCached.cachedFlag()).isTrue().isEqualTo(onFresh.cachedFlag());
        assertThat(onCached.inputPaths()).isEqualTo(onFresh.inputPaths());

        Expression copy = onCached.selectInitializer();
        assertThat(copy.findAncestor(CompilationUnit.class)).as("the copy is detached from the cached unit").isEmpty();
        Node copyLeaf = copy.findFirst(StringLiteralExpr.class).orElseThrow();
        copyLeaf.register(new AstObserverAdapter() { });
        copyLeaf.setRange(new Range(new Position(99, 1), new Position(99, 2)));
        assertThat(cached.findAll(Expression.class).stream().map(e -> e.getRange().orElseThrow()).toList())
                .as("setting a range on the copy leaves the cached tree's ranges unchanged")
                .isEqualTo(rangesBefore);
    }

    private record Evaluation(JavaConstantEvaluator.Text select, Boolean cachedFlag, List<String> inputPaths,
            Expression selectInitializer) {
    }

    private static Evaluation evaluate(CompilationUnit unit, String path) {
        var bindings = new JavaSourceBindings(Set.of(), Set.of());
        bindings.add(unit, path);
        var owner = bindings.owner("p.Sql", path);
        var constants = new JavaConstantEvaluator(bindings);
        var select = constants.text(new NameExpr("SELECT"), owner, Set.of());
        var flag = constants.bool(new NameExpr("CACHED"), owner, Set.of());
        var field = bindings.field(owner, "SELECT", Set.of());
        return new Evaluation(select, flag, constants.inputPaths(path), field.declaration().initializer());
    }
}
