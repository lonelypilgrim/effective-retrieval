package io.effective.retrieval.size;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Feature 358 (ROADMAP #222, FR-007/FR-007a) — the scan behind the async-index release guard.
 *
 * <p>Separated from its test class so the predicate can be exercised against a controlled tree while
 * the <em>floor</em> is enforced elsewhere. With the floor welded into a single entry point, a small
 * fixture tree dies on the floor before any predicate verdict is observable, and a guard that merely
 * "fails the scan" would then look correct.
 *
 * <h2>The predicate contract</h2>
 *
 * <p>The unit is a <b>submit site</b> — an individual call that starts asynchronous index work
 * against a {@code @TempDir} — not a method and not a file. An earlier draft judged whole method
 * bodies and whole files, and a fresh review demonstrated four ways through it: one release
 * laundered every submit in a method, a release written BEFORE a submit counted, a helper that was
 * declared and never called counted, and an ordinary {@code for} loop near a {@code "FRESH"}
 * assertion counted. All four are closed by scoring sites in order.
 *
 * <p>Two routes produce submit sites:
 *
 * <ul>
 *   <li><b>facade</b> — {@code x.indexProject(root)} where {@code x} was bound from
 *       {@code McpRetrievalFacade.withRuntimeFactory} and {@code root} is a {@code @TempDir} name.
 *       {@code new McpRetrievalFacade(service)} indexes synchronously and cannot race.</li>
 *   <li><b>gateway</b> — an {@code action=reindex} invocation in a file that builds an async gateway:
 *       {@code gatewayWithRuntimeFactory}, one-argument {@code gatewayForTier}, or
 *       {@code gatewayForTier(advanced, facade, factory)} whose facade argument is itself async —
 *       including when that facade was bound on an earlier line.</li>
 * </ul>
 *
 * <p>A submit site is an offender unless, <b>after it</b> in the same method — or anywhere in one of
 * the class's {@code @AfterEach} methods — there is a release:
 *
 * <ul>
 *   <li>a <b>call</b> (never a declaration) to {@code awaitTerminal} / {@code awaitBound} /
 *       {@code awaitSucceeded} / {@code awaitUntil} / {@code awaitState} (the last only when it
 *       names a terminal state), naming the same path — or an identity-preserving alias of it — or
 *       naming the receiver and no <em>other</em> declared {@code Path}; or</li>
 *   <li>a <b>polling loop</b> whose own body both reads index status and mentions a completion
 *       signal. The loop body is what counts: an assertion on {@code FRESH} that merely follows an
 *       unrelated loop is not a release, because asserting a signal is not waiting for one.</li>
 * </ul>
 *
 * <p>Or unless the site carries a reason-bearing exemption marker
 * ({@code // async-index-release-exempt: <reason>}) on one of the few lines above it. The marker is
 * scoped to the <b>site</b>, so a marker written for one call cannot silently absolve another —
 * which a file-scoped check previously allowed across routes.
 *
 * <h2>Stated blind spots (FR-007b)</h2>
 *
 * <ul>
 *   <li>A submit inside a private helper is released when every in-file caller releases after the
 *       call — but only ONE level: a helper invoked from another helper is not followed.</li>
 *   <li>A release reached only via a base class or a lambda is not followed.</li>
 *   <li>A facade bound with {@code var}, or an index call on a {@code Path} alias rather than the
 *       {@code @TempDir} identifier, is not recognised as a submit site.</li>
 *   <li>{@code tempDir.resolve("absent")} on a root refused at runtime is statically
 *       indistinguishable from a real project root; that is what the marker is for.</li>
 *   <li>A gateway site's target path lives inside a JSON string or a {@code Map} literal, so the
 *       target-path rule cannot be applied to it: any release after it in the method counts.</li>
 *   <li>Async-gateway construction is followed one helper deep; a gateway built three calls away is
 *       not recognised.</li>
 *   <li>{@code METHOD_START} matches four-space-indented methods; deeply nested or inner-class tests
 *       may not be split correctly.</li>
 *   <li>Comments are excluded from release matching and from alias detection. Calls inside
 *       <b>string literals and text blocks</b> are NOT excluded, so a release name appearing inside
 *       one still counts as a release. Both need deliberate authorship to reach.</li>
 * </ul>
 */
final class AsyncIndexTempDirReleaseGuard {

    /** Whitespace-tolerant: a line-wrapped {@code McpRetrievalFacade\n  .withRuntimeFactory(...)}
     *  is normal at this line width, and a literal-substring test dropped such files from the scan
     *  entirely — they were never even counted as examined, so the floor could not notice. */
    private static final Pattern ASYNC_FACADE = Pattern.compile(
            "McpRetrievalFacade\\s*\\.\\s*withRuntimeFactory");

    /** Every {@code Path} name in the file. A release naming a NON-@TempDir path is still naming a
     *  different root, and restricting this to @TempDir names let {@code awaitTerminal(mcp, corpus)}
     *  launder {@code mcp.indexProject(projectRoot)}. */
    private static final Pattern PATH_DECL = Pattern.compile(
            "(?:java\\.nio\\.file\\.)?\\bPath\\s+(\\w+)\\s*[=;,)]");

    private static final Pattern TEMPDIR_DECL = Pattern.compile(
            "@TempDir\\s+(?:(?:final|private|protected|public|static)\\s+)*"
                    + "(?:java\\.nio\\.file\\.)?Path\\s+(\\w+)");

    /** Receiver AND first argument: firing on the synchronous {@code cli.indexProject(root)} is wrong. */
    private static final Pattern INDEX_CALL = Pattern.compile(
            "\\b([A-Za-z_$][\\w$]*)\\.indexProject\\(\\s*([A-Za-z_$][\\w$]*)");

    private static final Pattern ASYNC_FACADE_VAR = Pattern.compile(
            "McpRetrievalFacade\\s+(\\w+)\\s*=\\s*McpRetrievalFacade\\s*\\.\\s*withRuntimeFactory");

    private static final Pattern ASYNC_GATEWAY_INLINE = Pattern.compile(
            "gatewayWithRuntimeFactory\\s*\\(|gatewayForTier\\s*\\(\\s*[^,()]+\\s*\\)"
                    + "|gatewayForTier\\s*\\([^)]*withRuntimeFactory");

    /** Three-arg form; async when the facade argument is, even if bound on an earlier line. */
    private static final Pattern GATEWAY_FOR_TIER_3ARG = Pattern.compile(
            "gatewayForTier\\s*\\(\\s*[^,]+,\\s*([A-Za-z_$][\\w$]*)\\s*,");

    private static final Pattern GATEWAY_REINDEX = Pattern.compile(
            "\"action\"\\s*[:,]\\s*\"reindex\"");

    /**
     * Release helper names. {@code awaitUntil} is the repo's lambda-based poll
     * ({@code AwaitUntil.awaitUntil(() -> "SUCCEEDED".equals(...), timeout)}) — omitting it
     * red-flagged a helper literally named {@code indexAndAwaitFresh}, which is as false a RED as
     * this guard can produce.
     *
     * <p>{@code awaitState} is accepted only when its arguments name a completion signal: it takes
     * the state to wait for, and {@code awaitState(g, root, id, "RUNNING")} waits for a job to
     * START, which is not a release.
     *
     * <p>Deliberately NOT accepted: {@code awaitStarted} and {@code awaitStartedCount}. They wait on
     * the extractor beginning, not finishing, so treating them as releases would be a false green —
     * and both exist in this tree.
     */
    private static final Pattern RELEASE_CALL = Pattern.compile(
            "\\b(?:AsyncIndexReleaseFixture\\s*\\.\\s*|AwaitUntil\\s*\\.\\s*)?"
                    + "(awaitTerminal|awaitBound|awaitSucceeded|awaitUntil|awaitState)\\s*\\(([^;]*)");

    /**
     * The same name in a method SIGNATURE — declaring a helper releases nothing.
     *
     * <p>Discriminated by how the line ENDS, not by what precedes the name. An earlier version keyed
     * on "a type-ish token before the name", which classified {@code return awaitTerminal(gateway);}
     * as a declaration and silently discarded a genuine release — reporting eleven correct files as
     * offenders. A signature ends in {@code {} or carries {@code throws}; a call ends in {@code ;}.
     */
    private static final Pattern RELEASE_DECL = Pattern.compile(
            "(?:awaitTerminal|awaitBound|awaitSucceeded|awaitUntil|awaitState)\\s*\\([^;]*\\)\\s*(?:throws [\\w., ]+)?\\{\\s*$");

    private static final Pattern LOOP_START = Pattern.compile("\\b(?:do|while|for)\\s*[({]");

    /** Reading index status — what makes a loop a POLL rather than an ordinary loop. */
    private static final Pattern STATUS_READ = Pattern.compile(
            "indexStatus\\s*\\(|\"inspect\"|\\.state\\s*\\(\\)|\\.freshness\\s*\\(\\)");

    /** A poll leaves its loop when the signal arrives; an assertion loop just iterates. */
    private static final Pattern LOOP_EXIT = Pattern.compile("\\b(?:break|return)\\b");

    private static final Pattern COMPLETION_SIGNAL = Pattern.compile(
            "\\b(SUCCEEDED|REUSED|FAILED|FRESH)\\b");

    /**
     * How far above a site a marker may sit. Generous on purpose: a marker that explains WHY no job
     * is created is often longer than a few lines, and a tight window silently stopped applying to
     * the site it was written for. Precision comes from the intervening-site rule in
     * {@link #exemptAt}, not from this count — a marker still cannot reach past another submit site.
     */
    private static final int MARKER_LOOKBACK_LINES = 20;

    private static final Pattern EXEMPTION = Pattern.compile(
            "//\\s*async-index-release-exempt:\\s*(\\S.*)");

    /** Annotations may sit on their own lines OR share the signature line ({@code @Test void f() {}). */
    private static final Pattern METHOD_START = Pattern.compile(
            "(?m)^\\s{4}(?:@\\w+(?:\\([^)]*\\))?[^\\n]*?[\\n\\s]\\s*)*?\\s*(?:public|private|protected|\\s)*\\s*"
                    + "(?:void|\\w[\\w<>,\\[\\]. ]*)\\s+(\\w+)\\s*\\([^;{]*\\)\\s*(?:throws [\\w., ]+)?\\{");

    private AsyncIndexTempDirReleaseGuard() {
    }

    record Offender(String file, String method, String path, String why) {
        @Override
        public String toString() {
            return file + "#" + method + "(" + path + ") — " + why;
        }
    }

    record Result(List<Offender> offenders, int examined, int filesWalked) {
    }

    static Result scan(List<Path> testSourceRoots) {
        List<Offender> offenders = new ArrayList<>();
        int examined = 0;
        int walked = 0;
        for (Path root : testSourceRoots) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            List<Path> javaFiles;
            try (Stream<Path> files = Files.walk(root)) {
                javaFiles = files.filter(f -> f.toString().endsWith(".java")).sorted().toList();
            } catch (IOException e) {
                throw new UncheckedIOException("walking " + root, e);
            }
            walked += javaFiles.size();
            for (Path file : javaFiles) {
                if (file.getFileName().toString().startsWith("AsyncIndexTempDirReleaseGuard")) {
                    continue;   // the guard's own sources quote every pattern and would self-match
                }
                String src;
                try {
                    src = Files.readString(file);
                } catch (IOException e) {
                    throw new UncheckedIOException("reading " + file, e);
                }
                if (!isAtRisk(src)) {
                    continue;
                }
                examined++;
                offenders.addAll(inspect(file.getFileName().toString(), src));
            }
        }
        return new Result(List.copyOf(offenders), examined, walked);
    }

    private static boolean isAtRisk(String src) {
        if (!src.contains("@TempDir")) {
            return false;
        }
        boolean facadeRoute = ASYNC_FACADE.matcher(src).find() && src.contains(".indexProject(");
        boolean gatewayRoute = hasAsyncGateway(src) && GATEWAY_REINDEX.matcher(src).find();
        return facadeRoute || gatewayRoute;
    }

    private static boolean hasAsyncGateway(String src) {
        if (ASYNC_GATEWAY_INLINE.matcher(src).find()) {
            return true;
        }
        Set<String> asyncFacades = asyncFacadeVars(src);
        Matcher m = GATEWAY_FOR_TIER_3ARG.matcher(src);
        while (m.find()) {
            if (asyncFacades.contains(m.group(1))) {
                return true;
            }
        }
        return false;
    }

    /** {@code McpRetrievalFacade x = someHelper();} where the helper builds an async facade. */
    private static final Pattern FACADE_FROM_HELPER = Pattern.compile(
            "McpRetrievalFacade\\s+(\\w+)\\s*=\\s*(\\w+)\\s*\\(");

    private static Set<String> asyncFacadeVars(String src) {
        Set<String> vars = new LinkedHashSet<>();
        Matcher m = ASYNC_FACADE_VAR.matcher(src);
        while (m.find()) {
            vars.add(m.group(1));
        }
        // The live idiom is `McpRetrievalFacade facade = freshFacade();` -- a literal-binding test
        // missed four real submit sites against @TempDir in McpAutoBindTest and
        // IndexStatusFromManifestTest. Resolve one level of helper.
        Set<String> asyncHelpers = new LinkedHashSet<>();
        for (Method m2 : methods(src)) {
            if (ASYNC_FACADE.matcher(m2.body()).find() && m2.signature().contains("McpRetrievalFacade")) {
                asyncHelpers.add(m2.name());
            }
        }
        Matcher fh = FACADE_FROM_HELPER.matcher(src);
        while (fh.find()) {
            if (asyncHelpers.contains(fh.group(2))) {
                vars.add(fh.group(1));
            }
        }
        return vars;
    }

    /**
     * A submit inside a private helper is released when every in-file caller releases after the
     * call. This is the dominant correct shape on the gateway route — {@code index(root)} submits,
     * the test that calls it polls — and treating the helper in isolation reported all of them as
     * defects. Applied to every method rather than only to helpers: a {@code @Test} method has no
     * in-file callers, so {@code sawCaller} stays false and it is judged on its own body — which
     * removes any dependence on recognising the {@code @Test} annotation. One level of indirection
     * only; a helper called from another helper is a stated blind spot rather than a silent pass,
     * and a helper nothing calls cannot race anything.
     */
    private static boolean callersRelease(String helperName, List<Method> methods,
            String pathToken, String receiver, Set<String> otherRoots, Set<String> submittingHelpers,
            Set<String> asyncFacadeVars, Set<String> tempDirNames, Set<String> asyncGatewayMethods,
            String aliasScope) {
        // Unqualified, or `this.`-qualified. A bare-name pattern also matched
        // `service.indexProject(root)` -- a different, synchronous method sharing the helper's name
        // -- and every such match was then demanded to release something it never submitted. But
        // excluding ALL qualified forms hid `this.indexIt(mcp)` from the caller scan, leaving the
        // helper reported as an offender though its caller releases correctly: a false RED, which
        // breaks the build rather than merely missing a defect.
        Pattern callSite = Pattern.compile("(?:(?<![.\\w])|(?<=\\bthis\\.))"
                + Pattern.quote(helperName) + "\\s*\\(");
        boolean sawCaller = false;
        for (Method caller : methods) {
            if (caller.name().equals(helperName)) {
                continue;
            }
            // Call sites of EVERY submitting helper, not just this one. Building the list from a
            // single helper meant the intervening-site test could not see another helper's call, so
            // a marker written for `reindexRefused(...)` silently absolved a `reindexReal(...)`
            // below it — the exact cross-site laundering the marker rule claims to prevent.
            List<Integer> helperCalls = new ArrayList<>();
            // The caller's OWN inline submit sites count too. Seeding only from helper calls let a
            // marker written for a direct `mcp.indexProject(refusedRoot)` absolve a helper call
            // below it -- the same cross-site laundering fold 4 closed between helpers, still open
            // between an inline site and a helper.
            // FILTERED exactly as `siteStarts` is. Seeding from every INDEX_CALL/GATEWAY_REINDEX
            // match let a SYNCHRONOUS `cli.indexProject(root)` sitting between a marker and its
            // helper call block the marker -- a false RED, the direction that breaks clean verify.
            Matcher inline = INDEX_CALL.matcher(caller.body());
            while (inline.find()) {
                if (asyncFacadeVars.contains(inline.group(1)) && tempDirNames.contains(inline.group(2))) {
                    helperCalls.add(inline.start());
                }
            }
            if (asyncGatewayMethods.contains(caller.name())) {
                Matcher inlineGw = GATEWAY_REINDEX.matcher(caller.body());
                while (inlineGw.find()) {
                    helperCalls.add(inlineGw.start());
                }
            }
            for (String h : submittingHelpers) {
                Matcher scan = Pattern.compile("(?:(?<![.\\w])|(?<=\\bthis\\.))"
                        + Pattern.quote(h) + "\\s*\\(").matcher(caller.body());
                while (scan.find()) {
                    helperCalls.add(scan.start());
                }
            }
            Matcher m = callSite.matcher(caller.body());
            while (m.find()) {
                sawCaller = true;
                // A reason-bearing marker at the CALL SITE says this particular call starts no job
                // (a refusal, a REUSED, a foreign writer). Without this the helper stayed an
                // offender no matter how carefully each caller was annotated.
                if (exemptAt(caller.body(), m.start(), helperCalls)) {
                    continue;
                }
                // Same rules as an inline release. Passing nulls here disabled BOTH the
                // target-path and same-flow rules at the one level of indirection the guard does
                // follow, so a caller awaiting a different facade on a different root counted.
                if (!releasedAfter(caller.body(), aliasScope, m.end(), pathToken, receiver, otherRoots)) {
                    return false;
                }
            }
        }
        return sawCaller;
    }

    /**
     * Which methods can actually start async gateway work.
     *
     * <p>Deciding this per FILE mis-fires on files that hold both kinds — {@code syncGateway(root)}
     * builds a gateway over {@code new McpRetrievalFacade(service)} and starts no job, but a
     * file-level flag marked its reindexes async anyway and reported correct tests as offenders.
     * A method qualifies when it constructs an async gateway itself, or calls a helper that does.
     * Two levels; deeper chains are a stated blind spot.
     */
    private static Set<String> methodsWithAsyncGateway(List<Method> methods, Set<String> asyncFacades) {
        Set<String> direct = new LinkedHashSet<>();
        for (Method m : methods) {
            if (constructsAsyncGateway(m.body(), asyncFacades)) {
                direct.add(m.name());
            }
        }
        Set<String> reaching = new LinkedHashSet<>(direct);
        for (Method m : methods) {
            for (String helper : direct) {
                if (!m.name().equals(helper)
                        && Pattern.compile("(?<![.\\w])" + Pattern.quote(helper) + "\\s*\\(")
                                .matcher(m.body()).find()) {
                    reaching.add(m.name());
                }
            }
        }
        // And the other direction: a helper that RECEIVES a McpToolGateway is async whenever an
        // async-gateway method calls it. This is the dominant live shape -- `index(gateway, root)`
        // submits while the caller constructs the gateway -- and scoring only constructors meant
        // those sites were never counted at all, so User Story 2's own Independent Test passed
        // clean. Iterate to a fixed point: helpers call helpers.
        boolean changed = true;
        while (changed) {
            changed = false;
            for (Method m : methods) {
                if (reaching.contains(m.name()) || !m.signature().contains("McpToolGateway")) {
                    continue;
                }
                Pattern callSite = Pattern.compile("(?<![.\\w])" + Pattern.quote(m.name()) + "\\s*\\(");
                for (Method caller : methods) {
                    if (!caller.name().equals(m.name()) && reaching.contains(caller.name())
                            && callSite.matcher(caller.body()).find()) {
                        reaching.add(m.name());
                        changed = true;
                        break;
                    }
                }
            }
        }
        return reaching;
    }

    private static boolean constructsAsyncGateway(String body, Set<String> asyncFacades) {
        if (ASYNC_GATEWAY_INLINE.matcher(body).find()) {
            return true;
        }
        Matcher m = GATEWAY_FOR_TIER_3ARG.matcher(body);
        while (m.find()) {
            if (asyncFacades.contains(m.group(1))) {
                return true;
            }
        }
        return false;
    }

    private static List<Offender> inspect(String fileName, String src) {
        Set<String> tempDirNames = new LinkedHashSet<>();
        Matcher decl = TEMPDIR_DECL.matcher(src);
        while (decl.find()) {
            tempDirNames.add(decl.group(1));
        }
        Set<String> asyncFacadeVars = asyncFacadeVars(src);

        List<Method> methods = methods(src);
        Set<String> asyncGatewayMethods = methodsWithAsyncGateway(methods, asyncFacadeVars);
        // @AfterEach bodies, checked per SITE with the same path/receiver rules. Previously this
        // was evaluated once with nulls and applied file-wide, so an @AfterEach releasing a
        // different facade on a different root laundered every submit in the class -- the very
        // laundering the inline and helper paths had just been fixed against.
        List<String> afterEachBodies = methods.stream().filter(Method::isAfterEach)
                .map(Method::body).toList();
        // Where an alias may be declared: field region and setup methods. Searching the WHOLE file
        // (fold 5) was looser than intended -- a name that is an alias in a sibling TEST method was
        // treated as an alias here, which silently released a submit awaited on an unrelated
        // directory. Body-local was too tight (it missed field-hoisted aliases); this is the middle.
        String fieldsRegion = methods.isEmpty() ? src : src.substring(0, src.indexOf(methods.get(0).body()));
        StringBuilder setupScope = new StringBuilder(fieldsRegion);
        for (Method m2 : methods) {
            if (m2.signature().contains("@BeforeEach") || m2.signature().contains("@BeforeAll")) {
                setupScope.append('\n').append(m2.body());
            }
        }
        String aliasScope = setupScope.toString();

        Set<String> allRoots = new LinkedHashSet<>();
        Matcher pathDecl = PATH_DECL.matcher(src);
        while (pathDecl.find()) {
            allRoots.add(pathDecl.group(1));
        }

        // Every method that contains a submit site of either kind — the set whose call sites a
        // marker must be measured against.
        Set<String> submittingHelpers = new LinkedHashSet<>();
        for (Method m2 : methods) {
            Matcher f = INDEX_CALL.matcher(m2.body());
            boolean submits = false;
            while (f.find()) {
                if (asyncFacadeVars.contains(f.group(1)) && tempDirNames.contains(f.group(2))) {
                    submits = true;
                }
            }
            if (!submits && asyncGatewayMethods.contains(m2.name())) {
                submits = GATEWAY_REINDEX.matcher(m2.body()).find();
            }
            if (submits) {
                submittingHelpers.add(m2.name());
            }
        }

        List<Offender> offenders = new ArrayList<>();
        for (Method method : methods) {
            String body = method.body();

            // Every submit site in this method, so a marker can be bound to the next one only.
            List<Integer> siteStarts = new ArrayList<>();
            Matcher siteScan = INDEX_CALL.matcher(body);
            while (siteScan.find()) {
                if (asyncFacadeVars.contains(siteScan.group(1))
                        && tempDirNames.contains(siteScan.group(2))) {
                    siteStarts.add(siteScan.start());
                }
            }
            if (asyncGatewayMethods.contains(method.name())) {
                Matcher gwScan = GATEWAY_REINDEX.matcher(body);
                while (gwScan.find()) {
                    siteStarts.add(gwScan.start());
                }
            }

            Matcher call = INDEX_CALL.matcher(body);
            while (call.find()) {
                String receiver = call.group(1);
                String arg = call.group(2);
                if (!asyncFacadeVars.contains(receiver) || !tempDirNames.contains(arg)) {
                    continue;
                }
                if (exemptAt(body, call.start(), siteStarts)) {
                    continue;
                }
                final String facadePath = arg;
                final String facadeReceiver = receiver;
                if (afterEachBodies.stream().anyMatch(
                        b -> releasedAfter(b, aliasScope, 0, facadePath, facadeReceiver, allRoots))) {
                    continue;
                }
                if (releasedAfter(body, aliasScope, call.end(), arg, receiver, allRoots)) {
                    continue;
                }
                if (callersRelease(method.name(), methods, arg, receiver, allRoots, submittingHelpers,
                        asyncFacadeVars, tempDirNames, asyncGatewayMethods, aliasScope)) {
                    continue;
                }
                offenders.add(new Offender(fileName, method.name(), arg,
                        "indexProject on a @TempDir path with no release after it"));
            }

            if (!asyncGatewayMethods.contains(method.name())) {
                continue;
            }
            Matcher reindex = GATEWAY_REINDEX.matcher(body);
            while (reindex.find()) {
                if (exemptAt(body, reindex.start(), siteStarts)) {
                    continue;
                }
                if (afterEachBodies.stream().anyMatch(b -> releasedAfter(b, 0, null, null, allRoots))) {
                    continue;
                }
                if (releasedAfter(body, reindex.end(), null, null, allRoots)) {
                    continue;
                }
                if (callersRelease(method.name(), methods, null, null, allRoots, submittingHelpers,
                        asyncFacadeVars, tempDirNames, asyncGatewayMethods, aliasScope)) {
                    continue;
                }
                offenders.add(new Offender(fileName, method.name(), "manage_project_index/reindex",
                        "gateway reindex with no release after it"));
            }
        }
        return offenders;
    }

    /**
     * A reason-bearing marker on one of the few lines above this submit site — and bound to the
     * FIRST site that follows it.
     *
     * <p>Without the intervening-site test the marker absolved anything within six lines, so
     * <pre>
     *   // async-index-release-exempt: this root is refused before submit
     *   mcp.indexProject(refusedRoot);
     *   mcp.indexProject(realRoot);     // real, unreleased, two lines below the marker
     * </pre>
     * passed clean. That is not hypothetical: {@code ManageProjectIndexGuardTest} already stacks a
     * marked refusal immediately above another invocation.
     */
    private static boolean exemptAt(String body, int siteStart, List<Integer> allSiteStarts) {
        int from = Math.max(0, siteStart);
        for (int i = 0; i < MARKER_LOOKBACK_LINES && from > 0; i++) {
            int prev = body.lastIndexOf('\n', from - 1);
            if (prev < 0) {
                from = 0;
                break;
            }
            from = prev;
        }
        String window = body.substring(from, Math.min(body.length(), siteStart));
        // The NEAREST marker above the site, not the first one in the window. Taking the first meant
        // a distant marker (belonging to an earlier site) was tested and rejected while the marker
        // actually written for this site, lower down, was never looked at.
        int markerAt = -1;
        Matcher m = EXEMPTION.matcher(window);
        while (m.find()) {
            if (!m.group(1).isBlank()) {
                markerAt = from + m.start();
            }
        }
        if (markerAt < 0) {
            return false;
        }
        // A marker belongs to the next site after it: if another submit site sits in between, this
        // is not the site it was written for.
        final int marker = markerAt;
        return allSiteStarts.stream().noneMatch(o -> o > marker && o < siteStart);
    }

    private static boolean releasedAfter(String body, int from, String pathToken, String receiver,
            Set<String> allTempDirNames) {
        return releasedAfter(body, null, from, pathToken, receiver, allTempDirNames);
    }

    private static boolean releasedAfter(String body, String fileSrc, int from, String pathToken,
            String receiver, Set<String> allTempDirNames) {
        body = blankComments(body);
        // Aliases are read from the BLANKED text too: a commented-out `// Path other = projectRoot;`
        // otherwise registered `other` as an alias and laundered a release aimed elsewhere.
        Set<String> aliases = pathToken == null
                ? Set.of() : aliasesOf(body, fileSrc == null ? null : blankComments(fileSrc), pathToken);
        Matcher m = RELEASE_CALL.matcher(body);
        while (m.find()) {
            if (m.start() < from || isDeclaration(body, m.start())) {
                continue;
            }
            String args = m.group(2);
            if ("awaitState".equals(m.group(1)) && !COMPLETION_SIGNAL.matcher(args).find()) {
                continue;   // awaiting a NON-terminal state is not a release
            }
            if (pathToken == null) {
                return true;
            }
            if (mentions(args, pathToken)) {
                return true;
            }
            // An alias of the same directory is not another root. `Path root =
            // projectRoot.toAbsolutePath().normalize();` appears in ~10 live test files, and
            // treating `awaitTerminal(mcp, root)` as "names another root" would have red-flagged
            // every one of them -- a false RED breaks the build for everyone.
            boolean namesAnotherRoot = allTempDirNames.stream()
                    .anyMatch(n -> !n.equals(pathToken) && !aliases.contains(n) && mentions(args, n));
            if (!namesAnotherRoot && receiver != null && mentions(args, receiver)) {
                return true;
            }
        }
        return pollingLoopAfter(body, from);
    }

    private static boolean isDeclaration(String body, int matchStart) {
        int lineStart = body.lastIndexOf('\n', Math.max(0, matchStart - 1)) + 1;
        int lineEnd = body.indexOf('\n', matchStart);
        String line = body.substring(lineStart, lineEnd < 0 ? body.length() : lineEnd);
        return RELEASE_DECL.matcher(line).find();
    }

    private static boolean pollingLoopAfter(String body, int from) {
        Matcher loop = LOOP_START.matcher(body);
        while (loop.find()) {
            if (loop.start() < from) {
                continue;
            }
            int brace = body.indexOf('{', loop.start());
            if (brace < 0) {
                continue;
            }
            // Region = the loop header + its body +, for do/while, the trailing condition. The
            // condition is where `do { ... } while (!"FRESH".equals(...))` keeps its signal, so a
            // body-only region reports a real poll as unreleased. Deliberately NOT a fixed window
            // of trailing characters: that is what let an ordinary loop borrow a nearby assertion.
            String loopBody = balanced(body, brace);
            String tail = trailingWhileCondition(body, brace + loopBody.length());
            String region = body.substring(loop.start(), brace) + loopBody + tail;
            // Read status, mention a completion signal, AND be able to stop on it. Without the exit
            // test, `for (...) { assertThat(inspect(g).state()).isNotEqualTo("FAILED"); }` counted as
            // waiting -- it reads status and names a signal, but it never waits for anything.
            // The exit may live in the loop HEADER (`while (!"SUCCEEDED".equals(state))`), in the
            // body (`if (...) break;`), or in a do/while tail. Testing the body alone red-flagged
            // the most canonical poll form there is.
            String header = body.substring(loop.start(), brace);
            boolean canExitOnSignal = LOOP_EXIT.matcher(loopBody).find()
                    || COMPLETION_SIGNAL.matcher(header).find()
                    || !tail.isBlank();
            if (STATUS_READ.matcher(region).find() && COMPLETION_SIGNAL.matcher(region).find()
                    && canExitOnSignal) {
                return true;
            }
        }
        return false;
    }

    /** For {@code do { ... } while (cond);} return {@code while (cond)}; otherwise the empty string. */
    private static String trailingWhileCondition(String src, int afterBody) {
        int i = afterBody;
        while (i < src.length() && Character.isWhitespace(src.charAt(i))) {
            i++;
        }
        if (!src.startsWith("while", i)) {
            return "";
        }
        int open = src.indexOf('(', i);
        if (open < 0) {
            return "";
        }
        int depth = 0;
        for (int j = open; j < src.length(); j++) {
            char c = src.charAt(j);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return src.substring(i, j + 1);
                }
            }
        }
        return "";
    }

    /**
     * Balanced-brace extraction that SKIPS string literals, text blocks, character literals and
     * comments.
     *
     * <p>Counting raw braces reads the {@code {"jsonrpc":...}} inside a JSON text block as Java
     * structure. When those braces do not balance, one method's extracted body swallows the methods
     * after it — and an unreleased submit in a later test is then reported under the earlier test's
     * name. That is a false RED on correct code and a wrong name on a real one, so this scanner is
     * load-bearing rather than tidiness.
     */
    private static String balanced(String src, int openBrace) {
        int depth = 0;
        int i = openBrace;
        while (i < src.length()) {
            char c = src.charAt(i);
            if (src.startsWith("\"\"\"", i)) {
                int close = src.indexOf("\"\"\"", i + 3);
                i = close < 0 ? src.length() : close + 3;
                continue;
            }
            if (c == '"' || c == '\'') {
                i = endOfLiteral(src, i, c);
                continue;
            }
            if (src.startsWith("//", i)) {
                int nl = src.indexOf('\n', i);
                i = nl < 0 ? src.length() : nl + 1;
                continue;
            }
            if (src.startsWith("/*", i)) {
                int close = src.indexOf("*/", i + 2);
                i = close < 0 ? src.length() : close + 2;
                continue;
            }
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return src.substring(openBrace, i + 1);
                }
            }
            i++;
        }
        return src.substring(openBrace);
    }

    private static int endOfLiteral(String src, int start, char quote) {
        int i = start + 1;
        while (i < src.length()) {
            char c = src.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (c == quote || c == '\n') {
                return i + 1;
            }
            i++;
        }
        return src.length();
    }

    /**
     * Names bound from {@code pathToken} by an IDENTITY-PRESERVING chain only —
     * {@code toAbsolutePath}, {@code normalize}, {@code toRealPath}, or a bare copy.
     *
     * <p>Accepting every derivation made {@code Path nested = projectRoot.resolve("submodule")} an
     * alias, so {@code awaitTerminal(mcp, nested)} laundered a submit against {@code projectRoot} —
     * a different directory. {@code <@TempDir>.resolve(...)} is the dominant sub-root idiom in this
     * tree, so that was the common case, not an exotic one.
     */
    /**
     * Blank out comment CONTENT (preserving offsets) before matching releases. A comment mentioning
     * {@code awaitSucceeded(...)} satisfied the release check -- this feature's own explanatory
     * comment in {@code McpStoredIndexRestartTest} was laundering a real site.
     */
    private static String blankComments(String src) {
        StringBuilder out = new StringBuilder(src);
        int i = 0;
        while (i < out.length()) {
            // Skip literals FIRST. Without this, a glob like "**/*.java" opens a block comment that
            // never closes, blanking the rest of the method and erasing every release in it -- a
            // build-breaking false RED. 207 literals containing "/*" live in these test sources, and
            // three of the 31 at-risk files already carry "//" inside XML string literals.
            if (out.length() - i >= 3 && out.charAt(i) == '"' && out.charAt(i + 1) == '"'
                    && out.charAt(i + 2) == '"') {
                int close = out.indexOf("\"\"\"", i + 3);
                i = close < 0 ? out.length() : close + 3;
                continue;
            }
            char c = out.charAt(i);
            if (c == '"' || c == '\'') {
                i = endOfLiteral(out.toString(), i, c);
                continue;
            }
            if (c == '/' && i + 1 < out.length() && out.charAt(i + 1) == '/') {
                while (i < out.length() && out.charAt(i) != '\n') {
                    out.setCharAt(i++, ' ');
                }
            } else if (c == '/' && i + 1 < out.length() && out.charAt(i + 1) == '*') {
                while (i < out.length() && !(out.charAt(i) == '*' && i + 1 < out.length()
                        && out.charAt(i + 1) == '/')) {
                    if (out.charAt(i) != '\n') {
                        out.setCharAt(i, ' ');
                    }
                    i++;
                }
            } else {
                i++;
            }
        }
        return out.toString();
    }

    private static Set<String> aliasesOf(String body, String fileSrc, String pathToken) {
        Set<String> out = new LinkedHashSet<>();
        // Search the whole FILE: the alias is often declared as a field and assigned in @BeforeEach
        // (`private Path root;` … `root = projectRoot.toAbsolutePath().normalize();`), which a
        // body-local search misses -- and missing it reports a CORRECT test as an offender.
        String chain = "\\s*((?:\\.\\s*(?:toAbsolutePath|normalize|toRealPath)\\s*\\([^)]*\\)\\s*)*)\\s*;";
        Matcher m = Pattern.compile("(?:\\bPath\\s+)?(\\w+)\\s*=\\s*" + Pattern.quote(pathToken) + chain)
                .matcher(fileSrc == null ? body : body + "\n" + fileSrc);
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }

    private static boolean mentions(String args, String token) {
        return Pattern.compile("\\b" + Pattern.quote(token) + "\\b").matcher(args).find();
    }

    private record Method(String name, String signature, String body, boolean isAfterEach) {
    }

    private static List<Method> methods(String src) {
        List<Method> out = new ArrayList<>();
        Matcher m = METHOD_START.matcher(src);
        while (m.find()) {
            int open = src.indexOf('{', m.end() - 1);
            if (open < 0) {
                continue;
            }
            // METHOD_START spans the method's own leading annotations, so read them from the MATCH.
            // Reading a fixed window BEFORE the match picked up the PREVIOUS method's annotations,
            // which shifted @AfterEach onto the following method: a class whose only release was a
            // correct @AfterEach was reported as an offender, while a class with @AfterEach followed
            // by two tests had EVERY site laundered. Both directions, from one off-by-one.
            String signature = m.group(0);
            String body = balanced(src, open);
            out.add(new Method(m.group(1), signature, body, signature.contains("@AfterEach")));
        }
        return out;
    }
}
