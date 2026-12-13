package io.effective.retrieval.index.lucene;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.store.Directory;

final class LuceneIndexSchema {
    // Feature 272: bumped "1" -> "2" — the generic declared-attribute attr.<key> fields are a new
    // on-disk shape; an index built at v1 has no attr.* fields, so validateSupported rejects it (re-index
    // required; the pre-public rider waives migration obligations).
    // Feature 338: bumped "2" -> "3" — evidencePrecision is a new stored shape, and unlike a
    // read-time default this bump is what actually PROPAGATES it. On a normal incremental the write
    // set is chosen by ArtifactContentFingerprint, which hashes the Artifact rather than the
    // Document and deliberately does not include precision (FR-012), so a producer newly declaring
    // one leaves its artifact classified unchanged and its stored document never revisited. Without
    // this bump the field would reach only artifacts that changed for unrelated reasons — making its
    // presence a fact about indexing history rather than about the producer, which is the dishonesty
    // this feature exists to remove. The mismatch self-heals as fullRebuild("index_schema_mismatch")
    // (IncrementalIndexingPlan:128-130): no --force, no error, no operator step.
    // Feature 343: bumped "3" -> "4" — the `calls` links minted by the Java plugin now carry two more
    // Link.fields keys (invocationForm / targetResolution) and the flagship walks DEFAULT to filtering on
    // them. The same 338 argument applies with sharper teeth: the incremental write set is chosen by
    // ArtifactContentFingerprint, so a producer newly declaring a field leaves unchanged files unvisited
    // and their `calls` links unlabelled. Unlabelled hops fail OPEN by design (SC-010), so without this
    // bump the two defaults would never bite on most of an existing corpus — silently, forever, since no
    // second bump is planned. The bump must never ship ahead of the mint: an index rebuilt at "4" whose
    // extractor did not yet mint the keys is exactly the permanently-unlabelled corpus this bump exists to
    // prevent.
    // Feature 344: bumped "4" -> "5" — spring-beans newly declares and mints the `spring.http.invokes`
    // client→endpoint edge. The same write-set argument applies: the incremental write set is chosen by
    // ArtifactContentFingerprint, so a producer newly declaring output leaves unchanged files unvisited,
    // and a CLIENT file that has not changed since the last index would never be re-visited — its links
    // never minted, permanently, since no second bump is planned. This bump ships in the SAME commit as
    // the first mint: an index rebuilt at "5" whose extractor does not yet mint the links is exactly the
    // permanently-unlinked corpus the bump exists to prevent.
    // Feature 351: bumped "5" -> "6" — the three weighted BM25F fields are analyzed under a different
    // chain, so an index written before this feature holds a DIFFERENT term vocabulary for the same
    // stored strings. Unlike the 338/343/344 bumps, this one is not about propagating a newly declared
    // field: the stored values are byte-identical and ArtifactContentFingerprint would classify every
    // artifact unchanged, so no incremental run would ever revisit a document. Without the bump an
    // existing index would keep serving stock-analyzed terms while the query side asked for chain terms
    // — two vocabularies that never meet, which is the exact defect this feature exists to remove,
    // re-entered from the upgrade path. The mismatch self-heals as fullRebuild("index_schema_mismatch")
    // (IncrementalIndexingPlan:130): no --force, no error, no operator step.
    // Feature 367: bumped "6" -> "7" — the spring.http.invokes rendezvous now selects its targets by the
    // presence of a non-empty urlPatterns field instead of by the spring.endpoint kind literal, so a
    // client file can now link to a route minted by jaxrs, entrypoint-xml or annotation-entrypoint. The
    // 338/343/344 write-set argument applies in its sharpest form here: the incremental write set is
    // chosen by ArtifactContentFingerprint, which hashes the ARTIFACT — and this feature changes no
    // artifact at all, only which LINKS a client file mints. An unchanged client file is therefore never
    // revisited and its new link is never minted, permanently, since no second bump is planned. This
    // bump ships in the SAME commit as the widening (R-5): an index rebuilt at "7" by a jar that does not
    // yet widen is exactly the permanently-unlinked corpus the bump exists to prevent. The mismatch
    // self-heals as fullRebuild("index_schema_mismatch") (IncrementalIndexingPlan:130): no --force, no
    // error, no operator step.
    // Feature 472: bumped "7" -> "8" — every document now carries the stored-only literalText field, which
    // the BM25 suppression policy reads as verbatim support. The 367 argument applies unchanged: this
    // feature changes no artifact, so ArtifactContentFingerprint classifies every file unchanged and an
    // existing index would gain the field only on files edited since — support, and so the served page,
    // would be a fact about indexing history (diff gate r2, Critical). The mismatch self-heals as
    // fullRebuild("index_schema_mismatch"): no --force, no error, no operator step. Every jar that writes
    // "8" also writes the field, so an index at "8" holds literalText on every literal-bearing document.
    // Feature 522: bumped "8" -> "9" — spring-beans newly mints `feign.http.invokes` (native Feign @RequestLine
    // client -> the route endpoint it calls). The 344/367 argument applies: the change is to LINKS and no
    // artifact, and the incremental write set is chosen by ArtifactContentFingerprint over artifacts, so without
    // the bump an existing index's Feign links would be a fact about indexing history. Plan R2 reads spring-beans
    // as rebuilding on every run anyway; the bump makes the upgrade unconditional rather than dependent on that
    // reading. It ships in the SAME commit as the first mint. Self-heals as fullRebuild("index_schema_mismatch").
    static final String VERSION = "9";
    static final String COMMIT_SCHEMA_VERSION = "schemaVersion";
    static final String COMMIT_GENERATION_ID = "generationId";

