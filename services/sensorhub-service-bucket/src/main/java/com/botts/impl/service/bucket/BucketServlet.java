package com.botts.impl.service.bucket;

import com.botts.impl.service.bucket.handler.BucketHandler;
import com.botts.impl.service.bucket.util.InvalidRequestException;
import com.botts.impl.service.bucket.util.RequestContext;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.impl.module.ModuleSecurity;
import org.slf4j.Logger;

import javax.servlet.AsyncContext;
import javax.servlet.AsyncEvent;
import javax.servlet.AsyncListener;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import static javax.servlet.http.HttpServletResponse.*;
import static javax.servlet.http.HttpServletResponse.SC_FORBIDDEN;
import static javax.servlet.http.HttpServletResponse.SC_INTERNAL_SERVER_ERROR;

public class BucketServlet extends HttpServlet {

    static final String LOG_REQUEST_MSG = "{} {}{} (from ip={}, user={})";
    static final String INTERNAL_ERROR_MSG = "Internal server error";
    static final String INTERNAL_ERROR_LOG_MSG = INTERNAL_ERROR_MSG + " while processing request " + LOG_REQUEST_MSG;
    static final String ACCESS_DENIED_ERROR_MSG = "Permission denied";
    static final String JSON_CONTENT_TYPE = "application/json";
    public static final String TRUST_PROXY_HEADERS_PROP = "org.vast.ows.trustProxyHeaders";
    private static final Pattern LOG_CONTROL_CHARS = Pattern.compile("[\\r\\n\\t\\p{Cntrl}]+");
    private static final Pattern SENSITIVE_QUERY_PARAM = Pattern.compile(
            "(?i)(^|&)(password|passwd|pwd|token|access_token|id_token|refresh_token|secret|api_key|apikey|key|auth|authorization|credential|credentials|session|sessionid|sig|signature)=([^&]*)");

    private final String rootUrl;
    private final ExecutorService threadPool;
    private final ModuleSecurity securityHandler;
    private final Logger log;
    private final BucketSecurity sec;
    private final BucketHandler bucketHandler;
    private final boolean enableCors;
    private final Set<String> allowedCorsOrigins;

    public BucketServlet(BucketService service, ModuleSecurity securityHandler, BucketHandler bucketHandler) {
        this(service, securityHandler, bucketHandler, service.getCorsAllowedOrigins());
    }

    BucketServlet(BucketService service,
                  ModuleSecurity securityHandler,
                  BucketHandler bucketHandler,
                  Collection<String> corsAllowedOrigins) {
        this.sec = (BucketSecurity) securityHandler;
        this.enableCors = service.getConfiguration().enableCORS;
        this.allowedCorsOrigins = sanitizeAllowedCorsOrigins(corsAllowedOrigins);
        this.threadPool = service.getThreadPool();
        this.securityHandler = securityHandler;
        this.log = service.getLogger();

        var endpointUrl = service.getPublicEndpointUrl();
        this.rootUrl = endpointUrl.endsWith("/") ? endpointUrl.substring(0, endpointUrl.length()-1) : endpointUrl;
        this.bucketHandler = bucketHandler;
    }

