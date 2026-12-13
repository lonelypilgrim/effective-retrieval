package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import io.effective.retrieval.core.api.plugin.sdk.SecretValueRedactor;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Feature 470 (T020–T022): which body string literals become searchable text, in what order, under
 * which caps, and which are withheld because they sit in a credential key context.
 */
class JavaBodyLiteralCollectorTest {

    private static final List<Pattern> DEFAULTS = SecretValueRedactor.resolveKeyPatterns(null).patterns();

    // ---------------------------------------------------------------- keep rules (T020)

    @Test
    void stringLiteralsAndTextBlocksAreKeptAndCharLiteralsAreNot() {
        JavaBodyLiteralCollector.Result result = collect("""
                void m() {
                    String q = "select c from Obs c where c.patient.patientId = :id";
                    String t = \"""
                        Content-Disposition
                        \""";
                    char c = 'x';
                }
                """);
        assertThat(result.values()).containsExactly(
                "select c from Obs c where c.patient.patientId = :id", "Content-Disposition\n");
        assertThat(result.truncated()).isFalse();
    }

    @Test
    void blankAndPunctuationOnlyLiteralsAreDroppedButOneLetterOrDigitIsEnough() {
        JavaBodyLiteralCollector.Result result = collect("""
                void m() {
                    use("");
                    use("   ");
                    use(", ");
                    use("/");
                    use("a");
                    use("7");
                    use("é");
                }
                """);
        assertThat(result.values()).containsExactly("a", "7", "é");
    }

    @Test
    void valuesAlreadyIndexedThroughTheDistinctiveFieldAreNotRepeated() {
        JavaBodyLiteralCollector.Result result = JavaBodyLiteralCollector.collect(
                bodyOf("""
                        void m() {
                            use("ORDER_STATUS_ID");
                            use("orderStatusId");
                        }
                        """),
                Set.of("ORDER_STATUS_ID"), DEFAULTS);
        assertThat(result.values()).containsExactly("orderStatusId");
    }

    @Test
    void outputIsInSourceOrderAndEachValueIsKeptOnceAtItsFirstOccurrence() {
        JavaBodyLiteralCollector.Result result = collect("""
                void m() {
                    use("third-line" + "same-line-later", "dup");
                    use("dup");
                    use(new String[] {"array-elem"});
                }
                """);
        assertThat(result.values()).containsExactly("third-line", "same-line-later", "dup", "array-elem");
    }

    @Test
    void sortingFollowsSourcePositionEvenWhenTreeOrderDiffers() {
        // Build a body whose child order is the reverse of the positions JavaParser recorded.
        BlockStmt body = bodyOf("""
                void m() {
                    use("first");
                    use("second");
                }
                """);
        var statements = body.getStatements();
        var second = statements.get(1);
        statements.remove(second);
        statements.addFirst(second);
        assertThat(JavaBodyLiteralCollector.collect(body, Set.of(), DEFAULTS).values())
                .containsExactly("first", "second");
    }

    @Test
    void literalsWithoutPositionsSortStablyInEncounterOrder() {
        BlockStmt synthetic = new BlockStmt();
        synthetic.addStatement(new ExpressionStmt(new StringLiteralExpr("zeta")));
        synthetic.addStatement(new ExpressionStmt(new StringLiteralExpr("alpha")));
        assertThat(JavaBodyLiteralCollector.collect(synthetic, Set.of(), DEFAULTS).values())
                .containsExactly("zeta", "alpha");
    }

    @Test
    void localClassesAndRecordsArePrunedButLambdasAndAnonymousClassesBelongToTheMember() {
        JavaBodyLiteralCollector.Result result = collect("""
                void m() {
                    class Local { String s() { return "in-local-class"; } }
                    record R(String a) { static String k() { return "in-local-record"; } }
                    Runnable r = () -> use("in-lambda");
                    Object o = new Object() { public String toString() { return "in-anonymous"; } };
                    use("outer");
                }
                """);
        assertThat(result.values()).containsExactly("in-lambda", "in-anonymous", "outer");
    }

