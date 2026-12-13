package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.DatabaseIdentifierComponent;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.sql.SqlTableReferenceExtractor;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import net.sf.jsqlparser.parser.CCJSqlParserTreeConstants;
import net.sf.jsqlparser.parser.Node;
import net.sf.jsqlparser.parser.SimpleNode;
import net.sf.jsqlparser.parser.Token;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.OutputClause;
import net.sf.jsqlparser.statement.ReturningClause;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.ParenthesedFromItem;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.TableFunction;
import net.sf.jsqlparser.statement.select.TableStatement;
import net.sf.jsqlparser.statement.select.Values;
import net.sf.jsqlparser.statement.select.WithItem;
import net.sf.jsqlparser.statement.update.Update;

import static io.effective.retrieval.plugin.mybatis.MyBatisSqlTokens.Kind.DELIMITED;
import static io.effective.retrieval.plugin.mybatis.MyBatisSqlTokens.Kind.LITERAL;
import static io.effective.retrieval.plugin.mybatis.MyBatisSqlTokens.Kind.WORD;

/** Directional table analysis for one rendered mapper SQL shape. Offsets are UTF-16, end-exclusive. */
final class MyBatisSqlAnalyzer {
    static final String HOLE = MyBatisSqlTokens.HOLE;
    private static final String READS = "reads";
    private static final String WRITES = "writes";
    private static final String UNSUPPORTED = "unsupported_sql";
    private static final String LIMIT = "primary_limit";
    private static final String UNKNOWN = "unknown_substitution";
    private static final int MAX_AST_NODES = 8_192;
    private static final int MAX_FALLBACK_BYTES = 16 * 1024;
    private static final Set<String> VERBS = Set.of("SELECT", "INSERT", "UPDATE", "DELETE");
    private static final Set<String> READ_END = Set.of("WHERE", "GROUP", "ORDER", "HAVING", "LIMIT", "OFFSET",
            "FETCH", "QUALIFY", "WINDOW", "FOR", "RETURNING", "UNION", "EXCEPT", "INTERSECT", "MINUS");
    private static final Set<String> NON_NAMES = Set.of("SELECT", "INSERT", "UPDATE", "DELETE", "INTO", "FROM",
            "JOIN", "WHERE", "GROUP", "ORDER", "BY", "HAVING", "LIMIT", "OFFSET", "FETCH", "QUALIFY", "WINDOW",
            "ON", "USING", "SET", "VALUES", "VALUE", "RETURNING", "OUTPUT", "LEFT", "RIGHT", "FULL", "INNER",
            "OUTER", "CROSS", "APPLY", "WITH", "RECURSIVE", "AS", "UNION", "EXCEPT", "INTERSECT", "MINUS",
            "FOR", "LATERAL", "ONLY", "TABLE", "PIVOT", "UNPIVOT", "NULL", "DEFAULT", "END");

    private final MyBatisParserWorker worker;

    MyBatisSqlAnalyzer() {
        this(MyBatisParserWorker.SHARED);
    }

    MyBatisSqlAnalyzer(MyBatisParserWorker worker) {
        this.worker = worker;
    }

    Result analyze(String sql, String kind, String statementId, Evidence origin) {
        return analyze(sql, kind, statementId, origin, new Budget());
    }

