package io.effective.retrieval.plugin.springdata;

import static org.assertj.core.api.Assertions.assertThat;
import io.effective.retrieval.core.api.plugin.ServiceSyntax;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DomainObservationTest {
    static final String SOURCE="""
        package r;
        import example.Invoice;
        import org.springframework.data.keyvalue.repository.KeyValueRepository;
        import org.springframework.stereotype.Repository;
        @Repository
        public interface Ledger extends KeyValueRepository<Invoice,Long>, Queries {}
        """;
    final SpringDataJpaRetrievalPlugin plugin=new SpringDataJpaRetrievalPlugin();
    private Optional<ServiceSyntax.Domain> domain(String source) {
        return plugin.domain("r.Ledger",source);
    }
    private void reject(String source) {
        assertThat(domain(source)).as(source).isEmpty();
    }
    @Test void directGeneric() {
        var d=domain(SOURCE).orElseThrow();
        assertThat(d.entity()).isEqualTo("example.Invoice");
        assertThat(d.parent()).isEqualTo("org.springframework.data.keyvalue.repository.KeyValueRepository");
        assertThat(d.line()).isEqualTo(6);
        assertThat(plugin.domain("other.Ledger",SOURCE)).isEmpty();
        assertThat(plugin.domain("r.Other",SOURCE)).isEmpty();
        assertThat(domain(SOURCE.replace(", Queries",""))).contains(d);
        assertThat(domain(SOURCE.replace("extends ","extends\n"))).contains(d);
        assertThat(domain(SOURCE.replace(", Queries","").replace("Long","String"))).contains(d);
    }
    @Test void markerAndAnnotationMustBeExact() {
        reject(SOURCE.replace("org.springframework.stereotype.","custom."));
        reject(SOURCE.replace("org.springframework.data.","custom."));
        reject(SOURCE.replace("import example.Invoice;",""));
        reject(SOURCE.replace("import example.Invoice;","import example.*;"));
        reject(SOURCE.replace("example.Invoice;","example.Invoice; import other.Invoice;"));
        reject(SOURCE.replace("example.Invoice;","example.Invoice; import static pkg.Other.Invoice;"));
        reject(SOURCE.replace("import example.","import static example."));
        reject(SOURCE.replace("@Repository","@Other"));
        reject(SOURCE.replace("@Repository","@Repository @Repository"));
        reject(SOURCE.replace("@Repository","// @Repository"));
        reject(SOURCE.replace("@Repository","@org.fake.Repository"));
        reject(SOURCE.replace("import org.springframework.stereotype.Repository;",""));
        reject(SOURCE.replace("package r;",""));
        reject(SOURCE.replace("package r;","package x;"));
        reject(SOURCE.replace("interface Ledger","class Ledger"));
    }
    @Test void markerShadowingAndParentConflicts() {
        reject(SOURCE.replace("import example.","import other.Repository; import example."));
        reject(SOURCE.replace("import example.","import other.KeyValueRepository; import example."));
        reject(SOURCE.replace("import example.","import other.Ledger; import example."));
        reject(SOURCE.replace("import example.","import other.*; import example."));
        reject(SOURCE.replace("extends KeyValueRepository","extends other.KeyValueRepository"));
        reject(SOURCE.replace("extends KeyValueRepository","extends Other"));
        reject(SOURCE.replace(", Queries",", KeyValueRepository"));
        reject(SOURCE.replace(", Queries",", Other<Invoice, Long>"));
        reject(SOURCE.replace(",Long>",",Long[]>"));
        reject(SOURCE.replace(",Long>",",? super Long>"));
        reject(SOURCE.replace(",Long>",",other.Long>"));
        reject(SOURCE.replace(",Long>",",Key<Long>>"));
        reject(SOURCE.replace("{}","{ interface Repository {} }"));
        reject(SOURCE.replace("{}","{ enum KeyValueRepository {} }"));
        var migrated=domain(SOURCE.replace("example.Invoice","other.Invoice"));
        assertThat(migrated.orElseThrow().entity()).isEqualTo("other.Invoice");
        assertThat(domain("\n"+SOURCE).orElseThrow().line()).isEqualTo(7);
    }
    @Test void rejectAmbiguousOrUnsupportedBindings() {
        reject(SOURCE.replace("<Invoice,Long>",""));
        reject(SOURCE.replace("<Invoice,Long>","<Invoice>"));
        reject(SOURCE.replace("<Invoice,Long>","<Invoice,Long,String>"));
        reject(SOURCE.replace("<Invoice,Long>","<Invoice[],Long>"));
        reject(SOURCE.replace("<Invoice,Long>","<Invoice<String>,Long>"));
        reject(SOURCE.replace("<Invoice,Long>","<example.Invoice,Long>"));
        reject(SOURCE.replace("<Invoice,Long>","<? extends Invoice,Long>"));
        reject(SOURCE.replace("<Invoice,Long>","<Unknown,Long>"));
        reject(SOURCE.replace("Ledger extends","Ledger<Invoice> extends"));
        reject(SOURCE.replace(", Queries",", Other<Invoice>"));
        reject(SOURCE.replace(", Queries",", KeyValueRepository<Invoice,Long>"));
        reject(SOURCE.replace("{}", "{ class Invoice {} }"));
        reject(SOURCE+"interface Other {}");
        reject(SOURCE.replace("{}", "{"));
        reject(SOURCE.replace("Invoice,Long","Invo\\u0069ce,Long"));
    }
}