    // ---------------------------------------------------------------- caps (T021)

    @Test
    void aLiteralIsCutToThePerLiteralCapAndShorterOnesAreWhole() {
        String at = "a".repeat(JavaBodyLiteralCollector.PER_LITERAL_CAP);
        String under = "b".repeat(JavaBodyLiteralCollector.PER_LITERAL_CAP - 1);
        String over = "c".repeat(JavaBodyLiteralCollector.PER_LITERAL_CAP) + "TAIL";
        JavaBodyLiteralCollector.Result result = collect(
                "void m() { use(\"" + under + "\"); use(\"" + at + "\"); use(\"" + over + "\"); }");
        assertThat(result.values()).containsExactly(under, at, "c".repeat(JavaBodyLiteralCollector.PER_LITERAL_CAP));
        assertThat(result.truncated()).isFalse();
    }

    @Test
    void aCutNeverSplitsASurrogatePair() {
        String prefix = "d".repeat(JavaBodyLiteralCollector.PER_LITERAL_CAP - 1);
        String emoji = "😀"; // one code point, two chars, straddling the cap
        JavaBodyLiteralCollector.Result result = collect("void m() { use(\"" + prefix + emoji + "tail\"); }");
        assertThat(result.values()).containsExactly(prefix);
    }

    @Test
    void theTotalCapIsInclusiveAndTheFirstLiteralThatWouldCrossItStopsTheList() {
        int each = JavaBodyLiteralCollector.PER_LITERAL_CAP;
        assertThat(JavaBodyLiteralCollector.TOTAL_CAP).isEqualTo(4 * each);
        String a = "a".repeat(each);
        String b = "b".repeat(each);
        String c = "c".repeat(each);

        String exact = "e".repeat(each);                // total == cap
        JavaBodyLiteralCollector.Result atCap = collect(uses(a, b, c, exact));
        assertThat(atCap.values()).containsExactly(a, b, c, exact);
        assertThat(atCap.truncated()).isFalse();

        String under = "u".repeat(each - 1);            // total == cap - 1
        JavaBodyLiteralCollector.Result underCap = collect(uses(a, b, c, under));
        assertThat(underCap.values()).containsExactly(a, b, c, under);
        assertThat(underCap.truncated()).isFalse();

        JavaBodyLiteralCollector.Result overCap = collect(uses(a, b, c, exact, "after", "later"));
        assertThat(overCap.values()).containsExactly(a, b, c, exact);
        assertThat(overCap.truncated()).isTrue();
    }