    /**
     * Feature 351: the {@link TokenizationMode} the index was BUILT with, stamped at commit and
     * compared at open ({@link #validateSupported}).
     *
     * <p>The schema version alone cannot carry this. Both modes are legal at schema "6", so two
     * indexes can share a version and still disagree about what a term means. The stamp is what makes
     * that disagreement detectable rather than silent.
     */
    static final String COMMIT_TOKENIZATION_MODE = "tokenizationMode";

    // Feature 272: the reserved prefix for generic plugin-declared structural-attribute fields. NO other
    // Lucene field uses this prefix (the registry rejects an attribute key containing '.', so attr.<key>
    // stays injective and collision-free). attrField(key) is the NORMATIVE field-name rule shared by the
    // indexer (ArtifactSearchDocument) and the query compiler (StructuralQueryCompiler).
    static final String ATTR_PREFIX = "attr.";

    static final String ID = "id";
    static final String ID_NORMALIZED = "idNormalized";
    static final String KIND = "kind";
    static final String MODULE = "module";
    static final String PRODUCER = "producer";
    static final String GENERATION_ID = "generationId";
    static final String SOURCE_LOCATION = "sourceLocation";
    static final String NAME = "name";
    static final String NAME_NORMALIZED = "nameNormalized";
    static final String QUALIFIED_NAME = "qualifiedName";
    static final String QUALIFIED_NAME_NORMALIZED = "qualifiedNameNormalized";
    static final String SUMMARY = "summary";
    static final String SEARCHABLE_TEXT = "searchableText";
    /**
     * Feature 472: stored-only (never analyzed, never queried) copy of an artifact's literal content
     * ({@code SearchLiteralFields}), read by id for BM25 verbatim-token support. Absent when the artifact
     * has none, and on documents written before 472, which then get no verbatim support (fail closed).
     */
    static final String LITERAL_TEXT = "literalText";
    static final String TEST_SCOPE = "testScope";
    static final String CONFIDENCE = "confidence";
    static final String ARCHITECTURAL_ROLE = "architecturalRole";
    static final String LEGACY_ID = "legacyId";
    static final String LEGACY_ID_NORMALIZED = "legacyIdNormalized";
    static final String TABLE_ORIGINAL = "tableOriginal";
    static final String TABLE_NORMALIZED = "tableNormalized";
    static final String TABLE_QUOTED = "tableQuoted";
    static final String SCHEMA_ORIGINAL = "schemaOriginal";
    static final String SCHEMA_NORMALIZED = "schemaNormalized";
    static final String SCHEMA_QUOTED = "schemaQuoted";
    static final String SCHEMA_MISSING = "schemaMissing";
    static final String CATALOG_ORIGINAL = "catalogOriginal";
    static final String CATALOG_NORMALIZED = "catalogNormalized";
    static final String CATALOG_QUOTED = "catalogQuoted";
    static final String CATALOG_MISSING = "catalogMissing";
    static final String QUALIFIER_SOURCE = "qualifierSource";

