package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContentSourceStatus;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.SearchContentTokens;
import io.effective.retrieval.core.api.model.SearchLiteralFields;
import io.effective.retrieval.core.api.model.SearchableText;
import io.effective.retrieval.core.api.model.SearchWeightedFields;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.api.model.SourceLocationDeriver;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.api.model.structural.StructuralSearchDiagnosticCodes;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.IndexableField;

final class ArtifactSearchDocument {
    private ArtifactSearchDocument() {
    }

    static Document fromArtifact(Artifact artifact) {
        return fromArtifact(artifact, artifact.generationId());
    }

    static Document fromArtifact(Artifact artifact, String generationId) {
        return fromArtifact(artifact, generationId, Map.of(), null);
    }

    /**
     * Feature 272: the generic, registry-driven {@code attr.<key>} index path. {@code projection} is the
     * boundary-safe {@code kind -> declared attributes} map (core-api records); the document gains one
     * {@code attr.<key>} keyword field per declared SINGLE attribute and one per element for a MULTI
     * attribute. A non-scalar runtime value is SKIPPED (never indexed) and reported to {@code diagnostics}
     * (when non-null) with the stable {@code non_scalar_attribute} code — the corpus is never aborted.
     */
    static Document fromArtifact(Artifact artifact, String generationId,
            Map<String, List<StructuralAttribute>> projection, Consumer<Diagnostic> diagnostics) {
        Document document = fromFields(
                artifact.id(),
                artifact.kind(),
                artifact.module(),
                artifact.producer(),
                generationId,
                artifact.sourceLocation(),
                artifact.name(),
                artifact.qualifiedName(),
                artifact.summary(),
                SearchableText.indexed(artifact),
                ResponseConfidenceCalculator.confidenceFromEvidence(artifact.evidence()).name(),
                artifact.fields());
        // Feature 127: derive structured coordinates at index time from primary evidence and store them
        // directly alongside the document — NOT threaded through the 13-arg fromFields choke point.
        SourceLocation loc = SourceLocationDeriver.derive(artifact);
        addKeyword(document, LuceneIndexSchema.PATH_RELATIVE, loc.path() != null ? loc.path() : "");
        addKeyword(document, LuceneIndexSchema.START_LINE, loc.startLine() != null ? loc.startLine().toString() : "");
        addKeyword(document, LuceneIndexSchema.END_LINE, loc.endLine() != null ? loc.endLine().toString() : "");
        addKeyword(document, LuceneIndexSchema.RANGE_PRECISION, loc.rangePrecision().name());
        addKeyword(document, LuceneIndexSchema.COORDINATE_SOURCE, loc.coordinateSource().name());
        // Feature 338: store the primary item's PRODUCER-CLAIMED precision, taken from the same
        // evidence().getFirst() that SourceLocationDeriver consults above. An artifact with no
        // evidence declares nothing and stores nothing — reaching for a first element that is not
        // there would turn an honest absence into a crash on the write path.
        addKeyword(document, LuceneIndexSchema.EVIDENCE_PRECISION, declaredPrecision(artifact));
        // Feature 144: a plugin-declared multi-valued content-token field — added OUTSIDE the scalar
        // fromFields choke point (which would stringify a List to "[a, b]"), mirroring the 127 pattern.
        addContentTokens(document, artifact.fields());
        // Feature 146: the plugin-declared DEFINING subset (which content tokens this artifact defines).
        addDefiningContentTokens(document, artifact.fields());
        // Feature 148: generic plugin-declared source status for CONTENT evidence.
        addContentSourceStatus(document, artifact.fields());
        // Feature 472: the stored-only literal content the BM25 verbatim-token support reads.
        addLiteralText(document, SearchLiteralFields.literalText(artifact.fields()));
        // Feature 272: the generic registry-driven structural-attribute loop (attr.<key>).
        addStructuralAttributes(document, artifact, projection, diagnostics);
        return document;
    }

    /**
     * Feature 272: index {@code attr.<key>} keyword fields for the artifact's declared structural
     * attributes. Generic and registry-driven (NOT a per-plugin add*Metadata block): for each declared
     * attribute of the artifact's kind it resolves the value (top-level component then {@code fields}),
     * indexes a scalar as one keyword field (SINGLE) or each element as a keyword field (MULTI), and
     * skips+diagnoses a non-scalar value.
     */
    private static void addStructuralAttributes(Document document, Artifact artifact,
            Map<String, List<StructuralAttribute>> projection, Consumer<Diagnostic> diagnostics) {
        if (projection == null || projection.isEmpty()) {
            return;
        }
        List<StructuralAttribute> declared = projection.get(artifact.kind());
        if (declared == null || declared.isEmpty()) {
            return;
        }
        for (StructuralAttribute attribute : declared) {
            Object value = resolveValue(artifact, attribute.attribute());
            if (value == null) {
                continue;
            }
            if (attribute.cardinality() == Cardinality.MULTI && value instanceof Collection<?> collection) {
                for (Object element : collection) {
                    if (element == null) {
                        continue;
                    }
                    if (!isScalar(element)) {
                        emitNonScalar(diagnostics, artifact, attribute.attribute());
                        // One non-scalar element taints the whole attribute (the field shape is wrong);
                        // skip the rest of this attribute for this artifact (one diagnostic per attribute).
                        break;
                    }
                    String token = String.valueOf(element);
                    if (!token.isBlank()) {
                        addAttrKeyword(document, attribute.attribute(), token);
                    }
                }
            } else if (isScalar(value)) {
                String token = String.valueOf(value);
                if (!token.isBlank()) {
                    addAttrKeyword(document, attribute.attribute(), token);
                }
            } else {
                // SINGLE non-scalar (Map/nested) or MULTI declared but value is a non-collection
                // non-scalar — skip + diagnose; never abort.
                emitNonScalar(diagnostics, artifact, attribute.attribute());
            }
        }
    }

    /**
     * Feature 272 {@code resolveValue} (critique I1): a declared attribute may name a TOP-LEVEL
     * {@link Artifact} component ({@code name}/{@code qualifiedName}) that is NOT a {@code fields} key.
     * Check the fixed top-level component set first, then the {@code fields} map.
     */
    private static Object resolveValue(Artifact artifact, String attribute) {
        switch (attribute) {
            case "name":
                return artifact.name();
            case "qualifiedName":
                return artifact.qualifiedName();
            default:
                Map<String, Object> fields = artifact.fields();
                return fields == null ? null : fields.get(attribute);
        }
    }

    /** A string-able scalar the generic loop can index: String/Number/Boolean/enum. */
    private static boolean isScalar(Object value) {
        return value instanceof CharSequence
                || value instanceof Number
                || value instanceof Boolean
                || value instanceof Enum<?>;
    }

    private static void addAttrKeyword(Document document, String attribute, String value) {
        document.add(new StringField(LuceneIndexSchema.attrField(attribute), value, Field.Store.YES));
    }