    Result analyze(String sql, String kind, String statementId, Evidence origin, Budget budget) {
        MyBatisParserWorker.requireActive(statementId, origin);
        if (budget.hardLimit) {
            return new Result(List.of(), List.of(LIMIT), false);
        }
        MyBatisSqlTokens.Scan scan = MyBatisSqlTokens.scan(sql);
        Analysis result = new Analysis(sql, scan, budget);
        if (scan.firstHole() < sql.length()) {
            result.reasons.add(UNKNOWN);
        }
        String fallbackReason = scan.reason();
        if (fallbackReason == null) {
            try {
                MyBatisParserWorker.Parsed parsed = worker.parse(sql, statementId, origin);
                if (result.index(parsed.root())) {
                    result.statement(parsed.statement());
                    result.auditUnclassifiedTables();
                    if (result.reasons.contains(UNSUPPORTED)) {
                        fallbackReason = UNSUPPORTED;
                    }
                } else {
                    fallbackReason = result.reasons.contains(LIMIT) ? LIMIT : UNSUPPORTED;
                }
            } catch (MyBatisParserWorker.InputFailure failure) {
                fallbackReason = failure.getMessage();
            }
        }
        boolean fallbackAttempted = false;
        if (fallbackReason != null) {
            result.reasons.add(fallbackReason);
            if (scan.recoverable() && !budget.hardLimit) {
                result.fallback(fallbackReason);
                fallbackAttempted = true;
            }
        }
        MyBatisParserWorker.requireActive(statementId, origin);
        return result.finish(fallbackAttempted);
    }

    /**
     * Feature 457 (FR-001..003): true when {@code tokens[index]} is an unquoted dialect keyword inside its
     * construct rather than a table name: PostgreSQL {@code ROWS FROM (} or Db2 {@code NEW|FINAL|OLD TABLE (} in a
     * relation slot (after {@code FROM}, {@code JOIN} or a comma),
     * or a MySQL modifier in {@code UPDATE LOW_PRIORITY|IGNORE <one token> SET}. The last shape is also
     * table-plus-alias where the word is not reserved, so the fallback refuses it rather than guess.
     * {@link MyBatisSqlTokens.Lexeme#is} never matches a delimited identifier. The analyzer and the warm-refresh
     * withdrawal proof share this one rule; indexes at or beyond {@code limit} never match.
     */
    static boolean dialectToken(List<MyBatisSqlTokens.Lexeme> tokens, int limit, int index, String direction) {
        if (index < 0 || index + 2 >= Math.min(limit, tokens.size())) {
            return false;
        }
        MyBatisSqlTokens.Lexeme token = tokens.get(index);
        MyBatisSqlTokens.Lexeme next = tokens.get(index + 1);
        MyBatisSqlTokens.Lexeme after = tokens.get(index + 2);
        if (READS.equals(direction)) {
            MyBatisSqlTokens.Lexeme before = index > 0 ? tokens.get(index - 1) : null;
            if (before == null || !(before.is("FROM") || before.is("JOIN") || before.is(","))) {
                return false;
            }
            return token.is("ROWS") && next.is("FROM") && after.is("(")
                    || (token.is("NEW") || token.is("FINAL") || token.is("OLD")) && next.is("TABLE") && after.is("(");
        }
        // The token between the modifier and SET is deliberately unconstrained: refusing a malformed shape such as
        // UPDATE IGNORE , SET is the safe side.
        return WRITES.equals(direction) && index > 0 && tokens.get(index - 1).is("UPDATE")
                && (token.is("LOW_PRIORITY") || token.is("IGNORE")) && after.is("SET");
    }

    /** Proves the old regex could only have found this unqualified read inside a string literal. */
    static boolean invalidatesLegacyLiteralReference(String sql, DatabaseTableIdentity target, String direction) {
        if (!READS.equals(direction) || !target.catalog().isMissing() || !target.schema().isMissing()
                || target.table().quoted() || !target.table().normalized().matches("[A-Z_][A-Z0-9_]*")) {
            return false;
        }
        MyBatisSqlTokens.Scan scan = MyBatisSqlTokens.scan(sql);
        if (scan.reason() != null || scan.firstHole() < sql.length()) {
            return false;
        }
        String table = Pattern.quote(target.table().normalized());
        Pattern word = Pattern.compile("(?i)(?<![\\p{L}\\p{N}_$])" + table + "(?![\\p{L}\\p{N}_$])");
        Pattern anchor = Pattern.compile("(?i)\\b(?:FROM|JOIN)\\s+" + table + "(?![\\p{L}\\p{N}_$]|\\s*\\.)");
        boolean found = false;
        for (MyBatisSqlTokens.Lexeme token : scan.tokens()) {
            if (token.kind() == LITERAL) {
                found |= anchor.matcher(token.image()).find();
            } else if (word.matcher(token.image()).find()) {
                return false;
            }
        }
        return found;
    }

