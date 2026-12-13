package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.PluginDocumentation;
import io.effective.retrieval.core.api.model.PluginDocumentationSection;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.tools.PluginMetadataTools;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 377 / ROADMAP {@code #262} — the 8 authored documentation sections now live on the
 * <b>descriptors of the 5 plugins that own them</b>, and {@code mcp/plugin-docs/sections.json} is
 * deleted.
 *
 * <p><b>What changed and why the shape of this class changed with it.</b> Feature 372 created that
 * resource as a staging post with a named removal condition — "delete this file when plugins declare
 * their own {@code PluginDocumentation} in their descriptor" — because 0 of 25 plugins declared any,
 * so the plugin-first route would have advertised nothing. Five plugins now declare, so the condition
 * is met. This is a <b>source switch</b>, not an additive move: {@code PluginLifecycleService} has
 * always populated {@code PluginLifecycleRecord.docs()} from {@code descriptor().documentation()}, and
 * {@code summariesFrom} ignored it in favour of the resource. Two populated sources would have existed
 * the moment a descriptor declared anything; there is now one.
 *
 * <p><b>Every population assertion here is a set relation against the in-process
 * {@code ServiceLoader}, never a literal count.</b> Discovery is classpath-relative — 10 plugins on
 * {@code retrieval-mcp}'s own test classpath against 25 on the distribution — so {@code hasSize(25)}
 * fails for a <i>correct</i> implementation. An <b>empty</b> population fails these tests rather than
 * satisfying them vacuously: a set relation over an empty set is trivially true, which is the vacuity
 * classpath-relative discovery makes easy to ship.
 */
class PluginDocSectionsTest {

    private final PluginMetadataTools tools = new PluginMetadataTools();

    /** The 8 authored pairs. Owner → its section ids. */
    private static final Map<String, Set<String>> AUTHORED = Map.of(
            "java-source", Set.of("overview", "playbooks", "route-to-table-java"),
            "spring-beans", Set.of("overview"),
            "sql-schema", Set.of("overview", "route-to-table-sql"),
            "jpa-hibernate", Set.of("route-to-table-hibernate"),
            "mybatis", Set.of("route-to-table-mybatis"));

    /**
     * The 8 authored bodies, including the MyBatis update from feature 405. Full-string equality, not substrings: this is the pin
     * {@link #truncatingOneMigratedBodyIsCaught()} sabotages, and a substring pin cannot detect a body
     * that gained content.
     */
    private static final Map<String, String> BODIES = Map.of(
            "java-source:overview",
            "Java source retrieval model: classes, methods, calls, and invokes.",
            "java-source:playbooks",
            "route-to-table-java: Java handler to persistence (workflow.route_to_table)",
            "java-source:route-to-table-java",
            "route-to-table-java: Java handler to persistence (workflow.route_to_table)\n"
                    + "Evidence: source_path, line_range, rank, score\n"
                    + "Diagnostics: retrieval.bm25_false_positive_risk\n"
                    + "Bounds: max_response_size=32768\n",
            "jpa-hibernate:route-to-table-hibernate",
            "Hibernate route-to-table playbook: entity maps_to links target canonical qualified db.table"
                    + " IDs; schema/catalog values are identity components, not deferred diagnostics.",
            "mybatis:route-to-table-mybatis",
            "MyBatis route-to-table analysis supports XML and annotated mapper statements."
                    + " JSqlParser supplies directional references from bounded SQL shapes, with heuristic fallback"
                    + " on verified SQL spans. Inspect coverage, conditions, and source evidence."
                    + " Unresolved input can report mybatis.dynamic_sql_unresolved."
                    + " Rejected mapper XML can report mybatis.xml_parse_failure.",
            "spring-beans:overview",
            "Spring beans retrieval model: spring.bean artifacts, configured_as Java definition links,"
                    + " injects bean dependency links, and diagnostics-first no-link handling including"
                    + " spring.configured_as_unresolved.",
            "sql-schema:overview",
            "SQL schema retrieval model: canonical qualified db.table artifacts with line-aware DDL"
                    + " evidence, sql.parse_failure/sql.reduced_precision diagnostics, legacyId"
                    + " compatibility metadata, and access links. A SQL file with ALTER TABLE, CREATE INDEX or"
                    + " MERGE statements is also a sql.script artifact, linked by script.creates_table and"
                    + " script.references_table to the indexed tables it changes.",
            "sql-schema:route-to-table-sql",
            "SQL route-to-table playbook: use"
                    + " db.table:catalog=<component>;schema=<component>;table=<component>, preserve"
                    + " legacyId, report db.table.legacy_ambiguous for unsafe legacy lookups, and expose"
                    + " sql.parse_failure/sql.reduced_precision when SQL evidence cannot stay exact.");

    // ---------------------------------------------------------------------------------------------
    // The predicates. Each takes its population as an argument, so the live assertion and its
    // standing sabotage drive the SAME rule over real and synthetic input.
    // ---------------------------------------------------------------------------------------------

    /** Every discovered descriptor, from the in-process {@code ServiceLoader}. */
    private static List<PluginDescriptor> discovered() {
        return ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .map(RetrievalPlugin::descriptor)
                .toList();
    }

    /** plugin id → the section ids its descriptor declares, in declaration order. */
    private static Map<String, List<String>> declaredBy(List<PluginDescriptor> descriptors) {
        Map<String, List<String>> out = new TreeMap<>();
        for (PluginDescriptor descriptor : descriptors) {
            out.put(descriptor.id(), descriptor.documentation().stream()
                    .flatMap(documentation -> documentation.sections().stream())
                    .map(PluginDocumentationSection::id)
                    .toList());
        }
        return out;
    }

    /**
     * FR-017 / SC-007. Both directions: a discovered owner must declare exactly its authored ids, and
     * every other discovered plugin must declare none.
     */
    private static List<String> declarationViolations(Map<String, List<String>> declared) {
        List<String> violations = new ArrayList<>();
        declared.forEach((pluginId, ids) -> {
            Set<String> actual = new TreeSet<>(ids);
            Set<String> expected = new TreeSet<>(AUTHORED.getOrDefault(pluginId, Set.of()));
            if (!actual.equals(expected)) {
                violations.add(pluginId + " declares " + actual + " but must declare " + expected);
            }
        });
        return violations.stream().sorted().toList();
    }

    /**
     * Final-review Optional 3. {@code PluginDocumentation} carries its own {@code pluginId}, and
     * {@code PluginMetadataTools.sectionsOf} <b>never reads it</b>: it filters by
     * {@code descriptor.id()} and then flatMaps every {@code documentation()} entry that descriptor
     * holds, whatever id the entry itself declares. A descriptor carrying
     * {@code new PluginDocumentation("some-other-plugin", …)} would therefore have its sections served
     * under the DESCRIPTOR's id with nothing red. All five migrated descriptors agree today; that
     * agreement was unasserted until this existed.
     *
     * @return {@code descriptorId:documentationPluginId} for every entry whose own id disagrees
     */
    private static List<String> documentationOwnerMismatches(List<PluginDescriptor> descriptors) {
        List<String> mismatches = new ArrayList<>();
        for (PluginDescriptor descriptor : descriptors) {
            for (PluginDocumentation documentation : descriptor.documentation()) {
                if (!descriptor.id().equals(documentation.pluginId())) {
                    mismatches.add(descriptor.id() + ":" + documentation.pluginId());
                }
            }
        }
        return mismatches.stream().sorted().toList();
    }

    /** FR-018 / SC-011. A duplicated section id inside ONE descriptor, named with its plugin. */
    private static List<String> duplicateSectionIds(List<PluginDescriptor> descriptors) {
        List<String> duplicates = new ArrayList<>();
        for (PluginDescriptor descriptor : descriptors) {
            Set<String> seen = new TreeSet<>();
            descriptor.documentation().stream()
                    .flatMap(documentation -> documentation.sections().stream())
                    .map(PluginDocumentationSection::id)
                    .forEach(id -> {
                        if (!seen.add(id)) {
                            duplicates.add(descriptor.id() + ":" + id);
                        }
                    });
        }
        return duplicates.stream().sorted().distinct().toList();
    }

    /** SC-006. Every authored pair whose body is not byte-identical to {@link #BODIES}. */
    private static List<String> bodyMismatches(Map<String, String> served) {
        return BODIES.entrySet().stream()
                .filter(expected -> !expected.getValue().equals(served.get(expected.getKey())))
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
    }

    /** pluginId:sectionId → the body the descriptors carry for it. */
    private static Map<String, String> servedBodies(List<PluginDescriptor> descriptors) {
        Map<String, String> out = new LinkedHashMap<>();
        for (PluginDescriptor descriptor : descriptors) {
            descriptor.documentation().stream()
                    .flatMap(documentation -> documentation.sections().stream())
                    .forEach(section -> out.putIfAbsent(descriptor.id() + ":" + section.id(),
                            section.markdown()));
        }
        return out;
    }

    // ---------------------------------------------------------------------------------------------
    // FR-017 / SC-007 — the replacement for noDescriptorDeclaresDocumentationYet
    // ---------------------------------------------------------------------------------------------

    @Test
    @DisplayName("SC-007: each discovered OWNER declares exactly its authored ids; every other plugin declares none")
    void theOwnersDeclareAndNobodyElseDoes() {
        List<PluginDescriptor> descriptors = discovered();

        assertThat(descriptors)
                .as("zero discovered plugins would make every set relation below trivially true — the "
                        + "vacuity classpath-relative discovery makes easy to ship")
                .isNotEmpty();
        assertThat(declarationViolations(declaredBy(descriptors)))
                .as("this REPLACES 372's noDescriptorDeclaresDocumentationYet, which asserted the exit "
                        + "condition for sections.json. The condition has now fired, so the guard "
                        + "becomes its successor rather than being deleted")
                .isEmpty();
        assertThat(declaredBy(descriptors).keySet())
                .as("...and at least one of the five owners must actually be on this classpath, or the "
                        + "relation holds over a population containing none of them")
                .containsAnyElementsOf(AUTHORED.keySet());
    }

    @Test
    @DisplayName("STANDING SABOTAGE (SC-007): a discovered NON-OWNER that declares documentation is named")
    void aNonOwnerDeclaringDocumentationIsCaught() {
        Map<String, List<String>> sabotaged = new TreeMap<>(declaredBy(discovered()));
        sabotaged.put("not-an-owner", List.of("overview"));

        assertThat(declarationViolations(sabotaged))
                .as("driven through a synthetic entry so this is a PERMANENT test rather than a one-off "
                        + "scratch commit; no literal roster size appears anywhere")
                .anySatisfy(violation -> assertThat(violation).contains("not-an-owner"));
    }

    @Test
    @DisplayName("SABOTAGE (SC-007, other direction): an OWNER that loses a section id is named")
    void anOwnerLosingASectionIsCaught() {
        Map<String, List<String>> sabotaged = new TreeMap<>(declaredBy(discovered()));
        sabotaged.put("java-source", List.of("overview"));

        assertThat(declarationViolations(sabotaged))
                .anySatisfy(violation -> assertThat(violation)
                        .contains("java-source")
                        .contains("route-to-table-java"));
    }

    // ---------------------------------------------------------------------------------------------
    // FR-018 / SC-011 — duplicate ids fail the BUILD, never the served path
    // ---------------------------------------------------------------------------------------------

    @Test
    @DisplayName("SC-011: no descriptor declares two documentation sections with the same id")
    void noDescriptorDeclaresADuplicateSectionId() {
        List<PluginDescriptor> descriptors = discovered();

        assertThat(descriptors).as("an empty population fails rather than passing over an empty loop")
                .isNotEmpty();
        assertThat(duplicateSectionIds(descriptors))
                .as("a plugin authoring mistake must break the BUILD, never the session: feature 372's "
                        + "round-1 Critical was an Error escaping on the served path and terminating "
                        + "the server with all 30 tools")
                .isEmpty();
    }

    @Test
    @DisplayName("SABOTAGE (SC-011): a descriptor with a duplicated section id is named, plugin and id")
    void aDuplicateSectionIdIsCaught() {
        PluginDescriptor sabotaged = new PluginDescriptor(
                "duplicating-plugin", "0.1.0", List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(),
                List.of(new PluginDocumentation("duplicating-plugin", List.of(
                        new PluginDocumentationSection("overview", "Overview", "", "first"),
                        new PluginDocumentationSection("overview", "Overview", "", "second")))));

        assertThat(duplicateSectionIds(List.of(sabotaged)))
                .containsExactly("duplicating-plugin:overview");
    }

    // ---------------------------------------------------------------------------------------------
    // FR-013 — the staging post is gone, and nothing reads a replacement
    // ---------------------------------------------------------------------------------------------

    @Test
    @DisplayName("FR-013: no classpath resource under mcp/plugin-docs/ resolves")
    void theStagingResourceIsGone() {
        assertThat(getClass().getClassLoader().getResource("mcp/plugin-docs/sections.json"))
                .as("deleting the file while leaving a reader is how a staging post comes back")
                .isNull();
        assertThat(getClass().getClassLoader().getResource("mcp/plugin-docs"))
                .as("and no replacement resource lives in that package either")
                .isNull();
    }

    // ---------------------------------------------------------------------------------------------
    // SC-006 — the bodies survive the move, byte for byte
    // ---------------------------------------------------------------------------------------------

    @Test
    @DisplayName("SC-006: every authored body matches its current pinned text")
    void theAuthoredBodiesSurviveTheMoveByteForByte() {
        Map<String, String> served = servedBodies(discovered());

        assertThat(served.keySet())
                .as("all 8 authored pairs must be declared somewhere on this classpath")
                .containsAll(BODIES.keySet());
        assertThat(bodyMismatches(served))
                .as("full-string equality, not substrings: a body that gained content is a drift too")
                .isEmpty();
    }

    @Test
    @DisplayName("SABOTAGE (SC-006): truncating ONE migrated body is caught and the pair is named")
    void truncatingOneMigratedBodyIsCaught() {
        Map<String, String> served = new LinkedHashMap<>(servedBodies(discovered()));
        String victim = "sql-schema:route-to-table-sql";

        assertThat(served).as("the sabotage needs a migrated body to truncate").containsKey(victim);
        served.put(victim, served.get(victim).substring(0, 20));

        assertThat(bodyMismatches(served))
                .as("without this, \"the bodies are pinned\" is a claim — and this exact pin was once "
                        + "published as covering 8 bodies while covering 6")
                .containsExactly(victim);
    }

    // ---------------------------------------------------------------------------------------------
    // FR-014 / SC-008 — advertised and record carry the SAME SET of ids, from one source
    // ---------------------------------------------------------------------------------------------

    @Test
    @DisplayName("SC-008: the lifecycle record's ids and the SERVED ids are the same SET, after sorting both")
    void theRecordAndTheServedListCarryTheSameSet() {
        List<PluginMetadataTools.PluginSummary> served = tools.pluginSummaries();

        assertThat(served).as("an empty roster fails rather than passing vacuously").isNotEmpty();
        // Diff gate r1, Optional 2: compared against the LIFECYCLE RECORD, not the descriptor. FR-015
        // says the served list reads `record.docs()`, so a flatten bug in PluginLifecycleService is
        // precisely what this must be able to catch — and a descriptor-to-served comparison would step
        // over the very component under test.
        Map<String, Set<String>> fromRecords =
                new io.effective.retrieval.core.runtime.plugin.PluginLifecycleService()
                        .evaluate(discovered()).stream()
                        .collect(Collectors.toMap(
                                io.effective.retrieval.core.api.model.PluginLifecycleRecord::pluginId,
                                record -> new TreeSet<>(record.docs())));
        assertThat(fromRecords)
                .as("...and the record set must cover the served set's plugins, or the loop below "
                        + "compares against absent entries")
                .containsKeys(served.stream().map(PluginMetadataTools.PluginSummary::pluginId)
                        .toArray(String[]::new));

        for (PluginMetadataTools.PluginSummary plugin : served) {
            assertThat(new TreeSet<>(plugin.documentationSections()))
                    .as("%s: the record keeps DECLARATION order and the served list is sorted ascending "
                            + "(FR-018a); both are contracts, so they are reconciled as SETS. List "
                            + "equality holds at HEAD only by the accident that most owners are already "
                            + "alphabetical, and would false-red on correct code the first time one is "
                            + "not — java-source deliberately declares out of alpha order", plugin.pluginId())
                    .isEqualTo(fromRecords.getOrDefault(plugin.pluginId(), new TreeSet<>()));
        }
    }

    @Test
    @DisplayName("FR-018a: the served ids are SORTED ASCENDING even where the descriptor declares them out of order")
    void theServedOrderIsSortedNotDeclarationOrder() {
        List<String> declared = declaredBy(discovered()).getOrDefault("java-source", List.of());

        assertThat(declared)
                .as("java-source declares out of alphabetical order ON PURPOSE, so the sort step below "
                        + "is exercised rather than assumed. If this ever becomes alphabetical, SC-008's "
                        + "set comparison stops being distinguishable from list equality")
                .isNotEqualTo(declared.stream().sorted().toList());
        assertThat(tools.documentationSections("java-source"))
                .containsExactly("overview", "playbooks", "route-to-table-java");
    }

    // ---------------------------------------------------------------------------------------------
    // The three served modes (T032) — including the one that does not change
    // ---------------------------------------------------------------------------------------------

    @Test
    @DisplayName("LIST mode: each owner advertises exactly its authored ids, sorted; others advertise none")
    void listModeAdvertisesExactlyTheAuthoredIds() {
        Map<String, List<String>> advertised = tools.pluginSummaries().stream()
                .collect(Collectors.toMap(PluginMetadataTools.PluginSummary::pluginId,
                        PluginMetadataTools.PluginSummary::documentationSections));

        assertThat(advertised).isNotEmpty();
        advertised.forEach((pluginId, ids) -> assertThat(new TreeSet<>(ids))
                .as("%s", pluginId)
                .isEqualTo(new TreeSet<>(AUTHORED.getOrDefault(pluginId, Set.of()))));
    }

    @Test
    @DisplayName("O3: every declared PluginDocumentation names its OWN descriptor — sectionsOf never checks")
    void everyDocumentationRecordNamesItsOwnDescriptor() {
        List<PluginDescriptor> descriptors = discovered();
        long declaring = descriptors.stream()
                .filter(descriptor -> !descriptor.documentation().isEmpty())
                .count();

        assertThat(declaring)
                .as("at least one discovered descriptor must declare documentation, or the mismatch "
                        + "scan below is a pass over an empty population")
                .isPositive();
        assertThat(documentationOwnerMismatches(descriptors))
                .as("these descriptors carry a PluginDocumentation whose own pluginId names a "
                        + "DIFFERENT plugin. PluginMetadataTools.sectionsOf filters by descriptor id "
                        + "and never reads the record's id, so those sections would be served under "
                        + "the descriptor's id with nothing else going red")
                .isEmpty();
        PluginDescriptor impostor = new PluginDescriptor(
                "borrowing-plugin", "0.1.0", List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(),
                List.of(new PluginDocumentation("some-other-plugin", List.of(
                        new PluginDocumentationSection("overview", "Overview", "", "body")))));

        assertThat(documentationOwnerMismatches(List.of(impostor)))
                .as("NEGATIVE CONTROL: a descriptor carrying another plugin's documentation record IS "
                        + "named, so the empty result above is a finding and not an inert scan")
                .containsExactly("borrowing-plugin:some-other-plugin");
    }

    @Test
    @DisplayName("TOOLS mode: toolsResponse is unchanged and reads no static section map")
    void toolsModeIsUnchanged() {
        PluginMetadataTools.ToolsResponse response = tools.toolsResponse("java-source");

        assertThat(tools.documentationSections("java-source"))
                .as("the plugin asked about must actually HAVE documentation, or \"tools mode carries "
                        + "none\" is proven over a plugin that has none to carry")
                .isNotEmpty();
        assertThat(response.tools())
                .as("no plugin declares a tool today, so tools mode serves an empty list — named "
                        + "explicitly because an unstated mode is where a leftover section lookup "
                        + "survives a deletion")
                .isEmpty();
        assertThat(response.diagnostics()).isEmpty();

        // Final-review Optional 2. The previous form of this leg serialized the two EMPTY lists and
        // asserted the JSON did not contain a section id. ResponseJson Rule 1 strips empty collections,
        // so that payload is the two bytes `{}` and the assertion could not discriminate: it would
        // have passed just as well over a tools list that DID carry the section id, because there is
        // no such list to strip from. The wire is therefore pinned by EQUALITY, and the serializer's
        // ability to reveal a section id is proven by a positive control over a non-empty list.
        String wire = ResponseJson.toJson(Map.of("tools", response.tools(),
                "diagnostics", response.diagnostics()));
        assertThat(wire)
                .as("tools mode serves no tool and no diagnostic, and Rule 1 strips both empties, so "
                        + "the whole payload is `{}` — asserted by equality rather than by a "
                        + "doesNotContain that an empty payload satisfies for free")
                .isEqualTo("{}");
        assertThat(ResponseJson.toJson(Map.of("tools", List.of("route-to-table-java"),
                        "diagnostics", List.of("Java source retrieval model"))))
                .as("POSITIVE CONTROL: the same serializer over a NON-empty list does surface a "
                        + "section id and a body fragment, so the `{}` above is a statement about "
                        + "tools mode's content and not about the serializer")
                .contains("route-to-table-java")
                .contains("Java source retrieval model");
    }

    @Test
    @DisplayName("DOCS mode: all 8 authored pairs resolve with the migrated bodies")
    void docsModeServesEveryAuthoredPair() {
        Map<String, String> unresolved = new TreeMap<>();
        for (Map.Entry<String, String> pair : BODIES.entrySet()) {
            String pluginId = pair.getKey().substring(0, pair.getKey().indexOf(':'));
            String sectionId = pair.getKey().substring(pair.getKey().indexOf(':') + 1);
            PluginMetadataTools.PluginDocSummary summary =
                    tools.docsResponse(pluginId, sectionId).summary();
            if (!summary.found() || !pair.getValue().equals(summary.content())) {
                unresolved.put(pair.getKey(), summary.content());
            }
        }

        assertThat(unresolved).as("every pluginId:sectionId must serve its migrated body").isEmpty();
    }

    @Test
    @DisplayName("DOCS mode: an unknown SECTION is an explicit not-found with the reason in content")
    void unknownSectionIsAnExplicitNotFound() {
        PluginMetadataTools.PluginDocSummary summary =
                tools.docsResponse("java-source", "no-such-section").summary();

        assertThat(summary.found()).isFalse();
        assertThat(summary.content())
                .as("372 FR-005a: the reason travels in `content`. A blank success is indistinguishable "
                        + "from a section that exists and happens to be empty, and a separate `reason` "
                        + "field would be the undeclared-field defect 372 removed. This contract had to "
                        + "cross the source switch, not be re-derived after it")
                .isNotBlank()
                .contains("no-such-section")
                .contains("overview");
    }

    @Test
    @DisplayName("DOCS mode: an unknown PLUGIN is also an explicit not-found")
    void unknownPluginIsAnExplicitNotFound() {
        PluginMetadataTools.PluginDocSummary summary =
                tools.docsResponse("no-such-plugin", "overview").summary();

        assertThat(summary.found()).isFalse();
        assertThat(summary.content()).isNotBlank().contains("no-such-plugin");
    }

    @Test
    @DisplayName("SC-003: every advertised section is servable, for every plugin on the classpath")
    void advertisedSectionsEqualServableSections() {
        for (PluginMetadataTools.PluginSummary plugin : tools.pluginSummaries()) {
            Set<String> advertised = new TreeSet<>(plugin.documentationSections());
            Set<String> servable = advertised.stream()
                    .filter(section -> tools.docsResponse(plugin.pluginId(), section).summary().found())
                    .collect(Collectors.toCollection(TreeSet::new));

            assertThat(servable)
                    .as("%s advertises %s but docs mode will only serve %s — advertising a section "
                            + "that answers with a not-found is the skew FR-005a removes by construction",
                            plugin.pluginId(), advertised, servable)
                    .isEqualTo(advertised);
        }
    }

    /**
     * <b>CHARACTERIZATION, not a proven-red guard.</b> The substring pins below protected these
     * bodies across 372's move into {@code sections.json} and across 377's move onto the descriptors.
     * They <b>cannot go red at HEAD</b> and are excluded from this feature's proven-red tally rather
     * than counted into it. The byte-level pin with a demonstrated red is
     * {@link #theAuthoredBodiesSurviveTheMoveByteForByte()} / {@link #truncatingOneMigratedBodyIsCaught()}.
     */
    @Test
    @DisplayName("CHARACTERIZATION (never red): the authored BODIES keep their substance, not merely their presence")
    void authoredBodiesArePinned() {
        assertThat(tools.getPluginDocs("java-source", "overview"))
                .isEqualTo("Java source retrieval model: classes, methods, calls, and invokes.");
        assertThat(tools.getPluginDocs("java-source", "route-to-table-java"))
                .contains("Evidence: source_path, line_range, rank, score")
                .contains("Bounds: max_response_size=32768");
        assertThat(tools.getPluginDocs("spring-beans", "overview"))
                .contains("spring.bean artifacts")
                .contains("injects bean dependency links")
                .contains("spring.configured_as_unresolved")
                .as("carried over from the deleted contract test: this body must not drift into the "
                        + "MVC-route wording that belongs to another plugin")
                .doesNotContain("Spring MVC route extraction");
        assertThat(tools.getPluginDocs("java-source", "playbooks"))
                .isEqualTo("route-to-table-java: Java handler to persistence (workflow.route_to_table)");
        assertThat(tools.getPluginDocs("sql-schema", "overview"))
                .contains("canonical qualified db.table artifacts")
                .contains("sql.parse_failure/sql.reduced_precision")
                .contains("legacyId compatibility metadata");
        assertThat(tools.getPluginDocs("sql-schema", "route-to-table-sql"))
                .contains("db.table:catalog=<component>;schema=<component>;table=<component>")
                .contains("preserve legacyId")
                .contains("db.table.legacy_ambiguous")
                .contains("sql.parse_failure")
                .contains("sql.reduced_precision");
        assertThat(tools.getPluginDocs("jpa-hibernate", "route-to-table-hibernate"))
                .contains("entity maps_to links target canonical qualified db.table IDs")
                .contains("schema/catalog values are identity components");
        assertThat(tools.getPluginDocs("mybatis", "route-to-table-mybatis"))
                .contains("XML and annotated mapper statements")
                .contains("JSqlParser supplies directional references")
                .contains("heuristic fallback on verified SQL spans")
                .contains("mybatis.dynamic_sql_unresolved")
                .contains("mybatis.xml_parse_failure");
    }

    /**
     * T027 — guards the CLAIM, not just the bodies. 372's version of this test compared {@code
     * AUTHORED} to {@code sections.json}; with the resource gone it compares {@code AUTHORED} to what
     * the <b>descriptors</b> declare. Without that comparison the class only proves its own map agrees
     * with itself, which is the exact defect its predecessor's comment records having shipped once.
     */
    /**
     * Final-review Optional 4. {@link #everyAuthoredSectionIsPinnedByThisClass} reads its own source,
     * and the path it used was relative to the process CWD — correct under Surefire's module-rooted
     * fork, wrong under any other working directory. It failed CLOSED, but "fails closed" and
     * "resolves" are different properties. This walks up from the CWD, accepts the module-rooted and
     * the repository-rooted form, and throws with the directory it searched from if neither exists.
     */
    private static java.nio.file.Path ownSource() {
        String relative = "src/test/java/io/effective/retrieval/mcp/PluginDocSectionsTest.java";
        java.nio.file.Path from = java.nio.file.Path.of("").toAbsolutePath();
        for (java.nio.file.Path dir = from; dir != null; dir = dir.getParent()) {
            for (java.nio.file.Path candidate : List.of(dir.resolve(relative),
                    dir.resolve("retrieval-mcp").resolve(relative))) {
                if (java.nio.file.Files.isRegularFile(candidate)) {
                    return candidate;
                }
            }
        }
        throw new IllegalStateException("cannot locate this test class's own source from " + from
                + "; the pin below READS that source, so an unresolvable path is a failure and never "
                + "a silently empty scan");
    }

    @Test
    @DisplayName("every authored section has a body assertion in this class, and AUTHORED equals the DESCRIPTORS")
    void everyAuthoredSectionIsPinnedByThisClass() throws Exception {
        Map<String, Set<String>> declared = new TreeMap<>();
        declaredBy(discovered()).forEach((pluginId, ids) -> {
            if (!ids.isEmpty()) {
                declared.put(pluginId, new TreeSet<>(ids));
            }
        });

        assertThat(declared)
                .as("AUTHORED is this test's model of what the descriptors declare; if a descriptor "
                        + "gains a section the model does not know about, every assertion here is "
                        + "scoped to the wrong set and the new body ships unpinned")
                .isEqualTo(new TreeMap<>(AUTHORED));
        assertThat(BODIES.keySet())
                .as("...and the body map must cover exactly the same pairs")
                .isEqualTo(AUTHORED.entrySet().stream()
                        .flatMap(e -> e.getValue().stream().map(id -> e.getKey() + ":" + id))
                        .collect(Collectors.toCollection(TreeSet::new)));

        String source = java.nio.file.Files.readString(ownSource());
        List<String> unpinned = AUTHORED.entrySet().stream()
                .flatMap(e -> e.getValue().stream().map(section -> new String[]{e.getKey(), section}))
                .filter(pair -> !source.contains("getPluginDocs(\"" + pair[0] + "\", \"" + pair[1] + "\")"))
                .map(pair -> pair[0] + ":" + pair[1])
                .sorted()
                .toList();

        assertThat(unpinned)
                .as("an authored body with no assertion can be truncated or swapped and stay green — "
                        + "which is exactly what happened to java-source:playbooks and sql-schema:overview")
                .isEmpty();
    }
}