    private static void emitNonScalar(Consumer<Diagnostic> diagnostics, Artifact artifact, String attribute) {
        if (diagnostics == null) {
            return;
        }
        diagnostics.accept(new Diagnostic(
                StructuralSearchDiagnosticCodes.NON_SCALAR_ATTRIBUTE,
                DiagnosticSeverity.WARN,
                "Declared structural attribute '" + attribute + "' on artifact '" + artifact.id()
                        + "' (kind " + artifact.kind() + ") has a non-scalar value; skipped from the attr.<key> index.",
                List.of(artifact.id()),
                artifact.sourceLocation(),
                List.of(),
                "Declare only scalar or list-of-scalar attributes structural, or fix the producer's value shape.",
                artifact.generationId(),
                "core-runtime",
                Map.of("kind", artifact.kind(), "attribute", attribute)));
    }

    static Document fromStoredFields(Document stored) {
        Document document = fromFields(
                stored.get(LuceneIndexSchema.ID),
                stored.get(LuceneIndexSchema.KIND),
                stored.get(LuceneIndexSchema.MODULE),
                stored.get(LuceneIndexSchema.PRODUCER),
                stored.get(LuceneIndexSchema.GENERATION_ID),
                stored.get(LuceneIndexSchema.SOURCE_LOCATION),
                stored.get(LuceneIndexSchema.NAME),
                stored.get(LuceneIndexSchema.QUALIFIED_NAME),
                stored.get(LuceneIndexSchema.SUMMARY),
                stored.get(LuceneIndexSchema.SEARCHABLE_TEXT),
                stored.get(LuceneIndexSchema.CONFIDENCE),
                storedFields(stored));
        // Feature 127: copy the 5 structured coordinate fields (stored directly alongside, not in fromFields)
        addKeyword(document, LuceneIndexSchema.PATH_RELATIVE, stored.get(LuceneIndexSchema.PATH_RELATIVE));
        addKeyword(document, LuceneIndexSchema.START_LINE, stored.get(LuceneIndexSchema.START_LINE));
        addKeyword(document, LuceneIndexSchema.END_LINE, stored.get(LuceneIndexSchema.END_LINE));
        addKeyword(document, LuceneIndexSchema.RANGE_PRECISION, stored.get(LuceneIndexSchema.RANGE_PRECISION));
        addKeyword(document, LuceneIndexSchema.COORDINATE_SOURCE, stored.get(LuceneIndexSchema.COORDINATE_SOURCE));
        // Feature 338: this copy is an EXPLICIT field list, so a field written only in fromArtifact
        // survives indexing and vanishes on save. Its one production caller is
        // LuceneArtifactSearch.save, which no index->serve round-trip cell exercises.
        addKeyword(document, LuceneIndexSchema.EVIDENCE_PRECISION,
                stored.get(LuceneIndexSchema.EVIDENCE_PRECISION));
        // Feature 144: round-trip ALL values of the multi-valued content-token field (already
        // normalized when first indexed) through the save->load copy path.
        for (String token : stored.getValues(LuceneIndexSchema.CONTENT_TOKEN_NORMALIZED)) {
            if (token != null && !token.isBlank()) {
                document.add(new StringField(LuceneIndexSchema.CONTENT_TOKEN_NORMALIZED, token, Field.Store.YES));
            }
        }
        // Feature 146: round-trip the DEFINING content-token field (already normalized when first indexed).
        for (String token : stored.getValues(LuceneIndexSchema.DEFINING_CONTENT_TOKEN_NORMALIZED)) {
            if (token != null && !token.isBlank()) {
                document.add(new StringField(LuceneIndexSchema.DEFINING_CONTENT_TOKEN_NORMALIZED, token, Field.Store.YES));
            }
        }
        addContentSourceStatus(document, stored.get(LuceneIndexSchema.CONTENT_SOURCE_STATUS));
        // Feature 472: an explicit copy like the ones above, or save would drop the literal content.
        addLiteralText(document, stored.get(LuceneIndexSchema.LITERAL_TEXT));
        // Feature 272: round-trip every stored attr.<key> field (single- and multi-valued) through the
        // save->load copy path generically — driven by the reserved attr.* prefix, NOT a per-attribute
        // allowlist (the registry is not available here; the prefix is the contract). Values are exact
        // keyword tokens, copied verbatim.
        for (IndexableField field : stored.getFields()) {
            if (LuceneIndexSchema.isAttrField(field.name())) {
                String value = field.stringValue();
                if (value != null) {
                    document.add(new StringField(field.name(), value, Field.Store.YES));
                }
            }
        }
        return document;
    }

    static Artifact toArtifact(Document stored) {
        String producer = stored.get(LuceneIndexSchema.PRODUCER);
        String sourceLocation = stored.get(LuceneIndexSchema.SOURCE_LOCATION);
        // Feature 149 C-2: read the structured coordinate fields stored by Feature 127 so that
        // line-anchored artifacts (java.method, java.class, db.table, config.property) carry
        // their REAL numeric lineStart/lineEnd in the reconstructed Evidence — NOT null.
        // Real plugins store a bare path in SOURCE_LOCATION and lines in separate START_LINE/
        // END_LINE fields; encoding the range in a ":L<s>-L<e>" SOURCE_LOCATION suffix was
        // NEVER how real plugins work (that was a synthetic test pattern only).
        String pathRelative = stored.get(LuceneIndexSchema.PATH_RELATIVE);
        String evidenceSourcePath = (pathRelative != null && !pathRelative.isBlank())
                ? pathRelative
                : (sourceLocation != null && !sourceLocation.isBlank() ? sourceLocation : "unknown");
        Integer lineStart = parseStoredInt(stored.get(LuceneIndexSchema.START_LINE));
        Integer lineEnd = parseStoredInt(stored.get(LuceneIndexSchema.END_LINE));
        Evidence evidence = new Evidence(
                producer == null || producer.isBlank() ? "lucene-artifact-search" : producer,
                evidenceSourcePath,
                lineStart,
                lineEnd,
                stored.get(LuceneIndexSchema.NAME),
                "Stored Lucene artifact lookup",
                confidence(stored.get(LuceneIndexSchema.CONFIDENCE)),
                // Feature 338: REPLAY the producer's declared precision. This site must never derive
                // a member from the line shape it happens to read back — a document whose stored
                // field is absent (an index written before this feature) states nothing, and giving
                // it a member here would manufacture a confident locality claim for every artifact
                // served out of the index.
                storedPrecision(stored.get(LuceneIndexSchema.EVIDENCE_PRECISION)));
        Map<String, Object> fields = new LinkedHashMap<>();
        String architecturalRole = stored.get(LuceneIndexSchema.ARCHITECTURAL_ROLE);
        if (architecturalRole != null && !architecturalRole.isBlank()) {
            fields.put(ArchitecturalRole.FIELD, architecturalRole);
        }
        addStoredString(fields, stored, LuceneIndexSchema.LEGACY_ID);
        addStoredString(fields, stored, LuceneIndexSchema.TABLE_ORIGINAL);
        addStoredString(fields, stored, LuceneIndexSchema.TABLE_NORMALIZED);
        addStoredBoolean(fields, stored, LuceneIndexSchema.TABLE_QUOTED);
        addStoredString(fields, stored, LuceneIndexSchema.SCHEMA_ORIGINAL);
        addStoredString(fields, stored, LuceneIndexSchema.SCHEMA_NORMALIZED);
        addStoredBoolean(fields, stored, LuceneIndexSchema.SCHEMA_QUOTED);
        addStoredBoolean(fields, stored, LuceneIndexSchema.SCHEMA_MISSING);
        addStoredString(fields, stored, LuceneIndexSchema.CATALOG_ORIGINAL);
        addStoredString(fields, stored, LuceneIndexSchema.CATALOG_NORMALIZED);
        addStoredBoolean(fields, stored, LuceneIndexSchema.CATALOG_QUOTED);
        addStoredBoolean(fields, stored, LuceneIndexSchema.CATALOG_MISSING);
        addStoredString(fields, stored, LuceneIndexSchema.QUALIFIER_SOURCE);
        ContentSourceStatus sourceStatus = contentSourceStatus(stored.get(LuceneIndexSchema.CONTENT_SOURCE_STATUS));
        if (sourceStatus != ContentSourceStatus.UNSPECIFIED) {
            fields.put(SearchContentTokens.SOURCE_STATUS_FIELD, sourceStatus.name());
        }
        addSpringDataStored(fields, stored);
        addMavenStored(fields, stored);
        addVersionStored(fields, stored);
        addDocStored(fields, stored);
        addJavadocStored(fields, stored);
        addDocSectionStored(fields, stored);
        return new Artifact(
                stored.get(LuceneIndexSchema.ID),
                stored.get(LuceneIndexSchema.KIND),
                stored.get(LuceneIndexSchema.MODULE),
                stored.get(LuceneIndexSchema.NAME),
                stored.get(LuceneIndexSchema.QUALIFIED_NAME),
                stored.get(LuceneIndexSchema.SUMMARY),
                stored.get(LuceneIndexSchema.SEARCHABLE_TEXT),
                sourceLocation,
                fields,
                producer,
                stored.get(LuceneIndexSchema.GENERATION_ID),
                List.of(evidence));
    }