    // Feature 154: springdata.repository served-artifact fields. These are added to the EXPLICIT
    // persist+restore allowlist (mirroring the table/schema/catalog precedent) so the Lucene-served
    // artifact carries the exact entity/marker/base/testScope/diagnostic fields the spring-data-jpa
    // plugin minted — rather than a generic all-fields round-trip that would surface previously-dropped
    // fields on other plugins' artifacts and break the OpenMRS additive-zero drift gate (SC-008).
    static final String SPRINGDATA_ENTITY_TYPE = "springdataEntityType";
    static final String SPRINGDATA_MARKER_TYPE = "springdataMarkerType";
    // baseRepositories is a LIST; this class has no multi-value stored-field precedent, so it is stored
    // as a deterministic walk-order-preserving joined string and split on restore.
    static final String SPRINGDATA_BASE_REPOSITORIES = "springdataBaseRepositories";
    static final String SPRINGDATA_TEST_SCOPE = "springdataTestScope";
    static final String SPRINGDATA_UNRESOLVED_REASON = "springdataUnresolvedReason";

    // Feature 154: the deterministic delimiter joining the baseRepositories list into a single stored
    // string. A newline cannot appear in a Java FQN, so it round-trips the list losslessly and preserves
    // walk order. An empty list stores "" and restores to an empty list.
    static final String SPRINGDATA_LIST_DELIMITER = "\n";

    // Feature 155: build.maven.module served-artifact fields. Added to the EXPLICIT persist+restore
    // allowlist (the 154 spring-data precedent) so the Lucene-served module artifact carries the exact
    // GA/version/packaging/modulePath/parentGa/reactorRoot/versionLiteral fields the maven plugin minted —
    // rather than a generic all-fields round-trip that would surface previously-dropped fields on other
    // plugins' artifacts and break the OpenMRS additive-N byte-identical drift gate (SC-008). All scalars
    // (String/boolean) — no list delimiter needed (scopes live on LINKS, round-tripped via the graph snapshot).
    static final String MAVEN_GROUP_ID = "mavenGroupId";
    static final String MAVEN_ARTIFACT_ID = "mavenArtifactId";
    static final String MAVEN_VERSION = "mavenVersion";
    static final String MAVEN_PACKAGING = "mavenPackaging";
    // The always-present marker key gating the whole maven round-trip block.
    static final String MAVEN_MODULE_PATH = "mavenModulePath";
    static final String MAVEN_PARENT_GA = "mavenParentGa";
    static final String MAVEN_REACTOR_ROOT = "mavenReactorRoot";
    static final String MAVEN_VERSION_LITERAL = "mavenVersionLiteral";

    // Feature 122: jpa.entity persistence-API version-band served-artifact fields. Added to the EXPLICIT
    // persist+restore allowlist (the 154 spring-data / 155 maven precedent) so the Lucene-served jpa.entity
    // artifact carries the exact versionBand/versionConfidence/frameworkDecisionId compact fields the jpa
    // plugin stamped (FR-009 / RC-003) — rather than a generic all-fields round-trip that would surface
    // previously-dropped fields on other plugins' artifacts and break the OpenMRS additive-zero drift gate.
    // All three are plain Strings (no list delimiter). frameworkDecisionId is the always-present marker key
    // gating the whole version block (it is always stamped on a jpa.entity), kept framework-agnostic here —
    // these are just three string field keys, with no javax/jakarta logic at the Lucene layer.
    static final String VERSION_BAND = "versionBand";
    static final String VERSION_CONFIDENCE = "versionConfidence";
    // The always-present marker key gating the whole jpa version round-trip block.
    static final String FRAMEWORK_DECISION_ID = "frameworkDecisionId";

    // Feature 160: GENERIC doc-trust served fields (Block 1), gated on DOC_KIND PRESENCE (any value),
    // NOT a javadoc-specific marker — so feature 161 (Markdown, docKind=markdown) and a future PDF
    // plugin reuse this restore path UNCHANGED. The two booleans are ALWAYS stored when docKind is
    // present so false round-trips distinguishably from absent (springdata testScope precedent). Core
    // names NO plugin (Plugin-First preserved); the explicit-key approach is drift-safe (a non-doc
    // artifact stores/restores nothing → byte-identical to before, SC-004a/SC-008).
    static final String DOC_KIND = "docKind";
    static final String DOC_STATUS = "docStatus";
    static final String DOC_TRUST = "docTrust";
    static final String DOC_BODY = "docBody";
    static final String DOC_CONTENT_TRUNCATED = "docContentTruncated";
    static final String DOC_LINE_APPROXIMATE = "docLineApproximate";

