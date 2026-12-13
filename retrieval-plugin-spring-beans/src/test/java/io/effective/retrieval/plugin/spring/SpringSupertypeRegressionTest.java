package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 201 Phase 5 (T012/T013, SC-004/SC-006, FR-006) — supertype keys MUST NOT regress concrete
 * resolution. Proves: (a) a concrete-typed injection still yields exactly one edge (no duplicate from the
 * supertype index); (b) a concrete-typed injection that resolves UNIQUELY today stays unique after supertype
 * keys exist — NOT flipped to ambiguous (the fallback-not-union contract); (c) the direct-only v1 bound is
 * OBSERVABLE: a TRANSITIVE-supertype injection (impl implements I extends J, inject J) stays honestly
 * unresolved.
 */
class SpringSupertypeRegressionTest {
    @TempDir
    Path project;

    @Test
    void concreteTypedInjectionStillYieldsExactlyOneEdgeNoDuplicate() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/c", "Beans.java", """
                package com.acme.c;

                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.stereotype.Service;

                @Service("repo")
                class Repo {
                }

                @Service("svc")
                class Svc {
                    @Autowired
                    private Repo repo;
                }
                """);
        ProjectProfile profile = SpringAnnotationTestFixtures.profile(project);
        List<Artifact> artifacts = new ArrayList<>(new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, profile).artifacts());
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.c.Repo"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.c.Svc"));
        LinkContext context = SpringLinkTestFixtures.context(profile, artifacts);

        List<Link> links = injectsLinks(context);

        assertThat(context.diagnostics()).isEmpty();
        // Exactly one edge — the concrete resolution; the supertype index added no duplicate.
        assertThat(links).extracting(Link::id)
                .containsExactly("spring.bean:svc:injects:spring.bean:repo:L12");
        assertThat(links.getFirst().fields()).containsEntry("resolvedType", "com.acme.c.Repo");
    }

    @Test
    void uniqueConcreteResolutionStaysUniqueWhenAnotherBeanDeclaresThatTypeAsSupertype() throws Exception {
        // Repo is BOTH a concrete bean (Repo impl) AND the declared superclass of a SECOND bean (ExtendedRepo).
        // Concrete resolution of `Repo` is unique (the Repo bean). If the supertype candidate (ExtendedRepo)
        // were UNIONED in, the set would become {repo, extendedRepo} -> ambiguous -> the working edge would be
        // suppressed. The fallback-not-union contract MUST keep it unique to the concrete bean.
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/u", "Beans.java", """
                package com.acme.u;

                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.stereotype.Service;

                @Service("svc")
                class Svc {
                    @Autowired
                    private Repo repo;
                }
                """);
        ProjectProfile profile = SpringAnnotationTestFixtures.profile(project);
        List<Artifact> artifacts = new ArrayList<>(new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, profile).artifacts());
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.u.Repo"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.u.Svc"));
        // The Repo bean (concrete-typed by Repo).
        artifacts.add(SpringLinkTestFixtures.springBean("spring.bean:repo", "repo", "com.acme.u.Repo", Map.of()));
        // A SECOND bean whose impl declares Repo as its DIRECT superclass -> the supertype index keys it under
        // com.acme.u.Repo. This MUST NOT be unioned into the concrete resolution of `Repo`.
        artifacts.add(SpringLinkTestFixtures.javaClassWithSupertypes(
                "com.acme.u.ExtendedRepoImpl", List.of(), "Repo", List.of(), List.of()));
        artifacts.add(SpringLinkTestFixtures.springBean("spring.bean:extendedRepo", "extendedRepo",
                "com.acme.u.ExtendedRepoImpl", Map.of()));
        LinkContext context = SpringLinkTestFixtures.context(profile, artifacts);

        List<Link> links = injectsLinks(context);

        assertThat(context.diagnostics()).noneMatch(d ->
                SpringExtractionDiagnosticCodes.INJECTION_AMBIGUOUS.equals(d.code()));
        // Exactly one edge, to the CONCRETE bean — not flipped to ambiguous by the supertype key.
        assertThat(links).extracting(Link::id)
                .containsExactly("spring.bean:svc:injects:spring.bean:repo:L8");
    }

    @Test
    void transitiveSupertypeInjectionStaysHonestlyUnresolvedDirectOnlyV1Bound() throws Exception {
        // The impl declares interface I DIRECTLY; I extends J. The injection is typed by J. v1 resolves DIRECT
        // declared supertypes only, so J is NOT in the supertype index -> honest INJECTION_UNRESOLVED, no edge.
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/t", "Beans.java", """
                package com.acme.t;

