package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 089 — the symbol-solver lane resolves each feature-117 headroom category to its IDEAL
 * declaring member, preserves the feature-064 redirect, and routes unsolved/external/ambiguous nodes
 * to honest diagnostics with NO link. Drives the real {@link JavaCallLinkExtractor} with the lane ON
 * over a generic synthetic fixture (neutral {@code com.example.ss} domain — NOT corpus-specific).
 */
class JavaSymbolSolverCallResolverTest {

    private List<Diagnostic> diagnostics;

    private List<Link> indexWithSolver(Path project) throws IOException {
        writeFixture(project);
        Map<String, List<String>> sourceRoots = Map.of("java", List.of("src/main/java"));
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of("target/**"),
                Map.of("java-source", Map.of("symbolSolver", true)), List.of(), sourceRoots, "gen");
        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extractWithDiagnostics(project, profile)
                .artifacts();
        LinkContext context = new LinkContext(profile, query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        List<Link> links = new JavaCallLinkExtractor().extract(context);
        this.diagnostics = context.diagnostics();
        return links;
    }

    private Link methodLink(List<Link> links, String sourceSuffix) {
        return links.stream()
                .filter(l -> "calls".equals(l.type()))
                .filter(l -> "method".equals(String.valueOf(l.fields().get("callKind"))))
                .filter(l -> l.sourceId().endsWith(sourceSuffix))
                .findFirst().orElseThrow(() -> new AssertionError("No method link from " + sourceSuffix
                        + " in " + links.stream().map(Link::targetId).toList()));
    }

    private boolean hasMethodLink(List<Link> links, String sourceSuffix) {
        return links.stream()
                .filter(l -> "calls".equals(l.type()))
                .filter(l -> "method".equals(String.valueOf(l.fields().get("callKind"))))
                .anyMatch(l -> l.sourceId().endsWith(sourceSuffix));
    }