    record Reference(DatabaseTableIdentity identity, String direction, int start, int end, String fallbackReason) {
        boolean fallback() {
            return fallbackReason != null;
        }
    }

    record Result(List<Reference> references, List<String> reasons, boolean fallbackAttempted) {
    }

    static final class Budget {
        private final Set<Fact> facts = new HashSet<>();
        private int fallbackCandidates = 128;
        private boolean hardLimit;

        private boolean admit(DatabaseTableIdentity identity, String direction) {
            Fact fact = new Fact(identity.id(), direction);
            if (facts.size() < 512 || facts.contains(fact)) {
                facts.add(fact);
                return true;
            }
            hardLimit = true;
            return false;
        }
    }

    private record Fact(String targetId, String direction) {
    }

    private record TreeFrame(Node node, Select scope) {
    }

    private record TableSpan(int start, int end, boolean wildcardQualifier) {
    }

    private record Scope(Set<String> visible, Set<String> pending) {
        private static final Scope EMPTY = new Scope(Set.of(), Set.of());

        private boolean uncertain(String name) {
            return pending.contains(name) || quoteCollision(visible, name) || quoteCollision(pending, name);
        }
    }

    private static final class Analysis {
        private final String sql;
        private final MyBatisSqlTokens.Scan scan;
        private final Budget budget;
        private final Set<String> reasons = new LinkedHashSet<>();
        private final List<Reference> references = new ArrayList<>();
        private final Map<Select, List<Select>> nestedQueries = new IdentityHashMap<>();
        private final Map<Table, TableSpan> tableSpans = new IdentityHashMap<>();
        private final Set<Select> visitedQueries = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Set<Table> classifiedTables = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Set<FromItem> blockedFromItems = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Set<Integer> parsedPositions = new HashSet<>();
        private final Set<String> fallbackCteNames = new HashSet<>();
        private int fallbackEnd;

        private Analysis(String sql, MyBatisSqlTokens.Scan scan, Budget budget) {
            this.sql = sql;
            this.scan = scan;
            this.budget = budget;
        }

        private boolean index(Node root) {
            if (root == null) {
                reasons.add(UNSUPPORTED);
                return false;
            }
            List<Integer> lines = lineStarts(sql);
            ArrayDeque<TreeFrame> stack = new ArrayDeque<>();
            stack.push(new TreeFrame(root, null));
            int nodes = 0;
            while (!stack.isEmpty()) {
                if (++nodes > MAX_AST_NODES) {
                    reasons.add(LIMIT);
                    parsedPositions.clear();
                    return false;
                }
                TreeFrame frame = stack.pop();
                Select scope = frame.scope();
                Node node = frame.node();
                if (node instanceof SimpleNode simple) {
                    if (simple.jjtGetValue() instanceof Select select && select != scope) {
                        nestedQueries.computeIfAbsent(scope, ignored -> new ArrayList<>()).add(select);
                        scope = select;
                    }
                    if (simple.getId() == CCJSqlParserTreeConstants.JJTTABLENAME
                            && simple.jjtGetValue() instanceof Table table) {
                        Token first = simple.jjtGetFirstToken();
                        Token last = simple.jjtGetLastToken();
                        int start = offset(lines, first.beginLine, first.beginColumn - 1);
                        int end = offset(lines, last.endLine, last.endColumn);
                        boolean wildcard = last.next != null && ".".equals(last.next.image)
                                && last.next.next != null && "*".equals(last.next.next.image);
                        tableSpans.put(table, new TableSpan(start, end, wildcard));
                        parsedPositions.add(start);
                    }
                }
                for (int i = node.jjtGetNumChildren() - 1; i >= 0; i--) {
                    stack.push(new TreeFrame(node.jjtGetChild(i), scope));
                }
            }
            return true;
        }

