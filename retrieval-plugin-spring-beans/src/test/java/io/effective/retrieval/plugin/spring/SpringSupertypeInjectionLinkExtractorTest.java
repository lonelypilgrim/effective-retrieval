package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 201 US1 (T004/T005, SC-001/SC-002/SC-005) — an {@code @Autowired} injection typed by an INTERFACE
 * or SUPERCLASS of a bean's impl resolves to that bean and produces the SAME {@code injects} edge as a
 * concrete-typed injection (id/direction/evidence shape). Row 066: {@code @Service patientService} injects
 * interface {@code PatientDAO}; {@code @Repository("patientDAO") HibernatePatientDAO implements PatientDAO}.
 *
 * <p>The impl {@code java.class} fixtures carry the REAL supertype-qualification fields (interfaces/superclass
 * as DIRECT simple names + the impl's own imports/package), so the production impl-context qualification path
 * is exercised — not bypassed by pre-qualified FQNs.
 */
class SpringSupertypeInjectionLinkExtractorTest {
    @TempDir
    Path project;

    @Test
    void interfaceTypedFieldInjectionResolvesToSingleImplementingBean() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/patient", "Beans.java", """
                package com.acme.patient;

                import com.acme.patient.dao.PatientDAO;
                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.stereotype.Service;

                @Service("patientService")
                class PatientServiceImpl {
                    @Autowired
                    private PatientDAO dao;
                }
                """);
        ProjectProfile profile = SpringAnnotationTestFixtures.profile(project);
        List<Artifact> artifacts = new ArrayList<>(new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, profile).artifacts());
        // The injection-point interface type (indexed java type so javaTypeCandidates resolves it).
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.patient.dao.PatientDAO"));
        // The service impl (the injecting bean's class).
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.patient.PatientServiceImpl"));
        // The DAO impl declares interface PatientDAO by SIMPLE name + a normal import qualifying it.
        artifacts.add(SpringLinkTestFixtures.javaClassWithSupertypes(
                "com.acme.patient.dao.hibernate.HibernatePatientDAO",
                List.of("PatientDAO"), "", List.of("com.acme.patient.dao.PatientDAO"), List.of()));
        // The @Repository("patientDAO") bean whose impl is HibernatePatientDAO.
        artifacts.add(SpringLinkTestFixtures.springBean("spring.bean:patientDAO", "patientDAO",
                "com.acme.patient.dao.hibernate.HibernatePatientDAO", java.util.Map.of()));
        LinkContext context = SpringLinkTestFixtures.context(profile, artifacts);

        List<Link> links = injectsLinks(context);

        assertThat(context.diagnostics()).isEmpty();
        assertThat(links).hasSize(1);
        Link edge = links.getFirst();
        // Same id form / direction / link type as a concrete-typed edge.
        assertThat(edge.id()).isEqualTo("spring.bean:patientService:injects:spring.bean:patientDAO:L9");
        assertThat(edge.sourceId()).isEqualTo("spring.bean:patientService");
        assertThat(edge.targetId()).isEqualTo("spring.bean:patientDAO");
        assertThat(edge.type()).isEqualTo("injects");
        assertThat(edge.confidence()).isEqualTo(Confidence.EXACT);
        // Same evidence/field shape: injectionKind, injectionType=the interface, resolvedType=the impl FQCN.
        assertThat(edge.fields())
                .containsEntry("injectionKind", "field")
                .containsEntry("injectionType", "PatientDAO")
                .containsEntry("resolvedType", "com.acme.patient.dao.PatientDAO");
        assertThat(edge.evidence()).hasSize(1);
        assertThat(edge.evidence().getFirst().lineStart()).isEqualTo(9);
    }

    @Test
    void genericInterfaceTypedInjectionResolvesAfterGenericErasureOnTheImplSupertype() throws Exception {
        // The impl declares its interface WITH generic arguments ("GenericDAO<Order>"); the resolver MUST
        // erase the generics to qualify and key the bean under com.acme.orders.dao.GenericDAO. The injection
        // point is the raw GenericDAO type. If eraseGenericArguments did nothing, no supertype key is minted
        // and this resolves to INJECTION_UNRESOLVED (no edge) — so the single edge below proves the erasure path.
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/orders", "Beans.java", """
                package com.acme.orders;

                import com.acme.orders.dao.GenericDAO;
                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.stereotype.Service;

                @Service("orderService")
                class OrderServiceImpl {
                    @Autowired
                    private GenericDAO orders;
                }
                """);
        ProjectProfile profile = SpringAnnotationTestFixtures.profile(project);
        List<Artifact> artifacts = new ArrayList<>(new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, profile).artifacts());
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.dao.GenericDAO"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.OrderServiceImpl"));
        // The impl declares interface "GenericDAO<Order>" (WITH generics) — erasure must strip "<Order>".
        artifacts.add(SpringLinkTestFixtures.javaClassWithSupertypes(
                "com.acme.orders.dao.hibernate.HibernateOrderDAO",
                List.of("GenericDAO<Order>"), "", List.of("com.acme.orders.dao.GenericDAO"), List.of()));
        artifacts.add(SpringLinkTestFixtures.springBean("spring.bean:orderDao", "orderDao",
                "com.acme.orders.dao.hibernate.HibernateOrderDAO", java.util.Map.of()));
        LinkContext context = SpringLinkTestFixtures.context(profile, artifacts);

        List<Link> links = injectsLinks(context);

        assertThat(context.diagnostics()).isEmpty();
        assertThat(links).hasSize(1);
        Link edge = links.getFirst();
        assertThat(edge.sourceId()).isEqualTo("spring.bean:orderService");
        assertThat(edge.targetId()).isEqualTo("spring.bean:orderDao");
        assertThat(edge.type()).isEqualTo("injects");
        assertThat(edge.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(edge.fields()).containsEntry("injectionType", "GenericDAO");
    }

    @Test
    void superclassTypedFieldInjectionResolvesToSingleExtendingBean() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/report", "Beans.java", """
                package com.acme.report;

                import com.acme.report.base.AbstractReport;
                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.stereotype.Service;

                @Service("reportConsumer")
                class ReportConsumer {
                    @Autowired
                    private AbstractReport report;
                }
                """);
        ProjectProfile profile = SpringAnnotationTestFixtures.profile(project);
        List<Artifact> artifacts = new ArrayList<>(new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, profile).artifacts());
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.report.base.AbstractReport"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.report.ReportConsumer"));
        artifacts.add(SpringLinkTestFixtures.javaClassWithSupertypes(
                "com.acme.report.impl.SalesReport",
                List.of(), "AbstractReport", List.of("com.acme.report.base.AbstractReport"), List.of()));
        artifacts.add(SpringLinkTestFixtures.springBean("spring.bean:salesReport", "salesReport",
                "com.acme.report.impl.SalesReport", java.util.Map.of()));
        LinkContext context = SpringLinkTestFixtures.context(profile, artifacts);

        List<Link> links = injectsLinks(context);

        assertThat(context.diagnostics()).isEmpty();
        assertThat(links).extracting(Link::id)
                .containsExactly("spring.bean:reportConsumer:injects:spring.bean:salesReport:L9");
        assertThat(links.getFirst().fields())
                .containsEntry("injectionKind", "field")
                .containsEntry("injectionType", "AbstractReport")
                .containsEntry("resolvedType", "com.acme.report.base.AbstractReport");
    }

    @Test
    void constructorAndMethodParamInterfaceTypedInjectionAlsoResolve() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/order", "Beans.java", """
                package com.acme.order;

                import com.acme.order.dao.OrderDAO;
                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.stereotype.Service;

                @Service("ctorService")
                class CtorService {
                    @Autowired
                    CtorService(OrderDAO dao) {
                    }
                }

                @Service("methodService")
                class MethodService {
                    @Autowired
                    void setDao(OrderDAO dao) {
                    }
                }
                """);
        ProjectProfile profile = SpringAnnotationTestFixtures.profile(project);
        List<Artifact> artifacts = new ArrayList<>(new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, profile).artifacts());
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.order.dao.OrderDAO"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.order.CtorService"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.order.MethodService"));
        artifacts.add(SpringLinkTestFixtures.javaClassWithSupertypes(
                "com.acme.order.dao.jdbc.JdbcOrderDAO",
                List.of("OrderDAO"), "", List.of("com.acme.order.dao.OrderDAO"), List.of()));
        artifacts.add(SpringLinkTestFixtures.springBean("spring.bean:orderDAO", "orderDAO",
                "com.acme.order.dao.jdbc.JdbcOrderDAO", java.util.Map.of()));
        LinkContext context = SpringLinkTestFixtures.context(profile, artifacts);

        List<Link> links = injectsLinks(context);

        assertThat(context.diagnostics()).isEmpty();
        assertThat(links).extracting(Link::id).containsExactlyInAnyOrder(
                "spring.bean:ctorService:injects:spring.bean:orderDAO:L10",
                "spring.bean:methodService:injects:spring.bean:orderDAO:L17");
        assertThat(SpringLinkTestFixtures.link(links, "spring.bean:ctorService", "spring.bean:orderDAO", "injects")
                .fields()).containsEntry("injectionKind", "constructor");
        assertThat(SpringLinkTestFixtures.link(links, "spring.bean:methodService", "spring.bean:orderDAO", "injects")
                .fields()).containsEntry("injectionKind", "method");
    }

    @Test
    void samePackageInterfaceQualifiesWithoutAnImport() throws Exception {
        // The impl and its interface share a package, so NO import is needed — packageName qualifies it.
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/inv", "Beans.java", """
                package com.acme.inv;

                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.stereotype.Service;

                interface InventoryDAO {
                }

                @Service("inventoryService")
                class InventoryService {
                    @Autowired
                    private InventoryDAO dao;
                }
                """);
        ProjectProfile profile = SpringAnnotationTestFixtures.profile(project);
        List<Artifact> artifacts = new ArrayList<>(new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, profile).artifacts());
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.inv.InventoryDAO"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.inv.InventoryService"));
        artifacts.add(SpringLinkTestFixtures.javaClassWithSupertypes(
                "com.acme.inv.InventoryDAOImpl",
                List.of("InventoryDAO"), "", List.of(), List.of()));
        artifacts.add(SpringLinkTestFixtures.springBean("spring.bean:inventoryDAO", "inventoryDAO",
                "com.acme.inv.InventoryDAOImpl", java.util.Map.of()));
        LinkContext context = SpringLinkTestFixtures.context(profile, artifacts);

        List<Link> links = injectsLinks(context);

        assertThat(context.diagnostics()).isEmpty();
        assertThat(links).extracting(Link::id)
                .containsExactly("spring.bean:inventoryService:injects:spring.bean:inventoryDAO:L11");
    }

    private static List<Link> injectsLinks(LinkContext context) {
        return new SpringInjectionLinkExtractor().extract(context).stream()
                .filter(link -> link.type().equals("injects"))
                .toList();
    }
}
