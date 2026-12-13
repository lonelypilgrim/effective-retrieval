package io.effective.retrieval.plugin.ofbiz;

import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.plugin.sdk.FilePatternSelector;
import io.effective.retrieval.core.api.plugin.sdk.XmlStartTagLines;
import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Feature 256 — the SINGLE shared discovery + parse helper (research D3; plan §0). The one source
 * of truth for "which entitymodel files exist" and "what entities/views/map they yield", called
 * IDENTICALLY by both the artifact extractor and the link extractor so the two phases can never
 * diverge (the FR-011/SC-008 structural-inertness keystone).
 *
 * <p>Parsing is XXE-safe: a StAX {@link XMLInputFactory} with {@code SUPPORT_DTD=true} (DOCTYPE
 * tolerated, since a real OFBiz entitymodel.xml carries one) + {@code
 * IS_SUPPORTING_EXTERNAL_ENTITIES=false} (external general/parameter entities never resolved), so a
 * DOCTYPE / external entity is never fetched (FR-010). StAX also exposes per-element line numbers for
 * EXACT evidence.
 */
public final class OfbizEntityDiscovery {

    /** The default discovery pattern (configurable via {@code pluginSettings.ofbiz-entity.filePatterns}). */
    static final FilePatternSelector DEFAULT_FILE_PATTERN_SELECTOR =
            FilePatternSelector.defaultOf(List.of("entitymodel*.xml"));

    static final String PLUGIN_ID = "ofbiz-entity";

    private OfbizEntityDiscovery() {
    }

    /**
     * Discover + parse every entitymodel file under {@code projectRoot} into an {@link OfbizModel}.
     * Empty discovery → an empty model (the activation gate).
     */
    public static OfbizModel discover(Path projectRoot, FilePatternSelector selector,
            Predicate<String> accept) {
        List<Path> files = discoverEntityModelFiles(projectRoot, selector, accept);
        if (files.isEmpty()) {
            return new OfbizModel(List.of(), Map.of(), Set.of(), List.of(), List.of(), List.of(), List.of());
        }

        List<String> relativeFiles = new ArrayList<>();
        List<OfbizEntityModel> entities = new ArrayList<>();
        List<OfbizEntityModel> views = new ArrayList<>();
        List<OfbizModel.ParseFailure> parseFailures = new ArrayList<>();

        for (Path file : files) {
            String relativePath = relativize(projectRoot, file);
            relativeFiles.add(relativePath);
            String xml;
            try {
                xml = Files.readString(file, StandardCharsets.UTF_8);
            } catch (IOException ex) {
                parseFailures.add(new OfbizModel.ParseFailure(relativePath, "read_failure"));
                continue;
            }
            try {
                parseFile(xml, relativePath, entities, views);
            } catch (XMLStreamException | RuntimeException ex) {
                parseFailures.add(new OfbizModel.ParseFailure(relativePath, "xml_parse_failure"));
            }
        }

        // Build the override-aware entityMap + the conflict list under sorted-path-then-document-order
        // (files are already lexicographically sorted; entities are appended in document order).
        Map<String, DatabaseTableIdentity> entityMap = new LinkedHashMap<>();
        Map<String, OfbizEntityModel> winners = new LinkedHashMap<>();
        List<OfbizModel.EntityNameConflict> conflicts = new ArrayList<>();
        for (OfbizEntityModel entity : entities) {
            String physical = OfbizTableIdentity.physicalTableName(entity);
            OfbizEntityModel winner = winners.get(entity.entityName());
            if (winner == null) {
                winners.put(entity.entityName(), entity);
                entityMap.put(entity.entityName(), OfbizTableIdentity.identity(physical));
                continue;
            }
            String winnerPhysical = OfbizTableIdentity.physicalTableName(winner);
            if (!winnerPhysical.equals(physical)) {
                // Divergent resolved physical name → conflict. First (sorted-path/doc-order) wins.
                conflicts.add(new OfbizModel.EntityNameConflict(
                        entity.entityName(), winnerPhysical, winner.sourcePath(), winner.tagEndLine(),
                        physical, entity.sourcePath(), entity.tagEndLine()));
            }
            // A same-name, same-physical redeclaration converges (no conflict, no map change).
        }

        Set<String> knownViews = new LinkedHashSet<>();
        for (OfbizEntityModel view : views) {
            knownViews.add(view.entityName());
        }

        return new OfbizModel(List.copyOf(relativeFiles), Map.copyOf(entityMap),
                Set.copyOf(knownViews), List.copyOf(entities), List.copyOf(views),
                List.copyOf(conflicts), List.copyOf(parseFailures));
    }