    @Test
    void inheritedMethodResolvesToDeclaringSuperclass(@TempDir Path project) throws IOException {
        List<Link> links = indexWithSolver(project);
        Link link = methodLink(links, "InheritanceUser#inheritedCall()");
        assertThat(link.targetId()).isEqualTo("java.method:com.example.ss.BaseEntity#describe()");
        assertThat(link.fields()).containsEntry("resolutionStrategy", "symbol-solver");
        // CG3 (275, FR-005): Symbol-Solver-resolved calls edges stay INFERRED — the EXACT band is gated on the
        // `bytecode-confirmed` marker only; SS inclusion is DEFERRED to a future feature (behind CG4).
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.confidence()).isNotEqualTo(Confidence.EXACT);
    }

    @Test
    void genericBaseResolvesToBaseDeclarationWithTypeVariableSignature(@TempDir Path project) throws IOException {
        List<Link> links = indexWithSolver(project);
        Link link = methodLink(links, "GenericBaseUser#persist(Widget)");
        assertThat(link.targetId()).isEqualTo("java.method:com.example.ss.BaseRepository#save(T)");
    }

    @Test
    void sameArityOverloadPicksByParameterType(@TempDir Path project) throws IOException {
        List<Link> links = indexWithSolver(project);
        Link link = methodLink(links, "OverloadUser#sameArity()");
        assertThat(link.targetId()).isEqualTo("java.method:com.example.ss.Calculator#combine(String)");
    }

    @Test
    void diffArityOverloadResolvesByArity(@TempDir Path project) throws IOException {
        List<Link> links = indexWithSolver(project);
        Link link = methodLink(links, "OverloadUser#diffArity()");
        assertThat(link.targetId()).isEqualTo("java.method:com.example.ss.Calculator#add(int,int)");
    }

    @Test
    void staticImportResolvesToDeclaringType(@TempDir Path project) throws IOException {
        List<Link> links = indexWithSolver(project);
        Link link = methodLink(links, "StaticImportUser#viaStaticImport()");
        assertThat(link.targetId()).isEqualTo("java.method:com.example.ss.Util#helper()");
    }

    @Test
    void varReceiverResolvesViaInferredType(@TempDir Path project) throws IOException {
        List<Link> links = indexWithSolver(project);
        Link link = methodLink(links, "EngineUser#viaVar()");
        assertThat(link.targetId()).isEqualTo("java.method:com.example.ss.Battery#charge()");
    }

    @Test
    void singleImplementorInterfaceAttachesToInterfaceMethod(@TempDir Path project) throws IOException {
        // CG2 (Feature 274, FR-002/FR-004, US1 AC1): the replicated single-implementor redirect in the
        // symbol-solver lane is RETIRED. The receiver `greeter` is statically typed `Greeter` (the
        // interface), so the `calls` edge now attaches to the INTERFACE method (static target), NOT the
        // single implementor's overriding method. The `single-implementor-interface` resolutionStrategy
        // marker is gone — the lane reports the ordinary `symbol-solver` strategy.
        List<Link> links = indexWithSolver(project);
        Link link = methodLink(links, "InterfaceUser#singleImplCall()");
        assertThat(link.targetId()).isEqualTo("java.method:com.example.ss.Greeter#greet()");
        assertThat(link.fields()).containsEntry("resolutionStrategy", "symbol-solver");
    }

    @Test
    void multiImplementorInterfaceKeepsInterfaceMethod(@TempDir Path project) throws IOException {
        List<Link> links = indexWithSolver(project);
        Link link = methodLink(links, "InterfaceUser#multiImplCall()");
        assertThat(link.targetId()).isEqualTo("java.method:com.example.ss.Formatter#format(String)");
        assertThat(link.fields()).containsEntry("resolutionStrategy", "symbol-solver");
    }

    @Test
    void constructorResolves(@TempDir Path project) throws IOException {
        List<Link> links = indexWithSolver(project);
        Link link = links.stream()
                .filter(l -> "constructor".equals(String.valueOf(l.fields().get("callKind"))))
                .filter(l -> l.sourceId().endsWith("EngineUser#viaConstructor()"))
                .findFirst().orElseThrow();
        assertThat(link.targetId()).isEqualTo("java.constructor:com.example.ss.Engine#<init>()");
    }

    @Test
    void ambiguousSimpleNameEmitsNoLinkAndDiagnostic(@TempDir Path project) throws IOException {
        List<Link> links = indexWithSolver(project);
        assertThat(hasMethodLink(links, "AmbiguousUser#ambiguousCall(Thing)")).isFalse();
        assertThat(diagnostics.stream().map(Diagnostic::code))
                .contains("java.ambiguous_call_reference");
    }

    @Test
    void externalReceiverEmitsNoLinkAndExternalDiagnostic(@TempDir Path project) throws IOException {
        List<Link> links = indexWithSolver(project);
        assertThat(hasMethodLink(links, "StaticImportUser#viaExternalReceiver()")).isFalse();
        assertThat(diagnostics.stream().map(Diagnostic::code))
                .contains("java.external_dependency_target");
    }

    @Test
    void resolutionIsDeterministicAcrossTwoRuns(@TempDir Path a, @TempDir Path b) throws IOException {
        List<Link> first = indexWithSolver(a).stream().sorted((x, y) -> x.id().compareTo(y.id())).toList();
        List<Link> second = indexWithSolver(b).stream().sorted((x, y) -> x.id().compareTo(y.id())).toList();
        List<String> firstSig = first.stream().map(l -> l.sourceId() + "->" + l.targetId() + "@"
                + l.fields().get("resolutionStrategy")).toList();
        List<String> secondSig = second.stream().map(l -> l.sourceId() + "->" + l.targetId() + "@"
                + l.fields().get("resolutionStrategy")).toList();
        assertThat(secondSig).isEqualTo(firstSig);
    }

    // ---- generic synthetic fixture (neutral com.example.ss domain) -------------------------------

    private void writeFixture(Path project) throws IOException {
        String pkg = "com.example.ss";
        w(project, "Battery.java", "package " + pkg + ";\npublic class Battery { public int charge(){return 1;} }\n");
        w(project, "Engine.java", "package " + pkg + ";\npublic class Engine { public Engine(){} public void start(){} }\n");
        w(project, "BaseEntity.java", "package " + pkg + ";\npublic class BaseEntity { public String describe(){return \"e\";} }\n");
        w(project, "Widget.java", "package " + pkg + ";\npublic class Widget extends BaseEntity { public int size(){return 1;} }\n");
        w(project, "BaseRepository.java", "package " + pkg + ";\npublic class BaseRepository<T> { public void save(T entity){} }\n");
        w(project, "WidgetRepository.java", "package " + pkg + ";\npublic class WidgetRepository extends BaseRepository<Widget> {}\n");
        w(project, "Calculator.java", "package " + pkg + ";\npublic class Calculator {\n"
                + " public int add(int a){return a;}\n public int add(int a,int b){return a+b;}\n"
                + " public int add(int a,int b,int c){return a+b+c;}\n"
                + " public String combine(int v){return Integer.toString(v);}\n"
                + " public String combine(String v){return v;}\n}\n");
        w(project, "Util.java", "package " + pkg + ";\npublic final class Util { private Util(){} public static String helper(){return \"h\";} }\n");
        w(project, "Greeter.java", "package " + pkg + ";\npublic interface Greeter { String greet(); }\n");
        w(project, "EnglishGreeter.java", "package " + pkg + ";\npublic class EnglishGreeter implements Greeter { public String greet(){return \"hi\";} }\n");
        w(project, "Formatter.java", "package " + pkg + ";\npublic interface Formatter { String format(String s); }\n");
        w(project, "UpperFormatter.java", "package " + pkg + ";\npublic class UpperFormatter implements Formatter { public String format(String s){return s.toUpperCase();} }\n");
        w(project, "LowerFormatter.java", "package " + pkg + ";\npublic class LowerFormatter implements Formatter { public String format(String s){return s.toLowerCase();} }\n");
        w(project, "a/Thing.java", "package " + pkg + ".a;\npublic class Thing { public void act(){} }\n");
        w(project, "b/Thing.java", "package " + pkg + ".b;\npublic class Thing { public void act(){} }\n");
        w(project, "EngineUser.java", "package " + pkg + ";\npublic class EngineUser {\n"
                + " private final Battery battery = new Battery();\n"
                + " public int viaField(){ return battery.charge(); }\n"
                + " public int viaParameter(Battery b){ return b.charge(); }\n"
                + " public int viaLocal(){ Battery local = new Battery(); return local.charge(); }\n"
                + " public int viaVar(){ var inferred = new Battery(); return inferred.charge(); }\n"
                + " public Engine viaConstructor(){ return new Engine(); }\n}\n");
        w(project, "InheritanceUser.java", "package " + pkg + ";\npublic class InheritanceUser {\n"
                + " private final Widget widget = new Widget();\n"
                + " public String inheritedCall(){ return widget.describe(); }\n}\n");
        w(project, "GenericBaseUser.java", "package " + pkg + ";\npublic class GenericBaseUser {\n"
                + " private final WidgetRepository repository = new WidgetRepository();\n"
                + " public void persist(Widget widget){ repository.save(widget); }\n}\n");
        w(project, "OverloadUser.java", "package " + pkg + ";\npublic class OverloadUser {\n"
                + " private final Calculator calculator = new Calculator();\n"
                + " public int diffArity(){ return calculator.add(1,2); }\n"
                + " public String sameArity(){ return calculator.combine(\"x\"); }\n}\n");
        w(project, "StaticImportUser.java", "package " + pkg + ";\n"
                + "import static " + pkg + ".Util.helper;\n"
                + "import java.time.LocalDate;\nimport java.util.ArrayList;\nimport java.util.List;\n"
                + "public class StaticImportUser {\n"
                + " public String viaStaticImport(){ return helper(); }\n"
                + " public int viaExternalReceiver(){ List<String> items = new ArrayList<>(); items.add(\"a\");"
                + " LocalDate today = LocalDate.now(); today.getDayOfMonth(); return items.size(); }\n}\n");
        w(project, "InterfaceUser.java", "package " + pkg + ";\npublic class InterfaceUser {\n"
                + " private final Greeter greeter = new EnglishGreeter();\n"
                + " private final Formatter formatter = new UpperFormatter();\n"
                + " public String singleImplCall(){ return greeter.greet(); }\n"
                + " public String multiImplCall(){ return formatter.format(\"x\"); }\n}\n");
        w(project, "AmbiguousUser.java", "package " + pkg + ";\nimport " + pkg + ".a.Thing;\n"
                + "public class AmbiguousUser { public void ambiguousCall(Thing thing){ thing.act(); } }\n");
    }

    private void w(Path project, String relative, String source) throws IOException {
        Path file = project.resolve("src/main/java/com/example/ss").resolve(relative);
        java.nio.file.Files.createDirectories(file.getParent());
        java.nio.file.Files.writeString(file, source);
    }
}