    // Feature 160: JAVADOC-METHOD served fields (Block 2), gated on the artifact kind starting with
    // "javadoc." (a javadoc.class carries none of these). Same explicit-allowlist drift-safety as Block 1.
    static final String JAVADOC_PARAMS = "javadocParams";
    static final String JAVADOC_RETURNS = "javadocReturns";
    static final String JAVADOC_THROWS = "javadocThrows";
    static final String JAVADOC_ANCHOR_ID = "javadocAnchorId";

    // Feature 161: DOC.SECTION served fields (Block 2 for doc.* kinds), gated on the artifact kind
    // starting with "doc." (set by the markdown plugin; reused by a future PDF plugin). Block 1 (the
    // generic docKind-gated trust/body fields, feature 160) still fires for doc.* because a doc.section/
    // doc.file carries docKind. A javadoc.* artifact does NOT start with "doc." so it never receives
    // these fields (cross-gate isolation). Same explicit-allowlist drift-safety as Blocks above; the
    // two list fields (codeRefs/docTags) are newline-joined (the 154 SPRINGDATA_LIST_DELIMITER pattern).
    static final String DOC_HEADING = "docHeading";
    static final String DOC_HEADING_PATH = "docHeadingPath";
    static final String DOC_SECTION_ID = "docSectionId";
    static final String DOC_CODE_REFS = "docCodeRefs";
    static final String DOC_SUPERSEDED_BY = "docSupersededBy";
    static final String DOC_DATE = "docDate";
    static final String DOC_TAGS = "docTags";
    static final String DOC_TRUST_ADVISORY = "docTrustAdvisory";

    // Feature 144: multi-valued normalized structured content tokens (plugin-declared via
    // SearchContentTokens.FIELD); enables the deterministic MatchPhase.CONTENT whole-token match.
    static final String CONTENT_TOKEN_NORMALIZED = "contentTokenNormalized";

    // Feature 146: the subset of CONTENT_TOKEN_NORMALIZED values for which the artifact is the
    // authoritative DEFINITION (plugin-declared via SearchContentTokens.DEFINING_FIELD). A CONTENT
    // match whose value is in this set is labelled DEFINES, else REFERENCES. Same normalization.
    static final String DEFINING_CONTENT_TOKEN_NORMALIZED = "definingContentTokenNormalized";

    // Feature 148: generic plugin-published source status for CONTENT evidence, consumed by ranking/output
    // without any plugin-specific generated-file rules in Lucene.
    static final String CONTENT_SOURCE_STATUS = "content_source_status";

    // Feature 092 (BM25F): the three ANALYZED, un-stored weighted search fields. BM25 scoring fans each
    // query token across these with per-field boosts (heading 3.0 / codeRefs 1.5 / body 1.0). They are
    // DERIVED at both index time and load time from the existing stored sources (heading/headingPath/
    // codeRefs doc keys + the artifact's searchableText), so they are indexed Store.NO and never queried
    // by the EXACT/PROBE/CONTENT tiers. Strictly disjoint from CONTENT_TOKEN_NORMALIZED (no CONTENT-tier
    // leak, FR-016) and from SEARCHABLE_TEXT (which BM25F no longer queries directly, FR-014).
    static final String HEADING_TEXT = "headingText";
    static final String BODY_TEXT = "bodyText";
    static final String CODE_REFS_TEXT = "codeRefsText";

    // Feature 092: the delimiter joining a multi-element codeRefs list into the analyzed codeRefsText
    // field. The StandardAnalyzer splits on the newline, so each ref re-tokenizes independently and a
    // newline-joined string round-trips identically index-time vs load-time (the load path receives
    // codeRefs as a List re-split from the stored newline-joined keyword).
    static final String WEIGHTED_FIELD_DELIMITER = "\n";

    // Feature 127: structured coordinate fields (derived at index time from primary evidence)
    static final String PATH_RELATIVE = "pathRelative";
    static final String START_LINE = "startLine";
    static final String END_LINE = "endLine";
    static final String RANGE_PRECISION = "rangePrecision";
    static final String COORDINATE_SOURCE = "coordinateSource";