    private static Document fromFields(
            String id,
            String kind,
            String module,
            String producer,
            String generationId,
            String sourceLocation,
            String name,
            String qualifiedName,
            String summary,
            String searchableText,
            String confidence,
            Map<String, Object> fields
    ) {
        Document document = new Document();
        String safeQualifiedName = qualifiedName == null ? "" : qualifiedName;
        String safeSourceLocation = sourceLocation == null ? "" : sourceLocation;
        String architecturalRole = stringField(fields, ArchitecturalRole.FIELD);
        addKeyword(document, LuceneIndexSchema.ID, id);
        addKeyword(document, LuceneIndexSchema.ID_NORMALIZED, LuceneIndexSchema.normalize(id));
        addKeyword(document, LuceneIndexSchema.KIND, kind);
        addKeyword(document, LuceneIndexSchema.MODULE, module);
        addKeyword(document, LuceneIndexSchema.PRODUCER, producer);
        addKeyword(document, LuceneIndexSchema.GENERATION_ID, generationId);
        addKeyword(document, LuceneIndexSchema.SOURCE_LOCATION, safeSourceLocation);
        addKeyword(document, LuceneIndexSchema.NAME, name);
        addKeyword(document, LuceneIndexSchema.NAME_NORMALIZED, LuceneIndexSchema.normalize(name));
        addKeyword(document, LuceneIndexSchema.QUALIFIED_NAME, safeQualifiedName);
        addKeyword(document, LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED, LuceneIndexSchema.normalize(safeQualifiedName));
        addKeyword(document, LuceneIndexSchema.SUMMARY, summary == null ? "" : summary);
        addKeyword(document, LuceneIndexSchema.CONFIDENCE, confidence == null || confidence.isBlank()
                ? Confidence.HEURISTIC.name()
                : confidence);
        addKeyword(document, LuceneIndexSchema.ARCHITECTURAL_ROLE, architecturalRole == null ? "" : architecturalRole);
        addKeyword(document, LuceneIndexSchema.TEST_SCOPE, isTestScope(safeSourceLocation) ? "true" : "false");
        addTableMetadata(document, fields);
        addSpringDataMetadata(document, fields);
        addMavenMetadata(document, fields);
        addVersionMetadata(document, fields);
        addDocMetadata(document, fields);
        addJavadocMetadata(document, fields, kind);
        addDocSectionMetadata(document, fields, kind);
        document.add(new TextField(LuceneIndexSchema.SEARCHABLE_TEXT, searchableText == null ? "" : searchableText,
                Field.Store.YES));
        addWeightedSearchFields(document, fields, searchableText);
        return document;
    }

    /**
     * Feature 092 (BM25F): derive the three analyzed, un-stored weighted search fields from the SAME
     * sources available on BOTH the index path ({@code fromArtifact→fromFields}, where {@code fields}
     * carries the plugin's raw {@code heading}/{@code headingPath}/{@code codeRefs}) AND the load path
     * ({@code fromStoredFields→fromFields}, where {@code addDocSectionStored} has re-populated those same
     * keys from the stored keyword fields). Because both paths converge here, the in-memory and reloaded
     * indexes are byte-equivalent for scoring (FR-010/FR-015 round-trip invariant).
     *
     * <p><b>Generic SDK seam (FR-004).</b> Each weighted field FIRST consults the plugin-agnostic
     * {@link SearchWeightedFields} SDK key ({@code searchHeading}/{@code searchBody}/{@code searchCodeRefs});
     * when that key is ABSENT it FALLS BACK to the legacy doc-meta source. This makes the seam real — ANY
     * plugin (not only Javadoc/Markdown) can route content into a weighted field by populating the SDK key
     * generically — while leaving the v1 (160/161) doc-artifact behavior byte-identical (those plugins do
     * not populate the SDK keys, so the doc-meta fallback fires unchanged).
     *
     * <ul>
     *   <li>{@code headingText} ← SDK {@code searchHeading}, else doc {@code heading} + {@code headingPath}
     *       (space-joined); empty otherwise.
     *   <li>{@code bodyText} ← SDK {@code searchBody}, else the SAME string passed as {@code searchableText}
     *       (so {@code body} aliases {@code searchableText} for code/non-doc artifacts and BM25F never
     *       double-counts it, FR-014).
     *   <li>{@code codeRefsText} ← SDK {@code searchCodeRefs}, else doc {@code codeRefs} (newline-joined);
     *       empty otherwise.
     * </ul>
     *
     * <p>All three are analyzed {@link TextField}s with {@link Field.Store#NO}; an empty source yields an
     * empty field (no terms, so no clause matches and no NaN).
     *
     * <p><b>Round-trip limitation.</b> The SDK keys are NOT persisted to dedicated stored fields, so the
     * {@code fromStoredFields→fromFields} reload path can only re-derive a weighted field from a stored
     * source. Doc artifacts (the v1 populators) round-trip via the doc-meta keys that
     * {@code addDocSectionStored} restores AND via {@code bodyText}'s {@code searchableText} alias (always
     * stored). A future non-doc plugin that populates ONLY an SDK key would, after save→load, fall back to
     * the doc-meta source on reload; if such a plugin needs reload-stable weighting it must also stash a
     * stored source (the same constraint every weighted field already has). The seam is fully effective on
     * the live index path (the path agents actually query before a snapshot exists).
     */
    private static void addWeightedSearchFields(Document document, Map<String, Object> fields,
            String searchableText) {
        document.add(new TextField(LuceneIndexSchema.HEADING_TEXT, weightedHeading(fields), Field.Store.NO));
        document.add(new TextField(LuceneIndexSchema.BODY_TEXT, weightedBody(fields, searchableText),
                Field.Store.NO));
        document.add(new TextField(LuceneIndexSchema.CODE_REFS_TEXT, weightedCodeRefs(fields), Field.Store.NO));
    }