    private static List<Path> discoverEntityModelFiles(Path projectRoot, FilePatternSelector selector,
            Predicate<String> accept) {
        if (!Files.isDirectory(projectRoot)) {
            return List.of();
        }
        try (var stream = Files.walk(projectRoot)) {
            return stream.filter(Files::isRegularFile)
                    .filter(path -> selector.matches(path.getFileName().toString()))
                    .filter(path -> !relativize(projectRoot, path).contains("/target/")
                            && !relativize(projectRoot, path).startsWith("target/"))
                    .filter(path -> accept.test(relativize(projectRoot, path)))
                    .filter(OfbizEntityDiscovery::sniffsAsEntityModel)
                    .sorted(Comparator.comparing(path -> relativize(projectRoot, path)))
                    .toList();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** StAX root-element sniff (DTD/external entities disabled): first START_ELEMENT is {@code entitymodel}. */
    private static boolean sniffsAsEntityModel(Path file) {
        try {
            String xml = Files.readString(file, StandardCharsets.UTF_8);
            XMLStreamReader reader = safeReader(xml);
            try {
                while (reader.hasNext()) {
                    if (reader.next() == XMLStreamConstants.START_ELEMENT) {
                        return "entitymodel".equals(reader.getLocalName());
                    }
                }
            } finally {
                reader.close();
            }
        } catch (IOException | XMLStreamException | RuntimeException ex) {
            return false;
        }
        return false;
    }

    private static void parseFile(String xml, String relativePath, List<OfbizEntityModel> entities,
            List<OfbizEntityModel> views) throws XMLStreamException {
        // Feature 504: the SDK wrapper gives each start tag's '<' line. With SUPPORT_DTD on, a DTD
        // declaring a markup entity makes startLine() empty and the tag-end line is kept (FR-010).
        XmlStartTagLines reader = XmlStartTagLines.open(safeFactory(), xml);
        try {
            while (reader.hasNext()) {
                if (reader.next() != XMLStreamConstants.START_ELEMENT) {
                    continue;
                }
                String local = reader.getLocalName();
                boolean isEntity = "entity".equals(local);
                boolean isView = "view-entity".equals(local);
                if (!isEntity && !isView) {
                    continue;
                }
                String entityName = reader.getAttributeValue(null, "entity-name");
                if (entityName == null || entityName.isBlank()) {
                    continue;
                }
                String tableName = reader.getAttributeValue(null, "table-name");
                String packageName = reader.getAttributeValue(null, "package-name");
                int tagEndLine = reader.getLocation().getLineNumber();
                int line = reader.startLine().orElse(tagEndLine);
                OfbizEntityModel model = new OfbizEntityModel(entityName, tableName, packageName, isView,
                        relativePath, line, tagEndLine);
                if (isView) {
                    views.add(model);
                } else {
                    entities.add(model);
                }
            }
        } finally {
            reader.close();
        }
    }

    private static XMLStreamReader safeReader(String xml) throws XMLStreamException {
        return safeFactory().createXMLStreamReader(new StringReader(xml));
    }

    private static XMLInputFactory safeFactory() {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        // XXE-safe: a real OFBiz entitymodel.xml carries a DOCTYPE, so the DOCTYPE must be TOLERATED
        // (SUPPORT_DTD=true) for both the root-element sniff and the parse — but external entities are
        // NEVER resolved or fetched (IS_SUPPORTING_EXTERNAL_ENTITIES=false), so a `<!ENTITY x SYSTEM
        // "file:///…">` reference is never inlined. Verified: dtd=true/ext=false reads the document and
        // never fetches the external entity; dtd=false would instead throw on the entity reference.
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, true);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        return factory;
    }

    static String relativize(Path projectRoot, Path file) {
        try {
            return projectRoot.toAbsolutePath().normalize()
                    .relativize(file.toAbsolutePath().normalize())
                    .toString().replace('\\', '/');
        } catch (IllegalArgumentException ex) {
            return file.toString().replace('\\', '/');
        }
    }
}