    @Test
    void theFirstCrossingLiteralStopsTheListSoAShortLaterOneIsNotAdmitted() {
        int each = JavaBodyLiteralCollector.PER_LITERAL_CAP;
        String a = "a".repeat(each);
        String b = "b".repeat(each);
        String c = "c".repeat(each);
        String d = "d".repeat(1000);                     // total 4,072
        String crossing = "f".repeat(100);               // 4,172 > cap
        JavaBodyLiteralCollector.Result result = collect(uses(a, b, c, d, crossing, "x"));
        assertThat(result.values()).containsExactly(a, b, c, d);   // "x" would fit, but the list has stopped
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void dedupeAppliesToTheCutValueSoTwoLongLiteralsWithTheSamePrefixCountOnce() {
        String prefix = "p".repeat(JavaBodyLiteralCollector.PER_LITERAL_CAP);
        JavaBodyLiteralCollector.Result result = collect(
                "void m() { use(\"" + prefix + "ONE\"); use(\"" + prefix + "TWO\"); }");
        assertThat(result.values()).containsExactly(prefix);
    }

    @Test
    void initializerBlocksShareOneBudgetAcrossRoots() {
        String s1 = "s".repeat(1000);
        String s2 = "t".repeat(1000);
        String s3 = "u".repeat(1000);
        String s4 = "v".repeat(1000);
        CompilationUnit unit = parse("""
                class C {
                    static { use("%s"); use("%s"); use("%s"); }
                    { use("%s"); use("%s"); }
                    static void use(Object o) {}
                }
                """.formatted(s1, s2, s3, s4, "w".repeat(200)));
        List<Node> blocks = List.copyOf(unit.findAll(com.github.javaparser.ast.body.InitializerDeclaration.class));
        JavaBodyLiteralCollector.Result result = JavaBodyLiteralCollector.collect(blocks, Set.of(), DEFAULTS);
        assertThat(result.values()).containsExactly(s1, s2, s3, s4);
        assertThat(result.truncated()).isTrue();
        // Either block alone stays under the cap: the budget is shared, not per block.
        assertThat(JavaBodyLiteralCollector.collect(blocks.get(1), Set.of(), DEFAULTS).truncated()).isFalse();
    }

    // ---------------------------------------------------------------- redaction (T022)

    @Test
    void context1LocalVariableNamedLikeACredentialHidesItsWholeInitializer() {
        JavaBodyLiteralCollector.Result result = collect("""
                void m(boolean f) {
                    String dbPassword = "hunter2";
                    String apiKey = "pre-" + "fix";
                    String token = f ? "tok-a" : "tok-b";
                    String user = "alice";
                }
                """);
        assertThat(result.values()).containsExactly("alice");
    }

    @Test
    void context2AssignmentToACredentialTargetHidesTheRightHandSide() {
        JavaBodyLiteralCollector.Result result = collect("""
                void m(Holder h, String[] secrets) {
                    this.clientSecret = "s1";
                    h.password = (String) "s2";
                    secrets[0] = "s3";
                    (this.authToken) = "s4";
                    this.endpoint = "https-endpoint";
                }
                """);
        assertThat(result.values()).containsExactly("https-endpoint");
    }

    @Test
    void context3CallOrConstructionNamedLikeACredentialHidesEveryArgument() {
        JavaBodyLiteralCollector.Result result = collect("""
                void m(javax.sql.DataSource ds) {
                    setPassword(String.format("sec-%s", "salt"));
                    Object a = new PasswordAuthentication("bob", "pw-literal");
                    setUser("visible-user");
                }
                """);
        assertThat(result.values()).containsExactly("visible-user");
    }

    @Test
    void context4OnlyTheArgumentImmediatelyAfterAMatchingKeyLiteralIsHidden() {
        JavaBodyLiteralCollector.Result result = collect("""
                void m(java.util.Map<String, String> props) {
                    props.put("db.password", "pw-value");
                    Object o = java.util.Map.of("api_key", "key-value", "user", "admin");
                    props.put(\"""
                        auth.token\""", "text-block-keyed");
                    props.get("password");
                }
                """);
        assertThat(result.values()).containsExactly(
                "db.password", "api_key", "user", "admin", "auth.token", "password");
    }

    @Test
    void context4AppliesToConstructionArgumentsToo() {
        JavaBodyLiteralCollector.Result result = collect("""
                void m() {
                    Object p = new Prop("db.password", "pw-construct");
                    use("kept-x");
                }
                """);
        assertThat(result.values()).containsExactly("db.password", "kept-x");
    }

    @Test
    void context5EveryReturnedLiteralOfAMethodNamedLikeACredentialIsHidden() {
        JavaBodyLiteralCollector.Result result = collectNamed("""
                String getPassword(boolean f) {
                    if (f) return "ret-secret";
                    use("kept-sibling");
                    Object o = new Object() { String getApiKey() { return "anon-secret"; } String name() { return "anon-name"; } };
                    return f ? "ternary-a" : "ternary-b";
                }
                """, "getPassword");
        assertThat(result.values()).containsExactly("kept-sibling", "anon-name");
        // A method whose name does not match keeps its returned literal.
        assertThat(collect("String m() { return \"plain-return\"; }").values()).containsExactly("plain-return");
    }

    @Test
    void context6ALiteralComparedOrPassedAlongsideACredentialNamedValueIsHidden() {
        JavaBodyLiteralCollector.Result result = collect("""
                void m(String password, User u) {
                    if (password.equals("eq-receiver")) { }
                    if ("eq-argument".equals(password)) { }
                    assertEquals("assert-getter", u.getPassword());
                    check(this.apiKey, "field-access");
                    boolean b = token == "binary-eq";
                    boolean n = "binary-ne" != secret;
                    use("kept-sibling", u.getName());
                    log("password reset for", u.getName());
                }
                """);
        assertThat(result.values()).containsExactly("kept-sibling", "password reset for");
    }

    @Test
    void context6DoesNotReachBackThroughAFluentChainToEarlierCalls() {
        // 470 diff r1 re-measurement: Shopizer's security config lost "/auth/login" because a later
        // .addFilterBefore(authenticationTokenFilter(), ...) withheld the whole receiver chain.
        JavaBodyLiteralCollector.Result result = collect("""
                void m(Http http) {
                    http.antMatchers("/auth/login").permitAll()
                        .antMatchers("/auth/register").permitAll()
                        .addFilterBefore(authenticationTokenFilter(), "filter-arg");
                }
                """);
        assertThat(result.values()).containsExactly("/auth/login", "/auth/register");
    }

    @Test
    void context6CoversABuilderCalleeAnEnclosedLiteralReceiverAndALambdaReturn() {
        // 470 diff r2 (Opus): the callee-name path keeps a non-literal receiver's literal; an
        // enclosed literal receiver is still a literal; context 5 reaches a return inside a lambda.
        JavaBodyLiteralCollector.Result calls = collect("""
                void m(Builder builder) {
                    builder.url("builder-url").password("builder-pw");
                    if (("enclosed-literal").equals(password)) { }
                }
                """);
        assertThat(calls.values()).containsExactly("builder-url");
        JavaBodyLiteralCollector.Result lambda = collectNamed("""
                String getPassword() {
                    Supplier<String> s = () -> { return "lambda-return"; };
                    use("kept-lambda-sibling");
                    return s.get();
                }
                """, "getPassword");
        assertThat(lambda.values()).containsExactly("kept-lambda-sibling");
    }

    @Test
    void documentedResidualAssertionStubAndCastChainsKeepTheirLiteral() {
        // 470 diff r2 (Opus): a documented residual (PLUGINS.md, spec Assumptions), closed by the
        // successor java-body-literal-redaction-chains. When that lands, this test flips.
        JavaBodyLiteralCollector.Result result = collect("""
                void m(User u, Repo r, Svc s) {
                    assertThat(u.getPassword()).isEqualTo("assert-chain");
                    when(r.getToken()).thenReturn("stub-chain");
                    doReturn("do-return").when(s).getPassword();
                    if (((String) password).equals("cast-receiver")) { }
                }
                """);
        assertThat(result.values())
                .containsExactlyInAnyOrder("assert-chain", "stub-chain", "do-return", "cast-receiver");
    }

    @Test
    void context4AppliesToExplicitConstructorInvocations() {
        CompilationUnit unit = parse("""
                class C extends Base {
                    C() { super("secret", "ctor-secret-value"); log("plain"); }
                    static void log(String s) {}
                }
                """);
        ConstructorDeclaration constructor = unit.findFirst(ConstructorDeclaration.class).orElseThrow();
        assertThat(JavaBodyLiteralCollector.collect(constructor.getBody(), Set.of(), DEFAULTS).values())
                .containsExactly("secret", "plain");
    }

    @Test
    void configuredPatternsReplaceTheDefaults() {
        List<Pattern> pinOnly = SecretValueRedactor.resolveKeyPatterns(List.of("pin")).patterns();
        JavaBodyLiteralCollector.Result result = JavaBodyLiteralCollector.collect(bodyOf("""
                void m() {
                    String cardPin = "1234-pin";
                    String password = "now-visible";
                }
                """), Set.of(), pinOnly);
        assertThat(result.values()).containsExactly("now-visible");
    }

    @Test
    void aValueThatLooksRandomIsKeptWhenNoKeyContextBindsIt() {
        JavaBodyLiteralCollector.Result result = collect("""
                void m() { use("Zx9qL0pR4mT7vW2y"); }
                """);
        assertThat(result.values()).containsExactly("Zx9qL0pR4mT7vW2y");
    }

    @Test
    void aValueWithheldOnceIsWithheldEverywhereInTheSameMemberInEitherOrder() {
        // secret_scan.py on OpenMRS/OFBiz (470 measurements): a password withheld at its keyed site was
        // still searchable from a second, unkeyed use in the same body (assertEquals, toCharArray()).
        JavaBodyLiteralCollector.Result result = collect("""
                void m(java.util.Map<String, String> req) {
                    char[] early = "changeit-x".toCharArray();
                    req.put("new_admin_password", "Admin123x");
                    use("Admin123x", "kept-sibling");
                    String password = "changeit-x";
                }
                """);
        assertThat(result.values()).containsExactly("new_admin_password", "kept-sibling");
    }

    @Test
    void withheldValuesPropagateAcrossTheRootsOfOneCallButNotBeyondIt() {
        CompilationUnit unit = parse("""
                class C {
                    static { use("shared-pw-1"); }
                    static { String secret = "shared-pw-1"; }
                    void other() { use("shared-pw-1"); }
                    static void use(Object o) {}
                }
                """);
        List<Node> blocks = List.copyOf(unit.findAll(com.github.javaparser.ast.body.InitializerDeclaration.class));
        assertThat(JavaBodyLiteralCollector.collect(blocks, Set.of(), DEFAULTS).values()).isEmpty();
        MethodDeclaration other = unit.findFirst(MethodDeclaration.class,
                candidate -> candidate.getNameAsString().equals("other")).orElseThrow();
        assertThat(JavaBodyLiteralCollector.collect(other.getBody().orElseThrow(), Set.of(), DEFAULTS).values())
                .containsExactly("shared-pw-1");
    }

    // ---------------------------------------------------------------- helpers

    private static JavaBodyLiteralCollector.Result collect(String method) {
        return JavaBodyLiteralCollector.collect(bodyOf(method), Set.of(), DEFAULTS);
    }

    private static JavaBodyLiteralCollector.Result collectNamed(String method, String name) {
        CompilationUnit unit = parse("class C {\n" + method + "\n static void use(Object... o) {}\n}");
        MethodDeclaration declaration = unit.findFirst(MethodDeclaration.class,
                candidate -> candidate.getNameAsString().equals(name)).orElseThrow();
        return JavaBodyLiteralCollector.collect(declaration.getBody().orElseThrow(), Set.of(), DEFAULTS);
    }

    private static String uses(String... literals) {
        StringBuilder method = new StringBuilder("void m() {");
        for (String literal : literals) {
            method.append(" use(\"").append(literal).append("\");");
        }
        return method.append(" }").toString();
    }

    private static BlockStmt bodyOf(String method) {
        CompilationUnit unit = parse("class C {\n" + method + "\n static void use(Object... o) {}\n}");
        MethodDeclaration declaration = unit.findFirst(MethodDeclaration.class,
                candidate -> candidate.getNameAsString().equals("m")).orElseThrow();
        return declaration.getBody().orElseThrow();
    }

    private static CompilationUnit parse(String source) {
        ParserConfiguration configuration = new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21);
        return new JavaParser(configuration).parse(source).getResult().orElseThrow();
    }
}