        private void statement(Statement statement) {
            Scope scope;
            switch (statement) {
                case Select select -> {
                    select(select, Scope.EMPTY);
                    return;
                }
                case Insert insert -> {
                    scope = with(insert.getWithItemsList(), Scope.EMPTY);
                    table(insert.getTable(), WRITES, scope);
                    select(insert.getSelect(), scope);
                    if (insert.getConflictAction() != null || insert.getConflictTarget() != null
                            || !orEmpty(insert.getSetUpdateSets()).isEmpty()
                            || !orEmpty(insert.getDuplicateUpdateSets()).isEmpty()) {
                        reasons.add(UNSUPPORTED);
                    }
                    returning(insert.getReturningClause(), insert.getOutputClause());
                }
                case Update update -> {
                    scope = with(update.getWithItemsList(), Scope.EMPTY);
                    Table target = update.getTable();
                    boolean ambiguous = !orEmpty(update.getStartJoins()).isEmpty();
                    if (target != null && target.getAlias() == null && target.getNameParts().size() == 1) {
                        blockTargetAlias(update.getFromItem(), target);
                        for (Join join : orEmpty(update.getJoins())) {
                            blockTargetAlias(join.getRightItem(), target);
                        }
                        ambiguous |= !blockedFromItems.isEmpty();
                    }
                    if (ambiguous) {
                        reasons.add(UNSUPPORTED);
                        exclude(target);
                    } else {
                        table(target, WRITES, scope);
                    }
                    from(update.getFromItem(), scope);
                    joins(update.getJoins(), scope);
                    returning(update.getReturningClause(), update.getOutputClause());
                }
                case Delete delete -> {
                    scope = with(delete.getWithItemsList(), Scope.EMPTY);
                    Table target = delete.getTable();
                    if (target != null && target.getAlias() == null && target.getNameParts().size() == 1) {
                        for (Table source : orEmpty(delete.getUsingList())) {
                            blockTargetAlias(source, target);
                        }
                    }
                    if (!delete.isHasFrom() || !orEmpty(delete.getTables()).isEmpty()
                            || !orEmpty(delete.getJoins()).isEmpty() || !blockedFromItems.isEmpty()) {
                        reasons.add(UNSUPPORTED);
                        exclude(target);
                        orEmpty(delete.getTables()).forEach(this::exclude);
                    } else {
                        table(target, WRITES, scope);
                    }
                    for (Table source : orEmpty(delete.getUsingList())) {
                        from(source, scope);
                    }
                    returning(delete.getReturningClause(), delete.getOutputClause());
                }
                default -> {
                    reasons.add(UNSUPPORTED);
                    return;
                }
            }
            // JJTree links expression subqueries even in dialect clauses that visitor adapters skip.
            nested(null, scope);
        }

        private void select(Select select, Scope outer) {
            if (select == null || !visitedQueries.add(select)) {
                return;
            }
            Scope scope = with(select.getWithItemsList(), outer);
            exclude(select.getForUpdateTable());
            switch (select) {
                case PlainSelect plain -> {
                    from(plain.getFromItem(), scope);
                    joins(plain.getJoins(), scope);
                    if (!orEmpty(plain.getIntoTables()).isEmpty() || plain.getIntoTempTable() != null
                            || !orEmpty(plain.getLateralViews()).isEmpty() || plain.isUsingOnly()
                            || plain.isUsingFinal()) {
                        reasons.add(UNSUPPORTED);
                        orEmpty(plain.getIntoTables()).forEach(this::exclude);
                        exclude(plain.getIntoTempTable());
                    }
                }
                case SetOperationList set -> orEmpty(set.getSelects()).forEach(branch -> select(branch, scope));
                case ParenthesedSelect parenthesed -> select(parenthesed.getSelect(), scope);
                case TableStatement tableStatement -> {
                    reasons.add(UNSUPPORTED);
                    exclude(tableStatement.getTable());
                }
                case Values ignored -> {
                    // Expressions nested in VALUES are visited through the same JJTree links.
                }
                default -> reasons.add(UNSUPPORTED);
            }
            nested(select, scope);
        }

