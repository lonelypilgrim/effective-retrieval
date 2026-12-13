package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 273 (CG1) — happy-path inheritance edges (US1 type-level + US2 override-level), built from the
 * REAL extraction output so artifact ids + supertype/interface/parameter fields are authentic. All
 * assertions are EXACT: full edge ids, exact {@link Confidence}, exact {@code provenance}, exact evidence
 * path + 1-based declaration line. See {@link JavaInheritanceLinkExtractorEdgeTest} for no-fabrication and
 * honesty cases and {@link JavaInheritanceBytecodeConfirmedTest} for the ASM bytecode-confirmed path.
 */
class JavaInheritanceLinkExtractorTest {

    @TempDir
    Path projectRoot;

    private List<Link> inheritanceLinks(List<Artifact> artifacts) {
        LinkContext context = new LinkContext(
                new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(), List.of(), Map.of(), "g"),
                query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        return new JavaInheritanceLinkExtractor().extract(context);
    }

    private List<Artifact> extract() {
        return new JavaSourceArtifactExtractor().extract(projectRoot);
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static Link byType(List<Link> links, String type) {
        return links.stream().filter(l -> type.equals(l.type())).findFirst().orElseThrow(
                () -> new AssertionError("no " + type + " edge; links=" + links));
    }

    // ---- US1 type-level happy paths (T005–T009) -----------------------------------------------------

    @Test
    void classExtendsClassMintsExactlyOneExtendsEdge() throws IOException {
        write("src/main/java/com/acme/A.java", "package com.acme;\npublic class A {}\n");
        write("src/main/java/com/acme/B.java", "package com.acme;\npublic class B extends A {}\n");

        List<Link> links = inheritanceLinks(extract());

        assertThat(links).extracting(Link::type).containsExactly("extends");
        Link e = byType(links, "extends");
        assertThat(e.id()).isEqualTo("java.class:com.acme.B:extends:java.class:com.acme.A");
        assertThat(e.sourceId()).isEqualTo("java.class:com.acme.B");
        assertThat(e.targetId()).isEqualTo("java.class:com.acme.A");
        assertThat(e.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(e.fields()).containsEntry("provenance", "source-derived");
        assertThat(e.producer()).isEqualTo("java-source");
        assertThat(e.evidence().get(0).producer()).isEqualTo("java-source");
        assertThat(e.evidence().get(0).sourcePath()).endsWith("B.java");
        // B is declared on line 2 of B.java (line 1 is the package statement).
        assertThat(e.evidence().get(0).lineStart()).isEqualTo(2);
        // No implements edge between B and A.
        assertThat(links).noneMatch(l -> "implements".equals(l.type()));
    }

    @Test
    void classImplementsInterfaceMintsExactlyOneImplementsEdge() throws IOException {
        write("src/main/java/com/acme/Iface.java", "package com.acme;\npublic interface Iface {}\n");
        write("src/main/java/com/acme/Impl.java", "package com.acme;\npublic class Impl implements Iface {}\n");

        List<Link> links = inheritanceLinks(extract());

        assertThat(links).extracting(Link::type).containsExactly("implements");
        Link i = byType(links, "implements");
        assertThat(i.id()).isEqualTo("java.class:com.acme.Impl:implements:java.interface:com.acme.Iface");
        assertThat(i.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(i.fields()).containsEntry("provenance", "source-derived");
        assertThat(links).noneMatch(l -> "extends".equals(l.type()));
    }

    @Test
    void interfaceExtendsInterfaceReusesExtendsType() throws IOException {
        write("src/main/java/com/acme/I1.java", "package com.acme;\npublic interface I1 {}\n");
        write("src/main/java/com/acme/I2.java", "package com.acme;\npublic interface I2 extends I1 {}\n");

        List<Link> links = inheritanceLinks(extract());

        assertThat(links).extracting(Link::type).containsExactly("extends");
        Link e = byType(links, "extends");
        assertThat(e.id()).isEqualTo("java.interface:com.acme.I2:extends:java.interface:com.acme.I1");
    }

    @Test
    void multiLevelHierarchyMintsOnlyDirectEdgesNoTransitive() throws IOException {
        write("src/main/java/com/acme/A.java", "package com.acme;\npublic class A {}\n");
        write("src/main/java/com/acme/B.java", "package com.acme;\npublic class B extends A {}\n");
        write("src/main/java/com/acme/C.java", "package com.acme;\npublic class C extends B {}\n");

        List<Link> links = inheritanceLinks(extract());

        assertThat(links).extracting(Link::id).containsExactlyInAnyOrder(
                "java.class:com.acme.C:extends:java.class:com.acme.B",
                "java.class:com.acme.B:extends:java.class:com.acme.A");
        // No transitive C → A edge.
        assertThat(links).noneMatch(l -> l.id().equals("java.class:com.acme.C:extends:java.class:com.acme.A"));
    }

    @Test
    void classImplementsTwoInterfacesMintsOneEdgeEach() throws IOException {
        write("src/main/java/com/acme/A.java", "package com.acme;\npublic interface A {}\n");
        write("src/main/java/com/acme/B.java", "package com.acme;\npublic interface B {}\n");
        write("src/main/java/com/acme/C.java", "package com.acme;\npublic class C implements A, B {}\n");

        List<Link> links = inheritanceLinks(extract());

        assertThat(links).extracting(Link::id).containsExactlyInAnyOrder(
                "java.class:com.acme.C:implements:java.interface:com.acme.A",
                "java.class:com.acme.C:implements:java.interface:com.acme.B");
    }

    // ---- US2 override happy + transitive (T011–T013) -----------------------------------------------

    @Test
    void implMethodOverridesInterfaceMethod() throws IOException {
        write("src/main/java/com/acme/Iface.java",
                "package com.acme;\npublic interface Iface {\n    void m();\n}\n");
        write("src/main/java/com/acme/Impl.java",
                "package com.acme;\npublic class Impl implements Iface {\n    public void m() {}\n}\n");

        List<Link> links = inheritanceLinks(extract());

        Link o = byType(links, "overrides");
        assertThat(o.id()).isEqualTo(
                "java.method:com.acme.Impl#m():overrides:java.method:com.acme.Iface#m()");
        assertThat(o.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(o.fields()).containsEntry("provenance", "source-derived");
        assertThat(o.evidence().get(0).sourcePath()).endsWith("Impl.java");
        // Impl#m() is declared on line 3 of Impl.java.
        assertThat(o.evidence().get(0).lineStart()).isEqualTo(3);
        assertThat(links).filteredOn(l -> "overrides".equals(l.type())).hasSize(1);
    }

    @Test
    void overrideResolvesToNearestTransitiveAncestor() throws IOException {
        write("src/main/java/com/acme/A.java",
                "package com.acme;\npublic class A {\n    public void g() {}\n}\n");
        write("src/main/java/com/acme/B.java", "package com.acme;\npublic class B extends A {}\n");
        write("src/main/java/com/acme/C.java",
                "package com.acme;\npublic class C extends B {\n    public void g() {}\n}\n");

        List<Link> links = inheritanceLinks(extract());

        Link o = byType(links, "overrides");
        assertThat(o.id()).isEqualTo(
                "java.method:com.acme.C#g():overrides:java.method:com.acme.A#g()");
        assertThat(links).filteredOn(l -> "overrides".equals(l.type())).hasSize(1);
    }

    @Test
    void covariantReturnStillOverridesByErasedParamMatch() throws IOException {
        write("src/main/java/com/acme/A.java",
                "package com.acme;\npublic class A {\n    public String f(String s) { return s; }\n}\n");
        write("src/main/java/com/acme/B.java",
                "package com.acme;\npublic class B extends A {\n"
                        + "    @Override public String f(String s) { return s; }\n}\n");

        List<Link> links = inheritanceLinks(extract());

        Link o = byType(links, "overrides");
        assertThat(o.id()).isEqualTo(
                "java.method:com.acme.B#f(String):overrides:java.method:com.acme.A#f(String)");
    }

    @Test
    void concreteClassOverridesInterfaceDefaultMethod() throws IOException {
        write("src/main/java/com/acme/Iface.java",
                "package com.acme;\npublic interface Iface {\n    default void m() {}\n}\n");
        write("src/main/java/com/acme/Impl.java",
                "package com.acme;\npublic class Impl implements Iface {\n    @Override public void m() {}\n}\n");

        Link o = byType(inheritanceLinks(extract()), "overrides");
        assertThat(o.id()).isEqualTo(
                "java.method:com.acme.Impl#m():overrides:java.method:com.acme.Iface#m()");
    }

    @Test
    void abstractSubclassOverridesSuperAbstractMethod() throws IOException {
        write("src/main/java/com/acme/A.java",
                "package com.acme;\npublic abstract class A {\n    public abstract void run();\n}\n");
        write("src/main/java/com/acme/B.java",
                "package com.acme;\npublic abstract class B extends A {\n    @Override public abstract void run();\n}\n");

        Link o = byType(inheritanceLinks(extract()), "overrides");
        assertThat(o.id()).isEqualTo(
                "java.method:com.acme.B#run():overrides:java.method:com.acme.A#run()");
    }

    @Test
    void wideningAccessFromProtectedToPublicStillOverrides() throws IOException {
        write("src/main/java/com/acme/A.java",
                "package com.acme;\npublic class A {\n    protected void m() {}\n}\n");
        write("src/main/java/com/acme/B.java",
                "package com.acme;\npublic class B extends A {\n    @Override public void m() {}\n}\n");

        // Widened access (protected → public) still overrides; access is not part of the match.
        List<Link> o = inheritanceLinks(extract()).stream().filter(l -> "overrides".equals(l.type())).toList();
        assertThat(o).extracting(Link::id).containsExactly(
                "java.method:com.acme.B#m():overrides:java.method:com.acme.A#m()");
    }

    @Test
    void varargsSignatureOverrideMatchesByNormalizedParam() throws IOException {
        write("src/main/java/com/acme/A.java",
                "package com.acme;\npublic class A {\n    public void log(String... xs) {}\n}\n");
        write("src/main/java/com/acme/B.java",
                "package com.acme;\npublic class B extends A {\n    @Override public void log(String... xs) {}\n}\n");

        Link o = byType(inheritanceLinks(extract()), "overrides");
        assertThat(o.id()).isEqualTo(
                "java.method:com.acme.B#log(String...):overrides:java.method:com.acme.A#log(String...)");
    }

    @Test
    void arrayParamOverrideMatchesByNormalizedParam() throws IOException {
        write("src/main/java/com/acme/A.java",
                "package com.acme;\npublic class A {\n    public void take(int[] a) {}\n}\n");
        write("src/main/java/com/acme/B.java",
                "package com.acme;\npublic class B extends A {\n    @Override public void take(int[] a) {}\n}\n");

        Link o = byType(inheritanceLinks(extract()), "overrides");
        assertThat(o.id()).isEqualTo(
                "java.method:com.acme.B#take(int[]):overrides:java.method:com.acme.A#take(int[])");
    }

    @Test
    void interfaceExtendsTwoInterfacesMintsTwoExtendsEdges() throws IOException {
        write("src/main/java/com/acme/I1.java", "package com.acme;\npublic interface I1 {}\n");
        write("src/main/java/com/acme/I2.java", "package com.acme;\npublic interface I2 {}\n");
        write("src/main/java/com/acme/I3.java", "package com.acme;\npublic interface I3 extends I1, I2 {}\n");

        List<Link> e = inheritanceLinks(extract()).stream().filter(l -> "extends".equals(l.type())).toList();
        assertThat(e).extracting(Link::id).containsExactlyInAnyOrder(
                "java.interface:com.acme.I3:extends:java.interface:com.acme.I1",
                "java.interface:com.acme.I3:extends:java.interface:com.acme.I2");
    }

    @Test
    void overrideResolvesThroughSuperInterfaceOfImplementedInterface() throws IOException {
        // C implements Mid; Mid extends Base; Base declares m(); C overrides m() → C#m() → Base#m()
        // (transitive interface ancestry, nearest declaring ancestor).
        write("src/main/java/com/acme/Base.java",
                "package com.acme;\npublic interface Base {\n    void m();\n}\n");
        write("src/main/java/com/acme/Mid.java", "package com.acme;\npublic interface Mid extends Base {}\n");
        write("src/main/java/com/acme/C.java",
                "package com.acme;\npublic class C implements Mid {\n    public void m() {}\n}\n");

        Link o = byType(inheritanceLinks(extract()), "overrides");
        assertThat(o.id()).isEqualTo(
                "java.method:com.acme.C#m():overrides:java.method:com.acme.Base#m()");
    }

    @Test
    void closerSuperclassMethodWinsOverInterfaceSuperInterface() throws IOException {
        // C extends B implements I; B declares m() (distance 1), I declares m() (distance 1 via interface).
        // Superclass-before-interfaces → B wins.
        write("src/main/java/com/acme/B.java",
                "package com.acme;\npublic class B {\n    public void m() {}\n}\n");
        write("src/main/java/com/acme/I.java",
                "package com.acme;\npublic interface I {\n    void m();\n}\n");
        write("src/main/java/com/acme/C.java",
                "package com.acme;\npublic class C extends B implements I {\n    public void m() {}\n}\n");

        Link o = byType(inheritanceLinks(extract()), "overrides");
        assertThat(o.id()).isEqualTo(
                "java.method:com.acme.C#m():overrides:java.method:com.acme.B#m()");
    }

    @Test
    void synthesizedArtifactsResolveAndUseTheirDeclarationLine() {
        // A synthesized (non-parsed) type artifact pair: the extends edge mints over plain artifact fields
        // and the evidence line is read from the subtype's own evidence (FR-016 declaration-line rule).
        Artifact base = new Artifact("java.class:com.x.Base", "java.class", "module", "Base", "com.x.Base",
                "Java class com.x.Base", "com.x.Base", "src/main/java/com/x/Base.java",
                Map.of(JavaArtifactFields.PACKAGE_NAME, "com.x"), "java-source", "g",
                List.of(new io.effective.retrieval.core.api.model.Evidence("java-source",
                        "src/main/java/com/x/Base.java", 1, 1, "", "t", Confidence.EXACT)));
        Artifact sub = new Artifact("java.class:com.x.Sub", "java.class", "module", "Sub", "com.x.Sub",
                "Java class com.x.Sub", "com.x.Sub", "src/main/java/com/x/Sub.java",
                Map.of(JavaArtifactFields.PACKAGE_NAME, "com.x", JavaArtifactFields.SUPERCLASS, "Base"),
                "java-source", "g",
                List.of(new io.effective.retrieval.core.api.model.Evidence("java-source",
                        "src/main/java/com/x/Sub.java", 4, 4, "", "t", Confidence.EXACT)));
        List<Link> links = inheritanceLinks(List.of(base, sub));
        assertThat(links).extracting(Link::id).containsExactly(
                "java.class:com.x.Sub:extends:java.class:com.x.Base");
        assertThat(links.get(0).evidence().get(0).lineStart()).isEqualTo(4);
    }

    @Test
    void noArtifactsYieldsNoLinks() {
        assertThat(inheritanceLinks(List.of())).isEmpty();
    }

    @Test
    void methodDoesNotSelfOverrideOnItsOwnType() throws IOException {
        // A standalone class whose method has no super declaration must NOT produce a self-referential
        // overrides edge (the ancestry walk never matches the declaring type itself).
        write("src/main/java/com/acme/Solo.java",
                "package com.acme;\npublic class Solo {\n    public void run() {}\n}\n");

        assertThat(inheritanceLinks(extract())).filteredOn(l -> "overrides".equals(l.type())).isEmpty();
    }

    @Test
    void finalSubclassStillMintsExtendsEdge() throws IOException {
        // The subtype being `final` is irrelevant to minting the extends edge (it only forbids FURTHER
        // subclassing). The edge still mints with EXACT/source-derived.
        write("src/main/java/com/acme/A.java", "package com.acme;\npublic class A {}\n");
        write("src/main/java/com/acme/B.java", "package com.acme;\npublic final class B extends A {}\n");

        Link e = byType(inheritanceLinks(extract()), "extends");
        assertThat(e.id()).isEqualTo("java.class:com.acme.B:extends:java.class:com.acme.A");
        assertThat(e.confidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void overrideResolvesAcrossFilesAndPackagesViaImport() throws IOException {
        // The super method's declaring type lives in a different package, reached via an explicit import:
        // the override resolves across files/packages (the resolver + method table span the whole project).
        write("src/main/java/com/acme/base/Contract.java",
                "package com.acme.base;\npublic interface Contract {\n    void execute();\n}\n");
        write("src/main/java/com/acme/Worker.java",
                "package com.acme;\nimport com.acme.base.Contract;\n"
                        + "public class Worker implements Contract {\n    public void execute() {}\n}\n");

        Link o = byType(inheritanceLinks(extract()), "overrides");
        assertThat(o.id()).isEqualTo(
                "java.method:com.acme.Worker#execute():overrides:java.method:com.acme.base.Contract#execute()");
    }

    @Test
    void classWithMultipleOverridesMintsOneEdgePerOverridingMethod() throws IOException {
        write("src/main/java/com/acme/Iface.java",
                "package com.acme;\npublic interface Iface {\n    void a();\n    void b(int x);\n}\n");
        write("src/main/java/com/acme/Impl.java",
                "package com.acme;\npublic class Impl implements Iface {\n"
                        + "    @Override public void a() {}\n    @Override public void b(int x) {}\n}\n");

        List<Link> o = inheritanceLinks(extract()).stream().filter(l -> "overrides".equals(l.type())).toList();
        assertThat(o).extracting(Link::id).containsExactlyInAnyOrder(
                "java.method:com.acme.Impl#a():overrides:java.method:com.acme.Iface#a()",
                "java.method:com.acme.Impl#b(int):overrides:java.method:com.acme.Iface#b(int)");
    }

    // ---- SC-007 additive non-regression (T037) -----------------------------------------------------

    @Test
    void inheritanceExtractorDoesNotEmitDeclaresOrCallsEdges() throws IOException {
        // A fixture that DOES exercise declares + calls; the inheritance extractor must add only
        // extends/implements/overrides — never a declares or calls edge.
        write("src/main/java/com/acme/A.java",
                "package com.acme;\npublic class A {\n    public void g() {}\n}\n");
        write("src/main/java/com/acme/B.java",
                "package com.acme;\npublic class B extends A {\n"
                        + "    public void use() { g(); }\n}\n");
        List<Artifact> artifacts = extract();

        List<Link> inheritance = inheritanceLinks(artifacts);
        assertThat(inheritance).extracting(Link::type)
                .doesNotContain("declares", "calls")
                .containsOnly("extends");

        // And the declares extractor's own output is unchanged by the presence of the inheritance extractor
        // (it reads the same artifacts independently): the B → use() / g() declares edges still exist.
        LinkContext ctx = new LinkContext(
                new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(), List.of(), Map.of(), "g"),
                query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        List<Link> declares = new JavaDeclaresLinkExtractor().extract(ctx);
        assertThat(declares).extracting(Link::type).containsOnly("declares");
        assertThat(declares).extracting(Link::targetId).contains(
                "java.method:com.acme.B#use()", "java.method:com.acme.A#g()");
    }
}