    private static String weightedHeading(Map<String, Object> fields) {
        String sdk = stringField(fields, SearchWeightedFields.HEADING);
        if (!sdk.isEmpty()) {
            return sdk.trim();
        }
        String heading = stringField(fields, DOC_HEADING_KEY);
        String headingPath = stringField(fields, DOC_HEADING_PATH_KEY);
        return (heading + " " + headingPath).trim();
    }

    private static String weightedBody(Map<String, Object> fields, String searchableText) {
        Object sdk = fields == null ? null : fields.get(SearchWeightedFields.BODY);
        if (sdk != null) {
            String value = String.valueOf(sdk);
            if (!value.isEmpty()) {
                return value;
            }
        }
        return searchableText == null ? "" : searchableText;
    }

    private static String weightedCodeRefs(Map<String, Object> fields) {
        Object sdk = fields == null ? null : fields.get(SearchWeightedFields.CODE_REFS);
        if (sdk != null) {
            return joinWeightedValue(sdk);
        }
        Object value = fields == null ? null : fields.get(DOC_CODE_REFS_KEY);
        return value == null ? "" : joinWeightedValue(value);
    }

    private static String joinWeightedValue(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().filter(java.util.Objects::nonNull).map(String::valueOf)
                    .collect(java.util.stream.Collectors.joining(LuceneIndexSchema.WEIGHTED_FIELD_DELIMITER));
        }
        return String.valueOf(value);
    }

    /** Delegates to {@link io.effective.retrieval.core.api.model.TestScopePredicate} — the ONE definition. */
    static boolean isTestScope(String sourceLocation) {
        return io.effective.retrieval.core.api.model.TestScopePredicate.isTestSourceLocation(sourceLocation);
    }

    private static Map<String, Object> storedFields(Document stored) {
        Map<String, Object> fields = new LinkedHashMap<>();
        addStoredString(fields, stored, LuceneIndexSchema.ARCHITECTURAL_ROLE);
        addStoredString(fields, stored, LuceneIndexSchema.LEGACY_ID);
        addStoredString(fields, stored, LuceneIndexSchema.TABLE_ORIGINAL);
        addStoredString(fields, stored, LuceneIndexSchema.TABLE_NORMALIZED);
        addStoredBoolean(fields, stored, LuceneIndexSchema.TABLE_QUOTED);
        addStoredString(fields, stored, LuceneIndexSchema.SCHEMA_ORIGINAL);
        addStoredString(fields, stored, LuceneIndexSchema.SCHEMA_NORMALIZED);
        addStoredBoolean(fields, stored, LuceneIndexSchema.SCHEMA_QUOTED);
        addStoredBoolean(fields, stored, LuceneIndexSchema.SCHEMA_MISSING);
        addStoredString(fields, stored, LuceneIndexSchema.CATALOG_ORIGINAL);
        addStoredString(fields, stored, LuceneIndexSchema.CATALOG_NORMALIZED);
        addStoredBoolean(fields, stored, LuceneIndexSchema.CATALOG_QUOTED);
        addStoredBoolean(fields, stored, LuceneIndexSchema.CATALOG_MISSING);
        addStoredString(fields, stored, LuceneIndexSchema.QUALIFIER_SOURCE);
        addSpringDataStored(fields, stored);
        addMavenStored(fields, stored);
        addVersionStored(fields, stored);
        addDocStored(fields, stored);
        addJavadocStored(fields, stored);
        addDocSectionStored(fields, stored);
        return fields;
    }

    private static void addTableMetadata(Document document, Map<String, Object> fields) {
        addMetadata(document, fields, LuceneIndexSchema.LEGACY_ID);
        String legacyId = stringField(fields, LuceneIndexSchema.LEGACY_ID);
        if (legacyId != null && !legacyId.isBlank()) {
            addKeyword(document, LuceneIndexSchema.LEGACY_ID_NORMALIZED, LuceneIndexSchema.normalize(legacyId));
        } else {
            addKeyword(document, LuceneIndexSchema.LEGACY_ID_NORMALIZED, "");
        }
        addMetadata(document, fields, LuceneIndexSchema.TABLE_ORIGINAL);
        addMetadata(document, fields, LuceneIndexSchema.TABLE_NORMALIZED);
        addMetadata(document, fields, LuceneIndexSchema.TABLE_QUOTED);
        addMetadata(document, fields, LuceneIndexSchema.SCHEMA_ORIGINAL);
        addMetadata(document, fields, LuceneIndexSchema.SCHEMA_NORMALIZED);
        addMetadata(document, fields, LuceneIndexSchema.SCHEMA_QUOTED);
        addMetadata(document, fields, LuceneIndexSchema.SCHEMA_MISSING);
        addMetadata(document, fields, LuceneIndexSchema.CATALOG_ORIGINAL);
        addMetadata(document, fields, LuceneIndexSchema.CATALOG_NORMALIZED);
        addMetadata(document, fields, LuceneIndexSchema.CATALOG_QUOTED);
        addMetadata(document, fields, LuceneIndexSchema.CATALOG_MISSING);
        addMetadata(document, fields, LuceneIndexSchema.QUALIFIER_SOURCE);
    }

    private static void addMetadata(Document document, Map<String, Object> fields, String name) {
        addKeyword(document, name, stringField(fields, name));
    }

    // Feature 154: the artifact-field keys minted by the spring-data-jpa plugin on springdata.repository.
    // Defined here (not depended on from the plugin) so the Lucene module stays plugin-agnostic; the
    // explicit-key approach is drift-safe (a generic all-fields round-trip would surface previously-dropped
    // fields on other plugins and break the OpenMRS byte-identical drift gate — SC-008).
    private static final String SPRINGDATA_ENTITY_TYPE_KEY = "entityType";
    private static final String SPRINGDATA_MARKER_TYPE_KEY = "markerType";
    private static final String SPRINGDATA_BASE_REPOSITORIES_KEY = "baseRepositories";
    private static final String SPRINGDATA_TEST_SCOPE_KEY = "testScope";
    private static final String SPRINGDATA_UNRESOLVED_REASON_KEY = "unresolvedReason";

    /**
     * Feature 154: persist the springdata.repository fields explicitly. A document that does not carry
     * these keys (every non-spring-data artifact) stores nothing — only the marker presence drives the
     * round-trip — so other plugins' served artifacts are byte-identical to before (drift gate SC-008).
     * {@code entityType}/{@code markerType}/{@code unresolvedReason} are scalar strings; {@code testScope}
     * is a boolean always stored when the marker fields are present so {@code false} and {@code true} both
     * round-trip distinguishably; {@code baseRepositories} is a LIST joined on a newline (a char absent
     * from FQNs) preserving walk order.
     */
    private static void addSpringDataMetadata(Document document, Map<String, Object> fields) {
        if (fields == null || !fields.containsKey(SPRINGDATA_MARKER_TYPE_KEY)) {
            return;
        }
        addKeyword(document, LuceneIndexSchema.SPRINGDATA_ENTITY_TYPE, stringField(fields, SPRINGDATA_ENTITY_TYPE_KEY));
        addKeyword(document, LuceneIndexSchema.SPRINGDATA_MARKER_TYPE, stringField(fields, SPRINGDATA_MARKER_TYPE_KEY));
        addKeyword(document, LuceneIndexSchema.SPRINGDATA_BASE_REPOSITORIES, joinBaseRepositories(fields));
        // Always stored (absent-is-false would be indistinguishable from an unstored field) so the
        // boolean round-trips both values.
        Object testScope = fields.get(SPRINGDATA_TEST_SCOPE_KEY);
        addKeyword(document, LuceneIndexSchema.SPRINGDATA_TEST_SCOPE,
                Boolean.parseBoolean(String.valueOf(testScope)) ? "true" : "false");
        // unresolvedReason is present only on the unresolved-entity path; store it only when present.
        if (fields.containsKey(SPRINGDATA_UNRESOLVED_REASON_KEY)) {
            addKeyword(document, LuceneIndexSchema.SPRINGDATA_UNRESOLVED_REASON,
                    stringField(fields, SPRINGDATA_UNRESOLVED_REASON_KEY));
        }
    }

    private static String joinBaseRepositories(Map<String, Object> fields) {
        Object value = fields.get(SPRINGDATA_BASE_REPOSITORIES_KEY);
        if (!(value instanceof List<?> list)) {
            return "";
        }
        return list.stream().map(String::valueOf).collect(
                java.util.stream.Collectors.joining(LuceneIndexSchema.SPRINGDATA_LIST_DELIMITER));
    }

    /**
     * Feature 154: restore the springdata.repository fields. The presence of the stored marker field
     * gates the whole block; a document with no stored marker (every non-spring-data artifact) adds
     * nothing, so its reconstructed {@code fields} map is identical to before this feature.
     */
    private static void addSpringDataStored(Map<String, Object> fields, Document stored) {
        String markerType = stored.get(LuceneIndexSchema.SPRINGDATA_MARKER_TYPE);
        if (markerType == null) {
            return;
        }
        fields.put(SPRINGDATA_ENTITY_TYPE_KEY, orEmpty(stored.get(LuceneIndexSchema.SPRINGDATA_ENTITY_TYPE)));
        fields.put(SPRINGDATA_MARKER_TYPE_KEY, markerType);
        fields.put(SPRINGDATA_BASE_REPOSITORIES_KEY, splitBaseRepositories(
                stored.get(LuceneIndexSchema.SPRINGDATA_BASE_REPOSITORIES)));
        fields.put(SPRINGDATA_TEST_SCOPE_KEY,
                Boolean.parseBoolean(stored.get(LuceneIndexSchema.SPRINGDATA_TEST_SCOPE)));
        String unresolvedReason = stored.get(LuceneIndexSchema.SPRINGDATA_UNRESOLVED_REASON);
        if (unresolvedReason != null && !unresolvedReason.isBlank()) {
            fields.put(SPRINGDATA_UNRESOLVED_REASON_KEY, unresolvedReason);
        }
    }

    private static List<String> splitBaseRepositories(String stored) {
        if (stored == null || stored.isEmpty()) {
            return List.of();
        }
        return List.of(stored.split(LuceneIndexSchema.SPRINGDATA_LIST_DELIMITER, -1));
    }

    // Feature 155: the build.maven.module field keys minted by the maven plugin. Defined here (not depended
    // on from the plugin) so the Lucene module stays plugin-agnostic; the explicit-key approach is drift-safe
    // (a generic all-fields round-trip would surface previously-dropped fields on other plugins and break the
    // OpenMRS byte-identical drift gate — SC-008). modulePath is the always-present marker key.
    private static final String MAVEN_GROUP_ID_KEY = "groupId";
    private static final String MAVEN_ARTIFACT_ID_KEY = "artifactId";
    private static final String MAVEN_VERSION_KEY = "version";
    private static final String MAVEN_PACKAGING_KEY = "packaging";
    private static final String MAVEN_MODULE_PATH_KEY = "modulePath";
    private static final String MAVEN_PARENT_GA_KEY = "parentGa";
    private static final String MAVEN_REACTOR_ROOT_KEY = "reactorRoot";
    private static final String MAVEN_VERSION_LITERAL_KEY = "versionLiteral";

    /**
     * Feature 155: persist the build.maven.module fields explicitly, gated on the always-present
     * {@code modulePath} marker (the 154 pattern). All eight fields are scalars. The two booleans
     * ({@code reactorRoot}/{@code versionLiteral}) are always stored when the marker is present so both
     * {@code true} and {@code false} round-trip distinguishably; {@code parentGa} is stored only when present
     * (a null parent → absent → restored null). A non-maven artifact (no {@code modulePath} key) stores
     * nothing → byte-identical to before (drift gate SC-008).
     */
    private static void addMavenMetadata(Document document, Map<String, Object> fields) {
        if (fields == null || !fields.containsKey(MAVEN_MODULE_PATH_KEY)
                || !fields.containsKey(MAVEN_GROUP_ID_KEY)) {
            return;
        }
        addKeyword(document, LuceneIndexSchema.MAVEN_GROUP_ID, stringField(fields, MAVEN_GROUP_ID_KEY));
        addKeyword(document, LuceneIndexSchema.MAVEN_ARTIFACT_ID, stringField(fields, MAVEN_ARTIFACT_ID_KEY));
        addKeyword(document, LuceneIndexSchema.MAVEN_VERSION, stringField(fields, MAVEN_VERSION_KEY));
        addKeyword(document, LuceneIndexSchema.MAVEN_PACKAGING, stringField(fields, MAVEN_PACKAGING_KEY));
        addKeyword(document, LuceneIndexSchema.MAVEN_MODULE_PATH, stringField(fields, MAVEN_MODULE_PATH_KEY));
        if (fields.containsKey(MAVEN_PARENT_GA_KEY)) {
            addKeyword(document, LuceneIndexSchema.MAVEN_PARENT_GA, stringField(fields, MAVEN_PARENT_GA_KEY));
        }
        addKeyword(document, LuceneIndexSchema.MAVEN_REACTOR_ROOT,
                Boolean.parseBoolean(String.valueOf(fields.get(MAVEN_REACTOR_ROOT_KEY))) ? "true" : "false");
        addKeyword(document, LuceneIndexSchema.MAVEN_VERSION_LITERAL,
                Boolean.parseBoolean(String.valueOf(fields.get(MAVEN_VERSION_LITERAL_KEY))) ? "true" : "false");
    }

    /**
     * Feature 155: restore the build.maven.module fields, gated on a stored {@code MAVEN_MODULE_PATH} marker.
     * A document with no stored marker (every non-maven artifact) adds nothing, so its reconstructed
     * {@code fields} map is identical to before this feature.
     */
    private static void addMavenStored(Map<String, Object> fields, Document stored) {
        String modulePath = stored.get(LuceneIndexSchema.MAVEN_MODULE_PATH);
        if (modulePath == null) {
            return;
        }
        fields.put(MAVEN_GROUP_ID_KEY, orEmpty(stored.get(LuceneIndexSchema.MAVEN_GROUP_ID)));
        fields.put(MAVEN_ARTIFACT_ID_KEY, orEmpty(stored.get(LuceneIndexSchema.MAVEN_ARTIFACT_ID)));
        fields.put(MAVEN_VERSION_KEY, orEmpty(stored.get(LuceneIndexSchema.MAVEN_VERSION)));
        fields.put(MAVEN_PACKAGING_KEY, orEmpty(stored.get(LuceneIndexSchema.MAVEN_PACKAGING)));
        fields.put(MAVEN_MODULE_PATH_KEY, modulePath);
        String parentGa = stored.get(LuceneIndexSchema.MAVEN_PARENT_GA);
        if (parentGa != null && !parentGa.isBlank()) {
            fields.put(MAVEN_PARENT_GA_KEY, parentGa);
        }
        fields.put(MAVEN_REACTOR_ROOT_KEY, Boolean.parseBoolean(stored.get(LuceneIndexSchema.MAVEN_REACTOR_ROOT)));
        fields.put(MAVEN_VERSION_LITERAL_KEY,
                Boolean.parseBoolean(stored.get(LuceneIndexSchema.MAVEN_VERSION_LITERAL)));
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value;
    }

    // Feature 122: the three compact jpa.entity version-band field keys stamped by the jpa-hibernate plugin
    // (FrameworkSelection.compactProjection). Defined here (not depended on from the plugin) so the Lucene
    // module stays plugin-agnostic; the explicit-key approach is drift-safe (the 154/155 precedent). All three
    // are plain Strings; frameworkDecisionId is the always-present marker key gating the whole block.
    private static final String VERSION_BAND_KEY = "versionBand";
    private static final String VERSION_CONFIDENCE_KEY = "versionConfidence";
    private static final String FRAMEWORK_DECISION_ID_KEY = "frameworkDecisionId";

    /**
     * Feature 122: persist the jpa.entity version-band compact fields explicitly, gated on the always-present
     * {@code frameworkDecisionId} marker (the 154/155 pattern). All three are plain Strings. A non-jpa.entity
     * artifact (no {@code frameworkDecisionId} key) stores nothing → byte-identical to before (additive-zero
     * drift gate). No javax/jakarta logic — these are just three opaque string field keys.
     */
    private static void addVersionMetadata(Document document, Map<String, Object> fields) {
        if (fields == null || !fields.containsKey(FRAMEWORK_DECISION_ID_KEY)) {
            return;
        }
        addKeyword(document, LuceneIndexSchema.VERSION_BAND, stringField(fields, VERSION_BAND_KEY));
        addKeyword(document, LuceneIndexSchema.VERSION_CONFIDENCE, stringField(fields, VERSION_CONFIDENCE_KEY));
        addKeyword(document, LuceneIndexSchema.FRAMEWORK_DECISION_ID, stringField(fields, FRAMEWORK_DECISION_ID_KEY));
    }

    /**
     * Feature 122: restore the jpa.entity version-band compact fields, gated on a stored
     * {@code FRAMEWORK_DECISION_ID} marker. A document with no stored marker (every non-jpa.entity artifact)
     * adds nothing, so its reconstructed {@code fields} map is identical to before this feature.
     */
    private static void addVersionStored(Map<String, Object> fields, Document stored) {
        String frameworkDecisionId = stored.get(LuceneIndexSchema.FRAMEWORK_DECISION_ID);
        if (frameworkDecisionId == null) {
            return;
        }
        fields.put(VERSION_BAND_KEY, orEmpty(stored.get(LuceneIndexSchema.VERSION_BAND)));
        fields.put(VERSION_CONFIDENCE_KEY, orEmpty(stored.get(LuceneIndexSchema.VERSION_CONFIDENCE)));
        fields.put(FRAMEWORK_DECISION_ID_KEY, frameworkDecisionId);
    }

    // Feature 160: the GENERIC doc-trust field keys (Block 1) + javadoc-method field keys (Block 2)
    // minted by the javadoc plugin (and reused by 161/PDF for Block 1). Defined here (not depended on
    // from the plugin) so the Lucene module stays plugin-agnostic; the explicit-key approach is
    // drift-safe (a non-doc, non-"javadoc." artifact stores/restores nothing → byte-identical to
    // before, SC-004a/SC-008). docKind is the always-present GENERIC marker gating Block 1.
    private static final String DOC_KIND_KEY = "docKind";
    private static final String DOC_STATUS_KEY = "docStatus";
    private static final String DOC_TRUST_KEY = "docTrust";
    private static final String DOC_BODY_KEY = "docBody";
    private static final String DOC_CONTENT_TRUNCATED_KEY = "contentTruncated";
    private static final String DOC_LINE_APPROXIMATE_KEY = "lineApproximate";
    private static final String JAVADOC_PARAMS_KEY = "params";
    private static final String JAVADOC_RETURNS_KEY = "returns";
    private static final String JAVADOC_THROWS_KEY = "throwsDoc";
    private static final String JAVADOC_ANCHOR_ID_KEY = "anchorId";

    // Feature 161: the doc.section Block-2 artifact-field keys minted by the markdown plugin. Defined here
    // (not depended on from the plugin) so the Lucene module stays plugin-agnostic; the explicit-key
    // approach is drift-safe (a non-doc artifact stores/restores nothing → byte-identical, SC-008/SC-011).
    private static final String DOC_HEADING_KEY = "heading";
    private static final String DOC_HEADING_PATH_KEY = "headingPath";
    private static final String DOC_SECTION_ID_KEY = "sectionId";
    private static final String DOC_CODE_REFS_KEY = "codeRefs";
    private static final String DOC_SUPERSEDED_BY_KEY = "supersededBy";
    private static final String DOC_DATE_KEY = "docDate";
    private static final String DOC_TAGS_KEY = "docTags";
    private static final String DOC_TRUST_ADVISORY_KEY = "trustAdvisory";
    private static final String DOC_LIST_DELIMITER = "\n";

    /**
     * Feature 160 — Block 1 (GENERIC doc). Persist the doc-trust fields explicitly, gated on the
     * always-present {@code docKind} marker (any value — NOT javadoc-specific, so 161/PDF reuse this
     * unchanged). The two booleans ({@code contentTruncated}/{@code lineApproximate}) are ALWAYS stored
     * when {@code docKind} is present so {@code false} round-trips distinguishably from absent (the
     * springdata {@code testScope} precedent). A non-doc artifact (no {@code docKind}) stores nothing.
     */
    private static void addDocMetadata(Document document, Map<String, Object> fields) {
        if (fields == null || !fields.containsKey(DOC_KIND_KEY)) {
            return;
        }
        addKeyword(document, LuceneIndexSchema.DOC_KIND, stringField(fields, DOC_KIND_KEY));
        addKeyword(document, LuceneIndexSchema.DOC_STATUS, stringField(fields, DOC_STATUS_KEY));
        addKeyword(document, LuceneIndexSchema.DOC_TRUST, stringField(fields, DOC_TRUST_KEY));
        addKeyword(document, LuceneIndexSchema.DOC_BODY, stringField(fields, DOC_BODY_KEY));
        addKeyword(document, LuceneIndexSchema.DOC_CONTENT_TRUNCATED,
                Boolean.parseBoolean(String.valueOf(fields.get(DOC_CONTENT_TRUNCATED_KEY))) ? "true" : "false");
        addKeyword(document, LuceneIndexSchema.DOC_LINE_APPROXIMATE,
                Boolean.parseBoolean(String.valueOf(fields.get(DOC_LINE_APPROXIMATE_KEY))) ? "true" : "false");
    }

    /**
     * Feature 160 — Block 1 restore, gated on a stored {@code DOC_KIND} marker (any value). A document
     * with no stored marker (every non-doc artifact) adds nothing → byte-identical to before. The two
     * booleans are always stored when docKind is present, so they restore distinguishably.
     */
    private static void addDocStored(Map<String, Object> fields, Document stored) {
        String docKind = stored.get(LuceneIndexSchema.DOC_KIND);
        if (docKind == null) {
            return;
        }
        fields.put(DOC_KIND_KEY, docKind);
        fields.put(DOC_STATUS_KEY, orEmpty(stored.get(LuceneIndexSchema.DOC_STATUS)));
        fields.put(DOC_TRUST_KEY, orEmpty(stored.get(LuceneIndexSchema.DOC_TRUST)));
        fields.put(DOC_BODY_KEY, orEmpty(stored.get(LuceneIndexSchema.DOC_BODY)));
        fields.put(DOC_CONTENT_TRUNCATED_KEY,
                Boolean.parseBoolean(stored.get(LuceneIndexSchema.DOC_CONTENT_TRUNCATED)));
        fields.put(DOC_LINE_APPROXIMATE_KEY,
                Boolean.parseBoolean(stored.get(LuceneIndexSchema.DOC_LINE_APPROXIMATE)));
    }

    /**
     * Feature 160 — Block 2 (javadoc-method). Persist {@code params}/{@code returns}/{@code throwsDoc}/
     * {@code anchorId} explicitly, gated on the artifact KIND starting with {@code "javadoc."} (a
     * {@code javadoc.class} carries none of these → the gate stores only present keys). A non-{@code javadoc.}
     * artifact stores nothing.
     */
    private static void addJavadocMetadata(Document document, Map<String, Object> fields, String kind) {
        if (fields == null || kind == null || !kind.startsWith("javadoc.")) {
            return;
        }
        if (fields.containsKey(JAVADOC_PARAMS_KEY)) {
            addKeyword(document, LuceneIndexSchema.JAVADOC_PARAMS, stringField(fields, JAVADOC_PARAMS_KEY));
        }
        if (fields.containsKey(JAVADOC_RETURNS_KEY)) {
            addKeyword(document, LuceneIndexSchema.JAVADOC_RETURNS, stringField(fields, JAVADOC_RETURNS_KEY));
        }
        if (fields.containsKey(JAVADOC_THROWS_KEY)) {
            addKeyword(document, LuceneIndexSchema.JAVADOC_THROWS, stringField(fields, JAVADOC_THROWS_KEY));
        }
        if (fields.containsKey(JAVADOC_ANCHOR_ID_KEY)) {
            addKeyword(document, LuceneIndexSchema.JAVADOC_ANCHOR_ID, stringField(fields, JAVADOC_ANCHOR_ID_KEY));
        }
    }

    /**
     * Feature 160 — Block 2 restore. Restores only the javadoc-method keys that were stored (present);
     * a {@code javadoc.class} stored none → none are restored (asserted ABSENT on a restored class).
     */
    private static void addJavadocStored(Map<String, Object> fields, Document stored) {
        addStoredJavadocString(fields, stored, LuceneIndexSchema.JAVADOC_PARAMS, JAVADOC_PARAMS_KEY);
        addStoredJavadocString(fields, stored, LuceneIndexSchema.JAVADOC_RETURNS, JAVADOC_RETURNS_KEY);
        addStoredJavadocString(fields, stored, LuceneIndexSchema.JAVADOC_THROWS, JAVADOC_THROWS_KEY);
        addStoredJavadocString(fields, stored, LuceneIndexSchema.JAVADOC_ANCHOR_ID, JAVADOC_ANCHOR_ID_KEY);
    }

    private static void addStoredJavadocString(Map<String, Object> fields, Document stored,
            String storedName, String fieldKey) {
        String value = stored.get(storedName);
        if (value != null) {
            fields.put(fieldKey, value);
        }
    }

    /**
     * Feature 161 — doc.section Block 2. Persist the 8 doc.section served fields explicitly, gated on the
     * artifact KIND starting with {@code "doc."}. ALL 8 are ALWAYS stored when the gate fires (an absent/
     * empty value as {@code ""}, so empty round-trips DISTINGUISHABLY from absent — the Block-1
     * always-stored precedent). A {@code doc.file} carries empty heading/headingPath/sectionId but may
     * carry non-empty supersededBy/docDate/docTags/trustAdvisory. The two list fields (codeRefs/docTags)
     * are newline-joined (a newline cannot appear in a backtick span or a tag). A non-{@code doc.}
     * artifact stores nothing → byte-identical to before.
     */
    private static void addDocSectionMetadata(Document document, Map<String, Object> fields, String kind) {
        if (fields == null || kind == null || !kind.startsWith("doc.")) {
            return;
        }
        addKeyword(document, LuceneIndexSchema.DOC_HEADING, stringField(fields, DOC_HEADING_KEY));
        addKeyword(document, LuceneIndexSchema.DOC_HEADING_PATH, stringField(fields, DOC_HEADING_PATH_KEY));
        addKeyword(document, LuceneIndexSchema.DOC_SECTION_ID, stringField(fields, DOC_SECTION_ID_KEY));
        addKeyword(document, LuceneIndexSchema.DOC_CODE_REFS, joinDocList(fields, DOC_CODE_REFS_KEY));
        addKeyword(document, LuceneIndexSchema.DOC_SUPERSEDED_BY, stringField(fields, DOC_SUPERSEDED_BY_KEY));
        addKeyword(document, LuceneIndexSchema.DOC_DATE, stringField(fields, DOC_DATE_KEY));
        addKeyword(document, LuceneIndexSchema.DOC_TAGS, joinDocList(fields, DOC_TAGS_KEY));
        addKeyword(document, LuceneIndexSchema.DOC_TRUST_ADVISORY, stringField(fields, DOC_TRUST_ADVISORY_KEY));
    }

    /**
     * Feature 161 — doc.section Block 2 restore, gated by READING the stored {@code KIND} field
     * ({@code kind.startsWith("doc.")}) — KIND is always persisted and available at both restore sites
     * (this differs from 160's per-field-presence gate; reading KIND is the decided, unambiguous gate
     * since empties are stored as {@code ""} and so are always present on a doc. document). A non-doc
     * artifact restores nothing → byte-identical.
     */
    private static void addDocSectionStored(Map<String, Object> fields, Document stored) {
        String kind = stored.get(LuceneIndexSchema.KIND);
        if (kind == null || !kind.startsWith("doc.")) {
            return;
        }
        fields.put(DOC_HEADING_KEY, orEmpty(stored.get(LuceneIndexSchema.DOC_HEADING)));
        fields.put(DOC_HEADING_PATH_KEY, orEmpty(stored.get(LuceneIndexSchema.DOC_HEADING_PATH)));
        fields.put(DOC_SECTION_ID_KEY, orEmpty(stored.get(LuceneIndexSchema.DOC_SECTION_ID)));
        fields.put(DOC_CODE_REFS_KEY, splitDocList(stored.get(LuceneIndexSchema.DOC_CODE_REFS)));
        fields.put(DOC_SUPERSEDED_BY_KEY, orEmpty(stored.get(LuceneIndexSchema.DOC_SUPERSEDED_BY)));
        fields.put(DOC_DATE_KEY, orEmpty(stored.get(LuceneIndexSchema.DOC_DATE)));
        fields.put(DOC_TAGS_KEY, splitDocList(stored.get(LuceneIndexSchema.DOC_TAGS)));
        fields.put(DOC_TRUST_ADVISORY_KEY, orEmpty(stored.get(LuceneIndexSchema.DOC_TRUST_ADVISORY)));
    }

    private static String joinDocList(Map<String, Object> fields, String key) {
        Object value = fields.get(key);
        if (!(value instanceof List<?> list)) {
            return "";
        }
        return list.stream().map(String::valueOf)
                .collect(java.util.stream.Collectors.joining(DOC_LIST_DELIMITER));
    }

    private static List<String> splitDocList(String stored) {
        if (stored == null || stored.isEmpty()) {
            return List.of();
        }
        return List.of(stored.split(DOC_LIST_DELIMITER, -1));
    }

    /** Feature 472: the stored-only literal content, never analyzed; absent when there is none. */
    private static void addLiteralText(Document document, String literalText) {
        if (literalText != null && !literalText.isEmpty()) {
            document.add(new StoredField(LuceneIndexSchema.LITERAL_TEXT, literalText));
        }
    }

    /**
     * Feature 144: index each value of the plugin-declared {@link SearchContentTokens#FIELD} list as a
     * separate NORMALIZED value of the multi-valued {@code contentTokenNormalized} keyword field. Skips
     * a non-list value, null/blank elements, and an absent key (no empty-string token). Generic — no
     * knowledge of which plugin/kind populated it.
     */
    private static void addContentTokens(Document document, Map<String, Object> fields) {
        Object value = fields == null ? null : fields.get(SearchContentTokens.FIELD);
        if (!(value instanceof List<?> tokens)) {
            return;
        }
        for (Object item : tokens) {
            if (item == null) {
                continue;
            }
            String token = String.valueOf(item);
            if (!token.isBlank()) {
                document.add(new StringField(LuceneIndexSchema.CONTENT_TOKEN_NORMALIZED,
                        LuceneIndexSchema.normalize(token), Field.Store.YES));
            }
        }
    }

    /**
     * Feature 146: index each value of the plugin-declared {@link SearchContentTokens#DEFINING_FIELD}
     * list as a separate NORMALIZED value of {@code definingContentTokenNormalized}, using the SAME
     * normalization as {@link #addContentTokens} so a CONTENT match (matched against the normalized
     * content-token field) can be classified by set-membership. Generic — no plugin/kind knowledge.
     */
    private static void addDefiningContentTokens(Document document, Map<String, Object> fields) {
        Object value = fields == null ? null : fields.get(SearchContentTokens.DEFINING_FIELD);
        if (!(value instanceof List<?> tokens)) {
            return;
        }
        for (Object item : tokens) {
            if (item == null) {
                continue;
            }
            String token = String.valueOf(item);
            if (!token.isBlank()) {
                document.add(new StringField(LuceneIndexSchema.DEFINING_CONTENT_TOKEN_NORMALIZED,
                        LuceneIndexSchema.normalize(token), Field.Store.YES));
            }
        }
    }

    private static void addContentSourceStatus(Document document, Map<String, Object> fields) {
        Object value = fields == null ? null : fields.get(SearchContentTokens.SOURCE_STATUS_FIELD);
        addContentSourceStatus(document, value);
    }

    private static void addContentSourceStatus(Document document, Object value) {
        ContentSourceStatus status = contentSourceStatus(value);
        if (status != ContentSourceStatus.UNSPECIFIED) {
            document.add(new StringField(LuceneIndexSchema.CONTENT_SOURCE_STATUS, status.name(), Field.Store.YES));
        }
    }

    private static ContentSourceStatus contentSourceStatus(Object value) {
        if (value instanceof ContentSourceStatus status) {
            return status;
        }
        if (value == null) {
            return ContentSourceStatus.UNSPECIFIED;
        }
        String name = String.valueOf(value).trim();
        if (name.isEmpty()) {
            return ContentSourceStatus.UNSPECIFIED;
        }
        try {
            return ContentSourceStatus.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return ContentSourceStatus.UNSPECIFIED;
        }
    }

    private static String stringField(Map<String, Object> fields, String name) {
        Object value = fields == null ? null : fields.get(name);
        return value == null ? "" : String.valueOf(value);
    }

    private static void addStoredString(Map<String, Object> fields, Document stored, String name) {
        String value = stored.get(name);
        if (value != null && !value.isBlank()) {
            fields.put(name, value);
        }
    }

    private static void addStoredBoolean(Map<String, Object> fields, Document stored, String name) {
        String value = stored.get(name);
        if (value != null && !value.isBlank()) {
            fields.put(name, Boolean.parseBoolean(value));
        }
    }

    private static void addKeyword(Document document, String name, String value) {
        document.add(new StringField(name, value == null ? "" : value, Field.Store.YES));
    }

    /**
     * The primary evidence item's declared precision, or {@code ""} when the producer declared none.
     *
     * <p>{@code getFirst()} is unguarded on purpose: {@code Artifact} rejects empty evidence at
     * construction, so there is no reachable empty case here. A defensive branch would be dead code
     * asserting a state the type system already forbids — and
     * {@link io.effective.retrieval.core.api.model.SourceLocationDeriver#derive} reads the same
     * primary item the same way, for the same reason.
     */
    private static String declaredPrecision(Artifact artifact) {
        EvidencePrecision precision = artifact.evidence().getFirst().precision();
        return precision == null ? "" : precision.name();
    }

    /**
     * Decodes a stored precision, treating absent and blank alike as <em>unstated</em>.
     *
     * <p>An unrecognised value is also unstated rather than an exception: a stored index is data,
     * and a member removed from the enum in some future generation must degrade to "this says
     * nothing" rather than making the whole index unreadable.
     */
    private static EvidencePrecision storedPrecision(String stored) {
        if (stored == null || stored.isBlank()) {
            return null;
        }
        try {
            return EvidencePrecision.valueOf(stored);
        } catch (IllegalArgumentException unknownMember) {
            return null;
        }
    }

    private static Confidence confidence(String value) {
        if (value == null || value.isBlank()) {
            return Confidence.HEURISTIC;
        }
        try {
            return Confidence.valueOf(value);
        } catch (IllegalArgumentException ex) {
            return Confidence.HEURISTIC;
        }
    }

    /**
     * Feature 149 C-2: parse a stored integer string from a Lucene keyword field.
     * Returns {@code null} when the stored value is null, blank, or not a valid integer
     * (malformed values are silently treated as absent — same graceful-null policy as
     * Feature 127 fromArtifact stores "" for null lines).
     */
    private static Integer parseStoredInt(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