        private Scope with(List<WithItem> definitions, Scope outer) {
            if (definitions == null || definitions.isEmpty()) {
                return outer;
            }
            Set<String> names = new LinkedHashSet<>();
            List<String> definitionNames = new ArrayList<>(definitions.size());
            Set<String> pending = new HashSet<>(outer.pending());
            Set<String> visible = new HashSet<>(outer.visible());
            boolean recursive = definitions.stream().anyMatch(WithItem::isRecursive);
            if (recursive) {
                reasons.add(UNSUPPORTED);
            }
            for (WithItem definition : definitions) {
                String name = parsedAliasKey(definition.getAlias() == null ? null : definition.getAlias().getName());
                definitionNames.add(name);
                if (name != null) {
                    if (!names.add(name)) {
                        reasons.add(UNSUPPORTED);
                    }
                    pending.add(name);
                }
            }
            for (int i = 0; i < definitions.size(); i++) {
                WithItem definition = definitions.get(i);
                visitedQueries.add(definition);
                String name = definitionNames.get(i);
                Set<String> bodyVisible = recursive ? new HashSet<>(visible) : visible;
                if (recursive) {
                    bodyVisible.addAll(names);
                }
                select(definition.getSelect(), new Scope(bodyVisible, pending));
                if (name != null) {
                    visible.add(name);
                    if (!outer.pending().contains(name)) {
                        pending.remove(name);
                    }
                }
            }
            return new Scope(visible, pending);
        }

        private void nested(Select owner, Scope scope) {
            for (Select query : orEmpty(nestedQueries.get(owner))) {
                select(query, scope);
            }
        }

        private void from(FromItem item, Scope scope) {
            if (item == null) {
                return;
            }
            if (item.getPivot() != null || item.getUnPivot() != null) {
                reasons.add(UNSUPPORTED);
            }
            switch (item) {
                case Table table -> {
                    if (blockedFromItems.contains(item)) {
                        exclude(table);
                    } else {
                        table(table, READS, scope);
                    }
                }
                case ParenthesedFromItem wrapped -> {
                    from(wrapped.getFromItem(), scope);
                    joins(wrapped.getJoins(), scope);
                }
                case Select query -> select(query, scope);
                case TableFunction ignored -> {
                    // The function name is never a table. Its nested queries are indexed separately.
                }
                default -> reasons.add(UNSUPPORTED);
            }
        }

        private void joins(List<Join> joins, Scope scope) {
            for (Join join : orEmpty(joins)) {
                from(join.getRightItem(), scope);
            }
        }

        private void blockTargetAlias(FromItem source, Table target) {
            if (source == null) {
                return;
            }
            String targetKey = parsedAliasKey(target.getNameParts().getFirst());
            if (source.getAlias() != null
                    && possiblySameName(targetKey, parsedAliasKey(source.getAlias().getName()))) {
                blockedFromItems.add(source);
            }
            if (source instanceof Table table && table.getNameParts().size() > 1
                    && possiblySameName(targetKey, parsedAliasKey(table.getNameParts().getFirst()))) {
                blockedFromItems.add(source);
            }
            if (source instanceof ParenthesedFromItem wrapped) {
                blockTargetAlias(wrapped.getFromItem(), target);
                for (Join join : orEmpty(wrapped.getJoins())) {
                    blockTargetAlias(join.getRightItem(), target);
                }
            }
        }

        private String parsedAliasKey(String name) {
            try {
                return aliasKey(name);
            } catch (IllegalArgumentException invalidIdentifier) {
                // JSqlParser accepts blank quoted aliases that canonical identifiers cannot encode.
                reasons.add(UNSUPPORTED);
                return null;
            }
        }