    // Feature 338: the PRODUCER-CLAIMED locality of the primary evidence item. Deliberately distinct
    // from RANGE_PRECISION above, which is feature 127's DERIVED coordinate precision computed from
    // line occupancy. The two vocabularies may legitimately disagree — a PARTIAL_LINE item with no
    // end line still derives as DECLARATION_LINE — and conflating them would make the round-trip
    // test vacuous, since it would read back a derived value and report it as declared.
    static final String EVIDENCE_PRECISION = "evidencePrecision";

    private LuceneIndexSchema() {
    }

    /**
     * Feature 272: the NORMATIVE Lucene field name for a declared structural attribute key —
     * {@code "attr." + key}. Identical rule used by the generic indexer and the query compiler so the
     * indexed field and the queried field can never drift. The key is guaranteed metachar/{@code .}-free
     * by {@code StructuralAttributeRegistry} validation, keeping the field name injective.
     */
    static String attrField(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("structural attribute key must be non-blank");
        }
        return ATTR_PREFIX + key;
    }

    /** Whether {@code fieldName} is a reserved generic structural-attribute field ({@code attr.*}). */
    static boolean isAttrField(String fieldName) {
        return fieldName != null && fieldName.startsWith(ATTR_PREFIX);
    }

    static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * Feature 351: BOTH overloads stamp the mode, so a write path cannot acquire the schema version
     * without also acquiring the stamp. That is deliberate — all five
     * {@code writer.setLiveCommitData(...)} sites in {@code LuceneArtifactSearch} feed through here,
     * and a future sixth would have to go out of its way to omit it.
     */
    static Map<String, String> commitMetadata(TokenizationMode mode) {
        return Map.of(COMMIT_SCHEMA_VERSION, VERSION,
                COMMIT_TOKENIZATION_MODE, requireMode(mode).wireValue());
    }

    static Map<String, String> commitMetadata(TokenizationMode mode, String generationId) {
        if (generationId == null || generationId.isBlank()) {
            return commitMetadata(mode);
        }
        return Map.of(COMMIT_SCHEMA_VERSION, VERSION,
                COMMIT_TOKENIZATION_MODE, requireMode(mode).wireValue(),
                COMMIT_GENERATION_ID, generationId.trim());
    }

    private static TokenizationMode requireMode(TokenizationMode mode) {
        if (mode == null) {
            // Defaulting here would write a stamp that describes the analyzer nobody chose, which is
            // worse than failing: the index would then VALIDATE against a mode it was not built with.
            throw new IllegalArgumentException("tokenization mode is required to stamp an index commit");
        }
        return mode;
    }

    /**
     * Feature 351: the schema version is checked FIRST, so a pre-351 index reports its version rather
     * than a missing stamp — the version is the accurate diagnosis, and "no tokenizationMode key" would
     * be a confusing way to say "built before this feature existed".
     *
     * <p>An ABSENT stamp at the current version is UNSUPPORTED, never defaulted to
     * {@link TokenizationMode#LEGACY}. After the bump no supported index can lack it, so absence means
     * a corrupt or hand-edited commit — and defaulting it would serve exactly the disagreeing analyzer
     * the stamp exists to prevent.
     */
    static void validateSupported(Directory directory, Path workspace, TokenizationMode expectedMode) {
        try (DirectoryReader reader = DirectoryReader.open(directory)) {
            Map<String, String> userData = reader.getIndexCommit().getUserData();
            String actual = userData.get(COMMIT_SCHEMA_VERSION);
            if (!VERSION.equals(actual)) {
                throw LuceneArtifactSearchException.load(workspace,
                        "Unsupported Lucene artifact index schema/version: " + actual);
            }
            String stamped = userData.get(COMMIT_TOKENIZATION_MODE);
            TokenizationMode stampedMode = TokenizationMode.fromWireValueOrNull(stamped);
            if (stampedMode == null) {
                throw LuceneArtifactSearchException.load(workspace,
                        "Unsupported Lucene artifact index tokenization mode: " + stamped
                                + " (expected one of " + TokenizationMode.acceptedValues() + ")");
            }
            if (stampedMode != requireMode(expectedMode)) {
                throw LuceneArtifactSearchException.load(workspace,
                        "Lucene artifact index tokenization mode mismatch: index was built as "
                                + stampedMode.wireValue() + " but the active profile selects "
                                + expectedMode.wireValue() + "; re-index to rebuild it");
            }
        } catch (LuceneArtifactSearchException ex) {
            throw ex;
        } catch (IOException ex) {
            throw LuceneArtifactSearchException.load(workspace, ex);
        }
    }
}