    static Set<String> sanitizeAllowedCorsOrigins(Collection<String> origins) {
        if (origins == null || origins.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> allowlist = new LinkedHashSet<>();
        for (String origin : origins) {
            if (origin == null) {
                continue;
            }
            String trimmed = origin.trim();
            // Never permit wildcard origins when Access-Control-Allow-Credentials: true is emitted.
            if (trimmed.isEmpty() || trimmed.contains("*") || trimmed.contains("\r") || trimmed.contains("\n")) {
                continue;
            }
            allowlist.add(trimmed);
        }
        return Collections.unmodifiableSet(allowlist);
    }

    boolean isAllowedCorsOrigin(String origin) {
        if (origin == null) {
            return false;
        }
        String trimmed = origin.trim();
        if (trimmed.isEmpty() || trimmed.contains("\r") || trimmed.contains("\n")) {
            return false;
        }
        return allowedCorsOrigins.contains(trimmed);
    }

    void applyCorsHeaders(HttpServletRequest req, HttpServletResponse resp) {
        String origin = req.getHeader("Origin");
        if (enableCors && isAllowedCorsOrigin(origin)) {
            resp.setHeader("Access-Control-Allow-Origin", origin.trim());
            resp.setHeader("Access-Control-Allow-Credentials", "true");
            resp.addHeader("Vary", "Origin");
            resp.setHeader("Access-Control-Allow-Methods", "POST, GET, OPTIONS, DELETE, PUT");
            resp.setHeader("Access-Control-Allow-Headers", "X-Requested-With, Content-Type, Accept, Authorization, Cache-Control, If-None-Match");
            resp.setHeader("Access-Control-Expose-Headers",
                    "ETag, Link, Retry-After, X-OSCAR-Object-Size, X-OSCAR-Truncated, X-OSCAR-Limit, X-OSCAR-Next-Cursor");
        }
    }

    static final long ASYNC_TIMEOUT_MS = 120_000L;

    @FunctionalInterface
    private interface BucketAction {
        void execute(RequestContext ctx) throws Exception;
    }

    private void dispatchAsync(HttpServletRequest req, HttpServletResponse resp, BucketAction action) {
        try {
            resp.setContentType(JSON_CONTENT_TYPE);
            var ctx = new RequestContext(req, resp, this);

            final AsyncContext aCtx = req.startAsync(req, resp);
            aCtx.setTimeout(ASYNC_TIMEOUT_MS);
            final AtomicBoolean finished = new AtomicBoolean(false);
            aCtx.addListener(new AsyncListener() {
                @Override
                public void onComplete(AsyncEvent event) {
                    finished.set(true);
                }

                @Override
                public void onTimeout(AsyncEvent event) {
                    if (finished.compareAndSet(false, true)) {
                        log.warn("Bucket async request timed out after {} ms: {} {}",
                                ASYNC_TIMEOUT_MS, req.getMethod(), req.getRequestURI());
                        if (!resp.isCommitted()) {
                            sendError(SC_GATEWAY_TIMEOUT, "Bucket request timed out", req, resp);
                        }
                        try {
                            aCtx.complete();
                        } catch (IllegalStateException ignored) {
                        }
                    }
                }

                @Override
                public void onError(AsyncEvent event) {
                    finished.set(true);
                }

                @Override
                public void onStartAsync(AsyncEvent event) {
                }
            });

            CompletableFuture.runAsync(() -> {
                try {
                    if (finished.get()) {
                        return;
                    }
                    setCurrentUser(req);
                    action.execute(ctx);
                } catch (InvalidRequestException e) {
                    if (!finished.get()) {
                        handleInvalidRequestException(req, resp, e);
                    }
                } catch (SecurityException e) {
                    if (!finished.get()) {
                        handleAuthException(req, resp, e);
                    }
                } catch (Exception e) {
                    if (!finished.get()) {
                        if (e.getCause() instanceof InvalidRequestException) {
                            handleInvalidRequestException(req, resp, (InvalidRequestException) e.getCause());
                        } else if (isClientDisconnect(e)) {
                            log.debug("Client closed stream early on {} {}", req.getMethod(), req.getRequestURI());
                        } else {
                            logError(req, e);
                            if (!resp.isCommitted()) {
                                sendError(SC_INTERNAL_SERVER_ERROR, INTERNAL_ERROR_MSG, req, resp);
                            }
                        }
                    }
                } finally {
                    clearCurrentUser();
                    if (finished.compareAndSet(false, true)) {
                        try {
                            aCtx.complete();
                        } catch (IllegalStateException ignored) {
                        }
                    }
                }
            }, threadPool);
        } catch (Exception e) {
            logError(req, e);
            sendError(SC_INTERNAL_SERVER_ERROR, INTERNAL_ERROR_MSG, req, resp);
        }
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        dispatchAsync(req, resp, bucketHandler::doGet);
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        dispatchAsync(req, resp, bucketHandler::doPost);
    }

    @Override
    protected void doPut(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        dispatchAsync(req, resp, bucketHandler::doPut);
    }

    @Override
    protected void doDelete(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        dispatchAsync(req, resp, ctx -> {
            bucketHandler.doDelete(ctx);
            ctx.getResponse().setStatus(HttpServletResponse.SC_NO_CONTENT);
        });
    }

    private void handleInvalidRequestException(HttpServletRequest req, HttpServletResponse resp, InvalidRequestException e) {
        log.debug("Invalid request ({}): {}", e.getErrorCode(), e.getMessage());

        switch (e.getErrorCode())
        {
            case UNSUPPORTED_OPERATION:
                sendError(SC_METHOD_NOT_ALLOWED, e.getMessage(), req, resp);
                break;

            case BAD_REQUEST:
            case BAD_PAYLOAD:
            case REQUEST_REJECTED:
                sendError(SC_BAD_REQUEST, e.getMessage(), req, resp);
                break;

            case NOT_FOUND:
                sendError(SC_NOT_FOUND, e.getMessage(), req, resp);
                break;

            case FORBIDDEN:
                sendError(SC_FORBIDDEN, e.getMessage(), req, resp);
                break;

            case REQUEST_ACCEPTED_TIMEOUT:
                sendError(202, e.getMessage(), req, resp);
                break;

            case PAYLOAD_TOO_LARGE:
                sendError(413, e.getMessage(), req, resp);
                break;

            case TOO_MANY_REQUESTS:
                if (e.getRetryAfterSeconds() > 0) {
                    resp.setHeader("Retry-After", Integer.toString(e.getRetryAfterSeconds()));
                }
                sendError(429, e.getMessage(), req, resp);
                break;

            case INSUFFICIENT_STORAGE:
                sendError(507, e.getMessage(), req, resp);
                break;

            default:
                sendError(SC_INTERNAL_SERVER_ERROR, INTERNAL_ERROR_MSG, req, resp);
        }
    }

    private void sendError(int code, String msg, HttpServletRequest req, HttpServletResponse resp) {
        try {
            var accept = req.getHeader("Accept");

            if (accept == null || accept.contains("json")) {
                resp.setStatus(code);
                if (msg != null) {
                    var json =
                            "{\n" +
                                    "  \"status\": " + code + ",\n" +
                                    "  \"message\": \"" + msg.replace("\"", "\\\"") + "\"\n" +
                                    "}";
                    resp.getOutputStream().write(json.getBytes());
                }
            } else
                resp.sendError(code, msg);
        } catch (IOException e) {
            log.error("Could not send error response", e);
        }
    }

    public BucketSecurity getSecurityHandler() {
        return sec;
    }

    private void setCurrentUser(HttpServletRequest req) {
        String userID = ISecurityManager.ANONYMOUS_USER;
        if (req.getRemoteUser() != null)
            userID = req.getRemoteUser();
        securityHandler.setCurrentUser(userID);
    }

    private static boolean isClientDisconnect(Throwable error) {
        for (Throwable cur = error; cur != null; cur = cur.getCause()) {
            if (cur instanceof java.io.EOFException) {
                return true;
            }
            String className = cur.getClass().getSimpleName();
            if ("EofException".equals(className)) {
                return true;
            }
            String msg = cur.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase(java.util.Locale.ROOT);
                if (lower.contains("broken pipe") || lower.contains("connection reset")) {
                    return true;
                }
            }
        }
        return false;
    }