        private void returning(ReturningClause returning, OutputClause output) {
            if (returning != null && !orEmpty(returning.getDataItems()).isEmpty()) {
                reasons.add(UNSUPPORTED);
            }
            if (output != null && (output.getOutputTable() != null || output.getTableVariable() != null)) {
                reasons.add(UNSUPPORTED);
                exclude(output.getOutputTable());
            }
        }

        private void exclude(Table table) {
            if (table != null) {
                classifiedTables.add(table);
            }
        }

        private void table(Table table, String direction, Scope scope) {
            if (table == null || !classifiedTables.add(table)) {
                return;
            }
            TableSpan span = tableSpans.get(table);
            if (span == null) {
                reasons.add(UNSUPPORTED);
                return;
            }
            if (span.end() > scan.firstHole()) {
                return;
            }
            MyBatisSqlTokens.Name name = scan.nameAt(scan.tokenAt(span.start()));
            if (name == null || name.end() != span.end()
                    || !name.parts().reversed().equals(table.getNameParts())) {
                reasons.add(UNSUPPORTED);
                return;
            }
            if (!scan.sourceBacked(name, sql.length())) {
                return;
            }
            if (name.parts().size() == 1) {
                String key = aliasKey(name.parts().getFirst());
                if (scope.visible().contains(key)) {
                    if (WRITES.equals(direction)) {
                        reasons.add(UNSUPPORTED);
                    }
                    return;
                }
                if (scope.uncertain(key)) {
                    reasons.add(UNSUPPORTED);
                    return;
                }
                if (READS.equals(direction) && key.equals("u:DUAL")) {
                    return;
                }
            }
            add(name, direction, null);
        }

        private void auditUnclassifiedTables() {
            if (tableSpans.entrySet().stream().anyMatch(entry -> !classifiedTables.contains(entry.getKey())
                    && !entry.getValue().wildcardQualifier() && entry.getValue().end() <= scan.firstHole())) {
                reasons.add(UNSUPPORTED);
            }
        }

        private void add(MyBatisSqlTokens.Name name, String direction, String fallbackReason) {
            DatabaseTableIdentity identity = name.identity();
            if (!budget.hardLimit && budget.admit(identity, direction)) {
                references.add(new Reference(identity, direction, name.start(), name.end(), fallbackReason));
            } else {
                reasons.add(LIMIT);
            }
        }

        private Result finish(boolean fallbackAttempted) {
            return new Result(List.copyOf(references), List.copyOf(reasons), fallbackAttempted);
        }

        private void fallback(String reason) {
            fallbackEnd = fallbackTokenEnd();
            int verb = verbAfterWith(0);
            if (verb < 0) {
                return;
            }
            if (is(verb, "SELECT")) {
                fallbackReads(verb, reason);
            } else if (is(verb, "INSERT") && is(verb + 1, "INTO")) {
                MyBatisSqlTokens.Name name = candidate(verb + 2);
                if (name != null && (is(name.next(), "(") || is(name.next(), "VALUES")
                        || is(name.next(), "DEFAULT") || is(name.next(), "WITH") || is(name.next(), "SELECT"))) {
                    recover(name, WRITES, "INSERT INTO ", "", reason);
                }
                int select = firstTopLevel(verb + 2, Set.of("SELECT", "WITH"));
                if (select >= 0) {
                    int source = verbAfterWith(select);
                    if (source >= 0 && is(source, "SELECT")) {
                        fallbackReads(source, reason);
                    }
                }
            } else if (is(verb, "UPDATE")) {
                MyBatisSqlTokens.Name name = candidate(verb + 1);
                if (name != null && !dialectToken(scan.tokens(), fallbackEnd, verb + 1, WRITES)) {
                    int clause = afterAlias(name.next());
                    MyBatisSqlTokens.Name column = scan.nameAt(clause + 1);
                    if (is(clause, "SET") && column != null && is(column.next(), "=")
                            && (name.parts().size() > 1
                                || (scan.atEnd(fallbackEnd) && firstTopLevel(clause + 1, Set.of("FROM")) < 0))) {
                        recover(name, WRITES, "UPDATE ", " SET er_column = 1", reason);
                    }
                }
            } else if (is(verb, "DELETE") && is(verb + 1, "FROM")) {
                MyBatisSqlTokens.Name name = candidate(verb + 2);
                if (name != null) {
                    int clause = afterAlias(name.next());
                    if (scan.atEnd(clause) || is(clause, ";") || is(clause, "WHERE")
                            || is(clause, "RETURNING") || is(clause, "ORDER") || is(clause, "LIMIT")) {
                        recover(name, WRITES, "DELETE FROM ", "", reason);
                    }
                }
            }
        }

