/* **************************** BEGIN LICENSE BLOCK ***************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 Copyright (C) 2026 Oak Ridge National Laboratory. All Rights Reserved.

 ******************************* END LICENSE BLOCK ***************************/

package com.botts.impl.service.oscar;

import org.junit.Test;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Static architectural fitness tests enforcing ORNL/osh-oakridge-modules
 * storage, connection-hygiene, and security invariants on every CI run
 * (Milestone #14 / ORNL/oscar#193).
 *
 * <p>Checks all {@code src/main/java} sources across {@code osh-oakridge-modules}:
 * <ul>
 *   <li>Zero raw {@code ?} / {@code ?|} / {@code ?&} PostgreSQL JSONB operators in JDBC SQL strings
 *       (must use {@code jsonb_exists*()} to avoid JDBC bind-parameter collisions).</li>
 *   <li>Zero {@code CREATE INDEX} statements over observation tables (or any SQL tables) in
 *       {@code osh-oakridge-modules} (Zero Growing SQL Indexes invariant).</li>
 *   <li>Every {@code IObsStore.select/selectKeys/selectEntries} and
 *       {@code ISystemDescStore.select/selectKeys/selectEntries} call is opened inside a
 *       {@code try (...)} try-with-resources block so PostgreSQL connections and DuckDB
 *       read permits are never leaked.</li>
 *   <li>Zero {@code /var/run/docker.sock} references in main Java sources.</li>
 * </ul>
 */
public class ArchitectureInvariantsTest {

    private static final String SENTINEL_SUBPATH = "services/sensorhub-service-oscar/src/main/java";

    /**
     * Explicit allowlist for any helper method that intentionally constructs and returns
     * an {@code IObsStore}/{@code ISystemDescStore} {@link Stream} to a caller that owns
     * closing it. Key format: {@code relativePath:methodName} -> justification.
     *
     * <p>Currently empty because all main-source {@code IObsStore} and {@code ISystemDescStore}
     * {@code select*} call sites already open directly inside {@code try-with-resources}.
     */
    private static final Map<String, String> STREAM_RETURNING_WRAPPER_ALLOWLIST = Map.of();

    private static final Pattern RAW_JSONB_CAST_QUESTION = Pattern.compile(
            "::jsonb\\s*\\?(?:[|&])?", Pattern.CASE_INSENSITIVE);
    private static final Pattern RAW_JSONB_ARROW_QUESTION = Pattern.compile(
            "(?:->|->>|#>|#>>)\\s*'[^']+'\\s*\\?(?:[|&])?", Pattern.CASE_INSENSITIVE);
    private static final Pattern RAW_JSONB_KEY_EXISTS_IN_JSONB_SQL = Pattern.compile(
            "\\bjsonb\\b[^;\\n]*(?:\\?[|&]|\\?\\s*'(?:[^'\\\\]|\\\\.)*')|"
                    + "(?:\\?[|&]|\\?\\s*'(?:[^'\\\\]|\\\\.)*')[^;\\n]*\\bjsonb\\b",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern CREATE_INDEX_PATTERN = Pattern.compile(
            "\\bCREATE\\s+(?:UNIQUE\\s+)?INDEX(?:\\s+CONCURRENTLY)?(?:\\s+IF\\s+NOT\\s+EXISTS)?\\b",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern DOCKER_SOCK_PATTERN = Pattern.compile(
            "/var/run/docker\\.sock|unix://[^\\s\"']*docker\\.sock",
            Pattern.CASE_INSENSITIVE);

    // Matches declarations like: IObsStore obsStore;  IObsStore a, b;  org.sensorhub...IObsStore laneObsStore;
    private static final Pattern STORE_TYPE_DECL_PATTERN = Pattern.compile(
            "(?:^|[^\\w.])(?:[\\w.]+\\.)?(?:IObsStore|ISystemDescStore)\\s+"
                    + "([A-Za-z_]\\w*(?:\\s*,\\s*[A-Za-z_]\\w*)*)(?=\\s*[;=,)])");

    // Matches: var store = something.getObservationStore(); / getSystemDescStore();
    private static final Pattern VAR_STORE_DECL_PATTERN = Pattern.compile(
            "\\bvar\\s+([A-Za-z_]\\w*)\\s*=[^;]*\\.(?:getObservationStore|getSystemDescStore)\\s*\\(\\s*\\)");

    // Matches: <receiver>.select( / .selectKeys( / .selectEntries(
    private static final Pattern SELECT_CALL_PATTERN = Pattern.compile(
            "\\.\\s*(select|selectKeys|selectEntries)\\s*\\(");

    private static final Pattern ENCLOSING_METHOD_PATTERN = Pattern.compile(
            "\\b(?:public|protected|private|static|final|synchronized|\\s)+"
                    + "(?:<[^>]+>\\s+)?[\\w.$<>\\[\\],?\\s]+?\\s+([A-Za-z_]\\w*)\\s*\\([^;{]*\\)\\s*(?:throws[^{]+)?\\{");

    @Test
    public void noRawJsonbQuestionMarkOperatorsInJdbcSql() throws IOException {
        Path repoRoot = resolveOakridgeModulesRoot();
        List<Path> mainJavaFiles = listMainJavaFiles(repoRoot);
        assertTrue("Expected > 100 main Java files under " + repoRoot + ", found " + mainJavaFiles.size(),
                mainJavaFiles.size() > 100);

        List<String> violations = new ArrayList<>();
        for (Path file : mainJavaFiles) {
            String source = Files.readString(file, StandardCharsets.UTF_8);
            String rel = repoRoot.relativize(file).toString().replace('\\', '/');
            violations.addAll(findRawJsonbQuestionMarkViolations(rel, source));
        }

        assertTrue(
                "Raw PostgreSQL JSONB '?' / '?|' / '?&' operator detected in JDBC SQL string(s). "
                        + "Use jsonb_exists()/jsonb_exists_any()/jsonb_exists_all() instead to avoid "
                        + "JDBC PreparedStatement bind-parameter collisions:\n  - "
                        + String.join("\n  - ", violations),
                violations.isEmpty());
    }

    @Test
    public void noCreateIndexStatementsInOakridgeModules() throws IOException {
        Path repoRoot = resolveOakridgeModulesRoot();
        List<Path> mainJavaFiles = listMainJavaFiles(repoRoot);
        assertTrue("Expected > 100 main Java files under " + repoRoot, mainJavaFiles.size() > 100);

        List<String> violations = new ArrayList<>();
        for (Path file : mainJavaFiles) {
            String source = Files.readString(file, StandardCharsets.UTF_8);
            String rel = repoRoot.relativize(file).toString().replace('\\', '/');
            violations.addAll(findCreateIndexViolations(rel, source));
        }

        assertTrue(
                "Unauthorized CREATE INDEX SQL statement found in osh-oakridge-modules main sources "
                        + "(violates Zero Growing SQL Indexes invariant):\n  - "
                        + String.join("\n  - ", violations),
                violations.isEmpty());
    }

    @Test
    public void allObsAndSystemDescStoreSelectCallsUseTryWithResources() throws IOException {
        Path repoRoot = resolveOakridgeModulesRoot();
        List<Path> mainJavaFiles = listMainJavaFiles(repoRoot);
        assertTrue("Expected > 100 main Java files under " + repoRoot, mainJavaFiles.size() > 100);

        int totalCheckedCalls = 0;
        List<String> violations = new ArrayList<>();
        for (Path file : mainJavaFiles) {
            String source = Files.readString(file, StandardCharsets.UTF_8);
            String rel = repoRoot.relativize(file).toString().replace('\\', '/');
            SelectAuditResult result = auditObsAndSystemDescStoreSelectCalls(rel, source);
            totalCheckedCalls += result.checkedCalls();
            violations.addAll(result.violations());
        }

        assertTrue(
                "Expected to audit >= 40 IObsStore/ISystemDescStore select* call sites across "
                        + "osh-oakridge-modules, but only found " + totalCheckedCalls,
                totalCheckedCalls >= 40);

        assertTrue(
                "IObsStore/ISystemDescStore select/selectKeys/selectEntries call(s) opened outside "
                        + "try-with-resources (leaks PostgreSQL connections and DuckDB permits):\n  - "
                        + String.join("\n  - ", violations),
                violations.isEmpty());
    }

    @Test
    public void noDockerSockReferencesInMainSources() throws IOException {
        Path repoRoot = resolveOakridgeModulesRoot();
        List<Path> mainJavaFiles = listMainJavaFiles(repoRoot);
        assertTrue("Expected > 100 main Java files under " + repoRoot, mainJavaFiles.size() > 100);

        List<String> violations = new ArrayList<>();
        for (Path file : mainJavaFiles) {
            String source = Files.readString(file, StandardCharsets.UTF_8);
            String rel = repoRoot.relativize(file).toString().replace('\\', '/');
            violations.addAll(findDockerSockViolations(rel, source));
        }

        assertTrue(
                "Forbidden /var/run/docker.sock reference found in main Java source(s):\n  - "
                        + String.join("\n  - ", violations),
                violations.isEmpty());
    }

    @Test
    public void invariantsDetectorCatchesSyntheticViolationsAndAllowsSafeCode() {
        // 1. Raw JSONB ? / ?| / ?& operators
        String badJsonbSql = "class X { String q = \"SELECT * FROM obs WHERE data::jsonb ? 'gammaAlarm'\"; "
                + "String q2 = \"SELECT * FROM obs WHERE data->'result' ?| array['a']\"; "
                + "String q3 = \"SELECT * FROM obs WHERE CAST(data AS jsonb) ?& array['a']\"; }";
        List<String> jsonbViolations = findRawJsonbQuestionMarkViolations("Synthetic.java", badJsonbSql);
        assertTrue("Expected 3 raw JSONB ? operator violations, got " + jsonbViolations,
                jsonbViolations.size() == 3);

        String goodJsonbSql = "class X { String q = \"SELECT * FROM obs WHERE jsonb_exists(data::jsonb, ?)\"; "
                + "String regex = \"(?i)([?&]password=)\"; }";
        assertTrue("Safe jsonb_exists() and regex should pass: "
                        + findRawJsonbQuestionMarkViolations("Synthetic.java", goodJsonbSql),
                findRawJsonbQuestionMarkViolations("Synthetic.java", goodJsonbSql).isEmpty());

        // 2. CREATE INDEX
        String badIndexSql = "class X { String ddl = \"CREATE INDEX IF NOT EXISTS idx_obs_foo ON obs_01 (phenomenontime)\"; }";
        assertFalse("Expected CREATE INDEX to be caught",
                findCreateIndexViolations("Synthetic.java", badIndexSql).isEmpty());
        String commentOnlyIndex = "// Never add CREATE INDEX on observation tables\nclass X {}";
        assertTrue("Comment mentioning CREATE INDEX should not trigger violation",
                findCreateIndexViolations("Synthetic.java", commentOnlyIndex).isEmpty());

        // 3. IObsStore / ISystemDescStore select* outside try-with-resources
        String badSelect = "class X {\n"
                + "  void leak(IObsStore obsStore, IObsSystemDatabase db) {\n"
                + "    var s1 = obsStore.select(filter);\n"
                + "    db.getObservationStore().selectKeys(filter).toList();\n"
                + "    var s3 = db.getSystemDescStore().selectEntries(sysFilter);\n"
                + "  }\n"
                + "}\n";
        SelectAuditResult badAudit = auditObsAndSystemDescStoreSelectCalls("Synthetic.java", badSelect);
        assertTrue("Expected 3 checked calls, got " + badAudit.checkedCalls(), badAudit.checkedCalls() == 3);
        assertTrue("Expected 3 violations, got " + badAudit.violations(), badAudit.violations().size() == 3);

        String goodSelect = "class X {\n"
                + "  void clean(IObsStore obsStore, IObsSystemDatabase db) {\n"
                + "    try (var s1 = obsStore.select(filter)) { s1.count(); }\n"
                + "    try (var s2 = db.getObservationStore().selectKeys(filter)) { s2.count(); }\n"
                + "    try (var s3 = db.getSystemDescStore().select(sysFilter)) { s3.count(); }\n"
                + "    var dsKeys = obsStore.getDataStreams().selectKeys(dsFilter);\n"
                + "  }\n"
                + "}\n";
        SelectAuditResult goodAudit = auditObsAndSystemDescStoreSelectCalls("Synthetic.java", goodSelect);
        assertTrue("Expected 3 checked calls, got " + goodAudit.checkedCalls(), goodAudit.checkedCalls() == 3);
        assertTrue("Expected zero violations for try-with-resources, got " + goodAudit.violations(),
                goodAudit.violations().isEmpty());

        // 4. /var/run/docker.sock
        String badDocker = "class X { String p = \"/var/run/docker.sock\"; }";
        assertFalse("Expected /var/run/docker.sock to be caught",
                findDockerSockViolations("Synthetic.java", badDocker).isEmpty());
        String goodDockerNote = "class X { String msg = \"read-only host health status (zero docker.sock)\"; }";
        assertTrue("Zero-docker.sock prose should not trigger violation",
                findDockerSockViolations("Synthetic.java", goodDockerNote).isEmpty());
    }

    // --- Static analysis helpers ---

    private record StringLiteral(int line, String content) {
    }

    private record SelectAuditResult(int checkedCalls, List<String> violations) {
    }

    private static Path resolveOakridgeModulesRoot() {
        List<Path> startCandidates = new ArrayList<>();
        String userDir = System.getProperty("user.dir");
        if (userDir != null && !userDir.isBlank()) {
            startCandidates.add(Path.of(userDir).toAbsolutePath().normalize());
        }
        try {
            URI codeSource = ArchitectureInvariantsTest.class.getProtectionDomain().getCodeSource().getLocation().toURI();
            startCandidates.add(Path.of(codeSource).toAbsolutePath().normalize());
        } catch (Exception ignored) {
        }

        for (Path start : startCandidates) {
            Path cur = start;
            while (cur != null) {
                if (Files.isDirectory(cur.resolve(SENTINEL_SUBPATH))) {
                    return cur;
                }
                Path nested = cur.resolve("include/osh-oakridge-modules");
                if (Files.isDirectory(nested.resolve(SENTINEL_SUBPATH))) {
                    return nested;
                }
                cur = cur.getParent();
            }
        }
        assertNotNull("Could not locate osh-oakridge-modules repository root from " + startCandidates, null);
        return null;
    }

    private static List<Path> listMainJavaFiles(Path repoRoot) throws IOException {
        List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(repoRoot)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".java"))
                    .filter(p -> {
                        String normalized = repoRoot.relativize(p).toString().replace('\\', '/');
                        return normalized.contains("/src/main/java/");
                    })
                    .sorted(Comparator.naturalOrder())
                    .forEach(files::add);
        }
        return files;
    }

    private static List<String> findRawJsonbQuestionMarkViolations(String relPath, String source) {
        List<String> violations = new ArrayList<>();
        for (StringLiteral lit : extractStringLiterals(source)) {
            String text = lit.content();
            if (RAW_JSONB_CAST_QUESTION.matcher(text).find()
                    || RAW_JSONB_ARROW_QUESTION.matcher(text).find()
                    || RAW_JSONB_KEY_EXISTS_IN_JSONB_SQL.matcher(text).find()) {
                violations.add(relPath + ":" + lit.line() + " -> " + summarize(text));
            }
        }
        return violations;
    }

    private static List<String> findCreateIndexViolations(String relPath, String source) {
        List<String> violations = new ArrayList<>();
        for (StringLiteral lit : extractStringLiterals(source)) {
            if (CREATE_INDEX_PATTERN.matcher(lit.content()).find()) {
                violations.add(relPath + ":" + lit.line() + " -> " + summarize(lit.content()));
            }
        }
        return violations;
    }

    private static List<String> findDockerSockViolations(String relPath, String source) {
        List<String> violations = new ArrayList<>();
        String[] lines = source.split("\\R", -1);
        for (int i = 0; i < lines.length; i++) {
            if (DOCKER_SOCK_PATTERN.matcher(lines[i]).find()) {
                violations.add(relPath + ":" + (i + 1) + " -> " + summarize(lines[i].trim()));
            }
        }
        return violations;
    }

    private static SelectAuditResult auditObsAndSystemDescStoreSelectCalls(String relPath, String source) {
        String masked = stripCommentsAndLiterals(source);
        Set<String> storeIdentifiers = collectObsAndSystemDescStoreIdentifiers(masked);

        String[] rawLines = source.split("\\R", -1);
        int checkedCalls = 0;
        List<String> violations = new ArrayList<>();

        Matcher matcher = SELECT_CALL_PATTERN.matcher(masked);
        while (matcher.find()) {
            int dotPos = matcher.start();
            String methodName = matcher.group(1);

            if (!isObsOrSystemDescStoreReceiver(masked, dotPos, storeIdentifiers)) {
                continue;
            }
            checkedCalls++;

            if (!isInsideTryWithResourcesHeader(masked, dotPos)) {
                int lineNumber = countLinesUpTo(masked, dotPos);
                String enclosingMethod = findEnclosingMethodName(masked, dotPos);
                String allowlistKey = relPath + ":" + enclosingMethod;
                if (STREAM_RETURNING_WRAPPER_ALLOWLIST.containsKey(allowlistKey)) {
                    continue;
                }
                String lineText = (lineNumber >= 1 && lineNumber <= rawLines.length)
                        ? rawLines[lineNumber - 1].trim()
                        : "";
                violations.add(relPath + ":" + lineNumber + " (in " + enclosingMethod
                        + ", ." + methodName + "()) -> " + summarize(lineText));
            }
        }
        return new SelectAuditResult(checkedCalls, violations);
    }

    private static Set<String> collectObsAndSystemDescStoreIdentifiers(String maskedSource) {
        Set<String> identifiers = new HashSet<>();
        Matcher typeDecl = STORE_TYPE_DECL_PATTERN.matcher(maskedSource);
        while (typeDecl.find()) {
            String declList = typeDecl.group(1);
            for (String part : declList.split(",")) {
                String name = part.trim();
                if (!name.isEmpty()) {
                    identifiers.add(name);
                }
            }
        }
        Matcher varDecl = VAR_STORE_DECL_PATTERN.matcher(maskedSource);
        while (varDecl.find()) {
            identifiers.add(varDecl.group(1));
        }
        return identifiers;
    }

    private static boolean isObsOrSystemDescStoreReceiver(
            String masked, int dotPos, Set<String> storeIdentifiers) {
        int i = dotPos - 1;
        while (i >= 0 && Character.isWhitespace(masked.charAt(i))) {
            i--;
        }
        if (i < 0) {
            return false;
        }

        // Case 1: chained method call ...getObservationStore().select*( or ...getSystemDescStore().select*(
        if (masked.charAt(i) == ')') {
            int openParen = findMatchingOpenParen(masked, i);
            if (openParen < 0) {
                return false;
            }
            int endId = openParen - 1;
            while (endId >= 0 && Character.isWhitespace(masked.charAt(endId))) {
                endId--;
            }
            int startId = endId;
            while (startId >= 0 && isJavaIdPart(masked.charAt(startId))) {
                startId--;
            }
            String callee = masked.substring(startId + 1, endId + 1);
            return "getObservationStore".equals(callee) || "getSystemDescStore".equals(callee);
        }

        // Case 2: direct variable/field receiver (e.g. obsStore.select*( or this.occupancyObsStore.select*()
        if (isJavaIdPart(masked.charAt(i))) {
            int startId = i;
            while (startId >= 0 && isJavaIdPart(masked.charAt(startId))) {
                startId--;
            }
            String ident = masked.substring(startId + 1, i + 1);
            return storeIdentifiers.contains(ident);
        }

        return false;
    }

    private static int findMatchingOpenParen(String s, int closePos) {
        int depth = 0;
        for (int i = closePos; i >= 0; i--) {
            char c = s.charAt(i);
            if (c == ')') {
                depth++;
            } else if (c == '(') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static boolean isInsideTryWithResourcesHeader(String masked, int dotPos) {
        int parenDepth = 0;
        int bracketDepth = 0;
        for (int i = dotPos - 1; i >= 0; i--) {
            char c = masked.charAt(i);
            if (c == ')') {
                parenDepth++;
            } else if (c == '(') {
                if (parenDepth == 0) {
                    int endWord = i - 1;
                    while (endWord >= 0 && Character.isWhitespace(masked.charAt(endWord))) {
                        endWord--;
                    }
                    int startWord = endWord;
                    while (startWord >= 0 && isJavaIdPart(masked.charAt(startWord))) {
                        startWord--;
                    }
                    String keyword = masked.substring(startWord + 1, endWord + 1);
                    return "try".equals(keyword);
                }
                parenDepth--;
            } else if (c == ']') {
                bracketDepth++;
            } else if (c == '[') {
                if (bracketDepth > 0) {
                    bracketDepth--;
                }
            } else if ((c == '{' || c == '}') && parenDepth == 0 && bracketDepth == 0) {
                return false;
            }
        }
        return false;
    }

    private static String findEnclosingMethodName(String masked, int pos) {
        String prefix = masked.substring(0, pos);
        Matcher m = ENCLOSING_METHOD_PATTERN.matcher(prefix);
        String lastMatch = "<unknown>";
        while (m.find()) {
            String candidate = m.group(1);
            if (!"if".equals(candidate) && !"for".equals(candidate) && !"while".equals(candidate)
                    && !"switch".equals(candidate) && !"catch".equals(candidate)
                    && !"synchronized".equals(candidate)) {
                lastMatch = candidate;
            }
        }
        return lastMatch;
    }

    private static List<StringLiteral> extractStringLiterals(String src) {
        List<StringLiteral> literals = new ArrayList<>();
        int n = src.length();
        int line = 1;
        int i = 0;
        while (i < n) {
            char c = src.charAt(i);
            if (c == '\n') {
                line++;
                i++;
            } else if (c == '/' && i + 1 < n && src.charAt(i + 1) == '/') {
                i += 2;
                while (i < n && src.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && i + 1 < n && src.charAt(i + 1) == '*') {
                i += 2;
                while (i < n && !(src.charAt(i) == '*' && i + 1 < n && src.charAt(i + 1) == '/')) {
                    if (src.charAt(i) == '\n') {
                        line++;
                    }
                    i++;
                }
                i = Math.min(n, i + 2);
            } else if (c == '\'') {
                i++;
                while (i < n && src.charAt(i) != '\'') {
                    if (src.charAt(i) == '\\' && i + 1 < n) {
                        i += 2;
                    } else {
                        if (src.charAt(i) == '\n') {
                            line++;
                        }
                        i++;
                    }
                }
                i = Math.min(n, i + 1);
            } else if (c == '"' && i + 2 < n && src.charAt(i + 1) == '"' && src.charAt(i + 2) == '"') {
                int startLine = line;
                i += 3;
                StringBuilder sb = new StringBuilder();
                while (i < n) {
                    if (src.charAt(i) == '\\' && i + 1 < n) {
                        sb.append(src.charAt(i)).append(src.charAt(i + 1));
                        if (src.charAt(i + 1) == '\n') {
                            line++;
                        }
                        i += 2;
                    } else if (src.charAt(i) == '"' && i + 2 < n
                            && src.charAt(i + 1) == '"' && src.charAt(i + 2) == '"') {
                        i += 3;
                        break;
                    } else {
                        if (src.charAt(i) == '\n') {
                            line++;
                        }
                        sb.append(src.charAt(i));
                        i++;
                    }
                }
                literals.add(new StringLiteral(startLine, sb.toString()));
            } else if (c == '"') {
                int startLine = line;
                i++;
                StringBuilder sb = new StringBuilder();
                while (i < n && src.charAt(i) != '"') {
                    if (src.charAt(i) == '\\' && i + 1 < n) {
                        sb.append(src.charAt(i)).append(src.charAt(i + 1));
                        i += 2;
                    } else {
                        if (src.charAt(i) == '\n') {
                            line++;
                        }
                        sb.append(src.charAt(i));
                        i++;
                    }
                }
                i = Math.min(n, i + 1);
                literals.add(new StringLiteral(startLine, sb.toString()));
            } else {
                i++;
            }
        }
        return literals;
    }

    /**
     * Replaces comments and string/char literal bodies with spaces while preserving newlines
     * so parentheses, braces, and keywords can be parsed with exact 1-based line numbers.
     */
    private static String stripCommentsAndLiterals(String src) {
        int n = src.length();
        StringBuilder out = new StringBuilder(n);
        int i = 0;
        while (i < n) {
            char c = src.charAt(i);
            if (c == '/' && i + 1 < n && src.charAt(i + 1) == '/') {
                while (i < n && src.charAt(i) != '\n') {
                    out.append(' ');
                    i++;
                }
            } else if (c == '/' && i + 1 < n && src.charAt(i + 1) == '*') {
                out.append("  ");
                i += 2;
                while (i < n && !(src.charAt(i) == '*' && i + 1 < n && src.charAt(i + 1) == '/')) {
                    out.append(src.charAt(i) == '\n' ? '\n' : ' ');
                    i++;
                }
                if (i < n) {
                    out.append("  ");
                    i += 2;
                }
            } else if (c == '"' && i + 2 < n && src.charAt(i + 1) == '"' && src.charAt(i + 2) == '"') {
                out.append("   ");
                i += 3;
                while (i < n) {
                    if (src.charAt(i) == '\\' && i + 1 < n) {
                        out.append(' ').append(src.charAt(i + 1) == '\n' ? '\n' : ' ');
                        i += 2;
                    } else if (src.charAt(i) == '"' && i + 2 < n
                            && src.charAt(i + 1) == '"' && src.charAt(i + 2) == '"') {
                        out.append("   ");
                        i += 3;
                        break;
                    } else {
                        out.append(src.charAt(i) == '\n' ? '\n' : ' ');
                        i++;
                    }
                }
            } else if (c == '"') {
                out.append(' ');
                i++;
                while (i < n && src.charAt(i) != '"') {
                    if (src.charAt(i) == '\\' && i + 1 < n) {
                        out.append("  ");
                        i += 2;
                    } else {
                        out.append(src.charAt(i) == '\n' ? '\n' : ' ');
                        i++;
                    }
                }
                if (i < n) {
                    out.append(' ');
                    i++;
                }
            } else if (c == '\'') {
                out.append(' ');
                i++;
                while (i < n && src.charAt(i) != '\'') {
                    if (src.charAt(i) == '\\' && i + 1 < n) {
                        out.append("  ");
                        i += 2;
                    } else {
                        out.append(src.charAt(i) == '\n' ? '\n' : ' ');
                        i++;
                    }
                }
                if (i < n) {
                    out.append(' ');
                    i++;
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static boolean isJavaIdPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private static int countLinesUpTo(String s, int index) {
        int line = 1;
        for (int i = 0; i < index && i < s.length(); i++) {
            if (s.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    private static String summarize(String text) {
        String singleLine = text.replaceAll("\\s+", " ").trim();
        return singleLine.length() > 140 ? singleLine.substring(0, 140) + "..." : singleLine;
    }
}