    private void clearCurrentUser() {
        securityHandler.clearCurrentUser();
    }

    protected void handleAuthException(HttpServletRequest req, HttpServletResponse resp, SecurityException e)
    {
        try
        {
            log.debug("Not authorized: {}", e.getMessage());

            if (req != null && resp != null)
            {
                if (req.getRemoteUser() == null)
                    req.authenticate(resp);
                else
                    sendError(SC_FORBIDDEN, ACCESS_DENIED_ERROR_MSG, req, resp);
            }
        }
        catch (Exception e1)
        {
            log.error("Could not send authentication request", e1);
        }
    }

    @Override
    protected void service(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        logRequest(req);
        applyCorsHeaders(req, resp);
        super.service(req, resp);
    }

    protected void logRequest(HttpServletRequest req)
    {
        if (log.isInfoEnabled())
            logRequestInfo(req, null);
    }


    protected void logError(HttpServletRequest req, Throwable e)
    {
        if (log.isErrorEnabled())
            logRequestInfo(req, e);
    }


    protected void logRequestInfo(HttpServletRequest req, Throwable error)
    {
        String method = req.getMethod();
        String url = req.getRequestURI();
        String ip = resolveLoggedClientIp(req);
        String user = req.getRemoteUser() != null ? req.getRemoteUser() : "anonymous";

        // detect websocket upgrade
        if ("websocket".equalsIgnoreCase(req.getHeader("Upgrade")))
            method += "/Websocket";

        // append redacted query string if any
        String query = "";
        if (req.getQueryString() != null)
            query = "?" + redactSensitiveQueryParams(req.getQueryString());

        if (error != null)
            log.error(INTERNAL_ERROR_LOG_MSG,
                    sanitizeForLog(method), sanitizeForLog(url), sanitizeForLog(query),
                    sanitizeForLog(ip), sanitizeForLog(user), error);
        else
            log.info(LOG_REQUEST_MSG,
                    sanitizeForLog(method), sanitizeForLog(url), sanitizeForLog(query),
                    sanitizeForLog(ip), sanitizeForLog(user));
    }

    static String resolveLoggedClientIp(HttpServletRequest req)
    {
        String ip = req.getRemoteAddr();
        if (Boolean.getBoolean(TRUST_PROXY_HEADERS_PROP))
        {
            String proxyHeader = req.getHeader("X-Forwarded-For");
            if (proxyHeader != null && !proxyHeader.isBlank())
            {
                String[] ips = proxyHeader.split(",");
                if (ips.length >= 1 && !ips[0].isBlank())
                    ip = ips[0].trim();
            }
        }
        return sanitizeForLog(ip);
    }

    static String redactSensitiveQueryParams(String queryString)
    {
        if (queryString == null || queryString.isEmpty())
            return "";
        return SENSITIVE_QUERY_PARAM.matcher(queryString).replaceAll("$1$2=[REDACTED]");
    }

    static String sanitizeForLog(String value)
    {
        if (value == null)
            return "";
        return LOG_CONTROL_CHARS.matcher(value).replaceAll("_");
    }

}
