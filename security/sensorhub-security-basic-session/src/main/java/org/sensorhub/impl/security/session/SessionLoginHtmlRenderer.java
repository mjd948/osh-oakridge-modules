/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package org.sensorhub.impl.security.session;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.sensorhub.impl.security.session.OscarIdentityStore.UserProfileRecord;

/**
 * Package-private HTML renderer and 11-language localization collaborator for
 * OSCAR login, forced password change, onboarding enrollment, no-web-access
 * pages, and {@code /login.js}.
 */
final class SessionLoginHtmlRenderer {

    static final String LOGIN_PATH = "/login";
    static final String LOGIN_JS_PATH = "/login.js";
    static final String LOGIN_OIDC_PATH = "/login/oidc";
    static final String LOGIN_PASSWORD_CHANGE_PATH = "/login/password-change";
    static final String LOGIN_ENROLL_PASSWORD_PATH = "/login/enroll/password";
    static final String LOGOUT_PATH = "/logout";

    static final String LOGIN_CSP =
            "default-src 'none'; style-src 'unsafe-inline'; script-src 'self'; connect-src 'self'; img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'; form-action 'self'";

    private static final String AUTH_THEME_CSS =
            ":root{color-scheme:light dark;--bg:#f4f6f8;--card:#fff;--fg:#0f172a;--sub:#475569;--body:#334155;"
            + "--muted:#64748b;--border:#cbd5e1;--divider:#e2e8f0;--surface:#f8fafc;--input-bg:#fff;"
            + "--primary:#0f4c81;--primary-hover:#0c3b66;--secondary-bg:#fff;--secondary-border:#94a3b8;"
            + "--secondary-hover:#f8fafc;--link:#0f4c81;--focus:#0f4c81;--shadow:0 6px 24px #0f172a18;"
            + "--err-fg:#b91c1c;--err-bg:#fef2f2;--err-border:#fecaca}"
            + "@media (prefers-color-scheme: dark){:root:not([data-color-scheme=\"light\"]){"
            + "color-scheme:dark;--bg:#0b1120;--card:#111827;--fg:#f1f5f9;--sub:#94a3b8;--body:#cbd5e1;"
            + "--muted:#94a3b8;--border:#334155;--divider:#1f2937;--surface:#1e293b;--input-bg:#0f172a;"
            + "--primary:#2563eb;--primary-hover:#1d4ed8;--secondary-bg:#1e293b;--secondary-border:#475569;"
            + "--secondary-hover:#334155;--link:#60a5fa;--focus:#60a5fa;--shadow:0 8px 28px rgba(0,0,0,.55);"
            + "--err-fg:#fca5a5;--err-bg:#450a0a;--err-border:#991b1b}}"
            + ":root[data-color-scheme=\"dark\"]{"
            + "color-scheme:dark;--bg:#0b1120;--card:#111827;--fg:#f1f5f9;--sub:#94a3b8;--body:#cbd5e1;"
            + "--muted:#94a3b8;--border:#334155;--divider:#1f2937;--surface:#1e293b;--input-bg:#0f172a;"
            + "--primary:#2563eb;--primary-hover:#1d4ed8;--secondary-bg:#1e293b;--secondary-border:#475569;"
            + "--secondary-hover:#334155;--link:#60a5fa;--focus:#60a5fa;--shadow:0 8px 28px rgba(0,0,0,.55);"
            + "--err-fg:#fca5a5;--err-bg:#450a0a;--err-border:#991b1b}"
            + ":root[data-color-scheme=\"light\"]{color-scheme:light}";

    private static final byte[] LOGIN_JS_BYTES = loadLoginJsResource();

    /** title, body (with %s for the user), sign-out button; per login language. */
    private static final Map<String, String[]> NO_WEB_ACCESS_COPY = Map.ofEntries(
            Map.entry("en", new String[] {"No web access for this account", "You are signed in as %s, but this account cannot open the OSCAR web app. Sign out to sign in as a different user.", "Sign out and switch user"}),
            Map.entry("es", new String[] {"Sin acceso web para esta cuenta", "Ha iniciado sesi\u00f3n como %s, pero esta cuenta no puede abrir la aplicaci\u00f3n web de OSCAR. Cierre la sesi\u00f3n para entrar con otro usuario.", "Cerrar sesi\u00f3n y cambiar de usuario"}),
            Map.entry("fr", new String[] {"Pas d\u2019acc\u00e8s web pour ce compte", "Vous \u00eates connect\u00e9 en tant que %s, mais ce compte ne peut pas ouvrir l\u2019application web OSCAR. D\u00e9connectez-vous pour vous connecter avec un autre utilisateur.", "Se d\u00e9connecter et changer d\u2019utilisateur"}),
            Map.entry("el", new String[] {"\u03a7\u03c9\u03c1\u03af\u03c2 \u03c0\u03c1\u03cc\u03c3\u03b2\u03b1\u03c3\u03b7 web \u03b3\u03b9\u03b1 \u03b1\u03c5\u03c4\u03cc\u03bd \u03c4\u03bf\u03bd \u03bb\u03bf\u03b3\u03b1\u03c1\u03b9\u03b1\u03c3\u03bc\u03cc", "\u0388\u03c7\u03b5\u03c4\u03b5 \u03c3\u03c5\u03bd\u03b4\u03b5\u03b8\u03b5\u03af \u03c9\u03c2 %s, \u03b1\u03bb\u03bb\u03ac \u03b1\u03c5\u03c4\u03cc\u03c2 \u03bf \u03bb\u03bf\u03b3\u03b1\u03c1\u03b9\u03b1\u03c3\u03bc\u03cc\u03c2 \u03b4\u03b5\u03bd \u03bc\u03c0\u03bf\u03c1\u03b5\u03af \u03bd\u03b1 \u03b1\u03bd\u03bf\u03af\u03be\u03b5\u03b9 \u03c4\u03b7\u03bd \u03b5\u03c6\u03b1\u03c1\u03bc\u03bf\u03b3\u03ae web \u03c4\u03bf\u03c5 OSCAR. \u0391\u03c0\u03bf\u03c3\u03c5\u03bd\u03b4\u03b5\u03b8\u03b5\u03af\u03c4\u03b5 \u03b3\u03b9\u03b1 \u03bd\u03b1 \u03c3\u03c5\u03bd\u03b4\u03b5\u03b8\u03b5\u03af\u03c4\u03b5 \u03bc\u03b5 \u03ac\u03bb\u03bb\u03bf\u03bd \u03c7\u03c1\u03ae\u03c3\u03c4\u03b7.", "\u0391\u03c0\u03bf\u03c3\u03cd\u03bd\u03b4\u03b5\u03c3\u03b7 \u03ba\u03b1\u03b9 \u03b1\u03bb\u03bb\u03b1\u03b3\u03ae \u03c7\u03c1\u03ae\u03c3\u03c4\u03b7"}),
            Map.entry("zh", new String[] {"\u6b64\u5e10\u6237\u65e0\u7f51\u9875\u8bbf\u95ee\u6743\u9650", "\u60a8\u5df2\u4ee5 %s \u8eab\u4efd\u767b\u5f55\uff0c\u4f46\u6b64\u5e10\u6237\u65e0\u6cd5\u6253\u5f00 OSCAR \u7f51\u9875\u5e94\u7528\u3002\u8bf7\u9000\u51fa\u767b\u5f55\uff0c\u518d\u4ee5\u5176\u4ed6\u7528\u6237\u8eab\u4efd\u767b\u5f55\u3002", "\u9000\u51fa\u5e76\u5207\u6362\u7528\u6237"}),
            Map.entry("hi", new String[] {"\u0907\u0938 \u0916\u093e\u0924\u0947 \u0915\u0947 \u0932\u093f\u090f \u0935\u0947\u092c \u092a\u0939\u0941\u0901\u091a \u0928\u0939\u0940\u0902 \u0939\u0948", "\u0906\u092a %s \u0915\u0947 \u0930\u0942\u092a \u092e\u0947\u0902 \u0938\u093e\u0907\u0928 \u0907\u0928 \u0939\u0948\u0902, \u0932\u0947\u0915\u093f\u0928 \u092f\u0939 \u0916\u093e\u0924\u093e OSCAR \u0935\u0947\u092c \u0910\u092a \u0928\u0939\u0940\u0902 \u0916\u094b\u0932 \u0938\u0915\u0924\u093e\u0964 \u0915\u093f\u0938\u0940 \u0905\u0928\u094d\u092f \u0909\u092a\u092f\u094b\u0917\u0915\u0930\u094d\u0924\u093e \u0915\u0947 \u0930\u0942\u092a \u092e\u0947\u0902 \u0938\u093e\u0907\u0928 \u0907\u0928 \u0915\u0930\u0928\u0947 \u0915\u0947 \u0932\u093f\u090f \u0938\u093e\u0907\u0928 \u0906\u0909\u091f \u0915\u0930\u0947\u0902\u0964", "\u0938\u093e\u0907\u0928 \u0906\u0909\u091f \u0915\u0930\u0947\u0902 \u0914\u0930 \u0909\u092a\u092f\u094b\u0917\u0915\u0930\u094d\u0924\u093e \u092c\u0926\u0932\u0947\u0902"}),
            Map.entry("ar", new String[] {"\u0644\u0627 \u064a\u0648\u062c\u062f \u0648\u0635\u0648\u0644 \u0639\u0628\u0631 \u0627\u0644\u0648\u064a\u0628 \u0644\u0647\u0630\u0627 \u0627\u0644\u062d\u0633\u0627\u0628", "\u0644\u0642\u062f \u0633\u062c\u0651\u0644\u062a \u0627\u0644\u062f\u062e\u0648\u0644 \u0628\u0627\u0633\u0645 %s\u060c \u0644\u0643\u0646 \u0647\u0630\u0627 \u0627\u0644\u062d\u0633\u0627\u0628 \u0644\u0627 \u064a\u0645\u0643\u0646\u0647 \u0641\u062a\u062d \u062a\u0637\u0628\u064a\u0642 \u0627\u0644\u0648\u064a\u0628 OSCAR. \u0633\u062c\u0651\u0644 \u0627\u0644\u062e\u0631\u0648\u062c \u0644\u062a\u0633\u062c\u064a\u0644 \u0627\u0644\u062f\u062e\u0648\u0644 \u0628\u0645\u0633\u062a\u062e\u062f\u0645 \u0622\u062e\u0631.", "\u062a\u0633\u062c\u064a\u0644 \u0627\u0644\u062e\u0631\u0648\u062c \u0648\u062a\u0628\u062f\u064a\u0644 \u0627\u0644\u0645\u0633\u062a\u062e\u062f\u0645"}),
            Map.entry("bn", new String[] {"\u098f\u0987 \u0985\u09cd\u09af\u09be\u0995\u09be\u0989\u09a8\u09cd\u099f\u09c7\u09b0 \u0993\u09af\u09bc\u09c7\u09ac \u0985\u09cd\u09af\u09be\u0995\u09cd\u09b8\u09c7\u09b8 \u09a8\u09c7\u0987", "\u0986\u09aa\u09a8\u09bf %s \u09b9\u09bf\u09b8\u09c7\u09ac\u09c7 \u09b8\u09be\u0987\u09a8 \u0987\u09a8 \u0995\u09b0\u09c7\u099b\u09c7\u09a8, \u0995\u09bf\u09a8\u09cd\u09a4\u09c1 \u098f\u0987 \u0985\u09cd\u09af\u09be\u0995\u09be\u0989\u09a8\u09cd\u099f\u099f\u09bf OSCAR \u0993\u09af\u09bc\u09c7\u09ac \u0985\u09cd\u09af\u09be\u09aa \u0996\u09c1\u09b2\u09a4\u09c7 \u09aa\u09be\u09b0\u09c7 \u09a8\u09be\u0964 \u0985\u09a8\u09cd\u09af \u09ac\u09cd\u09af\u09ac\u09b9\u09be\u09b0\u0995\u09be\u09b0\u09c0 \u09b9\u09bf\u09b8\u09c7\u09ac\u09c7 \u09b8\u09be\u0987\u09a8 \u0987\u09a8 \u0995\u09b0\u09a4\u09c7 \u09b8\u09be\u0987\u09a8 \u0986\u0989\u099f \u0995\u09b0\u09c1\u09a8\u0964", "\u09b8\u09be\u0987\u09a8 \u0986\u0989\u099f \u0995\u09b0\u09c7 \u09ac\u09cd\u09af\u09ac\u09b9\u09be\u09b0\u0995\u09be\u09b0\u09c0 \u09ac\u09a6\u09b2\u09be\u09a8"}),
            Map.entry("pt", new String[] {"Sem acesso web para esta conta", "Voc\u00ea entrou como %s, mas esta conta n\u00e3o pode abrir o aplicativo web do OSCAR. Saia para entrar com outro usu\u00e1rio.", "Sair e trocar de usu\u00e1rio"}),
            Map.entry("ru", new String[] {"\u041d\u0435\u0442 \u0432\u0435\u0431-\u0434\u043e\u0441\u0442\u0443\u043f\u0430 \u0434\u043b\u044f \u044d\u0442\u043e\u0439 \u0443\u0447\u0451\u0442\u043d\u043e\u0439 \u0437\u0430\u043f\u0438\u0441\u0438", "\u0412\u044b \u0432\u043e\u0448\u043b\u0438 \u043a\u0430\u043a %s, \u043d\u043e \u044d\u0442\u0430 \u0443\u0447\u0451\u0442\u043d\u0430\u044f \u0437\u0430\u043f\u0438\u0441\u044c \u043d\u0435 \u043c\u043e\u0436\u0435\u0442 \u043e\u0442\u043a\u0440\u044b\u0442\u044c \u0432\u0435\u0431-\u043f\u0440\u0438\u043b\u043e\u0436\u0435\u043d\u0438\u0435 OSCAR. \u0412\u044b\u0439\u0434\u0438\u0442\u0435, \u0447\u0442\u043e\u0431\u044b \u0432\u043e\u0439\u0442\u0438 \u043f\u043e\u0434 \u0434\u0440\u0443\u0433\u0438\u043c \u043f\u043e\u043b\u044c\u0437\u043e\u0432\u0430\u0442\u0435\u043b\u0435\u043c.", "\u0412\u044b\u0439\u0442\u0438 \u0438 \u0441\u043c\u0435\u043d\u0438\u0442\u044c \u043f\u043e\u043b\u044c\u0437\u043e\u0432\u0430\u0442\u0435\u043b\u044f"}),
            Map.entry("ur", new String[] {"\u0627\u0633 \u0627\u06a9\u0627\u0624\u0646\u0679 \u06a9\u06d2 \u0644\u06cc\u06d2 \u0648\u06cc\u0628 \u0631\u0633\u0627\u0626\u06cc \u0646\u06c1\u06cc\u06ba \u06c1\u06d2", "\u0622\u067e %s \u06a9\u06d2 \u0637\u0648\u0631 \u067e\u0631 \u0633\u0627\u0626\u0646 \u0627\u0646 \u06c1\u06cc\u06ba\u060c \u0644\u06cc\u06a9\u0646 \u06cc\u06c1 \u0627\u06a9\u0627\u0624\u0646\u0679 OSCAR \u0648\u06cc\u0628 \u0627\u06cc\u067e \u0646\u06c1\u06cc\u06ba \u06a9\u06be\u0648\u0644 \u0633\u06a9\u062a\u0627\u06d4 \u06a9\u0633\u06cc \u062f\u0648\u0633\u0631\u06d2 \u0635\u0627\u0631\u0641 \u06a9\u06d2 \u0637\u0648\u0631 \u067e\u0631 \u0633\u0627\u0626\u0646 \u0627\u0646 \u06a9\u0631\u0646\u06d2 \u06a9\u06d2 \u0644\u06cc\u06d2 \u0633\u0627\u0626\u0646 \u0622\u0624\u0679 \u06a9\u0631\u06cc\u06ba\u06d4", "\u0633\u0627\u0626\u0646 \u0622\u0624\u0679 \u06a9\u0631\u06cc\u06ba \u0627\u0648\u0631 \u0635\u0627\u0631\u0641 \u062a\u0628\u062f\u06cc\u0644 \u06a9\u0631\u06cc\u06ba"})
    );

    private final BasicSessionConfig config;
    private final OscarIdentityStore identityStore;
    private final SessionLifecycleHelper sessionHelper;

    SessionLoginHtmlRenderer(BasicSessionConfig config,
                             OscarIdentityStore identityStore,
                             SessionLifecycleHelper sessionHelper) {
        this.config = config;
        this.identityStore = identityStore;
        this.sessionHelper = sessionHelper;
    }

