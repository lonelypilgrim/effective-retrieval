package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T047 (US2, FR-010) — a DOCTYPE/external-entity file parses with NO network/file fetch; a malformed
 * file → ofbiz.entity.xml_parse_failure WARN, file skipped, index not aborted.
 */
class OfbizXxeSafetyTest {

    @TempDir
    Path projectRoot;

    @Test
    void doctypeExternalEntityIsNeverFetched() {
        ExtractionContext context = OfbizFixture.at(projectRoot)
                .writeResource("golden-doctype-entitymodel.xml", "entitydef/entitymodel.xml")
                .extractionContext();

        List<Artifact> tables = new OfbizEntityModelExtractor().extract(projectRoot, context).stream()
                .filter(a -> "db.table".equals(a.kind()))
                .toList();

        // The Secret entity still mints SECRET; the &xxe; external entity is never resolved/inlined.
        assertThat(tables).extracting(Artifact::id)
                .containsExactly("db.table:catalog=@missing;schema=@missing;table=u:SECRET");
        Artifact secret = tables.getFirst();
        // No /etc/passwd content leaked into name/searchable text.
        assertThat(secret.searchableText()).doesNotContain("root:");
        assertThat(secret.name()).isEqualTo("SECRET");
    }

    @Test
    void externalParameterEntityIsNeverResolved() {
        // An external PARAMETER entity (%p) in the internal DTD subset pointing at a local file.
        // IS_SUPPORTING_EXTERNAL_ENTITIES=false ⇒ %p is never fetched, so /etc/passwd is never read
        // and never reaches a minted artifact. The Secret entity still parses normally.
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE entitymodel [
                  <!ENTITY % p SYSTEM "file:///etc/passwd">
                  %p;
                ]>
                <entitymodel>
                    <title>XXE parameter-entity probe — %p must NEVER be fetched/inlined</title>
                    <entity entity-name="Secret" package-name="org.apache.ofbiz.secure">
                        <field name="id" type="id"/>
                    </entity>
                </entitymodel>
                """;
        ExtractionContext context = OfbizFixture.at(projectRoot)
                .write("entitydef/entitymodel.xml", xml)
                .extractionContext();

        List<Artifact> tables = new OfbizEntityModelExtractor().extract(projectRoot, context).stream()
                .filter(a -> "db.table".equals(a.kind()))
                .toList();

        // Either the document parses cleanly with the external %p never resolved (so SECRET is minted),
        // or it fails safely (no external fetch, no artifact) — but it must NEVER leak file content.
        assertThat(tables).extracting(Artifact::id)
                .containsExactly("db.table:catalog=@missing;schema=@missing;table=u:SECRET");
        Artifact secret = tables.getFirst();
        assertThat(secret.searchableText()).doesNotContain("root:");
        assertThat(secret.name()).isEqualTo("SECRET");
    }

    @Test
    void entityExpansionPayloadIsBoundedAndNeverInlined() {
        // Billion-laughs: nested internal entities whose naive expansion is exponential. JDK
        // secure-processing entity-expansion limits bound this — the parse either rejects with a
        // bounded error (file skipped via xml_parse_failure) or yields no expanded "lol" text in any
        // minted artifact. Either way: no OOM/hang, and the expanded bomb never reaches searchable text.
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE entitymodel [
                  <!ENTITY lol "lol">
                  <!ENTITY lol2 "&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;">
                  <!ENTITY lol3 "&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;">
                  <!ENTITY lol4 "&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;">
                  <!ENTITY lol5 "&lol4;&lol4;&lol4;&lol4;&lol4;&lol4;&lol4;&lol4;&lol4;&lol4;">
                  <!ENTITY lol6 "&lol5;&lol5;&lol5;&lol5;&lol5;&lol5;&lol5;&lol5;&lol5;&lol5;">
                  <!ENTITY lol7 "&lol6;&lol6;&lol6;&lol6;&lol6;&lol6;&lol6;&lol6;&lol6;&lol6;">
                  <!ENTITY lol8 "&lol7;&lol7;&lol7;&lol7;&lol7;&lol7;&lol7;&lol7;&lol7;&lol7;">
                  <!ENTITY lol9 "&lol8;&lol8;&lol8;&lol8;&lol8;&lol8;&lol8;&lol8;&lol8;&lol8;">
                ]>
                <entitymodel>
                    <title>&lol9;</title>
                    <entity entity-name="Bomb" package-name="org.apache.ofbiz.secure">
                        <field name="id" type="id"/>
                    </entity>
                </entitymodel>
                """;
        // The extract() call must return (bounded) and never OOM/hang.
        ExtractionContext context = OfbizFixture.at(projectRoot)
                .write("entitydef/entitymodel.xml", xml)
                .extractionContext();

        List<Artifact> artifacts = new OfbizEntityModelExtractor().extract(projectRoot, context);

        // No minted artifact's searchable text contains the expanded bomb (a long run of "lol").
        assertThat(artifacts)
                .allSatisfy(a -> assertThat(a.searchableText()).doesNotContain("lollollollol"));
        // Two safe outcomes are acceptable: a bounded parse failure (file skipped) OR a clean parse
        // whose only db.table is the Bomb entity. Neither leaks the expanded payload.
        List<Artifact> tables = artifacts.stream()
                .filter(a -> "db.table".equals(a.kind()))
                .toList();
        boolean rejected = context.diagnostics().stream()
                .anyMatch(d -> "ofbiz.entity.xml_parse_failure".equals(d.code()));
        if (rejected) {
            assertThat(tables).isEmpty();
        } else {
            assertThat(tables).extracting(Artifact::id)
                    .containsExactly("db.table:catalog=@missing;schema=@missing;table=u:BOMB");
        }
    }

    @Test
    void malformedFileEmitsParseFailureAndIsSkipped() {
        ExtractionContext context = OfbizFixture.at(projectRoot)
                .writeResource("golden-malformed-entitymodel.xml", "broken/entitymodel.xml")
                // A second, well-formed file proves the index is not aborted.
                .writeResource("golden-entitymodel-conv-a.xml", "ok/entitymodel.xml")
                .extractionContext();

        List<Artifact> tables = new OfbizEntityModelExtractor().extract(projectRoot, context).stream()
                .filter(a -> "db.table".equals(a.kind()))
                .toList();
        assertThat(tables).extracting(Artifact::id)
                .containsExactly("db.table:catalog=@missing;schema=@missing;table=u:PARTY");

        List<Diagnostic> failures = context.diagnostics().stream()
                .filter(d -> "ofbiz.entity.xml_parse_failure".equals(d.code()))
                .toList();
        assertThat(failures).hasSize(1);
        assertThat(failures.getFirst().severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(failures.getFirst().sourceLocation()).isEqualTo("broken/entitymodel.xml");
    }
}