        private int verbAfterWith(int start) {
            if (!is(start, "WITH")) {
                return verbAt(start);
            }
            int next = start + (is(start + 1, "RECURSIVE") ? 2 : 1);
            while (next < fallbackEnd) {
                MyBatisSqlTokens.Lexeme alias = scan.tokens().get(next);
                if (!alias.isName()) {
                    return -1;
                }
                fallbackCteNames.add(aliasKey(alias.image()));
                next++;
                if (is(next, "(")) {
                    next = afterParentheses(next);
                }
                if (next < 0 || !is(next, "AS") || !is(next + 1, "(")) {
                    return -1;
                }
                next = afterParentheses(next + 1);
                if (next < 0) {
                    return -1;
                }
                if (!is(next, ",")) {
                    return verbAt(next);
                }
                next++;
            }
            return -1;
        }

        private int verbAt(int index) {
            return index < fallbackEnd && VERBS.contains(scan.tokens().get(index).keyword()) ? index : -1;
        }

        private int afterParentheses(int start) {
            int depth = scan.tokens().get(start).depth();
            for (int i = start + 1; i < fallbackEnd; i++) {
                if (scan.tokens().get(i).depth() == depth && is(i, ")")) {
                    return i + 1;
                }
            }
            return -1;
        }

        private void fallbackReads(int select, String reason) {
            boolean inRelations = false;
            boolean commaAllowed = false;
            for (int i = select + 1; i < fallbackEnd; i++) {
                MyBatisSqlTokens.Lexeme token = scan.tokens().get(i);
                if (token.depth() != 0) {
                    continue;
                }
                if (READ_END.contains(token.keyword())) {
                    return;
                }
                if (!inRelations && token.is("FROM") && i == select + 1) {
                    return;
                }
                if (token.is("FROM") && is(i - 1, "DISTINCT")) {
                    continue;
                }
                if ((!inRelations && token.is("FROM"))
                        || (inRelations && (token.is("JOIN") || (commaAllowed && token.is(","))))) {
                    inRelations = true;
                    commaAllowed = true;
                    MyBatisSqlTokens.Name name = candidate(i + 1);
                    if (name != null && dialectToken(scan.tokens(), fallbackEnd, i + 1, READS)) {
                        continue;
                    }
                    if (name != null && !is(name.next(), "(") && !is(name.next(), "AS")
                            && !is(name.next(), "WITH")) {
                        recover(name, READS, "SELECT 1 FROM ", "", reason);
                    } else if (name != null && is(name.next(), "AS") && isAlias(name.next() + 1)) {
                        recover(name, READS, "SELECT 1 FROM ", "", reason);
                    }
                } else if (inRelations && token.is("ON")) {
                    commaAllowed = false;
                }
            }
        }

        private MyBatisSqlTokens.Name candidate(int index) {
            if (index >= fallbackEnd) {
                return null;
            }
            MyBatisSqlTokens.Lexeme token = scan.tokens().get(index);
            if (token.depth() != 0 || parsedPositions.contains(token.start())) {
                return null;
            }
            if (budget.fallbackCandidates == 0) {
                reasons.add(LIMIT);
                return null;
            }
            budget.fallbackCandidates--;
            MyBatisSqlTokens.Name name = scan.nameAt(index);
            if (name == null || name.next() > fallbackEnd
                    || (name.next() == fallbackEnd && !scan.atEnd(fallbackEnd))
                    || !scan.sourceBacked(name, sql.length())
                    || is(name.next(), "=") || (token.kind() == WORD && NON_NAMES.contains(token.keyword()))) {
                return null;
            }
            return name;
        }