    private static byte[] loadLoginJsResource() {
        try (InputStream in = BasicSessionAuthenticator.class.getResourceAsStream("login.js")) {
            if (in == null)
                return new byte[0];
            return in.readAllBytes();
        } catch (IOException e) {
            return new byte[0];
        }
    }

    void serveLoginScript(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!"GET".equalsIgnoreCase(request.getMethod()) && !"HEAD".equalsIgnoreCase(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("application/javascript; charset=UTF-8");
        response.setContentLength(LOGIN_JS_BYTES.length);
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        if (!"HEAD".equalsIgnoreCase(request.getMethod())) {
            response.getOutputStream().write(LOGIN_JS_BYTES);
        }
    }

    void renderLogin(HttpServletResponse response,
                     boolean failed,
                     String customError,
                     String redirectTarget,
                     String lang) throws IOException {
        renderLoginWithStatus(
                response,
                failed ? HttpServletResponse.SC_UNAUTHORIZED : HttpServletResponse.SC_OK,
                failed ? (customError != null ? customError : LoginCopy.forLanguage(lang).error) : null,
                redirectTarget,
                lang);
    }

    void renderLoginWithStatus(HttpServletResponse response,
                               int statusCode,
                               String errorText,
                               String redirectTarget,
                               String lang) throws IOException {
        LoginCopy copy = LoginCopy.forLanguage(lang);
        String error = (errorText != null && !errorText.isBlank())
                ? "<p class=\"error\" role=\"alert\">" + htmlEscape(errorText) + "</p>"
                : "";
        String continueInput = "<input type=\"hidden\" name=\"continue\" value=\""
                + htmlEscape(redirectTarget) + "\">";
        String langInput = "<input type=\"hidden\" name=\"lang\" value=\""
                + htmlEscape(copy.lang) + "\">";
        String encodedContinue = URLEncoder.encode(redirectTarget, StandardCharsets.UTF_8);

        String keepSignedInHtml = "";
        if (sessionHelper.isAllowKeepSignedIn()) {
            keepSignedInHtml = "<input type=\"hidden\" name=\"keepSignedInPresent\" value=\"1\">"
                    + "<label class=\"checkbox-row\" for=\"keep-signed-in\">"
                    + "<input id=\"keep-signed-in\" name=\"keepSignedIn\" type=\"checkbox\" value=\"true\" checked>"
                    + "<span>" + htmlEscape(copy.keepSignedIn) + "</span></label>";
        }

        String passkeySection = "<div id=\"passkey-section\" class=\"alt-auth\" hidden>"
                + "<div class=\"divider\"><span>" + htmlEscape(copy.orDivider) + "</span></div>"
                + "<button type=\"button\" id=\"passkey-signin-btn\" class=\"secondary-btn\""
                + " data-unknown-msg=\"" + htmlEscape(copy.passkeyUnknown) + "\""
                + " data-error-msg=\"" + htmlEscape(copy.passkeyFailed) + "\""
                + " data-blocked-msg=\"" + htmlEscape(copy.passkeyBlocked) + "\">"
                + htmlEscape(copy.passkeySignIn) + "</button>"
                + "<p id=\"passkey-status\" class=\"error\" role=\"alert\" hidden></p>"
                + "</div>";

        String oidcSection = "";
        if (config.oidcEnabled && config.oidcIssuerUrl != null && !config.oidcIssuerUrl.isBlank()) {
            String provider = (config.oidcProviderName == null || config.oidcProviderName.isBlank())
                    ? "Organization SSO"
                    : config.oidcProviderName.trim();
            String ssoLabel = copy.ssoSignInPrefix + " " + provider;
            String oidcHref = LOGIN_OIDC_PATH + "?continue=" + htmlEscape(encodedContinue);
            oidcSection = "<div class=\"alt-auth\"><a class=\"sso-link\" href=\"" + oidcHref + "\">"
                    + htmlEscape(ssoLabel) + "</a></div>";
        }

        String langNav = "<nav class=\"langs\" aria-label=\"" + htmlEscape(copy.languageAria) + "\">"
                + renderLanguageLink("en", "English", copy.lang, encodedContinue)
                + "<span aria-hidden=\"true\">&middot;</span>"
                + renderLanguageLink("es", "Espa\u00f1ol", copy.lang, encodedContinue)
                + "<span aria-hidden=\"true\">&middot;</span>"
                + renderLanguageLink("fr", "Fran\u00e7ais", copy.lang, encodedContinue)
                + "<span aria-hidden=\"true\">&middot;</span>"
                + renderLanguageLink("el", "\u0395\u03bb\u03bb\u03b7\u03bd\u03b9\u03ba\u03ac", copy.lang, encodedContinue)
                + "<span aria-hidden=\"true\">&middot;</span>"
                + renderLanguageLink("zh", "\u4e2d\u6587", copy.lang, encodedContinue)
                + "<span aria-hidden=\"true\">&middot;</span>"
                + renderLanguageLink("hi", "\u0939\u093f\u0928\u094d\u0926\u0940", copy.lang, encodedContinue)
                + "<span aria-hidden=\"true\">&middot;</span>"
                + renderLanguageLink("ar", "\u0627\u0644\u0639\u0631\u0628\u064a\u0629", copy.lang, encodedContinue)
                + "<span aria-hidden=\"true\">&middot;</span>"
                + renderLanguageLink("bn", "\u09ac\u09be\u0982\u09b2\u09be", copy.lang, encodedContinue)
                + "<span aria-hidden=\"true\">&middot;</span>"
                + renderLanguageLink("pt", "Portugu\u00eas", copy.lang, encodedContinue)
                + "<span aria-hidden=\"true\">&middot;</span>"
                + renderLanguageLink("ru", "\u0420\u0443\u0441\u0441\u043a\u0438\u0439", copy.lang, encodedContinue)
                + "<span aria-hidden=\"true\">&middot;</span>"
                + renderLanguageLink("ur", "\u0627\u0631\u062f\u0648", copy.lang, encodedContinue)
                + "</nav>";

        String page = "<!doctype html><html lang=\"" + htmlEscape(copy.lang)
                + "\" dir=\"" + directionForLanguage(copy.lang) + "\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<meta name=\"color-scheme\" content=\"light dark\">"
                + "<title>" + htmlEscape(copy.title) + "</title><style>"
                + AUTH_THEME_CSS
                + "body{font:16px system-ui,-apple-system,sans-serif;background:var(--bg);color:var(--fg);"
                + "display:grid;place-items:center;min-height:100vh;margin:0}"
                + "main{background:var(--card);padding:2rem;border-radius:.65rem;box-shadow:var(--shadow);"
                + "border:1px solid var(--divider);width:min(26rem,calc(100% - 2.5rem))}"
                + "h1{margin:0 0 .25rem;font-size:1.6rem;letter-spacing:.02em}p.sub{margin:0 0 1rem;color:var(--sub)}"
                + "label{display:block;margin-top:1rem;font-weight:500;font-size:.95rem}"
                + "input[type=text],input[type=password],button,.sso-link{display:block;width:100%;box-sizing:border-box;font:inherit}"
                + "input[type=text],input[type=password]{padding:.65rem .75rem;margin-top:.35rem;background:var(--input-bg);color:var(--fg);border:1px solid var(--border);border-radius:.4rem}"
                + "input:focus,button:focus-visible,a:focus-visible{outline:2px solid var(--focus);outline-offset:2px}"
                + ".pw-wrap{position:relative;display:flex;align-items:center;gap:.4rem;margin-top:.35rem}"
                + ".pw-wrap input{margin-top:0;flex:1}"
                + ".pw-toggle{width:auto;padding:.65rem .75rem;margin:0;background:var(--surface);border:1px solid var(--border);"
                + "border-radius:.4rem;color:var(--body);font-size:.875rem;cursor:pointer}"
                + ".checkbox-row{display:flex;align-items:center;gap:.55rem;margin-top:1rem;font-weight:400;font-size:.9rem;color:var(--body);cursor:pointer}"
                + ".checkbox-row input{width:1.05rem;height:1.05rem;margin:0}"
                + "button[type=submit]{margin-top:1.25rem;padding:.7rem;background:var(--primary);color:#fff;border:none;border-radius:.4rem;font-weight:600;cursor:pointer}"
                + "button[type=submit]:hover{background:var(--primary-hover)}"
                + ".alt-auth{margin-top:.9rem}.divider{display:flex;align-items:center;gap:.65rem;color:var(--muted);font-size:.82rem;margin:.85rem 0}"
                + ".divider::before,.divider::after{content:\"\";flex:1;border-top:1px solid var(--divider)}"
                + ".secondary-btn,.sso-link{padding:.65rem;background:var(--secondary-bg);color:var(--fg);border:1px solid var(--secondary-border);"
                + "border-radius:.4rem;font-weight:500;text-align:center;text-decoration:none;cursor:pointer}"
                + ".secondary-btn:hover,.sso-link:hover{background:var(--secondary-hover)}"
                + ".error{color:var(--err-fg);background:var(--err-bg);border:1px solid var(--err-border);padding:.6rem .75rem;border-radius:.4rem;font-size:.9rem;margin:.75rem 0 0}"
                + ".langs{margin-top:1.35rem;padding-top:.85rem;border-top:1px solid var(--divider);"
                + "display:flex;flex-wrap:wrap;justify-content:center;gap:.45rem;font-size:.875rem;color:var(--sub)}"
                + ".langs a{color:var(--link);text-decoration:none}.langs a[aria-current=\"true\"]{font-weight:700;color:var(--fg);text-decoration:underline}"
                + "</style></head><body><main><h1>OSCAR</h1><p class=\"sub\">" + htmlEscape(copy.subtitle) + "</p>"
                + error + "<form method=\"post\" action=\"" + LOGIN_PATH + "\">"
                + continueInput + langInput
                + "<label for=\"username\">" + htmlEscape(copy.username) + "</label>"
                + "<input id=\"username\" name=\"username\" type=\"text\" required maxlength=\"256\" autofocus"
                + " autocomplete=\"username webauthn\" spellcheck=\"false\" autocorrect=\"off\" autocapitalize=\"none\" enterkeyhint=\"next\">"
                + "<label for=\"current-password\">" + htmlEscape(copy.password) + "</label>"
                + "<div class=\"pw-wrap\">"
                + "<input id=\"current-password\" name=\"password\" type=\"password\" required maxlength=\"4096\""
                + " autocomplete=\"current-password\" spellcheck=\"false\" autocorrect=\"off\" autocapitalize=\"none\" enterkeyhint=\"done\">"
                + "<button type=\"button\" id=\"toggle-password\" class=\"pw-toggle\" aria-controls=\"current-password\""
                + " aria-pressed=\"false\" data-show-label=\"" + htmlEscape(copy.showPassword) + "\""
                + " data-hide-label=\"" + htmlEscape(copy.hidePassword) + "\" hidden>" + htmlEscape(copy.showPassword) + "</button>"
                + "</div>"
                + keepSignedInHtml
                + "<button type=\"submit\">" + htmlEscape(copy.submit) + "</button></form>"
                + passkeySection
                + oidcSection
                + langNav
                + "<script src=\"" + LOGIN_JS_PATH + "\" defer></script></main></body></html>";

        byte[] body = page.getBytes(StandardCharsets.UTF_8);
        response.setStatus(statusCode);
        response.setContentType("text/html; charset=UTF-8");
        response.setContentLength(body.length);
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Content-Security-Policy", LOGIN_CSP);
        response.setHeader("Referrer-Policy", "no-referrer");
        response.getOutputStream().write(body);
    }

    void renderPasswordChange(HttpServletResponse response,
                              int statusCode,
                              String errorMsg,
                              String redirectTarget,
                              LoginCopy copy,
                              boolean requireCurrentPassword) throws IOException {
        String error = (errorMsg != null && !errorMsg.isBlank())
                ? "<p class=\"error\" role=\"alert\">" + htmlEscape(errorMsg) + "</p>"
                : "";
        String currentPasswordHtml = requireCurrentPassword
                ? "<label for=\"current-password\">" + htmlEscape(copy.currentPasswordLabel) + "</label>"
                + "<input id=\"current-password\" name=\"currentPassword\" type=\"password\" required maxlength=\"4096\""
                + " autocomplete=\"current-password\" spellcheck=\"false\" autocorrect=\"off\" autocapitalize=\"none\" autofocus>"
                : "";
        String newPasswordAutofocus = requireCurrentPassword ? "" : " autofocus";
        String page = "<!doctype html><html lang=\"" + htmlEscape(copy.lang)
                + "\" dir=\"" + directionForLanguage(copy.lang) + "\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<meta name=\"color-scheme\" content=\"light dark\">"
                + "<title>" + htmlEscape(copy.changePasswordTitle) + "</title><style>"
                + AUTH_THEME_CSS
                + "body{font:16px system-ui,-apple-system,sans-serif;background:var(--bg);color:var(--fg);display:grid;place-items:center;min-height:100vh;margin:0}"
                + "main{background:var(--card);padding:2rem;border-radius:.65rem;box-shadow:var(--shadow);border:1px solid var(--divider);width:min(25rem,calc(100% - 2.5rem))}"
                + "h1{margin:0 0 .35rem;font-size:1.35rem}p{margin:0 0 1rem;color:var(--sub);font-size:.92rem}"
                + "label{display:block;margin-top:1rem;font-weight:500}"
                + "input,button{display:block;width:100%;box-sizing:border-box;font:inherit;padding:.65rem .75rem;margin-top:.35rem;border-radius:.4rem}"
                + "input{background:var(--input-bg);color:var(--fg);border:1px solid var(--border)}"
                + "input:focus,button:focus-visible{outline:2px solid var(--focus);outline-offset:2px}"
                + ".pw-wrap{display:flex;gap:.4rem;margin-top:.35rem}.pw-wrap input{margin-top:0;flex:1}"
                + ".pw-toggle{width:auto;margin:0;background:var(--surface);color:var(--body);border:1px solid var(--border);cursor:pointer;font-size:.875rem}"
                + "button[type=submit]{margin-top:1.35rem;background:var(--primary);color:#fff;border:none;font-weight:600;cursor:pointer}"
                + "button[type=submit]:hover{background:var(--primary-hover)}"
                + ".error{color:var(--err-fg);background:var(--err-bg);border:1px solid var(--err-border);padding:.6rem .75rem;border-radius:.4rem}"
                + "</style></head><body><main><h1>" + htmlEscape(copy.changePasswordTitle) + "</h1>"
                + "<p>" + htmlEscape(copy.changePasswordSubtitle) + "</p>"
                + error
                + "<form method=\"post\" action=\"" + LOGIN_PASSWORD_CHANGE_PATH + "\">"
                + "<input type=\"hidden\" name=\"continue\" value=\"" + htmlEscape(redirectTarget) + "\">"
                + currentPasswordHtml
                + "<label for=\"new-password\">" + htmlEscape(copy.newPasswordLabel) + "</label>"
                + "<div class=\"pw-wrap\">"
                + "<input id=\"new-password\" name=\"newPassword\" type=\"password\" required minlength=\"14\" maxlength=\"512\""
                + " autocomplete=\"new-password\" spellcheck=\"false\" autocorrect=\"off\" autocapitalize=\"none\"" + newPasswordAutofocus + ">"
                + "<button type=\"button\" id=\"toggle-new-password\" class=\"pw-toggle\" aria-controls=\"new-password\""
                + " aria-pressed=\"false\" data-show-label=\"" + htmlEscape(copy.showPassword) + "\""
                + " data-hide-label=\"" + htmlEscape(copy.hidePassword) + "\" hidden>" + htmlEscape(copy.showPassword) + "</button>"
                + "</div>"
                + "<label for=\"confirm-password\">" + htmlEscape(copy.confirmPasswordLabel) + "</label>"
                + "<input id=\"confirm-password\" name=\"confirmPassword\" type=\"password\" required minlength=\"14\" maxlength=\"512\""
                + " autocomplete=\"new-password\" spellcheck=\"false\" autocorrect=\"off\" autocapitalize=\"none\">"
                + "<button type=\"submit\">" + htmlEscape(copy.savePasswordButton) + "</button></form>"
                + "<script src=\"" + LOGIN_JS_PATH + "\" defer></script></main></body></html>";

        byte[] body = page.getBytes(StandardCharsets.UTF_8);
        response.setStatus(statusCode);
        response.setContentType("text/html; charset=UTF-8");
        response.setContentLength(body.length);
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Content-Security-Policy", LOGIN_CSP);
        response.setHeader("Referrer-Policy", "no-referrer");
        response.getOutputStream().write(body);
    }

    void renderEnrollPage(HttpServletRequest request,
                          HttpServletResponse response,
                          String rawToken,
                          UserProfileRecord profile,
                          String redirectTarget,
                          String lang,
                          boolean failed,
                          String errorMessage,
                          boolean rpSupported) throws IOException {
        LoginCopy copy = LoginCopy.forLanguage(lang);
        String welcomeTitle;
        String welcomeSub;
        String invalidInviteMsg;
        String passkeySetupBtn;
        String passkeyNamePlaceholder;
        switch (copy.lang) {
            case "es":
                welcomeTitle = "Activar cuenta de OSCAR";
                welcomeSub = "Configure una llave Passkey en un toque o elija su contrase\u00f1a privada.";
                invalidInviteMsg = "Este enlace de invitaci\u00f3n no es v\u00e1lido, ha caducado o ya se ha utilizado.";
                passkeySetupBtn = "Configurar Passkey e iniciar sesi\u00f3n (Recomendado)";
                passkeyNamePlaceholder = "Etiqueta opcional (ej. iPhone, Windows Hello o YubiKey)";
                break;
            case "fr":
                welcomeTitle = "Activer votre compte OSCAR";
                welcomeSub = "Enregistrez une cl\u00e9 Passkey en un geste ou choisissez votre mot de passe personnel.";
                invalidInviteMsg = "Ce lien d\u2019invitation est invalide, expir\u00e9 ou d\u00e9j\u00e0 utilis\u00e9.";
                passkeySetupBtn = "Configurer une cl\u00e9 Passkey et se connecter (Recommand\u00e9)";
                passkeyNamePlaceholder = "Libell\u00e9 facultatif (ex. iPhone, Windows Hello ou YubiKey)";
                break;
            case "el":
                welcomeTitle = "\u0395\u03bd\u03b5\u03c1\u03b3\u03bf\u03c0\u03bf\u03af\u03b7\u03c3\u03b7 \u03bb\u03bf\u03b3\u03b1\u03c1\u03b9\u03b1\u03c3\u03bc\u03bf\u03cd OSCAR";
                welcomeSub = "\u03a1\u03c5\u03b8\u03bc\u03af\u03c3\u03c4\u03b5 \u03ba\u03bb\u03b5\u03b9\u03b4\u03af Passkey \u03bc\u03b5 \u03ad\u03bd\u03b1 \u03ac\u03b3\u03b3\u03b9\u03b3\u03bc\u03b1 \u03ae \u03bf\u03c1\u03af\u03c3\u03c4\u03b5 \u03c0\u03c1\u03bf\u03c3\u03c9\u03c0\u03b9\u03ba\u03cc \u03ba\u03c9\u03b4\u03b9\u03ba\u03cc.";
                invalidInviteMsg = "\u039f \u03c3\u03cd\u03bd\u03b4\u03b5\u03c3\u03bc\u03bf\u03c2 \u03c0\u03c1\u03cc\u03c3\u03ba\u03bb\u03b7\u03c3\u03b7\u03c2 \u03b4\u03b5\u03bd \u03b5\u03af\u03bd\u03b1\u03b9 \u03ad\u03b3\u03ba\u03c5\u03c1\u03bf\u03c2, \u03ad\u03c7\u03b5\u03b9 \u03bb\u03ae\u03be\u03b5\u03b9 \u03ae \u03ad\u03c7\u03b5\u03b9 \u03ae\u03b4\u03b7 \u03c7\u03c1\u03b7\u03c3\u03b9\u03bc\u03bf\u03c0\u03bf\u03b9\u03b7\u03b8\u03b5\u03af.";
                passkeySetupBtn = "\u03a1\u03cd\u03b8\u03bc\u03b9\u03c3\u03b7 Passkey & \u03c3\u03cd\u03bd\u03b4\u03b5\u03c3\u03b7 (\u03a3\u03c5\u03bd\u03b9\u03c3\u03c4\u03ac\u03c4\u03b1\u03b9)";
                passkeyNamePlaceholder = "\u03a0\u03c1\u03bf\u03b1\u03b9\u03c1\u03b5\u03c4\u03b9\u03ba\u03ae \u03b5\u03c4\u03b9\u03ba\u03ad\u03c4\u03b1 (\u03c0.\u03c7. iPhone, Windows Hello \u03ae YubiKey)";
                break;
            case "zh":
                welcomeTitle = "\u6fc0\u6d3b\u60a8\u7684 OSCAR \u8d26\u6237";
                welcomeSub = "\u4e00\u952e\u8bbe\u7f6e\u901a\u884c\u5bc6\u94a5\uff08Passkey\uff09\u6216\u8bbe\u7f6e\u79c1\u4eba\u5bc6\u7801\u4ee5\u5b8c\u6210\u767b\u5f55\u3002";
                invalidInviteMsg = "\u6b64\u6ce8\u518c\u9080\u8bf7\u94fe\u63a5\u65e0\u6548\u3001\u5df2\u8fc7\u671f\u6216\u5df2\u88ab\u4f7f\u7528\u3002";
                passkeySetupBtn = "\u8bbe\u7f6e\u901a\u884c\u5bc6\u94a5\u5e76\u767b\u5f55\uff08\u63a8\u8350\uff09";
                passkeyNamePlaceholder = "\u53ef\u9009\u8bbe\u5907\u6807\u7b7e\uff08\u4f8b\u5982 iPhone\u3001Windows Hello \u6216 YubiKey\uff09";
                break;
            case "hi":
                welcomeTitle = "\u0905\u092a\u0928\u093e OSCAR \u0916\u093e\u0924\u093e \u0938\u0915\u094d\u0930\u093f\u092f \u0915\u0930\u0947\u0902";
                welcomeSub = "\u0938\u093e\u0907\u0928 \u0907\u0928 \u092a\u0942\u0930\u093e \u0915\u0930\u0928\u0947 \u0915\u0947 \u0932\u093f\u090f 1-\u091f\u0948\u092a Passkey \u0938\u0947\u091f \u0915\u0930\u0947\u0902 \u092f\u093e \u0928\u093f\u091c\u0940 \u092a\u093e\u0938\u0935\u0930\u094d\u0921 \u091a\u0941\u0928\u0947\u0902\u0964";
                invalidInviteMsg = "\u092f\u0939 \u0928\u093e\u092e\u093e\u0902\u0915\u0928 \u0906\u092e\u0902\u0924\u094d\u0930\u0923 \u0932\u093f\u0902\u0915 \u0905\u092e\u093e\u0928\u094d\u092f \u0939\u0948, \u0938\u092e\u093e\u092a\u094d\u0924 \u0939\u094b \u091a\u0941\u0915\u093e \u0939\u0948 \u092f\u093e \u092a\u0939\u0932\u0947 \u0939\u0940 \u0909\u092a\u092f\u094b\u0917 \u0915\u093f\u092f\u093e \u091c\u093e \u091a\u0941\u0915\u093e \u0939\u0948\u0964";
                passkeySetupBtn = "Passkey \u0938\u0947\u091f \u0915\u0930\u0947\u0902 \u0914\u0930 \u0938\u093e\u0907\u0928 \u0907\u0928 \u0915\u0930\u0947\u0902 (\u0905\u0928\u0941\u0936\u0902\u0938\u093f\u0924)";
                passkeyNamePlaceholder = "\u0935\u0948\u0915\u0932\u094d\u092a\u093f\u0915 \u0921\u093f\u0935\u093e\u0907\u0938 \u0932\u0947\u092c\u0932 (\u0909\u0926\u093e. iPhone, Windows Hello, \u092f\u093e YubiKey)";
                break;
            case "ar":
                welcomeTitle = "\u062a\u0641\u0639\u064a\u0644 \u062d\u0633\u0627\u0628 OSCAR \u0627\u0644\u062e\u0627\u0635 \u0628\u0643";
                welcomeSub = "\u0642\u0645 \u0628\u0625\u0639\u062f\u0627\u062f \u0645\u0641\u062a\u0627\u062d \u0645\u0631\u0648\u0631 (Passkey) \u0628\u0644\u0645\u0633\u0629 \u0648\u0627\u062d\u062f\u0629 \u0623\u0648 \u0627\u062e\u062a\u0631 \u0643\u0644\u0645\u0629 \u0645\u0631\u0648\u0631 \u062e\u0627\u0635\u0629 \u0644\u0625\u062a\u0645\u0627\u0645 \u062a\u0633\u062c\u064a\u0644 \u0627\u0644\u062f\u062e\u0648\u0644.";
                invalidInviteMsg = "\u0631\u0627\u0628\u0637 \u062f\u0639\u0648\u0629 \u0627\u0644\u062a\u0633\u062c\u064a\u0644 \u0647\u0630\u0627 \u063a\u064a\u0631 \u0635\u0627\u0644\u062d \u0623\u0648 \u0645\u0646\u062a\u0647\u064a \u0627\u0644\u0635\u0644\u0627\u062d\u064a\u0629 \u0623\u0648 \u062a\u0645 \u0627\u0633\u062a\u062e\u062f\u0627\u0645\u0647 \u0628\u0627\u0644\u0641\u0639\u0644.";
                passkeySetupBtn = "\u0625\u0639\u062f\u0627\u062f \u0645\u0641\u062a\u0627\u062d \u0627\u0644\u0645\u0631\u0648\u0631 \u0648\u062a\u0633\u062c\u064a\u0644 \u0627\u0644\u062f\u062e\u0648\u0644 (\u0645\u0648\u0635\u0649 \u0628\u0647)";
                passkeyNamePlaceholder = "\u062a\u0633\u0645\u064a\u0629 \u0627\u062e\u062a\u064a\u0627\u0631\u064a\u0629 \u0644\u0644\u062c\u0647\u0627\u0632 (\u0645\u062b\u0644 iPhone \u0623\u0648 Windows Hello \u0623\u0648 YubiKey)";
                break;
            case "bn":
                welcomeTitle = "\u0986\u09aa\u09a8\u09be\u09b0 OSCAR \u0985\u09cd\u09af\u09be\u0995\u09be\u0989\u09a8\u09cd\u099f \u09b8\u0995\u09cd\u09b0\u09bf\u09af\u09bc \u0995\u09b0\u09c1\u09a8";
                welcomeSub = "\u09b8\u09be\u0987\u09a8 \u0987\u09a8 \u09b8\u09ae\u09cd\u09aa\u09a8\u09cd\u09a8 \u0995\u09b0\u09a4\u09c7 \u09e7-\u099f\u09cd\u09af\u09be\u09aa Passkey \u09b8\u09c7\u099f \u0995\u09b0\u09c1\u09a8 \u0985\u09a5\u09ac\u09be \u098f\u0995\u099f\u09bf \u09ac\u09cd\u09af\u0995\u09cd\u09a4\u09bf\u0997\u09a4 \u09aa\u09be\u09b8\u0993\u09af\u09bc\u09be\u09b0\u09cd\u09a1 \u09ac\u09c7\u099b\u09c7 \u09a8\u09bf\u09a8\u0964";
                invalidInviteMsg = "\u098f\u0987 \u09a8\u09bf\u09ac\u09a8\u09cd\u09a7\u09a8 \u0986\u09ae\u09a8\u09cd\u09a4\u09cd\u09b0\u09a3 \u09b2\u09bf\u0999\u09cd\u0995\u099f\u09bf \u0985\u09ac\u09c8\u09a7, \u09ae\u09c7\u09af\u09bc\u09be\u09a6\u09cb\u09a4\u09cd\u09a4\u09c0\u09b0\u09cd\u09a3 \u09ac\u09be \u0987\u09a4\u09bf\u09ae\u09a7\u09cd\u09af\u09c7 \u09ac\u09cd\u09af\u09ac\u09b9\u09c3\u09a4 \u09b9\u09af\u09bc\u09c7\u099b\u09c7\u0964";
                passkeySetupBtn = "Passkey \u09b8\u09c7\u099f \u0986\u09aa \u0993 \u09b8\u09be\u0987\u09a8 \u0987\u09a8 \u0995\u09b0\u09c1\u09a8 (\u09aa\u09cd\u09b0\u09b8\u09cd\u09a4\u09be\u09ac\u09bf\u09a4)";
                passkeyNamePlaceholder = "\u0990\u099a\u09cd\u099b\u09bf\u0995 \u09a1\u09bf\u09ad\u09be\u0987\u09b8 \u09b2\u09c7\u09ac\u09c7\u09b2 (\u09af\u09c7\u09ae\u09a8 iPhone, Windows Hello \u09ac\u09be YubiKey)";
                break;
            case "pt":
                welcomeTitle = "Ative sua conta OSCAR";
                welcomeSub = "Configure uma chave de acesso (Passkey) com um toque ou escolha uma senha privada para concluir o acesso.";
                invalidInviteMsg = "Este link de convite de cadastro \u00e9 inv\u00e1lido, expirou ou j\u00e1 foi utilizado.";
                passkeySetupBtn = "Configurar Passkey e entrar (Recomendado)";
                passkeyNamePlaceholder = "R\u00f3tulo opcional do dispositivo (ex.: iPhone, Windows Hello ou YubiKey)";
                break;
            case "ru":
                welcomeTitle = "\u0410\u043a\u0442\u0438\u0432\u0430\u0446\u0438\u044f \u0443\u0447\u0435\u0442\u043d\u043e\u0439 \u0437\u0430\u043f\u0438\u0441\u0438 OSCAR";
                welcomeSub = "\u041d\u0430\u0441\u0442\u0440\u043e\u0439\u0442\u0435 \u043a\u043b\u044e\u0447 \u0434\u043e\u0441\u0442\u0443\u043f\u0430 (Passkey) \u0432 \u043e\u0434\u043d\u043e \u043a\u0430\u0441\u0430\u043d\u0438\u0435 \u0438\u043b\u0438 \u0437\u0430\u0434\u0430\u0439\u0442\u0435 \u043b\u0438\u0447\u043d\u044b\u0439 \u043f\u0430\u0440\u043e\u043b\u044c \u0434\u043b\u044f \u0437\u0430\u0432\u0435\u0440\u0448\u0435\u043d\u0438\u044f \u0432\u0445\u043e\u0434\u0430.";
                invalidInviteMsg = "\u042d\u0442\u0430 \u0441\u0441\u044b\u043b\u043a\u0430-\u043f\u0440\u0438\u0433\u043b\u0430\u0448\u0435\u043d\u0438\u0435 \u043d\u0435\u0434\u0435\u0439\u0441\u0442\u0432\u0438\u0442\u0435\u043b\u044c\u043d\u0430, \u043f\u0440\u043e\u0441\u0440\u043e\u0447\u0435\u043d\u0430 \u0438\u043b\u0438 \u0443\u0436\u0435 \u0438\u0441\u043f\u043e\u043b\u044c\u0437\u043e\u0432\u0430\u043d\u0430.";
                passkeySetupBtn = "\u041d\u0430\u0441\u0442\u0440\u043e\u0438\u0442\u044c Passkey \u0438 \u0432\u043e\u0439\u0442\u0438 (\u0420\u0435\u043a\u043e\u043c\u0435\u043d\u0434\u0443\u0435\u0442\u0441\u044f)";
                passkeyNamePlaceholder = "\u041d\u0435\u043e\u0431\u044f\u0437\u0430\u0442\u0435\u043b\u044c\u043d\u0430\u044f \u043c\u0435\u0442\u043a\u0430 \u0443\u0441\u0442\u0440\u043e\u0439\u0441\u0442\u0432\u0430 (\u043d\u0430\u043f\u0440\u0438\u043c\u0435\u0440, iPhone, Windows Hello \u0438\u043b\u0438 YubiKey)";
                break;
            case "ur":
                welcomeTitle = "\u0627\u067e\u0646\u0627 OSCAR \u0627\u06a9\u0627\u0624\u0646\u0679 \u0641\u0639\u0627\u0644 \u06a9\u0631\u06cc\u06ba";
                welcomeSub = "\u0633\u0627\u0626\u0646 \u0627\u0646 \u0645\u06a9\u0645\u0644 \u06a9\u0631\u0646\u06d2 \u06a9\u06d2 \u0644\u06cc\u06d2 1-\u0679\u06cc\u067e Passkey \u0633\u06cc\u0679 \u06a9\u0631\u06cc\u06ba \u06cc\u0627 \u0630\u0627\u062a\u06cc \u067e\u0627\u0633 \u0648\u0631\u0688 \u0645\u0646\u062a\u062e\u0628 \u06a9\u0631\u06cc\u06ba\u06d4";
                invalidInviteMsg = "\u06cc\u06c1 \u0627\u0646\u062f\u0631\u0627\u062c \u062f\u0639\u0648\u062a\u06cc \u0644\u0646\u06a9 \u063a\u0644\u0637 \u06c1\u06d2\u060c \u0645\u06cc\u0639\u0627\u062f \u062e\u062a\u0645 \u06c1\u0648 \u0686\u06a9\u06cc \u06c1\u06d2\u060c \u06cc\u0627 \u067e\u06c1\u0644\u06d2 \u06c1\u06cc \u0627\u0633\u062a\u0639\u0645\u0627\u0644 \u06c1\u0648 \u0686\u06a9\u0627 \u06c1\u06d2\u06d4";
                passkeySetupBtn = "Passkey \u0633\u06cc\u0679 \u06a9\u0631\u06cc\u06ba \u0627\u0648\u0631 \u0633\u0627\u0626\u0646 \u0627\u0646 \u06a9\u0631\u06cc\u06ba (\u062a\u062c\u0648\u06cc\u0632 \u06a9\u0631\u062f\u06c1)";
                passkeyNamePlaceholder = "\u0627\u062e\u062a\u06cc\u0627\u0631\u06cc \u0688\u06cc\u0648\u0627\u0626\u0633 \u0644\u06cc\u0628\u0644 (\u0645\u062b\u0644\u0627\u064b iPhone\u060c Windows Hello\u060c \u06cc\u0627 YubiKey)";
                break;
            default:
                welcomeTitle = "Activate your OSCAR account";
                welcomeSub = "Set up a 1-tap Passkey or choose a private password to finish signing in.";
                invalidInviteMsg = "This enrollment invite link is invalid, expired, or has already been used.";
                passkeySetupBtn = "Set Up Passkey & Sign In (Recommended)";
                passkeyNamePlaceholder = "Optional device label (e.g. iPhone, Windows Hello, or YubiKey)";
                break;
        }

        StringBuilder bodyHtml = new StringBuilder();
        bodyHtml.append("<!doctype html><html lang=\"").append(htmlEscape(copy.lang))
                .append("\" dir=\"").append(directionForLanguage(copy.lang)).append("\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
                .append("<meta name=\"color-scheme\" content=\"light dark\">")
                .append("<title>").append(htmlEscape(welcomeTitle)).append("</title><style>")
                .append(AUTH_THEME_CSS)
                .append("body{font:16px system-ui,-apple-system,sans-serif;background:var(--bg);color:var(--fg);display:grid;place-items:center;min-height:100vh;margin:0}")
                .append("main{background:var(--card);padding:2rem;border-radius:.65rem;box-shadow:var(--shadow);border:1px solid var(--divider);width:min(27rem,calc(100% - 2.5rem))}")
                .append("h1{margin:0 0 .3rem;font-size:1.45rem}p.sub{margin:0 0 1rem;color:var(--sub);font-size:.93rem}")
                .append(".badge-box{background:var(--surface);border:1px solid var(--divider);border-radius:.45rem;padding:.75rem .9rem;margin-bottom:1rem;font-size:.9rem}")
                .append(".badge-box strong{color:var(--fg)}.badge-meta{margin-top:.25rem;color:var(--sub)}")
                .append("label{display:block;margin-top:.95rem;font-weight:500;font-size:.92rem}")
                .append("input[type=text],input[type=password],button,a.btn-link{display:block;width:100%;box-sizing:border-box;font:inherit}")
                .append("input[type=text],input[type=password]{padding:.65rem .75rem;margin-top:.35rem;background:var(--input-bg);color:var(--fg);border:1px solid var(--border);border-radius:.4rem}")
                .append("input:focus,button:focus-visible,a:focus-visible{outline:2px solid var(--focus);outline-offset:2px}")
                .append(".pw-wrap{display:flex;gap:.4rem;margin-top:.35rem}.pw-wrap input{margin-top:0;flex:1}")
                .append(".pw-toggle{width:auto;padding:.65rem .75rem;margin:0;background:var(--surface);color:var(--body);border:1px solid var(--border);border-radius:.4rem;cursor:pointer;font-size:.875rem}")
                .append(".checkbox-row{display:flex;align-items:center;gap:.55rem;margin-top:.95rem;font-weight:400;font-size:.9rem;color:var(--body);cursor:pointer}")
                .append(".checkbox-row input{width:1.05rem;height:1.05rem;margin:0}")
                .append(".primary-btn{margin-top:.75rem;padding:.75rem;background:var(--primary);color:#fff;border:none;border-radius:.4rem;font-weight:600;cursor:pointer;text-align:center;text-decoration:none}")
                .append(".primary-btn:hover{background:var(--primary-hover)}")
                .append(".secondary-btn{margin-top:1.1rem;padding:.68rem;background:var(--secondary-bg);color:var(--fg);border:1px solid var(--secondary-border);border-radius:.4rem;font-weight:600;cursor:pointer}")
                .append(".secondary-btn:hover{background:var(--secondary-hover)}")
                .append(".divider{display:flex;align-items:center;gap:.65rem;color:var(--muted);font-size:.82rem;margin:1.1rem 0}")
                .append(".divider::before,.divider::after{content:\"\";flex:1;border-top:1px solid var(--divider)}")
                .append(".error{color:var(--err-fg);background:var(--err-bg);border:1px solid var(--err-border);padding:.6rem .75rem;border-radius:.4rem;font-size:.9rem;margin:.75rem 0}")
                .append("</style></head><body><main><h1>").append(htmlEscape(welcomeTitle)).append("</h1>");

        if (rawToken == null || profile == null || !rawToken.matches("^[A-Za-z0-9._-]{8,256}$")) {
            bodyHtml.append("<p class=\"error\" role=\"alert\">").append(htmlEscape(invalidInviteMsg)).append("</p>")
                    .append("<a class=\"btn-link primary-btn\" href=\"").append(LOGIN_PATH).append("\">")
                    .append(htmlEscape(copy.submit)).append("</a>")
                    .append("<script src=\"").append(LOGIN_JS_PATH).append("\" defer></script></main></body></html>");
            byte[] errBytes = bodyHtml.toString().getBytes(StandardCharsets.UTF_8);
            response.setStatus(HttpServletResponse.SC_GONE);
            response.setContentType("text/html; charset=UTF-8");
            response.setContentLength(errBytes.length);
            response.setHeader("Cache-Control", "no-store");
            response.setHeader("Content-Security-Policy", LOGIN_CSP);
            response.setHeader("Referrer-Policy", "no-referrer");
            if (!"HEAD".equalsIgnoreCase(request.getMethod()))
                response.getOutputStream().write(errBytes);
            return;
        }

        String primaryRole = identityStore.getPrimaryRole(profile.userId);
        String scopeSummary = (profile.allowedViews == null || profile.allowedViews.isEmpty())
                ? "All Lanes"
                : String.join(", ", profile.allowedViews);

        bodyHtml.append("<p class=\"sub\">").append(htmlEscape(welcomeSub)).append("</p>")
                .append("<div class=\"badge-box\"><div><strong>")
                .append(htmlEscape(profile.displayName != null ? profile.displayName : profile.userId))
                .append("</strong> (@").append(htmlEscape(profile.userId)).append(")</div>")
                .append("<div class=\"badge-meta\">Role: <strong>")
                .append(htmlEscape(primaryRole.toUpperCase(Locale.ROOT)))
                .append("</strong> &middot; Gates: <strong>").append(htmlEscape(scopeSummary)).append("</strong></div></div>");

        if (failed && errorMessage != null) {
            bodyHtml.append("<p class=\"error\" role=\"alert\">").append(htmlEscape(errorMessage)).append("</p>");
        }

        if (rpSupported) {
            bodyHtml.append("<div id=\"enroll-passkey-section\" hidden>")
                    .append("<input id=\"enroll-passkey-name\" type=\"text\" maxlength=\"64\" placeholder=\"")
                    .append(htmlEscape(passkeyNamePlaceholder)).append("\">")
                    .append("<button type=\"button\" id=\"enroll-passkey-btn\" class=\"primary-btn\" data-error-msg=\"")
                    .append(htmlEscape(copy.passkeyFailed))
                    .append("\" data-blocked-msg=\"")
                    .append(htmlEscape(copy.passkeyBlocked)).append("\">")
                    .append(htmlEscape(passkeySetupBtn)).append("</button>")
                    .append("<p id=\"enroll-passkey-status\" class=\"error\" role=\"alert\" hidden></p>")
                    .append("<div class=\"divider\"><span>").append(htmlEscape(copy.orDivider)).append("</span></div>")
                    .append("</div>");
        }

        bodyHtml.append("<form method=\"post\" action=\"").append(LOGIN_ENROLL_PASSWORD_PATH).append("\">")
                .append("<input type=\"hidden\" id=\"enroll-token\" name=\"token\" value=\"").append(htmlEscape(rawToken)).append("\">")
                .append("<input type=\"hidden\" name=\"continue\" value=\"").append(htmlEscape(redirectTarget)).append("\">")
                .append("<label for=\"new-password\">").append(htmlEscape(copy.newPasswordLabel)).append(" (14+)</label>")
                .append("<div class=\"pw-wrap\">")
                .append("<input id=\"new-password\" name=\"newPassword\" type=\"password\" required minlength=\"14\" maxlength=\"512\"")
                .append(" autocomplete=\"new-password\" spellcheck=\"false\" autocorrect=\"off\" autocapitalize=\"none\">")
                .append("<button type=\"button\" id=\"toggle-new-password\" class=\"pw-toggle\" aria-controls=\"new-password\"")
                .append(" aria-pressed=\"false\" data-show-label=\"").append(htmlEscape(copy.showPassword)).append("\"")
                .append(" data-hide-label=\"").append(htmlEscape(copy.hidePassword)).append("\" hidden>")
                .append(htmlEscape(copy.showPassword)).append("</button></div>")
                .append("<label for=\"confirm-password\">").append(htmlEscape(copy.confirmPasswordLabel)).append("</label>")
                .append("<input id=\"confirm-password\" name=\"confirmPassword\" type=\"password\" required minlength=\"14\" maxlength=\"512\"")
                .append(" autocomplete=\"new-password\" spellcheck=\"false\" autocorrect=\"off\" autocapitalize=\"none\">");

        if (sessionHelper.isAllowKeepSignedIn()) {
            bodyHtml.append("<input type=\"hidden\" name=\"keepSignedInPresent\" value=\"1\">")
                    .append("<label class=\"checkbox-row\" for=\"keep-signed-in\">")
                    .append("<input id=\"keep-signed-in\" name=\"keepSignedIn\" type=\"checkbox\" value=\"true\" checked>")
                    .append("<span>").append(htmlEscape(copy.keepSignedIn)).append("</span></label>");
        }

        bodyHtml.append("<button type=\"submit\" class=\"").append(rpSupported ? "secondary-btn" : "primary-btn").append("\">")
                .append(htmlEscape(copy.savePasswordButton)).append("</button></form>")
                .append("<script src=\"").append(LOGIN_JS_PATH).append("\" defer></script></main></body></html>");

        byte[] outBytes = bodyHtml.toString().getBytes(StandardCharsets.UTF_8);
        response.setStatus(failed ? HttpServletResponse.SC_BAD_REQUEST : HttpServletResponse.SC_OK);
        response.setContentType("text/html; charset=UTF-8");
        response.setContentLength(outBytes.length);
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Content-Security-Policy", LOGIN_CSP);
        response.setHeader("Referrer-Policy", "no-referrer");
        if (!"HEAD".equalsIgnoreCase(request.getMethod())) {
            response.getOutputStream().write(outBytes);
        }
    }

    void renderNoWebAccess(HttpServletRequest request, HttpServletResponse response, String username)
            throws IOException {
        String lang = resolveLoginLanguage(request);
        String[] copy = NO_WEB_ACCESS_COPY.getOrDefault(lang, NO_WEB_ACCESS_COPY.get("en"));
        String body = htmlEscape(copy[1]).replace("%s", "<strong>" + htmlEscape(username) + "</strong>");
        String dirAttr = isRtlLanguage(lang) ? " dir=\"rtl\"" : "";
        String page = "<!doctype html><html lang=\"" + htmlEscape(lang) + "\"" + dirAttr + "><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<meta name=\"color-scheme\" content=\"light dark\">"
                + "<title>" + htmlEscape(copy[0]) + "</title><style>"
                + AUTH_THEME_CSS
                + "body{font:16px system-ui,-apple-system,sans-serif;background:var(--bg);color:var(--fg);"
                + "display:grid;place-items:center;min-height:100vh;margin:0}"
                + "main{background:var(--card);padding:2rem;border-radius:.65rem;box-shadow:var(--shadow);"
                + "border:1px solid var(--divider);width:min(25rem,calc(100% - 2.5rem))}"
                + "h1{margin:0 0 .75rem;font-size:1.4rem}p{margin:0 0 1.25rem;color:var(--body);line-height:1.45}"
                + "a.btn{display:block;padding:.7rem;background:var(--primary);color:#fff;border-radius:.4rem;"
                + "font-weight:600;text-align:center;text-decoration:none}a.btn:hover{background:var(--primary-hover)}"
                + "a.btn:focus-visible{outline:2px solid var(--focus);outline-offset:2px}"
                + "</style></head><body><main><h1>" + htmlEscape(copy[0]) + "</h1>"
                + "<p>" + body + "</p>"
                + "<a class=\"btn\" href=\"" + LOGOUT_PATH + "\">" + htmlEscape(copy[2]) + "</a>"
                + "<script src=\"" + LOGIN_JS_PATH + "\" defer></script></main></body></html>";
        byte[] bodyBytes = page.getBytes(StandardCharsets.UTF_8);
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Content-Security-Policy", LOGIN_CSP);
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setContentType("text/html; charset=UTF-8");
        response.setContentLength(bodyBytes.length);
        response.getOutputStream().write(bodyBytes);
    }

    String resolveLoginLanguage(HttpServletRequest request) {
        String fromCookie = normalizeSupportedLanguage(
                SessionLifecycleHelper.readCookie(request, SessionLifecycleHelper.LANGUAGE_COOKIE_NAME));
        if (fromCookie != null)
            return fromCookie;
        String acceptLanguage = request.getHeader("Accept-Language");
        if (acceptLanguage != null && !acceptLanguage.trim().isEmpty()) {
            try {
                List<Locale.LanguageRange> ranges = Locale.LanguageRange.parse(acceptLanguage);
                for (Locale.LanguageRange range : ranges) {
                    String candidate = normalizeSupportedLanguage(range.getRange());
                    if (candidate != null)
                        return candidate;
                }
            } catch (IllegalArgumentException ignored) {
                for (String token : acceptLanguage.split(",")) {
                    int semi = token.indexOf(';');
                    String tag = semi >= 0 ? token.substring(0, semi) : token;
                    String candidate = normalizeSupportedLanguage(tag);
                    if (candidate != null)
                        return candidate;
                }
            }
        }
        return "en";
    }

    static String normalizeSupportedLanguage(String raw) {
        if (raw == null)
            return null;
        String cleaned = raw.trim().toLowerCase(Locale.ROOT);
        if (cleaned.isEmpty() || "*".equals(cleaned))
            return null;
        int dash = cleaned.indexOf('-');
        if (dash >= 0)
            cleaned = cleaned.substring(0, dash);
        int underscore = cleaned.indexOf('_');
        if (underscore >= 0)
            cleaned = cleaned.substring(0, underscore);
        switch (cleaned) {
            case "en": return "en";
            case "es": return "es";
            case "fr": return "fr";
            case "el": return "el";
            case "zh": return "zh";
            case "hi": return "hi";
            case "ar": return "ar";
            case "bn": return "bn";
            case "pt": return "pt";
            case "ru": return "ru";
            case "ur": return "ur";
            default: return null;
        }
    }

    static boolean isRtlLanguage(String lang) {
        return "ar".equals(lang) || "ur".equals(lang);
    }

    static String directionForLanguage(String lang) {
        return isRtlLanguage(lang) ? "rtl" : "ltr";
    }

    static String htmlEscape(String value) {
        if (value == null)
            return "";
        return value
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    private static String renderLanguageLink(String code, String label, String activeLang, String encodedContinue) {
        String currentAttr = code.equals(activeLang) ? " aria-current=\"true\"" : "";
        String dirAttr = isRtlLanguage(code) ? " dir=\"rtl\"" : "";
        return "<a href=\"" + LOGIN_PATH + "?lang=" + code + "&amp;continue=" + htmlEscape(encodedContinue)
                + "\" lang=\"" + code + "\"" + dirAttr + currentAttr + ">" + htmlEscape(label) + "</a>";
    }

    static final class LoginCopy {
        final String lang;
        final String title;
        final String subtitle;
        final String error;
        final String rateLimited;
        final String username;
        final String password;
        final String showPassword;
        final String hidePassword;
        final String keepSignedIn;
        final String submit;
        final String orDivider;
        final String passkeySignIn;
        final String passkeyUnknown;
        final String passkeyFailed;
        final String passkeyBlocked;
        final String ssoSignInPrefix;
        final String oidcUnavailable;
        final String changePasswordTitle;
        final String changePasswordSubtitle;
        final String currentPasswordLabel;
        final String newPasswordLabel;
        final String confirmPasswordLabel;
        final String savePasswordButton;
        final String passwordMismatch;
        final String languageAria;

        private LoginCopy(String lang, String title, String subtitle, String error, String rateLimited,
                          String username, String password, String showPassword, String hidePassword,
                          String keepSignedIn, String submit, String orDivider,
                          String passkeySignIn, String passkeyUnknown, String passkeyFailed, String passkeyBlocked,
                          String ssoSignInPrefix, String oidcUnavailable,
                          String changePasswordTitle, String changePasswordSubtitle,
                          String currentPasswordLabel, String newPasswordLabel, String confirmPasswordLabel,
                          String savePasswordButton, String passwordMismatch, String languageAria) {
            this.lang = lang;
            this.title = title;
            this.subtitle = subtitle;
            this.error = error;
            this.rateLimited = rateLimited;
            this.username = username;
            this.password = password;
            this.showPassword = showPassword;
            this.hidePassword = hidePassword;
            this.keepSignedIn = keepSignedIn;
            this.submit = submit;
            this.orDivider = orDivider;
            this.passkeySignIn = passkeySignIn;
            this.passkeyUnknown = passkeyUnknown;
            this.passkeyFailed = passkeyFailed;
            this.passkeyBlocked = passkeyBlocked;
            this.ssoSignInPrefix = ssoSignInPrefix;
            this.oidcUnavailable = oidcUnavailable;
            this.changePasswordTitle = changePasswordTitle;
            this.changePasswordSubtitle = changePasswordSubtitle;
            this.currentPasswordLabel = currentPasswordLabel;
            this.newPasswordLabel = newPasswordLabel;
            this.confirmPasswordLabel = confirmPasswordLabel;
            this.savePasswordButton = savePasswordButton;
            this.passwordMismatch = passwordMismatch;
            this.languageAria = languageAria;
        }

        private static final LoginCopy EN = new LoginCopy(
                "en",
                "OSCAR sign in",
                "Sign in to continue.",
                "Invalid username or password.",
                "Too many failed attempts. Please wait one minute before trying again.",
                "Username",
                "Password",
                "Show",
                "Hide",
                "Keep me signed in until I log out",
                "Sign in",
                "or",
                "Sign in with a passkey",
                "This passkey is no longer registered on this OSCAR node.",
                "Passkey sign-in could not be completed. Use your password or try again.",
                "Your browser blocked Passkey access immediately. Check the address bar for a certificate warning icon (\u26a0\ufe0f / Not secure). On Android after installing OSCAR\u2019s Root CA certificate, open Settings \u2192 Apps \u2192 Chrome \u2192 Force stop, reopen OSCAR in a new tab until the warning disappears, and try again.",
                "Sign in with",
                "Organization SSO is currently unreachable. Sign in with your local OSCAR password or passkey.",
                "Update your OSCAR password",
                "Choose a new password (at least 14 characters) to finish signing in.",
                "Current password",
                "New password",
                "Confirm new password",
                "Save password & continue",
                "Passwords do not match.",
                "Language");

        private static final LoginCopy ES = new LoginCopy(
                "es",
                "Iniciar sesi\u00f3n en OSCAR",
                "Inicie sesi\u00f3n para continuar.",
                "Usuario o contrase\u00f1a no v\u00e1lidos.",
                "Demasiados intentos fallidos. Espere un minuto antes de volver a intentarlo.",
                "Usuario",
                "Contrase\u00f1a",
                "Mostrar",
                "Ocultar",
                "Mantener la sesi\u00f3n iniciada hasta cerrar sesi\u00f3n",
                "Iniciar sesi\u00f3n",
                "o",
                "Iniciar sesi\u00f3n con llave de acceso (Passkey)",
                "Esta llave de acceso ya no est\u00e1 registrada en este nodo OSCAR.",
                "No se pudo completar el acceso con llave. Use su contrase\u00f1a o int\u00e9ntelo de nuevo.",
                "El navegador bloque\u00f3 el acceso con Passkey de inmediato. Revise la barra de direcciones por un icono de advertencia (\u26a0\ufe0f). En Android tras instalar la CA Ra\u00edz de OSCAR, abra Ajustes \u2192 Aplicaciones \u2192 Chrome \u2192 Forzar detenci\u00f3n, abra OSCAR en una pesta\u00f1a nueva e int\u00e9ntelo de nuevo.",
                "Iniciar sesi\u00f3n con",
                "El inicio de sesi\u00f3n corporativo no est\u00e1 disponible. Use su contrase\u00f1a o llave local de OSCAR.",
                "Actualizar contrase\u00f1a de OSCAR",
                "Elija una contrase\u00f1a nueva (m\u00ednimo 14 caracteres) para continuar.",
                "Contrase\u00f1a actual",
                "Nueva contrase\u00f1a",
                "Confirmar nueva contrase\u00f1a",
                "Guardar contrase\u00f1a y continuar",
                "Las contrase\u00f1as no coinciden.",
                "Idioma");

        private static final LoginCopy FR = new LoginCopy(
                "fr",
                "Connexion OSCAR",
                "Connectez-vous pour continuer.",
                "Nom d\u2019utilisateur ou mot de passe incorrect.",
                "Trop de tentatives infructueuses. Veuillez patienter une minute.",
                "Utilisateur",
                "Mot de passe",
                "Afficher",
                "Masquer",
                "Rester connect\u00e9 jusqu\u2019\u00e0 la d\u00e9connexion",
                "Se connecter",
                "ou",
                "Se connecter avec une cl\u00e9 d\u2019acc\u00e8s (Passkey)",
                "Cette cl\u00e9 d\u2019acc\u00e8s n\u2019est plus enregistr\u00e9e sur ce n\u0153ud OSCAR.",
                "La connexion par cl\u00e9 d\u2019acc\u00e8s a \u00e9chou\u00e9. Utilisez votre mot de passe ou r\u00e9essayez.",
                "Votre navigateur a imm\u00e9diatement bloqu\u00e9 la cl\u00e9 Passkey. V\u00e9rifiez la barre d\u2019adresse (ic\u00f4ne \u26a0\ufe0f). Sur Android apr\u00e8s l\u2019installation de la CA Racine OSCAR, ouvrez Param\u00e8tres \u2192 Applications \u2192 Chrome \u2192 Forcer l\u2019arr\u00eat, rouvrez OSCAR dans un nouvel onglet et r\u00e9essayez.",
                "Se connecter avec",
                "Le fournisseur SSO est inaccessible. Connectez-vous avec votre mot de passe ou cl\u00e9 locale OSCAR.",
                "Mettre \u00e0 jour votre mot de passe OSCAR",
                "Choisissez un nouveau mot de passe (au moins 14 caract\u00e8res) pour continuer.",
                "Mot de passe actuel",
                "Nouveau mot de passe",
                "Confirmer le nouveau mot de passe",
                "Enregistrer et continuer",
                "Les mots de passe ne correspondent pas.",
                "Langue");

        private static final LoginCopy EL = new LoginCopy(
                "el",
                "\u03a3\u03cd\u03bd\u03b4\u03b5\u03c3\u03b7 OSCAR",
                "\u03a3\u03c5\u03bd\u03b4\u03b5\u03b8\u03b5\u03af\u03c4\u03b5 \u03b3\u03b9\u03b1 \u03c3\u03c5\u03bd\u03ad\u03c7\u03b5\u03b9\u03b1.",
                "\u039c\u03b7 \u03ad\u03b3\u03ba\u03c5\u03c1\u03bf \u03cc\u03bd\u03bf\u03bc\u03b1 \u03c7\u03c1\u03ae\u03c3\u03c4\u03b7 \u03ae \u03ba\u03c9\u03b4\u03b9\u03ba\u03cc\u03c2.",
                "\u03a0\u03ac\u03c1\u03b1 \u03c0\u03bf\u03bb\u03bb\u03ad\u03c2 \u03b1\u03c0\u03bf\u03c4\u03c5\u03c7\u03b7\u03bc\u03ad\u03bd\u03b5\u03c2 \u03c0\u03c1\u03bf\u03c3\u03c0\u03ac\u03b8\u03b5\u03b9\u03b5\u03c2. \u03a0\u03b5\u03c1\u03b9\u03bc\u03ad\u03bd\u03b5\u03c4\u03b5 \u03ad\u03bd\u03b1 \u03bb\u03b5\u03c0\u03c4\u03cc.",
                "\u038c\u03bd\u03bf\u03bc\u03b1 \u03c7\u03c1\u03ae\u03c3\u03c4\u03b7",
                "\u039a\u03c9\u03b4\u03b9\u03ba\u03cc\u03c2 \u03c0\u03c1\u03cc\u03c3\u03b2\u03b1\u03c3\u03b7\u03c2",
                "\u0395\u03bc\u03c6\u03ac\u03bd\u03b9\u03c3\u03b7",
                "\u0391\u03c0\u03cc\u03ba\u03c1\u03c5\u03c8\u03b7",
                "\u0394\u03b9\u03b1\u03c4\u03ae\u03c1\u03b7\u03c3\u03b7 \u03c3\u03cd\u03bd\u03b4\u03b5\u03c3\u03b7\u03c2 \u03ad\u03c9\u03c2 \u03c4\u03b7\u03bd \u03b1\u03c0\u03bf\u03c3\u03cd\u03bd\u03b4\u03b5\u03c3\u03b7",
                "\u03a3\u03cd\u03bd\u03b4\u03b5\u03c3\u03b7",
                "\u03ae",
                "\u03a3\u03cd\u03bd\u03b4\u03b5\u03c3\u03b7 \u03bc\u03b5 \u03ba\u03bb\u03b5\u03b9\u03b4\u03af \u03c0\u03c1\u03cc\u03c3\u03b2\u03b1\u03c3\u03b7\u03c2 (Passkey)",
                "\u0391\u03c5\u03c4\u03cc \u03c4\u03bf \u03ba\u03bb\u03b5\u03b9\u03b4\u03af \u03c0\u03c1\u03cc\u03c3\u03b2\u03b1\u03c3\u03b7\u03c2 \u03b4\u03b5\u03bd \u03b5\u03af\u03bd\u03b1\u03b9 \u03c0\u03bb\u03ad\u03bf\u03bd \u03ba\u03b1\u03c4\u03b1\u03c7\u03c9\u03c1\u03b7\u03bc\u03ad\u03bd\u03bf \u03c3\u03b5 \u03b1\u03c5\u03c4\u03cc\u03bd \u03c4\u03bf\u03bd \u03ba\u03cc\u03bc\u03b2\u03bf OSCAR.",
                "\u0397 \u03c3\u03cd\u03bd\u03b4\u03b5\u03c3\u03b7 \u03bc\u03b5 \u03ba\u03bb\u03b5\u03b9\u03b4\u03af \u03c0\u03c1\u03cc\u03c3\u03b2\u03b1\u03c3\u03b7\u03c2 \u03b1\u03c0\u03ad\u03c4\u03c5\u03c7\u03b5. \u03a7\u03c1\u03b7\u03c3\u03b9\u03bc\u03bf\u03c0\u03bf\u03b9\u03ae\u03c3\u03c4\u03b5 \u03c4\u03bf\u03bd \u03ba\u03c9\u03b4\u03b9\u03ba\u03cc \u03c3\u03b1\u03c2.",
                "\u039f browser \u03b1\u03c0\u03ad\u03ba\u03bb\u03b5\u03b9\u03c3\u03b5 \u03b1\u03bc\u03ad\u03c3\u03c9\u03c2 \u03c4\u03bf Passkey. \u0395\u03bb\u03ad\u03b3\u03be\u03c4\u03b5 \u03b3\u03b9\u03b1 \u03b5\u03b9\u03ba\u03bf\u03bd\u03af\u03b4\u03b9\u03bf \u03c0\u03c1\u03bf\u03b5\u03b9\u03b4\u03bf\u03c0\u03bf\u03af\u03b7\u03c3\u03b7\u03c2 (\u26a0\ufe0f). \u03a3\u03b5 Android \u03bc\u03b5\u03c4\u03ac \u03c4\u03b7\u03bd \u03b5\u03b3\u03ba\u03b1\u03c4\u03ac\u03c3\u03c4\u03b1\u03c3\u03b7 Root CA, \u03b1\u03bd\u03bf\u03af\u03be\u03c4\u03b5 \u03a1\u03c5\u03b8\u03bc\u03af\u03c3\u03b5\u03b9\u03c2 \u2192 \u0395\u03c6\u03b1\u03c1\u03bc\u03bf\u03b3\u03ad\u03c2 \u2192 Chrome \u2192 \u0391\u03bd\u03b1\u03b3\u03ba\u03b1\u03c3\u03c4\u03b9\u03ba\u03ae \u03b4\u03b9\u03b1\u03ba\u03bf\u03c0\u03ae, \u03b1\u03bd\u03bf\u03af\u03be\u03c4\u03b5 \u03be\u03b1\u03bd\u03ac \u03c3\u03b5 \u03bd\u03ad\u03b1 \u03ba\u03b1\u03c1\u03c4\u03ad\u03bb\u03b1 \u03ba\u03b1\u03b9 \u03b4\u03bf\u03ba\u03b9\u03bc\u03ac\u03c3\u03c4\u03b5 \u03be\u03b1\u03bd\u03ac.",
                "\u03a3\u03cd\u03bd\u03b4\u03b5\u03c3\u03b7 \u03bc\u03b5",
                "\u0397 \u03c5\u03c0\u03b7\u03c1\u03b5\u03c3\u03af\u03b1 SSO \u03b4\u03b5\u03bd \u03b5\u03af\u03bd\u03b1\u03b9 \u03b4\u03b9\u03b1\u03b8\u03ad\u03c3\u03b9\u03bc\u03b7. \u03a3\u03c5\u03bd\u03b4\u03b5\u03b8\u03b5\u03af\u03c4\u03b5 \u03bc\u03b5 \u03c4\u03bf\u03c0\u03b9\u03ba\u03cc \u03ba\u03c9\u03b4\u03b9\u03ba\u03cc \u03ae Passkey.",
                "\u0395\u03bd\u03b7\u03bc\u03ad\u03c1\u03c9\u03c3\u03b7 \u03ba\u03c9\u03b4\u03b9\u03ba\u03bf\u03cd OSCAR",
                "\u0395\u03c0\u03b9\u03bb\u03ad\u03be\u03c4\u03b5 \u03bd\u03ad\u03bf \u03ba\u03c9\u03b4\u03b9\u03ba\u03cc (\u03c4\u03bf\u03c5\u03bb\u03ac\u03c7\u03b9\u03c3\u03c4\u03bf\u03bd 14 \u03c7\u03b1\u03c1\u03b1\u03ba\u03c4\u03ae\u03c1\u03b5\u03c2) \u03b3\u03b9\u03b1 \u03c3\u03c5\u03bd\u03ad\u03c7\u03b5\u03b9\u03b1.",
                "\u03a4\u03c1\u03ad\u03c7\u03c9\u03bd \u03ba\u03c9\u03b4\u03b9\u03ba\u03cc\u03c2",
                "\u039d\u03ad\u03bf\u03c2 \u03ba\u03c9\u03b4\u03b9\u03ba\u03cc\u03c2",
                "\u0395\u03c0\u03b9\u03b2\u03b5\u03b2\u03b1\u03af\u03c9\u03c3\u03b7 \u03bd\u03ad\u03bf\u03c5 \u03ba\u03c9\u03b4\u03b9\u03ba\u03bf\u03cd",
                "\u0391\u03c0\u03bf\u03b8\u03ae\u03ba\u03b5\u03c5\u03c3\u03b7 \u03ba\u03b1\u03b9 \u03c3\u03c5\u03bd\u03ad\u03c7\u03b5\u03b9\u03b1",
                "\u039f\u03b9 \u03ba\u03c9\u03b4\u03b9\u03ba\u03bf\u03af \u03b4\u03b5\u03bd \u03c4\u03b1\u03b9\u03c1\u03b9\u03ac\u03b6\u03bf\u03c5\u03bd.",
                "\u0393\u03bb\u03ce\u03c3\u03c3\u03b1");

        private static final LoginCopy ZH = new LoginCopy(
                "zh",
                "\u767b\u5f55 OSCAR",
                "\u8bf7\u767b\u5f55\u4ee5\u7ee7\u7eed\u3002",
                "\u7528\u6237\u540d\u6216\u5bc6\u7801\u65e0\u6548\u3002",
                "\u5931\u8d25\u5c1d\u8bd5\u6b21\u6570\u8fc7\u591a\u3002\u8bf7\u7b49\u5f85\u4e00\u5206\u949f\u540e\u518d\u8bd5\u3002",
                "\u7528\u6237\u540d",
                "\u5bc6\u7801",
                "\u663e\u793a",
                "\u9690\u85cf",
                "\u4fdd\u6301\u767b\u5f55\u72b6\u6001\u76f4\u5230\u6211\u6ce8\u9500",
                "\u767b\u5f55",
                "\u6216",
                "\u4f7f\u7528\u901a\u884c\u5bc6\u94a5\uff08Passkey\uff09\u767b\u5f55",
                "\u6b64\u901a\u884c\u5bc6\u94a5\u672a\u5728\u6b64 OSCAR \u8282\u70b9\u4e0a\u6ce8\u518c\u6216\u5df2\u88ab\u79fb\u9664\u3002",
                "\u65e0\u6cd5\u5b8c\u6210\u901a\u884c\u5bc6\u94a5\u767b\u5f55\u3002\u8bf7\u4f7f\u7528\u5bc6\u7801\u767b\u5f55\u6216\u91cd\u8bd5\u3002",
                "\u6d4f\u89c8\u5668\u7acb\u5373\u963b\u6b62\u4e86\u901a\u884c\u5bc6\u94a5\u8bbf\u95ee\u3002\u8bf7\u68c0\u67e5\u5730\u5740\u680f\u4e2d\u662f\u5426\u6709\u8bc1\u4e66\u8b66\u544a\u56fe\u6807\uff08\u26a0\ufe0f / \u4e0d\u5b89\u5168\uff09\u3002\u5728 Android \u4e0a\u5b89\u88c5 OSCAR \u6839 CA \u8bc1\u4e66\u540e\uff0c\u8bf7\u6253\u5f00\u8bbe\u7f6e \u2192 \u5e94\u7528 \u2192 Chrome \u2192 \u5f3a\u884c\u505c\u6b62\uff0c\u7136\u540e\u5728\u65b0\u6807\u7b7e\u9875\u4e2d\u91cd\u65b0\u6253\u5f00 OSCAR \u76f4\u81f3\u8b66\u544a\u6d88\u5931\u518d\u91cd\u8bd5\u3002",
                "\u4f7f\u7528\u4ee5\u4e0b\u65b9\u5f0f\u767b\u5f55\uff1a",
                "\u7ec4\u7ec7\u5355\u70b9\u767b\u5f55\uff08SSO\uff09\u5f53\u524d\u65e0\u6cd5\u8fde\u63a5\u3002\u8bf7\u4f7f\u7528\u672c\u5730 OSCAR \u5bc6\u7801\u6216\u901a\u884c\u5bc6\u94a5\u767b\u5f55\u3002",
                "\u66f4\u65b0\u60a8\u7684 OSCAR \u5bc6\u7801",
                "\u8bf7\u9009\u62e9\u65b0\u5bc6\u7801\uff08\u81f3\u5c11 14 \u4e2a\u5b57\u7b26\uff09\u4ee5\u5b8c\u6210\u767b\u5f55\u3002",
                "\u5f53\u524d\u5bc6\u7801",
                "\u65b0\u5bc6\u7801",
                "\u786e\u8ba4\u65b0\u5bc6\u7801",
                "\u4fdd\u5b58\u5bc6\u7801\u5e76\u7ee7\u7eed",
                "\u4e24\u6b21\u8f93\u5165\u7684\u5bc6\u7801\u4e0d\u5339\u914d\u3002",
                "\u8bed\u8a00");

        private static final LoginCopy HI = new LoginCopy(
                "hi",
                "OSCAR \u0938\u093e\u0907\u0928 \u0907\u0928",
                "\u091c\u093e\u0930\u0940 \u0930\u0916\u0928\u0947 \u0915\u0947 \u0932\u093f\u090f \u0938\u093e\u0907\u0928 \u0907\u0928 \u0915\u0930\u0947\u0902\u0964",
                "\u0905\u092e\u093e\u0928\u094d\u092f \u0909\u092a\u092f\u094b\u0917\u0915\u0930\u094d\u0924\u093e \u0928\u093e\u092e \u092f\u093e \u092a\u093e\u0938\u0935\u0930\u094d\u0921\u0964",
                "\u092c\u0939\u0941\u0924 \u0905\u0927\u093f\u0915 \u0935\u093f\u092b\u0932 \u092a\u094d\u0930\u092f\u093e\u0938\u0964 \u0915\u0943\u092a\u092f\u093e \u092b\u093f\u0930 \u0938\u0947 \u092a\u094d\u0930\u092f\u093e\u0938 \u0915\u0930\u0928\u0947 \u0938\u0947 \u092a\u0939\u0932\u0947 \u090f\u0915 \u092e\u093f\u0928\u091f \u092a\u094d\u0930\u0924\u0940\u0915\u094d\u0937\u093e \u0915\u0930\u0947\u0902\u0964",
                "\u0909\u092a\u092f\u094b\u0917\u0915\u0930\u094d\u0924\u093e \u0928\u093e\u092e",
                "\u092a\u093e\u0938\u0935\u0930\u094d\u0921",
                "\u0926\u093f\u0916\u093e\u090f\u0901",
                "\u091b\u093f\u092a\u093e\u090f\u0901",
                "\u0932\u0949\u0917 \u0906\u0909\u091f \u0915\u0930\u0928\u0947 \u0924\u0915 \u092e\u0941\u091d\u0947 \u0938\u093e\u0907\u0928 \u0907\u0928 \u0930\u0916\u0947\u0902",
                "\u0938\u093e\u0907\u0928 \u0907\u0928 \u0915\u0930\u0947\u0902",
                "\u092f\u093e",
                "Passkey \u0938\u0947 \u0938\u093e\u0907\u0928 \u0907\u0928 \u0915\u0930\u0947\u0902",
                "\u092f\u0939 Passkey \u0905\u092c \u0907\u0938 OSCAR \u0928\u094b\u0921 \u092a\u0930 \u092a\u0902\u091c\u0940\u0915\u0943\u0924 \u0928\u0939\u0940\u0902 \u0939\u0948\u0964",
                "Passkey \u0938\u093e\u0907\u0928 \u0907\u0928 \u092a\u0942\u0930\u093e \u0928\u0939\u0940\u0902 \u0939\u094b \u0938\u0915\u093e\u0964 \u0905\u092a\u0928\u0947 \u092a\u093e\u0938\u0935\u0930\u094d\u0921 \u0915\u093e \u0909\u092a\u092f\u094b\u0917 \u0915\u0930\u0947\u0902 \u092f\u093e \u092a\u0941\u0928\u0903 \u092a\u094d\u0930\u092f\u093e\u0938 \u0915\u0930\u0947\u0902\u0964",
                "\u0906\u092a\u0915\u0947 \u092c\u094d\u0930\u093e\u0909\u091c\u093c\u0930 \u0928\u0947 Passkey \u090f\u0915\u094d\u0938\u0947\u0938 \u0924\u0941\u0930\u0902\u0924 \u092c\u094d\u0932\u0949\u0915 \u0915\u0930 \u0926\u093f\u092f\u093e\u0964 \u090f\u0921\u094d\u0930\u0947\u0938 \u092c\u093e\u0930 \u092e\u0947\u0902 \u092a\u094d\u0930\u092e\u093e\u0923\u092a\u0924\u094d\u0930 \u091a\u0947\u0924\u093e\u0935\u0928\u0940 \u0906\u0907\u0915\u0928 (\u26a0\ufe0f / \u0905\u0938\u0941\u0930\u0915\u094d\u0937\u093f\u0924) \u091c\u093e\u0902\u091a\u0947\u0902\u0964 Android \u092a\u0930 OSCAR \u0915\u093e Root CA \u092a\u094d\u0930\u092e\u093e\u0923\u092a\u0924\u094d\u0930 \u0907\u0902\u0938\u094d\u091f\u0949\u0932 \u0915\u0930\u0928\u0947 \u0915\u0947 \u092c\u093e\u0926, Settings \u2192 Apps \u2192 Chrome \u2192 Force stop \u0916\u094b\u0932\u0947\u0902, \u091a\u0947\u0924\u093e\u0935\u0928\u0940 \u0939\u091f\u0928\u0947 \u0924\u0915 \u0928\u090f \u091f\u0948\u092c \u092e\u0947\u0902 OSCAR \u092b\u093f\u0930 \u0938\u0947 \u0916\u094b\u0932\u0947\u0902 \u0914\u0930 \u092a\u0941\u0928\u0903 \u092a\u094d\u0930\u092f\u093e\u0938 \u0915\u0930\u0947\u0902\u0964",
                "\u0907\u0938\u0915\u0947 \u0938\u093e\u0925 \u0938\u093e\u0907\u0928 \u0907\u0928 \u0915\u0930\u0947\u0902",
                "\u0938\u0902\u0917\u0920\u0928 SSO \u0935\u0930\u094d\u0924\u092e\u093e\u0928 \u092e\u0947\u0902 \u0905\u0928\u0941\u092a\u0932\u092c\u094d\u0927 \u0939\u0948\u0964 \u0905\u092a\u0928\u0947 \u0938\u094d\u0925\u093e\u0928\u0940\u092f OSCAR \u092a\u093e\u0938\u0935\u0930\u094d\u0921 \u092f\u093e Passkey \u0938\u0947 \u0938\u093e\u0907\u0928 \u0907\u0928 \u0915\u0930\u0947\u0902\u0964",
                "\u0905\u092a\u0928\u093e OSCAR \u092a\u093e\u0938\u0935\u0930\u094d\u0921 \u0905\u092a\u0921\u0947\u091f \u0915\u0930\u0947\u0902",
                "\u0938\u093e\u0907\u0928 \u0907\u0928 \u092a\u0942\u0930\u093e \u0915\u0930\u0928\u0947 \u0915\u0947 \u0932\u093f\u090f \u090f\u0915 \u0928\u092f\u093e \u092a\u093e\u0938\u0935\u0930\u094d\u0921 (\u0915\u092e \u0938\u0947 \u0915\u092e 14 \u0935\u0930\u094d\u0923) \u091a\u0941\u0928\u0947\u0902\u0964",
                "\u0935\u0930\u094d\u0924\u092e\u093e\u0928 \u092a\u093e\u0938\u0935\u0930\u094d\u0921",
                "\u0928\u092f\u093e \u092a\u093e\u0938\u0935\u0930\u094d\u0921",
                "\u0928\u090f \u092a\u093e\u0938\u0935\u0930\u094d\u0921 \u0915\u0940 \u092a\u0941\u0937\u094d\u091f\u093f \u0915\u0930\u0947\u0902",
                "\u092a\u093e\u0938\u0935\u0930\u094d\u0921 \u0938\u0939\u0947\u091c\u0947\u0902 \u0914\u0930 \u091c\u093e\u0930\u0940 \u0930\u0916\u0947\u0902",
                "\u092a\u093e\u0938\u0935\u0930\u094d\u0921 \u092e\u0947\u0932 \u0928\u0939\u0940\u0902 \u0916\u093e\u0924\u0947\u0964",
                "\u092d\u093e\u0937\u093e");

        private static final LoginCopy AR = new LoginCopy(
                "ar",
                "\u062a\u0633\u062c\u064a\u0644 \u0627\u0644\u062f\u062e\u0648\u0644 \u0625\u0644\u0649 OSCAR",
                "\u0633\u062c\u0651\u0644 \u0627\u0644\u062f\u062e\u0648\u0644 \u0644\u0644\u0645\u062a\u0627\u0628\u0639\u0629.",
                "\u0627\u0633\u0645 \u0627\u0644\u0645\u0633\u062a\u062e\u062f\u0645 \u0623\u0648 \u0643\u0644\u0645\u0629 \u0627\u0644\u0645\u0631\u0648\u0631 \u063a\u064a\u0631 \u0635\u0627\u0644\u062d\u0629.",
                "\u0645\u062d\u0627\u0648\u0644\u0627\u062a \u0641\u0627\u0634\u0644\u0629 \u0643\u062b\u064a\u0631\u0629 \u062c\u062f\u064b\u0627. \u064a\u0631\u062c\u0649 \u0627\u0644\u0627\u0646\u062a\u0638\u0627\u0631 \u062f\u0642\u064a\u0642\u0629 \u0648\u0627\u062d\u062f\u0629 \u0642\u0628\u0644 \u0627\u0644\u0645\u062d\u0627\u0648\u0644\u0629 \u0645\u0631\u0629 \u0623\u062e\u0631\u0649.",
                "\u0627\u0633\u0645 \u0627\u0644\u0645\u0633\u062a\u062e\u062f\u0645",
                "\u0643\u0644\u0645\u0629 \u0627\u0644\u0645\u0631\u0648\u0631",
                "\u0625\u0638\u0647\u0627\u0631",
                "\u0625\u062e\u0641\u0627\u0621",
                "\u0625\u0628\u0642\u0627\u0626\u064a \u0645\u0633\u062c\u0651\u0644 \u0627\u0644\u062f\u062e\u0648\u0644 \u062d\u062a\u0649 \u0623\u0642\u0648\u0645 \u0628\u062a\u0633\u062c\u064a\u0644 \u0627\u0644\u062e\u0631\u0648\u062c",
                "\u062a\u0633\u062c\u064a\u0644 \u0627\u0644\u062f\u062e\u0648\u0644",
                "\u0623\u0648",
                "\u062a\u0633\u062c\u064a\u0644 \u0627\u0644\u062f\u062e\u0648\u0644 \u0628\u0627\u0633\u062a\u062e\u062f\u0627\u0645 \u0645\u0641\u062a\u0627\u062d \u0627\u0644\u0645\u0631\u0648\u0631 (Passkey)",
                "\u0645\u0641\u062a\u0627\u062d \u0627\u0644\u0645\u0631\u0648\u0631 \u0647\u0630\u0627 \u0644\u0645 \u064a\u0639\u062f \u0645\u0633\u062c\u0651\u0644\u064b\u0627 \u0639\u0644\u0649 \u0639\u0642\u062f\u0629 OSCAR \u0647\u0630\u0647.",
                "\u062a\u0639\u0630\u0651\u0631 \u0625\u0643\u0645\u0627\u0644 \u062a\u0633\u062c\u064a\u0644 \u0627\u0644\u062f\u062e\u0648\u0644 \u0628\u0645\u0641\u062a\u0627\u062d \u0627\u0644\u0645\u0631\u0648\u0631. \u0627\u0633\u062a\u062e\u062f\u0645 \u0643\u0644\u0645\u0629 \u0627\u0644\u0645\u0631\u0648\u0631 \u0623\u0648 \u062d\u0627\u0648\u0644 \u0645\u0631\u0629 \u0623\u062e\u0631\u0649.",
                "\u0642\u0627\u0645 \u0627\u0644\u0645\u062a\u0635\u0641\u062d \u0628\u062d\u0638\u0631 \u0627\u0644\u0648\u0635\u0648\u0644 \u0625\u0644\u0649 \u0645\u0641\u062a\u0627\u062d \u0627\u0644\u0645\u0631\u0648\u0631 \u0641\u0648\u0631\u064b\u0627. \u062a\u062d\u0642\u0651\u0642 \u0645\u0646 \u0634\u0631\u064a\u0637 \u0627\u0644\u0639\u0646\u0648\u0627\u0646 \u0628\u062d\u062b\u064b\u0627 \u0639\u0646 \u0623\u064a\u0642\u0648\u0646\u0629 \u062a\u062d\u0630\u064a\u0631 \u0627\u0644\u0634\u0647\u0627\u062f\u0629 (\u26a0\ufe0f / \u063a\u064a\u0631 \u0622\u0645\u0646). \u0639\u0644\u0649 Android \u0628\u0639\u062f \u062a\u062b\u0628\u064a\u062a \u0634\u0647\u0627\u062f\u0629 Root CA \u0644\u0646\u0638\u0627\u0645 OSCAR\u060c \u0627\u0641\u062a\u062d \u0627\u0644\u0625\u0639\u062f\u0627\u062f\u0627\u062a \u2192 \u0627\u0644\u062a\u0637\u0628\u064a\u0642\u0627\u062a \u2192 Chrome \u2192 \u0641\u0631\u0636 \u0627\u0644\u0625\u064a\u0642\u0627\u0641\u060c \u062b\u0645 \u0623\u0639\u062f \u0641\u062a\u062d OSCAR \u0641\u064a \u0639\u0644\u0627\u0645\u0629 \u062a\u0628\u0648\u064a\u0628 \u062c\u062f\u064a\u062f\u0629 \u062d\u062a\u0649 \u064a\u062e\u062a\u0641\u064a \u0627\u0644\u062a\u062d\u0630\u064a\u0631 \u0648\u062d\u0627\u0648\u0644 \u0645\u0631\u0629 \u0623\u062e\u0631\u0649.",
                "\u062a\u0633\u062c\u064a\u0644 \u0627\u0644\u062f\u062e\u0648\u0644 \u0628\u0627\u0633\u062a\u062e\u062f\u0627\u0645",
                "\u062e\u062f\u0645\u0629 \u0627\u0644\u062f\u062e\u0648\u0644 \u0627\u0644\u0645\u0648\u062d\u0651\u062f (SSO) \u0644\u0644\u0645\u0624\u0633\u0633\u0629 \u063a\u064a\u0631 \u0645\u062a\u0627\u062d\u0629 \u062d\u0627\u0644\u064a\u064b\u0627. \u0633\u062c\u0651\u0644 \u0627\u0644\u062f\u062e\u0648\u0644 \u0628\u0643\u0644\u0645\u0629 \u0645\u0631\u0648\u0631 OSCAR \u0627\u0644\u0645\u062d\u0644\u064a\u0629 \u0623\u0648 \u0645\u0641\u062a\u0627\u062d \u0627\u0644\u0645\u0631\u0648\u0631.",
                "\u062a\u062d\u062f\u064a\u062b \u0643\u0644\u0645\u0629 \u0645\u0631\u0648\u0631 OSCAR",
                "\u0627\u062e\u062a\u0631 \u0643\u0644\u0645\u0629 \u0645\u0631\u0648\u0631 \u062c\u062f\u064a\u062f\u0629 (14 \u062d\u0631\u0641\u064b\u0627 \u0639\u0644\u0649 \u0627\u0644\u0623\u0642\u0644) \u0644\u0625\u0643\u0645\u0627\u0644 \u062a\u0633\u062c\u064a\u0644 \u0627\u0644\u062f\u062e\u0648\u0644.",
                "\u0643\u0644\u0645\u0629 \u0627\u0644\u0645\u0631\u0648\u0631 \u0627\u0644\u062d\u0627\u0644\u064a\u0629",
                "\u0643\u0644\u0645\u0629 \u0627\u0644\u0645\u0631\u0648\u0631 \u0627\u0644\u062c\u062f\u064a\u062f\u0629",
                "\u062a\u0623\u0643\u064a\u062f \u0643\u0644\u0645\u0629 \u0627\u0644\u0645\u0631\u0648\u0631 \u0627\u0644\u062c\u062f\u064a\u062f\u0629",
                "\u062d\u0641\u0638 \u0643\u0644\u0645\u0629 \u0627\u0644\u0645\u0631\u0648\u0631 \u0648\u0627\u0644\u0645\u062a\u0627\u0628\u0639\u0629",
                "\u0643\u0644\u0645\u062a\u0627 \u0627\u0644\u0645\u0631\u0648\u0631 \u063a\u064a\u0631 \u0645\u062a\u0637\u0627\u0628\u0642\u062a\u064a\u0646.",
                "\u0627\u0644\u0644\u063a\u0629");

        private static final LoginCopy BN = new LoginCopy(
                "bn",
                "OSCAR \u09b8\u09be\u0987\u09a8 \u0987\u09a8",
                "\u099a\u09be\u09b2\u09bf\u09af\u09bc\u09c7 \u09af\u09c7\u09a4\u09c7 \u09b8\u09be\u0987\u09a8 \u0987\u09a8 \u0995\u09b0\u09c1\u09a8\u0964",
                "\u0985\u09ac\u09c8\u09a7 \u09ac\u09cd\u09af\u09ac\u09b9\u09be\u09b0\u0995\u09be\u09b0\u09c0\u09b0 \u09a8\u09be\u09ae \u09ac\u09be \u09aa\u09be\u09b8\u0993\u09af\u09bc\u09be\u09b0\u09cd\u09a1\u0964",
                "\u0985\u09a4\u09bf\u09b0\u09bf\u0995\u09cd\u09a4 \u09ac\u09cd\u09af\u09b0\u09cd\u09a5 \u099a\u09c7\u09b7\u09cd\u099f\u09be \u09b9\u09af\u09bc\u09c7\u099b\u09c7\u0964 \u0985\u09a8\u09c1\u0997\u09cd\u09b0\u09b9 \u0995\u09b0\u09c7 \u0986\u09ac\u09be\u09b0 \u099a\u09c7\u09b7\u09cd\u099f\u09be \u0995\u09b0\u09be\u09b0 \u0986\u0997\u09c7 \u098f\u0995 \u09ae\u09bf\u09a8\u09bf\u099f \u0985\u09aa\u09c7\u0995\u09cd\u09b7\u09be \u0995\u09b0\u09c1\u09a8\u0964",
                "\u09ac\u09cd\u09af\u09ac\u09b9\u09be\u09b0\u0995\u09be\u09b0\u09c0\u09b0 \u09a8\u09be\u09ae",
                "\u09aa\u09be\u09b8\u0993\u09af\u09bc\u09be\u09b0\u09cd\u09a1",
                "\u09a6\u09c7\u0996\u09be\u09a8",
                "\u09b2\u09c1\u0995\u09be\u09a8",
                "\u09b2\u0997 \u0986\u0989\u099f \u09a8\u09be \u0995\u09b0\u09be \u09aa\u09b0\u09cd\u09af\u09a8\u09cd\u09a4 \u0986\u09ae\u09be\u0995\u09c7 \u09b8\u09be\u0987\u09a8 \u0987\u09a8 \u09b0\u09be\u0996\u09c1\u09a8",
                "\u09b8\u09be\u0987\u09a8 \u0987\u09a8",
                "\u0985\u09a5\u09ac\u09be",
                "Passkey \u09a6\u09bf\u09af\u09bc\u09c7 \u09b8\u09be\u0987\u09a8 \u0987\u09a8 \u0995\u09b0\u09c1\u09a8",
                "\u098f\u0987 Passkey \u099f\u09bf \u0986\u09b0 \u098f\u0987 OSCAR \u09a8\u09cb\u09a1\u09c7 \u09a8\u09bf\u09ac\u09a8\u09cd\u09a7\u09bf\u09a4 \u09a8\u09c7\u0987\u0964",
                "Passkey \u09b8\u09be\u0987\u09a8 \u0987\u09a8 \u09b8\u09ae\u09cd\u09aa\u09a8\u09cd\u09a8 \u0995\u09b0\u09be \u09af\u09be\u09af\u09bc\u09a8\u09bf\u0964 \u0986\u09aa\u09a8\u09be\u09b0 \u09aa\u09be\u09b8\u0993\u09af\u09bc\u09be\u09b0\u09cd\u09a1 \u09ac\u09cd\u09af\u09ac\u09b9\u09be\u09b0 \u0995\u09b0\u09c1\u09a8 \u09ac\u09be \u0986\u09ac\u09be\u09b0 \u099a\u09c7\u09b7\u09cd\u099f\u09be \u0995\u09b0\u09c1\u09a8\u0964",
                "\u0986\u09aa\u09a8\u09be\u09b0 \u09ac\u09cd\u09b0\u09be\u0989\u099c\u09be\u09b0 \u09a4\u09be\u09ce\u0995\u09cd\u09b7\u09a3\u09bf\u0995\u09ad\u09be\u09ac\u09c7 Passkey \u0985\u09cd\u09af\u09be\u0995\u09cd\u09b8\u09c7\u09b8 \u09ac\u09cd\u09b2\u0995 \u0995\u09b0\u09c7\u099b\u09c7\u0964 \u0985\u09cd\u09af\u09be\u09a1\u09cd\u09b0\u09c7\u09b8 \u09ac\u09be\u09b0\u09c7 \u09b8\u09be\u09b0\u09cd\u099f\u09bf\u09ab\u09bf\u0995\u09c7\u099f \u09b8\u09a4\u09b0\u09cd\u0995\u09a4\u09be \u0986\u0987\u0995\u09a8 (\u26a0\ufe0f / \u09a8\u09bf\u09b0\u09be\u09aa\u09a6 \u09a8\u09af\u09bc) \u09aa\u09b0\u09c0\u0995\u09cd\u09b7\u09be \u0995\u09b0\u09c1\u09a8\u0964 Android-\u098f OSCAR-\u098f\u09b0 Root CA \u09b8\u09be\u09b0\u09cd\u099f\u09bf\u09ab\u09bf\u0995\u09c7\u099f \u0987\u09a8\u09b8\u09cd\u099f\u09b2 \u0995\u09b0\u09be\u09b0 \u09aa\u09b0\u09c7 Settings \u2192 Apps \u2192 Chrome \u2192 Force stop \u0996\u09c1\u09b2\u09c1\u09a8, \u09b8\u09a4\u09b0\u09cd\u0995\u09a4\u09be \u09a6\u09c2\u09b0 \u09a8\u09be \u09b9\u0993\u09af\u09bc\u09be \u09aa\u09b0\u09cd\u09af\u09a8\u09cd\u09a4 \u09a8\u09a4\u09c1\u09a8 \u099f\u09cd\u09af\u09be\u09ac\u09c7 OSCAR \u09aa\u09c1\u09a8\u09b0\u09be\u09af\u09bc \u0996\u09c1\u09b2\u09c1\u09a8 \u098f\u09ac\u0982 \u0986\u09ac\u09be\u09b0 \u099a\u09c7\u09b7\u09cd\u099f\u09be \u0995\u09b0\u09c1\u09a8\u0964",
                "\u098f\u09b0 \u09ae\u09be\u09a7\u09cd\u09af\u09ae\u09c7 \u09b8\u09be\u0987\u09a8 \u0987\u09a8 \u0995\u09b0\u09c1\u09a8",
                "\u09aa\u09cd\u09b0\u09a4\u09bf\u09b7\u09cd\u09a0\u09be\u09a8\u09c7\u09b0 SSO \u09ac\u09b0\u09cd\u09a4\u09ae\u09be\u09a8\u09c7 \u0985\u09aa\u09cd\u09b0\u09be\u09aa\u09cd\u09af\u0964 \u0986\u09aa\u09a8\u09be\u09b0 \u09b8\u09cd\u09a5\u09be\u09a8\u09c0\u09af\u09bc OSCAR \u09aa\u09be\u09b8\u0993\u09af\u09bc\u09be\u09b0\u09cd\u09a1 \u09ac\u09be Passkey \u09a6\u09bf\u09af\u09bc\u09c7 \u09b8\u09be\u0987\u09a8 \u0987\u09a8 \u0995\u09b0\u09c1\u09a8\u0964",
                "\u0986\u09aa\u09a8\u09be\u09b0 OSCAR \u09aa\u09be\u09b8\u0993\u09af\u09bc\u09be\u09b0\u09cd\u09a1 \u0986\u09aa\u09a1\u09c7\u099f \u0995\u09b0\u09c1\u09a8",
                "\u09b8\u09be\u0987\u09a8 \u0987\u09a8 \u09b8\u09ae\u09cd\u09aa\u09c2\u09b0\u09cd\u09a3 \u0995\u09b0\u09a4\u09c7 \u098f\u0995\u099f\u09bf \u09a8\u09a4\u09c1\u09a8 \u09aa\u09be\u09b8\u0993\u09af\u09bc\u09be\u09b0\u09cd\u09a1 (\u0985\u09a8\u09cd\u09a4\u09a4 \u09e7\u09ea \u0985\u0995\u09cd\u09b7\u09b0\u09c7\u09b0) \u09ac\u09c7\u099b\u09c7 \u09a8\u09bf\u09a8\u0964",
                "\u09ac\u09b0\u09cd\u09a4\u09ae\u09be\u09a8 \u09aa\u09be\u09b8\u0993\u09af\u09bc\u09be\u09b0\u09cd\u09a1",
                "\u09a8\u09a4\u09c1\u09a8 \u09aa\u09be\u09b8\u0993\u09af\u09bc\u09be\u09b0\u09cd\u09a1",
                "\u09a8\u09a4\u09c1\u09a8 \u09aa\u09be\u09b8\u0993\u09af\u09bc\u09be\u09b0\u09cd\u09a1 \u09a8\u09bf\u09b6\u09cd\u099a\u09bf\u09a4 \u0995\u09b0\u09c1\u09a8",
                "\u09aa\u09be\u09b8\u0993\u09af\u09bc\u09be\u09b0\u09cd\u09a1 \u09b8\u0982\u09b0\u0995\u09cd\u09b7\u09a3 \u0993 \u099a\u09be\u09b2\u09bf\u09af\u09bc\u09c7 \u09af\u09be\u09a8",
                "\u09aa\u09be\u09b8\u0993\u09af\u09bc\u09be\u09b0\u09cd\u09a1 \u09a6\u09c1\u099f\u09bf \u09ae\u09c7\u09b2\u09c7\u09a8\u09bf\u0964",
                "\u09ad\u09be\u09b7\u09be");

        private static final LoginCopy PT = new LoginCopy(
                "pt",
                "Entrar no OSCAR",
                "Entre para continuar.",
                "Nome de usu\u00e1rio ou senha inv\u00e1lidos.",
                "Muitas tentativas malsucedidas. Aguarde um minuto antes de tentar novamente.",
                "Usu\u00e1rio",
                "Senha",
                "Mostrar",
                "Ocultar",
                "Manter-me conectado at\u00e9 sair",
                "Entrar",
                "ou",
                "Entrar com chave de acesso (Passkey)",
                "Esta chave de acesso n\u00e3o est\u00e1 mais registrada neste n\u00f3 OSCAR.",
                "N\u00e3o foi poss\u00edvel concluir o acesso com Passkey. Use sua senha ou tente novamente.",
                "Seu navegador bloqueou imediatamente o acesso por Passkey. Verifique a barra de endere\u00e7os quanto a um \u00edcone de aviso de certificado (\u26a0\ufe0f / N\u00e3o seguro). No Android, ap\u00f3s instalar o certificado CA Raiz do OSCAR, abra Configura\u00e7\u00f5es \u2192 Apps \u2192 Chrome \u2192 For\u00e7ar parada, reabra o OSCAR em uma nova guia at\u00e9 o aviso desaparecer e tente novamente.",
                "Entrar com",
                "O SSO da organiza\u00e7\u00e3o est\u00e1 indispon\u00edvel no momento. Entre com sua senha local do OSCAR ou Passkey.",
                "Atualizar sua senha do OSCAR",
                "Escolha uma nova senha (pelo menos 14 caracteres) para concluir o acesso.",
                "Senha atual",
                "Nova senha",
                "Confirmar nova senha",
                "Salvar senha e continuar",
                "As senhas n\u00e3o coincidem.",
                "Idioma");

        private static final LoginCopy RU = new LoginCopy(
                "ru",
                "\u0412\u0445\u043e\u0434 \u0432 OSCAR",
                "\u0412\u043e\u0439\u0434\u0438\u0442\u0435, \u0447\u0442\u043e\u0431\u044b \u043f\u0440\u043e\u0434\u043e\u043b\u0436\u0438\u0442\u044c.",
                "\u041d\u0435\u0432\u0435\u0440\u043d\u043e\u0435 \u0438\u043c\u044f \u043f\u043e\u043b\u044c\u0437\u043e\u0432\u0430\u0442\u0435\u043b\u044f \u0438\u043b\u0438 \u043f\u0430\u0440\u043e\u043b\u044c.",
                "\u0421\u043b\u0438\u0448\u043a\u043e\u043c \u043c\u043d\u043e\u0433\u043e \u043d\u0435\u0443\u0434\u0430\u0447\u043d\u044b\u0445 \u043f\u043e\u043f\u044b\u0442\u043e\u043a. \u041f\u043e\u0434\u043e\u0436\u0434\u0438\u0442\u0435 \u043e\u0434\u043d\u0443 \u043c\u0438\u043d\u0443\u0442\u0443 \u043f\u0435\u0440\u0435\u0434 \u043f\u043e\u0432\u0442\u043e\u0440\u043d\u043e\u0439 \u043f\u043e\u043f\u044b\u0442\u043a\u043e\u0439.",
                "\u0418\u043c\u044f \u043f\u043e\u043b\u044c\u0437\u043e\u0432\u0430\u0442\u0435\u043b\u044f",
                "\u041f\u0430\u0440\u043e\u043b\u044c",
                "\u041f\u043e\u043a\u0430\u0437\u0430\u0442\u044c",
                "\u0421\u043a\u0440\u044b\u0442\u044c",
                "\u041e\u0441\u0442\u0430\u0432\u0430\u0442\u044c\u0441\u044f \u0432 \u0441\u0438\u0441\u0442\u0435\u043c\u0435 \u0434\u043e \u044f\u0432\u043d\u043e\u0433\u043e \u0432\u044b\u0445\u043e\u0434\u0430",
                "\u0412\u043e\u0439\u0442\u0438",
                "\u0438\u043b\u0438",
                "\u0412\u043e\u0439\u0442\u0438 \u0441 \u043f\u043e\u043c\u043e\u0449\u044c\u044e \u043a\u043b\u044e\u0447\u0430 \u0434\u043e\u0441\u0442\u0443\u043f\u0430 (Passkey)",
                "\u042d\u0442\u043e\u0442 \u043a\u043b\u044e\u0447 \u0434\u043e\u0441\u0442\u0443\u043f\u0430 \u0431\u043e\u043b\u044c\u0448\u0435 \u043d\u0435 \u0437\u0430\u0440\u0435\u0433\u0438\u0441\u0442\u0440\u0438\u0440\u043e\u0432\u0430\u043d \u043d\u0430 \u0434\u0430\u043d\u043d\u043e\u043c \u0443\u0437\u043b\u0435 OSCAR.",
                "\u041d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c \u0432\u044b\u043f\u043e\u043b\u043d\u0438\u0442\u044c \u0432\u0445\u043e\u0434 \u043f\u043e \u043a\u043b\u044e\u0447\u0443 \u0434\u043e\u0441\u0442\u0443\u043f\u0430. \u0418\u0441\u043f\u043e\u043b\u044c\u0437\u0443\u0439\u0442\u0435 \u043f\u0430\u0440\u043e\u043b\u044c \u0438\u043b\u0438 \u043f\u043e\u0432\u0442\u043e\u0440\u0438\u0442\u0435 \u043f\u043e\u043f\u044b\u0442\u043a\u0443.",
                "\u0411\u0440\u0430\u0443\u0437\u0435\u0440 \u043d\u0435\u043c\u0435\u0434\u043b\u0435\u043d\u043d\u043e \u0437\u0430\u0431\u043b\u043e\u043a\u0438\u0440\u043e\u0432\u0430\u043b \u0434\u043e\u0441\u0442\u0443\u043f \u043a Passkey. \u041f\u0440\u043e\u0432\u0435\u0440\u044c\u0442\u0435 \u0430\u0434\u0440\u0435\u0441\u043d\u0443\u044e \u0441\u0442\u0440\u043e\u043a\u0443 \u043d\u0430 \u043d\u0430\u043b\u0438\u0447\u0438\u0435 \u0437\u043d\u0430\u0447\u043a\u0430 \u043f\u0440\u0435\u0434\u0443\u043f\u0440\u0435\u0436\u0434\u0435\u043d\u0438\u044f \u043e \u0441\u0435\u0440\u0442\u0438\u0444\u0438\u043a\u0430\u0442\u0435 (\u26a0\ufe0f / \u041d\u0435 \u0437\u0430\u0449\u0438\u0449\u0435\u043d\u043e). \u041d\u0430 Android \u043f\u043e\u0441\u043b\u0435 \u0443\u0441\u0442\u0430\u043d\u043e\u0432\u043a\u0438 \u043a\u043e\u0440\u043d\u0435\u0432\u043e\u0433\u043e \u0441\u0435\u0440\u0442\u0438\u0444\u0438\u043a\u0430\u0442\u0430 CA OSCAR \u043e\u0442\u043a\u0440\u043e\u0439\u0442\u0435 \u041d\u0430\u0441\u0442\u0440\u043e\u0439\u043a\u0438 \u2192 \u041f\u0440\u0438\u043b\u043e\u0436\u0435\u043d\u0438\u044f \u2192 Chrome \u2192 \u041e\u0441\u0442\u0430\u043d\u043e\u0432\u0438\u0442\u044c, \u043e\u0442\u043a\u0440\u043e\u0439\u0442\u0435 OSCAR \u0432 \u043d\u043e\u0432\u043e\u0439 \u0432\u043a\u043b\u0430\u0434\u043a\u0435 \u0434\u043e \u0438\u0441\u0447\u0435\u0437\u043d\u043e\u0432\u0435\u043d\u0438\u044f \u043f\u0440\u0435\u0434\u0443\u043f\u0440\u0435\u0436\u0434\u0435\u043d\u0438\u044f \u0438 \u043f\u043e\u0432\u0442\u043e\u0440\u0438\u0442\u0435 \u043f\u043e\u043f\u044b\u0442\u043a\u0443.",
                "\u0412\u043e\u0439\u0442\u0438 \u0447\u0435\u0440\u0435\u0437",
                "\u041a\u043e\u0440\u043f\u043e\u0440\u0430\u0442\u0438\u0432\u043d\u044b\u0439 SSO \u0441\u0435\u0439\u0447\u0430\u0441 \u043d\u0435\u0434\u043e\u0441\u0442\u0443\u043f\u0435\u043d. \u0412\u043e\u0439\u0434\u0438\u0442\u0435 \u0441 \u043f\u043e\u043c\u043e\u0449\u044c\u044e \u043b\u043e\u043a\u0430\u043b\u044c\u043d\u043e\u0433\u043e \u043f\u0430\u0440\u043e\u043b\u044f OSCAR \u0438\u043b\u0438 \u043a\u043b\u044e\u0447\u0430 Passkey.",
                "\u041e\u0431\u043d\u043e\u0432\u043b\u0435\u043d\u0438\u0435 \u043f\u0430\u0440\u043e\u043b\u044f OSCAR",
                "\u0417\u0430\u0434\u0430\u0439\u0442\u0435 \u043d\u043e\u0432\u044b\u0439 \u043f\u0430\u0440\u043e\u043b\u044c (\u043d\u0435 \u043c\u0435\u043d\u0435\u0435 14 \u0441\u0438\u043c\u0432\u043e\u043b\u043e\u0432), \u0447\u0442\u043e\u0431\u044b \u0437\u0430\u0432\u0435\u0440\u0448\u0438\u0442\u044c \u0432\u0445\u043e\u0434.",
                "\u0422\u0435\u043a\u0443\u0449\u0438\u0439 \u043f\u0430\u0440\u043e\u043b\u044c",
                "\u041d\u043e\u0432\u044b\u0439 \u043f\u0430\u0440\u043e\u043b\u044c",
                "\u041f\u043e\u0434\u0442\u0432\u0435\u0440\u0434\u0438\u0442\u0435 \u043d\u043e\u0432\u044b\u0439 \u043f\u0430\u0440\u043e\u043b\u044c",
                "\u0421\u043e\u0445\u0440\u0430\u043d\u0438\u0442\u044c \u043f\u0430\u0440\u043e\u043b\u044c \u0438 \u043f\u0440\u043e\u0434\u043e\u043b\u0436\u0438\u0442\u044c",
                "\u041f\u0430\u0440\u043e\u043b\u0438 \u043d\u0435 \u0441\u043e\u0432\u043f\u0430\u0434\u0430\u044e\u0442.",
                "\u042f\u0437\u044b\u043a");

        private static final LoginCopy UR = new LoginCopy(
                "ur",
                "OSCAR \u0633\u0627\u0626\u0646 \u0627\u0646",
                "\u062c\u0627\u0631\u06cc \u0631\u06a9\u06be\u0646\u06d2 \u06a9\u06d2 \u0644\u06cc\u06d2 \u0633\u0627\u0626\u0646 \u0627\u0646 \u06a9\u0631\u06cc\u06ba\u06d4",
                "\u0635\u0627\u0631\u0641 \u0646\u0627\u0645 \u06cc\u0627 \u067e\u0627\u0633 \u0648\u0631\u0688 \u063a\u0644\u0637 \u06c1\u06d2\u06d4",
                "\u0628\u06c1\u062a \u0632\u06cc\u0627\u062f\u06c1 \u0646\u0627\u06a9\u0627\u0645 \u06a9\u0648\u0634\u0634\u06cc\u06ba\u06d4 \u0628\u0631\u0627\u06c1 \u06a9\u0631\u0645 \u062f\u0648\u0628\u0627\u0631\u06c1 \u06a9\u0648\u0634\u0634 \u06a9\u0631\u0646\u06d2 \u0633\u06d2 \u067e\u06c1\u0644\u06d2 \u0627\u06cc\u06a9 \u0645\u0646\u0679 \u0627\u0646\u062a\u0638\u0627\u0631 \u06a9\u0631\u06cc\u06ba\u06d4",
                "\u0635\u0627\u0631\u0641 \u0646\u0627\u0645",
                "\u067e\u0627\u0633 \u0648\u0631\u0688",
                "\u062f\u06a9\u06be\u0627\u0626\u06cc\u06ba",
                "\u0686\u06be\u067e\u0627\u0626\u06cc\u06ba",
                "\u0644\u0627\u06af \u0622\u0624\u0679 \u06a9\u0631\u0646\u06d2 \u062a\u06a9 \u0645\u062c\u06be\u06d2 \u0633\u0627\u0626\u0646 \u0627\u0646 \u0631\u06a9\u06be\u06cc\u06ba",
                "\u0633\u0627\u0626\u0646 \u0627\u0646 \u06a9\u0631\u06cc\u06ba",
                "\u06cc\u0627",
                "Passkey \u06a9\u06d2 \u0633\u0627\u062a\u06be \u0633\u0627\u0626\u0646 \u0627\u0646 \u06a9\u0631\u06cc\u06ba",
                "\u06cc\u06c1 Passkey \u0627\u0628 \u0627\u0633 OSCAR \u0646\u0648\u0688 \u067e\u0631 \u0631\u062c\u0633\u0679\u0631\u0688 \u0646\u06c1\u06cc\u06ba \u06c1\u06d2\u06d4",
                "Passkey \u0633\u0627\u0626\u0646 \u0627\u0646 \u0645\u06a9\u0645\u0644 \u0646\u06c1 \u06c1\u0648 \u0633\u06a9\u0627\u06d4 \u0627\u067e\u0646\u0627 \u067e\u0627\u0633 \u0648\u0631\u0688 \u0627\u0633\u062a\u0639\u0645\u0627\u0644 \u06a9\u0631\u06cc\u06ba \u06cc\u0627 \u062f\u0648\u0628\u0627\u0631\u06c1 \u06a9\u0648\u0634\u0634 \u06a9\u0631\u06cc\u06ba\u06d4",
                "\u0622\u067e \u06a9\u06d2 \u0628\u0631\u0627\u0624\u0632\u0631 \u0646\u06d2 Passkey \u0631\u0633\u0627\u0626\u06cc \u0641\u0648\u0631\u06cc \u0637\u0648\u0631 \u067e\u0631 \u0628\u0644\u0627\u06a9 \u06a9\u0631 \u062f\u06cc\u06d4 \u0627\u06cc\u0688\u0631\u06cc\u0633 \u0628\u0627\u0631 \u0645\u06cc\u06ba \u0633\u0631\u0679\u06cc\u0641\u06a9\u06cc\u0679 \u0627\u0646\u062a\u0628\u0627\u06c1\u06cc \u0622\u0626\u06cc\u06a9\u0646 (\u26a0\ufe0f / \u063a\u06cc\u0631 \u0645\u062d\u0641\u0648\u0638) \u0686\u06cc\u06a9 \u06a9\u0631\u06cc\u06ba\u06d4 Android \u067e\u0631 OSCAR \u06a9\u0627 Root CA \u0633\u0631\u0679\u06cc\u0641\u06a9\u06cc\u0679 \u0627\u0646\u0633\u0679\u0627\u0644 \u06a9\u0631\u0646\u06d2 \u06a9\u06d2 \u0628\u0639\u062f\u060c Settings \u2192 Apps \u2192 Chrome \u2192 Force stop \u06a9\u06be\u0648\u0644\u06cc\u06ba\u060c \u0627\u0646\u062a\u0628\u0627\u06c1 \u062e\u062a\u0645 \u06c1\u0648\u0646\u06d2 \u062a\u06a9 \u0646\u0626\u06d2 \u0679\u06cc\u0628 \u0645\u06cc\u06ba OSCAR \u062f\u0648\u0628\u0627\u0631\u06c1 \u06a9\u06be\u0648\u0644\u06cc\u06ba \u0627\u0648\u0631 \u067e\u06be\u0631 \u06a9\u0648\u0634\u0634 \u06a9\u0631\u06cc\u06ba\u06d4",
                "\u0627\u0633 \u06a9\u06d2 \u0633\u0627\u062a\u06be \u0633\u0627\u0626\u0646 \u0627\u0646 \u06a9\u0631\u06cc\u06ba",
                "\u062a\u0646\u0638\u06cc\u0645 \u06a9\u0627 SSO \u0641\u06cc \u0627\u0644\u062d\u0627\u0644 \u062f\u0633\u062a\u06cc\u0627\u0628 \u0646\u06c1\u06cc\u06ba \u06c1\u06d2\u06d4 \u0627\u067e\u0646\u06d2 \u0645\u0642\u0627\u0645\u06cc OSCAR \u067e\u0627\u0633 \u0648\u0631\u0688 \u06cc\u0627 Passkey \u0633\u06d2 \u0633\u0627\u0626\u0646 \u0627\u0646 \u06a9\u0631\u06cc\u06ba\u06d4",
                "\u0627\u067e\u0646\u0627 OSCAR \u067e\u0627\u0633 \u0648\u0631\u0688 \u0627\u067e \u0688\u06cc\u0679 \u06a9\u0631\u06cc\u06ba",
                "\u0633\u0627\u0626\u0646 \u0627\u0646 \u0645\u06a9\u0645\u0644 \u06a9\u0631\u0646\u06d2 \u06a9\u06d2 \u0644\u06cc\u06d2 \u0646\u06cc\u0627 \u067e\u0627\u0633 \u0648\u0631\u0688 (\u06a9\u0645 \u0627\u0632 \u06a9\u0645 14 \u062d\u0631\u0648\u0641) \u0645\u0646\u062a\u062e\u0628 \u06a9\u0631\u06cc\u06ba\u06d4",
                "\u0645\u0648\u062c\u0648\u062f\u06c1 \u067e\u0627\u0633 \u0648\u0631\u0688",
                "\u0646\u06cc\u0627 \u067e\u0627\u0633 \u0648\u0631\u0688",
                "\u0646\u0626\u06d2 \u067e\u0627\u0633 \u0648\u0631\u0688 \u06a9\u06cc \u062a\u0635\u062f\u06cc\u0642 \u06a9\u0631\u06cc\u06ba",
                "\u067e\u0627\u0633 \u0648\u0631\u0688 \u0645\u062d\u0641\u0648\u0638 \u06a9\u0631\u06cc\u06ba \u0627\u0648\u0631 \u062c\u0627\u0631\u06cc \u0631\u06a9\u06be\u06cc\u06ba",
                "\u067e\u0627\u0633 \u0648\u0631\u0688 \u0645\u0645\u0627\u062b\u0644 \u0646\u06c1\u06cc\u06ba \u06c1\u06cc\u06ba\u06d4",
                "\u0632\u0628\u0627\u0646");

        static LoginCopy forLanguage(String lang) {
            if (lang == null)
                return EN;
            switch (lang) {
                case "es": return ES;
                case "fr": return FR;
                case "el": return EL;
                case "zh": return ZH;
                case "hi": return HI;
                case "ar": return AR;
                case "bn": return BN;
                case "pt": return PT;
                case "ru": return RU;
                case "ur": return UR;
                default: return EN;
            }
        }
    }
}