                import com.acme.t.spi.J;
                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.stereotype.Service;

                @Service("consumer")
                class Consumer {
                    @Autowired
                    private J dependency;
                }
                """);
        ProjectProfile profile = SpringAnnotationTestFixtures.profile(project);
        List<Artifact> artifacts = new ArrayList<>(new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, profile).artifacts());
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.t.spi.J"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.t.spi.I"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.t.Consumer"));
        // The impl declares I DIRECTLY (not J). J is only a transitive supertype (via I extends J).
        artifacts.add(SpringLinkTestFixtures.javaClassWithSupertypes(
                "com.acme.t.impl.Impl", List.of("I"), "", List.of("com.acme.t.spi.I"), List.of()));
        artifacts.add(SpringLinkTestFixtures.springBean("spring.bean:impl", "impl",
                "com.acme.t.impl.Impl", Map.of()));
        LinkContext context = SpringLinkTestFixtures.context(profile, artifacts);

        List<Link> links = injectsLinks(context);

        assertThat(links).isEmpty();
        List<Diagnostic> unresolved = context.diagnostics().stream()
                .filter(d -> SpringExtractionDiagnosticCodes.INJECTION_UNRESOLVED.equals(d.code()))
                .toList();
        assertThat(unresolved).hasSize(1);
        assertThat(unresolved.getFirst().details()).containsEntry("injectionType", "J");
    }

    @Test
    void simpleNameCollisionDoesNotProduceAFalseSupertypeKeyOrEdge() throws Exception {
        // FR-003 soundness gate: the impl declares interface `Audit` by SIMPLE name but neither imports the
        // injected `com.acme.audit.Audit` NOR lives in its package (it imports a DIFFERENT, external Audit).
        // The injection is typed by com.acme.audit.Audit. Qualifying the impl's `Audit` in the IMPL's context
        // yields only com.ext.Audit (which is NOT an indexed project type) -> no key under com.acme.audit.Audit
        // -> the injection stays honestly unresolved, no false edge from the simple-name clash.
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/audit", "Beans.java", """
                package com.acme.audit;

                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.stereotype.Service;

                interface Audit {
                }

                @Service("auditConsumer")
                class AuditConsumer {
                    @Autowired
                    private Audit audit;
                }
                """);
        ProjectProfile profile = SpringAnnotationTestFixtures.profile(project);
        List<Artifact> artifacts = new ArrayList<>(new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, profile).artifacts());
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.audit.Audit"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.audit.AuditConsumer"));
        // The impl declares `Audit` simply, but its ONLY Audit reference is an external import com.ext.Audit
        // (different package, no project-local Audit import) -> qualifies to com.ext.Audit, not the project's.
        artifacts.add(SpringLinkTestFixtures.javaClassWithSupertypes(
                "com.acme.other.AuditImpl", List.of("Audit"), "", List.of("com.ext.Audit"), List.of()));
        artifacts.add(SpringLinkTestFixtures.springBean("spring.bean:auditImpl", "auditImpl",
                "com.acme.other.AuditImpl", Map.of()));
        LinkContext context = SpringLinkTestFixtures.context(profile, artifacts);

        List<Link> links = injectsLinks(context);

        // No edge: the simple-name collision did NOT mint a false com.acme.audit.Audit supertype key.
        assertThat(links).isEmpty();
        assertThat(context.diagnostics())
                .anyMatch(d -> SpringExtractionDiagnosticCodes.INJECTION_UNRESOLVED.equals(d.code()));
    }

    private static List<Link> injectsLinks(LinkContext context) {
        return new SpringInjectionLinkExtractor().extract(context).stream()
                .filter(link -> link.type().equals("injects"))
                .toList();
    }
}
