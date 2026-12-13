package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.plugin.mybatis.MyBatisAnalysis.Declaration;
import io.effective.retrieval.plugin.mybatis.MyBatisAnalysis.Fragment;
import io.effective.retrieval.plugin.mybatis.MyBatisAnalysis.KeyQuery;
import io.effective.retrieval.plugin.mybatis.MyBatisAnalysis.Origin;
import io.effective.retrieval.plugin.mybatis.MyBatisAnalysis.Variant;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

final class MyBatisLineage {
    static final int DIAGNOSTIC_LIMIT = 8;
    static final String GENERATION = "artifacts-1";
    static final String PRODUCER = "mybatis";
    private static final MyBatisSqlAnalyzer SQL = new MyBatisSqlAnalyzer();
    private static final int MAX_VARIANTS = 32;
    private static final int MAX_RENDER_BYTES = 512 * 1024;
    private static final int MAX_REFERENCES = 512;
    private static final int MAX_SUPPORT = 8;
    private static final Pattern SIMPLE_IDENTIFIER =
            Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*){0,2}");

    private MyBatisLineage() {
    }

    /**
     * The run's facts, plus (feature 458) the counterfactual: a statement's links re-derived from this run's inputs
     * with guard pruning off.
     */
    record Run(List<Artifact> artifacts, List<Link> directionalLinks, List<Diagnostic> diagnostics,
               Function<String, List<Link>> legacyLinks) {
        Run {
            artifacts = List.copyOf(artifacts);
            directionalLinks = List.copyOf(directionalLinks);
            diagnostics = List.copyOf(diagnostics);
            legacyLinks = legacyLinks == null ? id -> List.of() : legacyLinks;
        }

        Run(List<Artifact> artifacts, List<Link> directionalLinks, List<Diagnostic> diagnostics) {
            this(artifacts, directionalLinks, diagnostics, null);
        }
    }

    static Run analyze(Path projectRoot, ExtractionContext context) {
        context.budgetDiagnostics("mybatis.xml_parse_failure", DIAGNOSTIC_LIMIT);
        context.budgetDiagnostics("mybatis.source_unresolved", DIAGNOSTIC_LIMIT);
        var inputs = MyBatisXmlInputs.read(projectRoot, context);
        Map<String, List<Declaration>> statements = new LinkedHashMap<>();
        inputs.declarations().forEach(d -> statements.computeIfAbsent(d.id(), ignored -> new ArrayList<>()).add(d));
        MyBatisAnnotationInputs.read(projectRoot, context)
                .forEach(d -> statements.computeIfAbsent(d.id(), ignored -> new ArrayList<>()).add(d));

        Settings settings = Settings.from(context);
        Map<String, List<Fragment>> fragments = MyBatisShapeExpander.indexFragments(inputs.fragments());
        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        List<Diagnostic> diagnostics = new ArrayList<>();
        Map<String, Artifact> tableArtifacts = new LinkedHashMap<>();
        Map<String, List<Artifact>> byOrigin = new LinkedHashMap<>();
        Map<String, List<Declaration>> byStatement = new HashMap<>();
        for (List<Declaration> declarations : statements.values()) {
            var result = analyzeStatement(declarations, fragments, settings, true, false, List.of());
            if (result.limited()) {
                // Guard-only cases share the budget. Rather than lose cases 0.2.5 analyzed, keep its analysis.
                result = analyzeStatement(declarations, fragments, settings, false, false, List.of());
            }
            if (result.budgeted()) {
                // Feature 459 (FR-005): depth-first order lets an early arm or database case spend the whole
                // budget. Within the same budgets, give every reachable arm one shape, and say coverage is partial.
                // Seeding covers each alternative, not each combination, so keep what the depth-first run found.
                result = analyzeStatement(declarations, fragments, settings, false, true, result.dependencies());
            }
            artifacts.add(result.artifact());
            byStatement.put(result.artifact().id(), declarations);
            for (Declaration declaration : declarations) {
                String key = mapperKey(declaration.namespace(), declaration.origin());
                List<Artifact> mapperStatements = byOrigin.computeIfAbsent(key, ignored -> new ArrayList<>());
                if (!mapperStatements.contains(result.artifact())) {
                    mapperStatements.add(result.artifact());
                }
            }
            for (Dependency dependency : result.dependencies()) {
                Link link = dependency.link(result.artifact().id());
                links.add(link);
                Artifact table = MyBatisTableArtifactFactory.fromReference(dependency.identity, link.evidence());
                tableArtifacts.merge(table.id(), table, (previous, current) ->
                        current.evidence().getFirst().confidence().weight()
                                > previous.evidence().getFirst().confidence().weight() ? current : previous);
            }
            diagnostics.addAll(result.diagnostics());
        }
        for (var mapper : inputs.mappers()) {
            List<Artifact> mapped = byOrigin.getOrDefault(mapperKey(mapper.namespace(), mapper.origin()), List.of());
            var names = new ArrayList<String>();
            var tables = new TreeSet<String>();
            var types = new TreeMap<String, Integer>();
            for (Artifact statement : mapped) {
                names.add(statement.name());
                if (statement.fields().get("tables") instanceof List<?> namesOfTables) {
                    namesOfTables.forEach(table -> tables.add(String.valueOf(table)));
                }
                types.merge(String.valueOf(statement.fields().get("sqlType")), 1, Integer::sum);
            }
            artifacts.add(MyBatisStatementExtractor.mapperArtifact(mapper.namespace(), mapper.origin().path(),
                    names, tables, types, mapper.origin().startLine(), mapper.tagEndLine()));
        }
        artifacts.addAll(tableArtifacts.values());
        // FR-008: the counterfactual re-derives one statement from this run's inputs with pruning off.
        Function<String, List<Link>> legacy = id -> {
            List<Declaration> declarations = byStatement.get(id);
            return declarations == null ? List.of() : analyzeStatement(declarations, fragments, settings, false, false, List.of())
                    .dependencies().stream().map(dependency -> dependency.link(id)).toList();
        };
        return new Run(artifacts, links, diagnostics, legacy);
    }

    private static String mapperKey(String namespace, Origin origin) {
        return namespace + "\u0000" + origin.path();
    }

    private record Settings(String databaseId, Map<String, List<String>> identifierValues) {
        static Settings from(ExtractionContext context) {
            if (context.projectProfile() == null
                    || !(context.projectProfile().pluginSettings().get(PRODUCER) instanceof Map<?, ?> raw)) {
                return new Settings(null, Map.of());
            }
            String databaseId = raw.get("databaseId") instanceof String text && !text.isBlank() ? text : null;
            Map<String, List<String>> values = new TreeMap<>();
            if (raw.get("identifierValues") instanceof Map<?, ?> identifiers) {
                identifiers.forEach((key, value) -> {
                    if (key instanceof String name && value instanceof List<?> list && !list.isEmpty()
                            && list.size() <= MAX_VARIANTS && list.stream().allMatch(item -> item instanceof String text
                            && text.length() <= 256 && SIMPLE_IDENTIFIER.matcher(text).matches())) {
                        values.put(name, list.stream().map(String.class::cast).distinct().sorted().toList());
                    }
                });
            }
            return new Settings(databaseId, Map.copyOf(values));
        }
    }

    /** {@code budgeted}: a variant, byte or expansion budget ran out (not the fragment-roster limit). */
    private record StatementResult(Artifact artifact, List<Dependency> dependencies, List<Diagnostic> diagnostics,
                                   boolean limited, boolean budgeted) {
    }

    private static StatementResult analyzeStatement(List<Declaration> declarations,
            Map<String, List<Fragment>> fragments, Settings settings, boolean prune, boolean seed,
            List<Dependency> unseeded) {
        Declaration first = declarations.getFirst();
        var work = new StatementWork(fragments, settings, prune, seed);
        var fragmentDatabases = MyBatisShapeExpander.possibleFragmentDatabases(declarations, fragments);
        Set<String> sourceDatabases = databaseCases(declarations, fragmentDatabases.selectors());
        if (prune) {
            // FR-002: a selector a guard names is a case of its own, so the default case can rule it out.
            sourceDatabases.addAll(fragmentDatabases.guardSelectors());
        }
        List<String> databases = settings.databaseId() == null
                ? List.copyOf(sourceDatabases) : List.of(settings.databaseId());
        // A mapping can win because another declaration's selector does not match.
        List<String> selectorInputs = selectorInputs(declarations);
        Map<String, MainCase> mainCases = new LinkedHashMap<>();
        if (declarations.stream().anyMatch(d -> d.databaseId() == null)) {
            work.reasons.add("unresolved_database_id");
        }
        if (!fragmentDatabases.complete()) {
            work.reasons.add("variant_limit");
        }
        if (!work.reasons.contains("unresolved_database_id")) {
            for (int ordinal = 0; ordinal < databases.size() && work.hasRoom(); ordinal++) {
                String database = databases.get(ordinal);
                List<Declaration> selected = selectMapping(declarations, database);
                MainCase main = switch (selected.size()) {
                    case 0 -> new MainCase(null, work.skip(null));
                    case 1 -> new MainCase(selected.getFirst(), work.analyze(selected.getFirst(), database,
                            caseCondition(database, ordinal, sourceDatabases), selectorInputs, null, sourceDatabases));
                    default -> new MainCase(null, work.skip("mapping_conflict"));
                };
                mainCases.put(database, main);
            }
        }
        // Give main statements first use of the shared budgets. A database introduced
        // only by a key query uses the already analyzed main default case.
        List<CaseCoverage> coverage = keyCoverage(sourceDatabases, fragmentDatabases.complete(), mainCases, selectorInputs, work);
        Set<String> reasons = work.reasons;
        if (seed) {
            // Added after every case and key query ran: work.limit() would have stopped them.
            reasons.add("variant_limit");
            for (Dependency dependency : unseeded) {
                String key = dependency.direction + "\u0000" + dependency.identity.id();
                if (work.dependencies.containsKey(key)) continue;
                if (work.dependencies.size() >= MAX_REFERENCES) {
                    reasons.add("reference_limit");
                    break;
                }
                work.dependencies.put(key, dependency.carried(work.count));
            }
        }
        boolean complete = reasons.isEmpty();
        work.dependencies.forEach((key, dependency) -> {
            boolean verifiedAbsence = coverage.stream().anyMatch(c -> c.provesAbsence(key));
            dependency.applicability = verifiedAbsence ? "CONDITIONAL"
                    : complete && coverage.stream().allMatch(c -> c.provesPresence(key)) ? "COMMON" : "UNKNOWN";
        });
        List<Dependency> refs = List.copyOf(work.dependencies.values());
        boolean noMapping = complete && databases.size() == 1 && selectMapping(declarations, databases.getFirst()).isEmpty();
        Artifact artifact = statementArtifact(declarations, first, complete, noMapping, reasons, work.issues, refs, seed);
        List<Diagnostic> diagnostics = new ArrayList<>();
        if (!complete) {
            String reason = reasons.iterator().next();
            diagnostics.add(diagnostic(artifact, first.origin(), "mybatis.dynamic_sql_unresolved", reason, !refs.isEmpty()));
            reasons.stream().filter(r -> switch (r) {
                case "mapping_conflict", "unresolved_database_id", "key_mapping_conflict",
                        "unresolved_key_database_id", "unresolved_key_annotation" -> true;
                default -> false;
            }).findFirst().ifPresent(r -> diagnostics.add(
                    diagnostic(artifact, first.origin(), "mybatis.source_unresolved", r, !refs.isEmpty())));
        } else if (noMapping) {
            diagnostics.add(diagnostic(artifact, first.origin(), "mybatis.source_unresolved", "no_active_mapping", false));
        }
        if (work.fallback) {
            diagnostics.add(diagnostic(artifact, first.origin(), "mybatis.sql_fallback",
                    reasons.stream().filter(r -> r.equals("parse_error") || r.equals("primary_limit"))
                            .findFirst().orElse("unsupported_sql"), !refs.isEmpty()));
        }
        return new StatementResult(artifact, refs, diagnostics, reasons.contains("variant_limit"), work.limited);
    }

    private static List<String> selectorInputs(List<Declaration> declarations) {
        return declarations.stream().flatMap(d -> d.selectorInputPaths().stream()).distinct().toList();
    }

    private static List<Declaration> selectMapping(List<Declaration> declarations, String database) {
        List<Declaration> selected = declarations.stream().filter(d -> database.equals(d.databaseId())).toList();
        return selected.isEmpty() && !database.isEmpty()
                ? declarations.stream().filter(d -> "".equals(d.databaseId())).toList() : selected;
    }

    private record MainCase(Declaration declaration, PhaseCoverage coverage) {
    }

    private static List<CaseCoverage> keyCoverage(Set<String> mainDatabases, boolean mainRosterComplete,
            Map<String, MainCase> mainCases, List<String> selectorInputs, StatementWork work) {
        List<Declaration> keys = mainCases.values().stream().map(MainCase::declaration).filter(Objects::nonNull)
                .distinct().flatMap(d -> d.keyQueries().stream()).map(KeyQuery::sql).toList();
        if (keys.isEmpty()) {
            return mainCases.values().stream().map(main -> new CaseCoverage(main.coverage(), PhaseCoverage.EMPTY))
                    .toList();
        }
        String configuredDatabase = work.settings.databaseId();
        List<Declaration> fragmentRoots = keys;
        if (configuredDatabase != null) {
            var selected = selectKey(mainCases.get(configuredDatabase).declaration(), configuredDatabase);
            fragmentRoots = selected.query() == null ? List.of() : List.of(selected.query().sql());
        }
        var fragmentDatabases = MyBatisShapeExpander.possibleFragmentDatabases(fragmentRoots, work.fragments);
        if (!fragmentDatabases.complete()) {
            work.reasons.add("variant_limit");
        }
        // Key supports have a wider database roster. Leave main support ordinals unchanged.
        Set<String> sourceDatabases = databaseCases(keys, fragmentDatabases.selectors());
        sourceDatabases.addAll(mainDatabases);
        if (work.prune) {
            sourceDatabases.addAll(fragmentDatabases.guardSelectors());
        }
        List<String> databases = configuredDatabase == null ? List.copyOf(sourceDatabases) : List.of(configuredDatabase);
        List<CaseCoverage> coverage = new ArrayList<>();
        for (int ordinal = 0; ordinal < databases.size() && !work.limited; ordinal++) {
            if (ordinal >= MAX_VARIANTS) {
                work.limit();
                break;
            }
            String database = databases.get(ordinal);
            boolean keyOnlyCase = configuredDatabase == null && !mainDatabases.contains(database);
            MainCase main = mainCases.get(keyOnlyCase ? "" : database);
            if (main == null) {
                continue;
            }
            PhaseCoverage key = analyzeKey(main.declaration(), database,
                    caseCondition(database, ordinal, sourceDatabases), selectorInputs, work, sourceDatabases);
            PhaseCoverage mainCoverage = keyOnlyCase && !mainRosterComplete ? PhaseCoverage.UNKNOWN : main.coverage();
            coverage.add(new CaseCoverage(mainCoverage, key));
        }
        return coverage;
    }

    private static PhaseCoverage analyzeKey(Declaration parent, String database, Map<String, Object> databaseCondition,
            List<String> parentSelectorInputs, StatementWork work, Set<String> roster) {
        KeySelection selection = selectKey(parent, database);
        if (selection.reason() != null) {
            return work.skip(selection.reason());
        }
        KeyQuery key = selection.query();
        if (key == null) {
            return PhaseCoverage.EMPTY;
        }
        if (!work.hasRoom()) {
            return PhaseCoverage.UNKNOWN;
        }
        var keySelectors = parent.keyQueries().stream().flatMap(candidate -> candidate.sql().selectorInputPaths().stream());
        List<String> inputs = Stream.concat(parentSelectorInputs.stream(), keySelectors).toList();
        return work.analyze(key.sql(), database, databaseCondition, inputs, key.order(), roster);
    }

    private record KeySelection(KeyQuery query, String reason) {
        private static final KeySelection NONE = new KeySelection(null, null);
    }

    private static KeySelection selectKey(Declaration parent, String database) {
        if (parent == null || parent.keyQueries().isEmpty()) {
            return KeySelection.NONE;
        }
        List<KeyQuery> keys = parent.keyQueries();
        List<Declaration> candidates = keys.stream().map(KeyQuery::sql).toList();
        var unresolvedSelector = candidates.stream().filter(d -> d.databaseId() == null).findFirst();
        if (unresolvedSelector.isPresent()) {
            String reason = unresolvedSelector.get().unresolvedReason();
            return new KeySelection(null, "unresolved_key_annotation".equals(reason) ? reason : "unresolved_key_database_id");
        }
        // Java rejects duplicate selectors before testing which database matches.
        if (parent.canonicalOwner() != null
                && candidates.stream().map(Declaration::databaseId).distinct().count() != candidates.size()) {
            return new KeySelection(null, "key_mapping_conflict");
        }
        List<Declaration> selected = selectMapping(candidates, database);
        if (selected.isEmpty()) {
            return KeySelection.NONE;
        }
        if (selected.size() != 1) {
            return new KeySelection(null, "key_mapping_conflict");
        }
        return new KeySelection(keys.get(candidates.indexOf(selected.getFirst())), null);
    }

    private record PhaseCoverage(boolean exhaustive, List<Set<String>> completeShapes) {
        private static final PhaseCoverage EMPTY = new PhaseCoverage(true, List.of(Set.of()));
        private static final PhaseCoverage UNKNOWN = new PhaseCoverage(false, List.of());

        boolean hasAbsence(String key) {
            return completeShapes.stream().anyMatch(shape -> !shape.contains(key));
        }

        boolean neverContains(String key) {
            return exhaustive && completeShapes.stream().noneMatch(shape -> shape.contains(key));
        }

        boolean alwaysContains(String key) {
            return exhaustive && !completeShapes.isEmpty() && completeShapes.stream().allMatch(shape -> shape.contains(key));
        }
    }

    private record CaseCoverage(PhaseCoverage main, PhaseCoverage keyQuery) {
        boolean provesAbsence(String key) {
            // Separate phases may evaluate the same runtime guard. An omission in
            // one shape of each phase alone does not prove a joint omission.
            return (main.hasAbsence(key) && keyQuery.neverContains(key))
                    || (keyQuery.hasAbsence(key) && main.neverContains(key));
        }

        boolean provesPresence(String key) {
            return main.alwaysContains(key) || keyQuery.alwaysContains(key);
        }
    }

    private static final class StatementWork {
        private final Map<String, List<Fragment>> fragments;
        private final Settings settings;
        private final boolean prune;
        private final boolean seed;
        private final Set<String> reasons = new LinkedHashSet<>();
        private final Set<Map<String, Object>> issues = new LinkedHashSet<>();
        private final Map<String, Dependency> dependencies = new LinkedHashMap<>();
        private final MyBatisShapeExpander.Budget expansionBudget = new MyBatisShapeExpander.Budget();
        private final MyBatisSqlAnalyzer.Budget parserBudget = new MyBatisSqlAnalyzer.Budget();
        private boolean fallback;
        private boolean limited;
        private int count;
        private int bytes;

        private StatementWork(Map<String, List<Fragment>> fragments, Settings settings, boolean prune, boolean seed) {
            this.fragments = fragments;
            this.settings = settings;
            this.prune = prune;
            this.seed = seed;
        }

        boolean hasRoom() {
            if (count >= MAX_VARIANTS) {
                limit();
            }
            return !limited;
        }

        private void limit() {
            limited = true;
            reasons.add("variant_limit");
        }

        PhaseCoverage skip(String reason) {
            if (!hasRoom()) {
                return PhaseCoverage.UNKNOWN;
            }
            count++;
            if (reason == null) {
                return PhaseCoverage.EMPTY;
            }
            reasons.add(reason);
            return PhaseCoverage.UNKNOWN;
        }

        PhaseCoverage analyze(Declaration declaration, String database, Map<String, Object> databaseCondition,
                List<String> selectorInputs, String keyOrder, Set<String> roster) {
            if (declaration.unresolvedReason() != null || declaration.sql() == null) {
                return skip(declaration.unresolvedReason() == null ? "unsupported_sql" : declaration.unresolvedReason());
            }
            List<String> bindingInputs = Stream.concat(declaration.bindingInputPaths().stream(), selectorInputs.stream())
                    .distinct().toList();
            // A roster case is always named; the default case is any selector off the roster (FR-001).
            var cases = prune ? new MyBatisShapeExpander.Cases(settings.databaseId() != null || !database.isEmpty(),
                    roster.stream().filter(name -> !name.isEmpty()).collect(Collectors.toSet())) : null;
            var expansion = MyBatisShapeExpander.expand(declaration, database, fragments, settings.identifierValues(),
                    expansionBudget, cases, seed);
            reasons.addAll(expansion.reasons());
            // A seeded expansion skips alternatives, so it never proves that a table is always or never read.
            boolean exhaustive = expansion.reasons().isEmpty() && !seed;
            List<Set<String>> completeShapes = new ArrayList<>();
            for (Variant variant : expansion.variants()) {
                int nextBytes = variant.sql().getBytes(StandardCharsets.UTF_8).length;
                if (!hasRoom() || bytes + nextBytes > MAX_RENDER_BYTES) {
                    limit();
                    exhaustive = false;
                    break;
                }
                bytes += nextBytes;
                int ordinal = count++;
                for (var condition : variant.conditions()) {
                    if (issues.size() < MAX_VARIANTS && "unresolved".equals(condition.get("kind"))) {
                        issues.add(condition);
                    }
                }
                if (variant.noMapping()) {
                    completeShapes.add(Set.of());
                    continue;
                }
                var result = SQL.analyze(variant.sql(), declaration.kind(), declaration.id(),
                        declaration.origin().evidence(Confidence.EXACT, "MyBatis mapper declaration"), parserBudget);
                fallback |= result.fallbackAttempted();
                Set<String> shapeReasons = new LinkedHashSet<>(result.reasons());
                if (variant.unresolved() && expansion.reasons().isEmpty()) {
                    shapeReasons.add("unsupported_sql");
                }
                Set<String> found = new LinkedHashSet<>();
                for (var ref : result.references()) {
                    String key = ref.direction() + "\u0000" + ref.identity().id();
                    if (!dependencies.containsKey(key) && dependencies.size() >= MAX_REFERENCES) {
                        shapeReasons.add("reference_limit");
                        continue;
                    }
                    found.add(key);
                    var dependency = dependencies.computeIfAbsent(key, ignored ->
                            new Dependency(ref.identity(), ref.direction()));
                    Origin origin = variant.originFor(ref.start(), ref.end(), declaration.origin());
                    List<Map<String, Object>> conditions = new ArrayList<>(variant.conditions());
                    if (!databaseCondition.isEmpty()) {
                        conditions.add(databaseCondition);
                    }
                    dependency.add(origin, ref.fallbackReason(), ordinal, conditions,
                            variant.additionalInputPaths(ref.start(), ref.end(), origin), bindingInputs, keyOrder);
                }
                reasons.addAll(shapeReasons);
                exhaustive &= shapeReasons.isEmpty();
                if (result.reasons().isEmpty() && !variant.unresolved()) {
                    completeShapes.add(Set.copyOf(found));
                }
            }
            if (expansion.reasons().contains("variant_limit")) {
                limit();
            }
            return new PhaseCoverage(exhaustive, completeShapes);
        }
    }

    private static Set<String> databaseCases(List<Declaration> declarations, Set<String> fragmentDatabases) {
        Set<String> databases = new TreeSet<>();
        databases.add("");
        declarations.stream().map(Declaration::databaseId).filter(Objects::nonNull).forEach(databases::add);
        // A named fragment is observable even when the statement itself has only a default mapping.
        if (declarations.stream().anyMatch(d -> hasInclude(d.sql()))) {
            databases.addAll(fragmentDatabases);
        }
        return databases;
    }

    private static Map<String, Object> caseCondition(String database, int ordinal, Set<String> sourceDatabases) {
        if (sourceDatabases.size() <= 1) {
            return Map.of();
        }
        if (!database.isEmpty() && sourceDatabases.contains(database)) {
            return Map.of("kind", "database", "ordinal", ordinal, "matched", true, "selector", database);
        }
        // A profile-only selector stays private. The default case lists the source-defined alternatives.
        return Map.of("kind", "database", "ordinal", ordinal, "matched", false,
                "excludedSelectors", sourceDatabases.stream().filter(name -> !name.isEmpty()).toList());
    }

    private static boolean hasInclude(MyBatisAnalysis.Node node) {
        return node != null && ("include".equals(node.tag()) || node.children().stream().anyMatch(MyBatisLineage::hasInclude));
    }

    private static Artifact statementArtifact(List<Declaration> declarations, Declaration first, boolean complete,
            boolean noMapping, Set<String> reasons, Set<Map<String, Object>> issues, List<Dependency> refs,
            boolean seeded) {
        String sourceSql = first.sourceSql() == null ? "" : first.sourceSql();
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("sql", sourceSql);
        fields.put("statementKind", first.kind());
        fields.put("namespace", first.namespace());
        fields.put("statementId", first.name());
        var owners = declarations.stream().map(Declaration::canonicalOwner).filter(Objects::nonNull)
                .distinct().toList();
        if (owners.size() == 1) {
            fields.put("mybatis.declaringType", owners.getFirst());
            declarations.stream().filter(d -> owners.getFirst().equals(d.canonicalOwner())).findFirst()
                    .ifPresent(d -> fields.put("mybatis.declaringPath", d.origin().path()));
        }
        var tables = refs.stream().map(ref -> ref.identity.table().original()).distinct()
                .sorted(String.CASE_INSENSITIVE_ORDER.thenComparing(Comparator.naturalOrder())).toList();
        new MyBatisStatementMetadata(MyBatisStatementMetadata.sqlTypeFromElement(first.kind()), tables,
                MyBatisStatementMetadata.lockingFromSql(sourceSql)).writeInto(fields);
        Map<String, Object> analysis = new LinkedHashMap<>();
        analysis.put("coverage", complete ? "COMPLETE" : "INCOMPLETE");
        var origins = declarations.stream().map(MyBatisLineage::declarationFields).distinct().toList();
        analysis.put("origins", origins.stream().limit(MAX_VARIANTS).toList());
        if (origins.size() > MAX_VARIANTS) {
            analysis.put("omittedOriginCount", origins.size() - MAX_VARIANTS);
        }
        if (noMapping) {
            analysis.put("mapping", "NONE");
        }
        if (!issues.isEmpty()) {
            analysis.put("issues", List.copyOf(issues));
        }
        analysis.put("reasonCodes", List.copyOf(reasons));
        if (seeded) {
            analysis.put("exploration", "ARM_SEEDS");
        }
        analysis.put("dependencies", refs.stream().map(Dependency::fields).toList());
        if (declarations.size() == 1) {
            analysis.putAll(first.provider());
        }
        fields.put(MyBatisAnalysis.FIELD, Map.copyOf(analysis));
        List<Evidence> evidence = declarations.stream().map(Declaration::origin).distinct()
                .map(origin -> origin.evidence(Confidence.EXACT, "MyBatis mapped statement")).toList();
        return new Artifact(first.id(), "mybatis.statement", "root", first.name(),
                first.namespace() + "." + first.name(), "MyBatis statement " + first.name(), sourceSql,
                first.origin().path(), Map.copyOf(fields), PRODUCER, GENERATION, evidence);
    }

    private static Map<String, Object> declarationFields(Declaration declaration) {
        Map<String, Object> fields = new LinkedHashMap<>(declaration.origin().fields());
        fields.put("kind", declaration.kind());
        if (declaration.databaseId() != null && !declaration.databaseId().isEmpty()) {
            fields.put("databaseSelector", declaration.databaseId());
        }
        fields.putAll(declaration.provider());
        return Map.copyOf(fields);
    }

    private static Diagnostic diagnostic(Artifact artifact, Origin origin, String code, String reason, boolean emitted) {
        return new Diagnostic(code, DiagnosticSeverity.WARN, "MyBatis table analysis reported " + reason + ".",
                List.of(artifact.id()), origin.path(), artifact.evidence(),
                "Inspect the mapper declaration and its project profile settings.", GENERATION, PRODUCER,
                Map.of("reason", reason, "statementId", artifact.id(), "sourcePath", origin.path(),
                        "lineStart", origin.startLine(), "lineEnd", origin.endLine(), "targetEmitted", emitted,
                        "statementKind", artifact.fields().get("statementKind")));
    }

    private record Support(Evidence evidence, Map<String, Object> fields) {
        boolean sameBand(Support other) {
            return evidence.confidence() == other.evidence.confidence()
                    && Objects.equals(fields.get("keyOrder"), other.fields.get("keyOrder"));
        }
    }

    private static final class Dependency {
        private final DatabaseTableIdentity identity;
        private final String direction;
        private final List<Support> support = new ArrayList<>();
        private final Set<String> additionalInputPaths = new LinkedHashSet<>();
        private String applicability;
        private Confidence confidence = Confidence.HEURISTIC;
        private int omitted;

        private Dependency(DatabaseTableIdentity identity, String direction) {
            this.identity = identity;
            this.direction = direction;
        }

        private void add(Origin origin, String fallbackReason, int variant, List<Map<String, Object>> conditions,
                List<String> inputPaths, List<String> bindingInputPaths, String keyOrder) {
            additionalInputPaths.addAll(inputPaths);
            bindingInputPaths.stream().filter(path -> !path.equals(origin.path()))
                    .forEach(additionalInputPaths::add);
            Confidence band = fallbackReason == null ? Confidence.INFERRED : Confidence.HEURISTIC;
            if (band.weight() > confidence.weight()) {
                confidence = band;
            }
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("provenance", fallbackReason == null ? "JSQLPARSER" : "REGEX_FALLBACK");
            fields.put("confidence", band.name());
            fields.put("variant", variant);
            fields.put("conditions", List.copyOf(conditions));
            fields.put("evidence", origin.fields());
            if (keyOrder != null) {
                fields.put("keyOrder", keyOrder);
            }
            if (fallbackReason != null) {
                fields.put("fallbackReason", fallbackReason);
            }
            var item = new Support(origin.evidence(band, fallbackReason == null
                    ? "SQL table reference" : "SQL table reference from guarded fallback"), Map.copyOf(fields));
            if (support.contains(item)) {
                return;
            }
            if (support.size() < MAX_SUPPORT) {
                support.add(item);
            } else {
                // Keep the first representative of each provenance and execution phase.
                if (support.stream().noneMatch(item::sameBand)) {
                    for (int i = support.size() - 1; i > 0; i--) {
                        if (support.subList(0, i).stream().anyMatch(support.get(i)::sameBand)) {
                            support.set(i, item);
                            break;
                        }
                    }
                }
                omitted++;
            }
        }

        /**
         * Feature 459: support from the depth-first run of a seeded statement. Its variants are renumbered past the
         * seeded run's, so a variant ordinal names one shape, and it is marked, since its branch ordinals are that run's.
         */
        private Dependency carried(int offset) {
            for (int i = 0; i < support.size(); i++) {
                var item = support.get(i);
                Map<String, Object> fields = new LinkedHashMap<>(item.fields());
                fields.put("variant", (Integer) fields.get("variant") + offset);
                fields.put("exploration", "DEPTH_FIRST");
                support.set(i, new Support(item.evidence(), Map.copyOf(fields)));
            }
            return this;
        }

        private Map<String, Object> fields() {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("targetId", identity.id());
            fields.put("direction", direction);
            fields.put("applicability", applicability);
            fields.put("confidence", confidence.name());
            fields.put("support", support.stream().map(Support::fields).toList());
            fields.put("omittedSupportCount", omitted);
            if (!additionalInputPaths.isEmpty()) {
                fields.put("sourceInputs", additionalInputPaths.stream().sorted().toList());
            }
            return Map.copyOf(fields);
        }

        private Link link(String statementId) {
            return MyBatisTableLinkExtractor.analyzedLink(statementId, identity, direction, confidence, fields(),
                    support.stream().map(Support::evidence).toList());
        }
    }
}
