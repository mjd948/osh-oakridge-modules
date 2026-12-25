/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 The Initial Developer is Botts Innovative Research Inc. Portions created by the Initial
 Developer are Copyright (C) 2026 the Initial Developer. All Rights Reserved.

 ******************************************************************************/

package com.botts.impl.service.oscar.diagnostics;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Automated edge redactor for OSCAR troubleshooting support bundles.
 *
 * <p>Scrubs credentials, password hashes, secret file paths, session identifiers,
 * Authorization headers, query-string tokens, PEM private keys, and embedded URI
 * userinfo (such as {@code rtsp://user:pass@camera}) from configuration JSON and
 * diagnostic text before serialization into a support archive.</p>
 */
public final class SupportBundleRedactor {
    public static final String REDACTED = "[REDACTED]";
    public static final String REDACTED_SECRET_FILE = "[REDACTED_SECRET_FILE]";
    public static final String REDACTED_PRIVATE_KEY = "[REDACTED_PRIVATE_KEY]";

    private static final Set<String> SAFE_KEY_ALLOWLIST = Set.of(
            "cookiename",
            "keyalias",
            "idprovidertype",
            "authmethod",
            "securecookie",
            "mustchangepassword",
            "oidchasclientsecret",
            "trustedtunnelhassharedsecret",
            "passwordconfigured",
            "tokenprefix",
            "hasclientsecret",
            "hassharedsecret",
            "authconfigured",
            "hassecret"
    );

    private static final Set<String> SECRET_FILE_KEYS = Set.of(
            "passwordfile",
            "secretfile",
            "privatekeyfile",
            "keystorepath",
            "truststorepath"
    );

    private static final Set<String> EXACT_SENSITIVE_KEYS = Set.of(
            "password",
            "passwd",
            "pwd",
            "secret",
            "secretkey",
            "secret_key",
            "authkey",
            "auth_key",
            "signingkey",
            "signing_key",
            "encryptionkey",
            "encryption_key",
            "hmackey",
            "hmac_key",
            "sessionkey",
            "session_key",
            "accesskey",
            "access_key",
            "token",
            "accesstoken",
            "access_token",
            "refreshtoken",
            "refresh_token",
            "idtoken",
            "id_token",
            "apikey",
            "api_key",
            "authorization",
            "cookie",
            "cookies",
            "set-cookie",
            "sessioncookie",
            "oscar_session",
            "jsessionid",
            "privatekey",
            "private_key",
            "privatekeypem",
            "private_key_pem",
            "passphrase",
            "credential",
            "credentials",
            "passwordsalt",
            "password_salt",
            "clientsecret",
            "client_secret",
            "sharedsecret",
            "shared_secret",
            "keystorepassword",
            "truststorepassword",
            "encryptedpassword",
            "smbpassword",
            "webrelaypassword",
            "hmac"
    );

    private static final Pattern PEM_BEGIN_LINE_PATTERN = Pattern.compile(
            "-----BEGIN(?: [A-Z0-9]{1,32}){0,4} PRIVATE KEY-----");
    private static final Pattern PEM_END_LINE_PATTERN = Pattern.compile(
            "-----END(?: [A-Z0-9]{1,32}){0,4} PRIVATE KEY-----");

    private static final Pattern AUTH_HEADER_PATTERN = Pattern.compile(
            "(?i)(\\bAuthorization[ \\t]*[:=][ \\t]*(?:Basic|Bearer|Digest|Token)[ \\t]+)([^\\s,;\"']+)");

    private static final Pattern STANDALONE_AUTH_SCHEME_PATTERN = Pattern.compile(
            "(?i)\\b(Bearer|Basic)[ \\t]+([A-Za-z0-9._~+/=-]{12,})");

    private static final Pattern COOKIE_VALUE_PATTERN = Pattern.compile(
            "(?i)\\b(OSCAR_SESSION|JSESSIONID)[ \\t]*=[ \\t]*([^;\\s\"',]+)");

    private static final Pattern COOKIE_HEADER_PATTERN = Pattern.compile(
            "(?i)(\\b(?:Cookie|Set-Cookie)[ \\t]*:[ \\t]*)([A-Za-z0-9._-]+)=([^;\\s\"',]+)((?:[ \\t]*;[ \\t]*[A-Za-z0-9._-]+=[^;\\s\"',]+)*)");

    private static final Pattern OSCAR_TOKEN_PATTERN = Pattern.compile(
            "\\boscar_(?:fed|inv)_[A-Za-z0-9]{4,32}_[A-Za-z0-9_-]{4,}(?![A-Za-z0-9_-])");

    private static final Pattern QUERY_SECRET_PATTERN = Pattern.compile(
            "(?i)([?&][A-Za-z0-9_.-]{0,64}(?:password|passwd|pwd|token|api[_-]?key|secret|auth|session|sig|signature)=)([^&\\s\"'#]+)");

    private static final Pattern KEY_VALUE_SECRET_PATTERN = Pattern.compile(
            "(?i)(\"?((?<![A-Za-z0-9_.-])[A-Za-z0-9_.-]{0,64}(?:password(?:[_-]?hash)?|passwd|pwd|secret|api[_-]?key|token|private[_-]?key|passphrase|credential))\"?[ \\t]*[:=][ \\t]*)(\"[^\"]*\"|'[^']*'|[^\\s,;}\\]\"']+)");

    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9._%+-])([A-Za-z0-9._%+-])[A-Za-z0-9._%+-]{0,63}@([A-Za-z0-9.-]{1,253}\\.[A-Za-z]{2,24})(?![A-Za-z])");

    private SupportBundleRedactor() {
    }

    public static final class RedactionStats {
        private int jsonFieldsRedacted;
        private int uriCredentialsRedacted;
        private int authHeadersRedacted;
        private int cookiesRedacted;
        private int querySecretsRedacted;
        private int keyValueSecretsRedacted;
        private int pemBlocksRedacted;
        private int emailsMasked;

        public int jsonFieldsRedacted() {
            return jsonFieldsRedacted;
        }

        public int uriCredentialsRedacted() {
            return uriCredentialsRedacted;
        }

        public int authHeadersRedacted() {
            return authHeadersRedacted;
        }

        public int cookiesRedacted() {
            return cookiesRedacted;
        }

        public int querySecretsRedacted() {
            return querySecretsRedacted;
        }

        public int keyValueSecretsRedacted() {
            return keyValueSecretsRedacted;
        }

        public int pemBlocksRedacted() {
            return pemBlocksRedacted;
        }

        public int emailsMasked() {
            return emailsMasked;
        }

        public int totalRedactions() {
            return jsonFieldsRedacted
                    + uriCredentialsRedacted
                    + authHeadersRedacted
                    + cookiesRedacted
                    + querySecretsRedacted
                    + keyValueSecretsRedacted
                    + pemBlocksRedacted
                    + emailsMasked;
        }
    }

    public static JsonElement redactJson(JsonElement element, RedactionStats stats) {
        if (element == null || element.isJsonNull()) {
            return JsonNull.INSTANCE;
        }
        if (element.isJsonArray()) {
            JsonArray input = element.getAsJsonArray();
            JsonArray out = new JsonArray(input.size());
            for (JsonElement item : input) {
                out.add(redactJson(item, stats));
            }
            return out;
        }
        if (element.isJsonObject()) {
            JsonObject input = element.getAsJsonObject();
            JsonObject out = new JsonObject();
            for (Map.Entry<String, JsonElement> entry : input.entrySet()) {
                String key = entry.getKey();
                JsonElement val = entry.getValue();
                if (isSecretFileKey(key)) {
                    if (val != null && val.isJsonPrimitive() && val.getAsJsonPrimitive().isString()) {
                        String raw = val.getAsString();
                        if (!raw.isBlank()) {
                            if (stats != null)
                                stats.jsonFieldsRedacted++;
                            out.addProperty(key, REDACTED_SECRET_FILE);
                        } else {
                            out.addProperty(key, "");
                        }
                    } else {
                        out.add(key, redactJson(val, stats));
                    }
                } else if (isSensitiveKey(key)) {
                    if (val == null || val.isJsonNull()) {
                        out.add(key, JsonNull.INSTANCE);
                    } else if (val.isJsonPrimitive() && val.getAsJsonPrimitive().isString()
                            && val.getAsString().isEmpty()) {
                        out.addProperty(key, "");
                    } else {
                        if (stats != null)
                            stats.jsonFieldsRedacted++;
                        out.addProperty(key, REDACTED);
                    }
                } else {
                    out.add(key, redactJson(val, stats));
                }
            }
            return out;
        }
        if (element.isJsonPrimitive()) {
            JsonPrimitive prim = element.getAsJsonPrimitive();
            if (prim.isString()) {
                return new JsonPrimitive(redactText(prim.getAsString(), stats));
            }
            return prim;
        }
        return element;
    }

    public static String redactText(String raw, RedactionStats stats) {
        if (raw == null || raw.isEmpty()) {
            return raw == null ? "" : raw;
        }
        String result = raw;

        result = redactPemPrivateKeyBlocks(result, stats);

        result = redactUriUserinfo(result, true, stats);

        result = replaceCounting(AUTH_HEADER_PATTERN, result,
                matcher -> matcher.group(1) + REDACTED,
                count -> {
                    if (stats != null) stats.authHeadersRedacted += count;
                });

        result = replaceCounting(STANDALONE_AUTH_SCHEME_PATTERN, result,
                matcher -> matcher.group(1) + " " + REDACTED,
                count -> {
                    if (stats != null) stats.authHeadersRedacted += count;
                });

        result = replaceCounting(COOKIE_HEADER_PATTERN, result,
                matcher -> {
                    String prefix = matcher.group(1) + matcher.group(2) + "=" + REDACTED;
                    String rest = matcher.group(4);
                    if (rest == null || rest.isEmpty()) {
                        return prefix;
                    }
                    return prefix + redactCookiePairs(rest);
                },
                count -> {
                    if (stats != null) stats.cookiesRedacted += count;
                });

        result = replaceCounting(COOKIE_VALUE_PATTERN, result,
                matcher -> matcher.group(1) + "=" + REDACTED,
                count -> {
                    if (stats != null) stats.cookiesRedacted += count;
                });

        result = replaceCounting(OSCAR_TOKEN_PATTERN, result,
                matcher -> REDACTED,
                count -> {
                    if (stats != null) stats.keyValueSecretsRedacted += count;
                });

        result = replaceCounting(QUERY_SECRET_PATTERN, result,
                matcher -> matcher.group(1) + REDACTED,
                count -> {
                    if (stats != null) stats.querySecretsRedacted += count;
                });

        result = replaceCounting(KEY_VALUE_SECRET_PATTERN, result,
                matcher -> {
                    String matchedKey = matcher.group(2);
                    if (isNonSecretMetadataKey(matchedKey)) {
                        return null;
                    }
                    String valueToken = matcher.group(3);
                    if (valueToken == null || valueToken.isEmpty()
                            || "\"\"".equals(valueToken) || "''".equals(valueToken)
                            || valueToken.contains(REDACTED)) {
                        return null;
                    }
                    if (valueToken.startsWith("\"") && valueToken.endsWith("\"") && valueToken.length() >= 2) {
                        return matcher.group(1) + "\"" + REDACTED + "\"";
                    }
                    if (valueToken.startsWith("'") && valueToken.endsWith("'") && valueToken.length() >= 2) {
                        return matcher.group(1) + "'" + REDACTED + "'";
                    }
                    return matcher.group(1) + REDACTED;
                },
                count -> {
                    if (stats != null) stats.keyValueSecretsRedacted += count;
                });

        result = replaceCounting(EMAIL_PATTERN, result,
                matcher -> matcher.group(1) + "***@" + matcher.group(2),
                count -> {
                    if (stats != null) stats.emailsMasked += count;
                });

        return result;
    }

    /**
     * Redacts a sequence of log lines while tracking multi-line PEM private key
     * blocks (including truncated heads or tails split across log-tail boundaries)
     * so base64 key body lines never survive into diagnostic archives.
     */
    public static List<String> redactLogLines(List<String> lines, RedactionStats stats) {
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        int orphanEndIdx = -1;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line == null) {
                continue;
            }
            if (PEM_BEGIN_LINE_PATTERN.matcher(line).find()) {
                break;
            }
            if (PEM_END_LINE_PATTERN.matcher(line).find()) {
                orphanEndIdx = i;
                break;
            }
        }

        List<String> out = new ArrayList<>(lines.size());
        int startIdx = 0;
        if (orphanEndIdx >= 0) {
            if (stats != null) {
                stats.pemBlocksRedacted++;
            }
            out.add(REDACTED_PRIVATE_KEY);
            startIdx = orphanEndIdx + 1;
        }

        boolean inPemBlock = false;
        for (int i = startIdx; i < lines.size(); i++) {
            String rawLine = lines.get(i);
            if (rawLine == null) {
                continue;
            }
            if (inPemBlock) {
                if (PEM_END_LINE_PATTERN.matcher(rawLine).find()) {
                    inPemBlock = false;
                }
                continue;
            }
            boolean hasBegin = PEM_BEGIN_LINE_PATTERN.matcher(rawLine).find();
            boolean hasEnd = PEM_END_LINE_PATTERN.matcher(rawLine).find();
            if (hasBegin && !hasEnd) {
                inPemBlock = true;
                if (stats != null) {
                    stats.pemBlocksRedacted++;
                }
                String prefix = PEM_BEGIN_LINE_PATTERN.matcher(rawLine).replaceAll(REDACTED_PRIVATE_KEY);
                out.add(redactText(prefix, stats));
                continue;
            }
            out.add(redactText(rawLine, stats));
        }
        return out;
    }

    public record SanitizedUri(String url, boolean authConfigured) {}

    /**
     * Strips embedded URI userinfo ({@code scheme://user:pass@host} -> {@code scheme://host})
     * without echoing credentials and scrubs any query-string secrets. Reports {@code authConfigured = true}
     * whenever userinfo or query authentication parameters were present.
     */
    public static SanitizedUri stripUriUserinfo(String raw) {
        if (raw == null || raw.isBlank()) {
            return new SanitizedUri("", false);
        }
        String trimmed = raw.trim();
        RedactionStats uriStats = new RedactionStats();
        trimmed = redactUriUserinfo(trimmed, false, uriStats);
        boolean hadAuth = uriStats.uriCredentialsRedacted() > 0;
        RedactionStats queryStats = new RedactionStats();
        String scrubbed = redactText(trimmed, queryStats);
        if (queryStats.querySecretsRedacted() > 0 || queryStats.authHeadersRedacted() > 0) {
            hadAuth = true;
        }
        return new SanitizedUri(scrubbed, hadAuth);
    }

    public static boolean isSensitiveKeyName(String key) {
        return isSensitiveKey(key);
    }

    public static boolean isSecretFileKeyName(String key) {
        return isSecretFileKey(key);
    }

    static boolean isSecretFileKey(String key) {
        if (key == null || key.isBlank())
            return false;
        String normalized = key.trim().toLowerCase(Locale.ROOT);
        if (isNonSecretMetadataKey(normalized))
            return false;
        if (SECRET_FILE_KEYS.contains(normalized))
            return true;
        return normalized.endsWith("secretfile")
                || normalized.endsWith("secret_file")
                || normalized.endsWith("passwordfile")
                || normalized.endsWith("password_file")
                || normalized.endsWith("privatekeyfile")
                || normalized.endsWith("private_key_file")
                || normalized.endsWith("keyfile")
                || normalized.endsWith("key_file")
                || normalized.endsWith("keystorepath")
                || normalized.endsWith("truststorepath");
    }

    static boolean isNonSecretMetadataKey(String key) {
        if (key == null || key.isBlank()) {
            return false;
        }
        String normalized = key.trim().toLowerCase(Locale.ROOT);
        int lastDot = normalized.lastIndexOf('.');
        String leaf = lastDot >= 0 ? normalized.substring(lastDot + 1) : normalized;
        return SAFE_KEY_ALLOWLIST.contains(normalized)
                || SAFE_KEY_ALLOWLIST.contains(leaf)
                || leaf.endsWith("hasclientsecret")
                || leaf.endsWith("hassharedsecret");
    }

    static boolean isSensitiveKey(String key) {
        if (key == null || key.isBlank())
            return false;
        String normalized = key.trim().toLowerCase(Locale.ROOT);
        if (isNonSecretMetadataKey(normalized))
            return false;
        if (EXACT_SENSITIVE_KEYS.contains(normalized))
            return true;
        return normalized.endsWith("password")
                || normalized.endsWith("passwordhash")
                || normalized.endsWith("password_hash")
                || normalized.endsWith("passwordsalt")
                || normalized.endsWith("password_salt")
                || normalized.endsWith("passwd")
                || normalized.endsWith("secret")
                || normalized.endsWith("secretkey")
                || normalized.endsWith("secret_key")
                || normalized.endsWith("authkey")
                || normalized.endsWith("auth_key")
                || normalized.endsWith("signingkey")
                || normalized.endsWith("signing_key")
                || normalized.endsWith("encryptionkey")
                || normalized.endsWith("encryption_key")
                || normalized.endsWith("hmackey")
                || normalized.endsWith("hmac_key")
                || normalized.endsWith("sessionkey")
                || normalized.endsWith("session_key")
                || normalized.endsWith("accesskey")
                || normalized.endsWith("access_key")
                || normalized.endsWith("token")
                || normalized.endsWith("apikey")
                || normalized.endsWith("api_key")
                || normalized.endsWith("privatekey")
                || normalized.endsWith("private_key")
                || normalized.endsWith("privatekeypem")
                || normalized.endsWith("private_key_pem")
                || normalized.endsWith("credential")
                || normalized.endsWith("credentials")
                || normalized.endsWith("passphrase");
    }

    @FunctionalInterface
    private interface MatchReplacer {
        /** Return null to leave the matched span unchanged without counting a redaction. */
        String replacement(Matcher matcher);
    }

    @FunctionalInterface
    private interface CountConsumer {
        void accept(int count);
    }

    private static String redactUriUserinfo(String input, boolean keepRedactedPlaceholder, RedactionStats stats) {
        int sep = input.indexOf("://");
        if (sep < 1) {
            return input;
        }
        StringBuilder sb = null;
        int cursor = 0;
        int count = 0;
        int searchFrom = 0;
        while ((sep = input.indexOf("://", searchFrom)) >= 0) {
            int authStart = sep + 3;
            int authEnd = authStart;
            int lastAt = -1;
            while (authEnd < input.length()) {
                char c = input.charAt(authEnd);
                if (c == '/' || c == '"' || c == '\'' || c == '<' || c == '>' || c == '?' || c == '#'
                        || Character.isWhitespace(c)) {
                    break;
                }
                if (c == '@') {
                    lastAt = authEnd;
                }
                authEnd++;
            }
            if (lastAt > authStart && hasValidUriSchemeBefore(input, sep)) {
                if (sb == null) {
                    sb = new StringBuilder(input.length());
                }
                sb.append(input, cursor, authStart);
                if (keepRedactedPlaceholder) {
                    sb.append(REDACTED).append('@');
                }
                cursor = lastAt + 1;
                count++;
            }
            searchFrom = authEnd;
        }
        if (sb == null) {
            return input;
        }
        sb.append(input, cursor, input.length());
        if (stats != null && count > 0) {
            stats.uriCredentialsRedacted += count;
        }
        return sb.toString();
    }

    private static boolean hasValidUriSchemeBefore(String input, int sepIndex) {
        int start = sepIndex;
        while (start > 0 && (sepIndex - start) < 32) {
            char c = input.charAt(start - 1);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '+' || c == '.' || c == '-') {
                start--;
            } else {
                break;
            }
        }
        if (start >= sepIndex) {
            return false;
        }
        char first = input.charAt(start);
        return (first >= 'a' && first <= 'z') || (first >= 'A' && first <= 'Z');
    }

    private static String redactCookiePairs(String rest) {
        if (rest == null || rest.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(rest.length() + 16);
        int pos = 0;
        int len = rest.length();
        while (pos < len) {
            int semi = rest.indexOf(';', pos);
            int segEnd = (semi < 0) ? len : semi;
            String segment = rest.substring(pos, segEnd);
            int eq = segment.indexOf('=');
            if (eq > 0 && eq + 1 < segment.length()) {
                out.append(segment, 0, eq + 1).append(REDACTED);
            } else {
                out.append(segment);
            }
            if (semi >= 0) {
                out.append(';');
                pos = semi + 1;
            } else {
                break;
            }
        }
        return out.toString();
    }

    private static String redactPemPrivateKeyBlocks(String input, RedactionStats stats) {
        Matcher beginMatcher = PEM_BEGIN_LINE_PATTERN.matcher(input);
        if (!beginMatcher.find()) {
            return input;
        }
        Matcher endMatcher = PEM_END_LINE_PATTERN.matcher(input);
        StringBuilder sb = new StringBuilder(input.length());
        int cursor = 0;
        int count = 0;
        int searchFrom = 0;
        while (beginMatcher.find(searchFrom)) {
            int beginStart = beginMatcher.start();
            int beginEnd = beginMatcher.end();
            if (!endMatcher.find(beginEnd)) {
                break;
            }
            int endEnd = endMatcher.end();
            sb.append(input, cursor, beginStart);
            sb.append(REDACTED_PRIVATE_KEY);
            cursor = endEnd;
            searchFrom = endEnd;
            count++;
        }
        if (count == 0) {
            return input;
        }
        sb.append(input, cursor, input.length());
        if (stats != null) {
            stats.pemBlocksRedacted += count;
        }
        return sb.toString();
    }

    private static String replaceCounting(Pattern pattern,
                                          String input,
                                          MatchReplacer replacer,
                                          CountConsumer countConsumer) {
        Matcher matcher = pattern.matcher(input);
        if (!matcher.find()) {
            return input;
        }
        StringBuilder sb = new StringBuilder(input.length());
        int count = 0;
        do {
            String replacement = replacer.replacement(matcher);
            if (replacement == null) {
                matcher.appendReplacement(sb, Matcher.quoteReplacement(matcher.group(0)));
            } else {
                matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
                count++;
            }
        } while (matcher.find());
        matcher.appendTail(sb);
        if (count > 0) {
            countConsumer.accept(count);
        }
        return sb.toString();
    }
}