        private void recover(MyBatisSqlTokens.Name name, String direction, String prefix, String suffix, String reason) {
            if (name.parts().size() == 1) {
                String key = aliasKey(name.parts().getFirst());
                if (fallbackCteNames.contains(key) || quoteCollision(fallbackCteNames, key)) {
                    return;
                }
            }
            // The legacy regex sees a proven relation or target span in isolation. In particular, it
            // cannot scan projected strings, CTE aliases, expression FROM or neighboring clauses.
            String raw = String.join(".", name.parts());
            var salvaged = SqlTableReferenceExtractor.salvage(prefix + raw + suffix).refs();
            if (salvaged.size() == 1 && salvaged.getFirst().linkType().equals(direction)
                    && salvaged.getFirst().identity().id().equals(name.identity().id())) {
                add(name, direction, reason);
            }
        }

        private int afterAlias(int index) {
            if (is(index, "AS") && isAlias(index + 1)) {
                return index + 2;
            }
            return isAlias(index) ? index + 1 : index;
        }

        private boolean isAlias(int index) {
            if (index >= fallbackEnd) {
                return false;
            }
            MyBatisSqlTokens.Lexeme token = scan.tokens().get(index);
            return token.isName() && (token.kind() == DELIMITED || !NON_NAMES.contains(token.keyword()));
        }

        private boolean is(int index, String keyword) {
            return index >= 0 && index < fallbackEnd && scan.tokens().get(index).is(keyword);
        }

        private int firstTopLevel(int start, Set<String> keywords) {
            for (int i = start; i < fallbackEnd; i++) {
                MyBatisSqlTokens.Lexeme token = scan.tokens().get(i);
                if (token.depth() == 0 && token.kind() == WORD && keywords.contains(token.keyword())) {
                    return i;
                }
            }
            return -1;
        }

        private int fallbackTokenEnd() {
            int offset = 0;
            int bytes = 0;
            while (offset < scan.firstHole()) {
                int codePoint = sql.codePointAt(offset);
                bytes += codePoint <= 0x7f ? 1 : codePoint <= 0x7ff ? 2 : codePoint <= 0xffff ? 3 : 4;
                if (bytes > MAX_FALLBACK_BYTES) {
                    break;
                }
                offset += Character.charCount(codePoint);
            }
            int tokenCount = 0;
            while (tokenCount < scan.tokens().size() && scan.tokens().get(tokenCount).end() <= offset) {
                tokenCount++;
            }
            return tokenCount;
        }
    }

    private static String aliasKey(String name) {
        DatabaseIdentifierComponent component = DatabaseIdentifierComponent.fromRaw(name);
        return (component.quoted() ? "q:" : "u:") + component.normalized();
    }

    private static boolean quoteCollision(Set<String> aliases, String name) {
        return aliases.stream().anyMatch(alias -> quoteCollision(alias, name));
    }

    private static boolean possiblySameName(String first, String second) {
        return first != null && second != null && (first.equals(second) || quoteCollision(first, second));
    }

    private static boolean quoteCollision(String first, String second) {
        return first.charAt(0) != second.charAt(0)
                && first.substring(2).equalsIgnoreCase(second.substring(2));
    }

    private static <T> List<T> orEmpty(List<T> items) {
        return items == null ? List.of() : items;
    }

    private static List<Integer> lineStarts(String text) {
        List<Integer> starts = new ArrayList<>();
        starts.add(0);
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                i++;
            }
            if (ch == '\r' || ch == '\n') {
                starts.add(i + 1);
            }
        }
        return starts;
    }

    private static int offset(List<Integer> starts, int line, int column) {
        return line >= 1 && line <= starts.size() ? starts.get(line - 1) + column : -1;
    }
}
