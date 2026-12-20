/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 ******************************************************************************/

package com.botts.impl.service.oscar.mobile;

import com.botts.api.service.bucket.IBucketStore;
import com.botts.impl.sensor.phone.PhoneEvent;
import com.botts.impl.sensor.phone.PhoneLiveBatch;
import com.botts.impl.sensor.phone.PhonePushSensor;
import com.botts.impl.service.bucket.BucketSecurity;
import com.botts.impl.service.bucket.handler.DefaultObjectHandler;
import com.botts.impl.service.bucket.util.IngestRateLimiter;
import com.botts.impl.service.bucket.util.MultipartRequestParser;
import com.botts.impl.service.bucket.util.RequestContext;
import com.botts.impl.service.bucket.util.ServiceErrors;
import com.google.gson.JsonObject;
import net.opengis.swe.v20.DataBlock;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.common.SensorHubException;
import org.sensorhub.api.data.IDataProducer;
import org.sensorhub.api.datastore.DataStoreException;
import org.sensorhub.api.module.IModule;
import org.sensorhub.impl.security.session.BasicSessionAuthenticator;
import org.sensorhub.impl.sensor.SensorSystem;
import org.sensorhub.impl.utils.rad.RADHelper;
import org.sensorhub.impl.utils.rad.output.N42Output;
import org.sensorhub.impl.utils.rad.webid.WebIdAnalyzer;
import org.sensorhub.impl.utils.rad.webid.WebIdClient;
import org.sensorhub.impl.utils.rad.webid.WebIdRequestContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * The upload endpoint for OSCAR-MIKE phones, on the {@code mobile} bucket:
 * <ul>
 *   <li>{@code GET  /mobile/{lane}}: {@code {laneUid, started, connected}} (the phone's "Test
 *       connection"), plus {@code laneKey}, {@code serverTime} and {@code lastLiveAt};</li>
 *   <li>{@code POST /mobile/{lane}/live}: a JSON batch of live readings (at most 512 KiB and
 *       {@value PhoneLiveBatch#MAX_SAMPLES} samples), answered with
 *       {@code {accepted, dropped, serverTime, laneUid}};</li>
 *   <li>{@code POST /mobile/{lane}/event}: multipart, field {@code event} (JSON) and optional file
 *       {@code foreground} ({@code <eventId>.n42}), each part at most 8 MiB. The alarm is stored
 *       as an occupancy of the lane and its N42 attached to it. 201
 *       {@code {status:"linked", occupancyObsId, laneUid, n42, webId}}; a retry of the same event
 *       gets 200 and the same body; the same ID with a different event summary gets 409;</li>
 *   <li>{@code GET  /mobile/{lane}/event/{eventId}}: this node's record of that event.</li>
 * </ul>
 * The bucket service has already checked the bucket permission (create for POST, get for GET)
 * before this handler runs; it checks it again, then the lane's allowed users. It is registered
 * before {@code WebIdResourceHandler} so it wins routing, and it never reads the query parameters
 * that handler claims requests by ({@code webIdEnabled}, {@code occupancyObsId}, {@code laneUid}).
 */
public class MobileIngestHandler extends DefaultObjectHandler {

    public static final String BUCKET = MobileEventLedger.BUCKET;
    static final int MAX_LIVE_BYTES = 512 * 1024;
    static final int MAX_EVENT_JSON_BYTES = 64 * 1024;
    static final long MAX_PART_BYTES = 8L * 1024 * 1024;
    private static final int LOCK_STRIPES = 64;
    private static final int WEBID_QUEUE = 32;
    private static final double LIVE_RATE_PER_SECOND = 10.0;
    private static final double LIVE_BURST = 30.0;
    private static final double EVENT_RATE_PER_SECOND = 0.5;
    private static final double EVENT_BURST = 15.0;

    private static final Logger logger = LoggerFactory.getLogger(MobileIngestHandler.class);

    private final ISensorHub hub;
    private final MobileEventLedger ledger;
    private final WebIdAnalyzer webIdAnalyzer;
    private final ThreadPoolExecutor webIdExecutor;
    private final ScheduledExecutorService spoolSweepExecutor;
    private final IngestRateLimiter liveLimiter;
    private final IngestRateLimiter eventLimiter;
    private final Object[] eventLocks = new Object[LOCK_STRIPES];

    private record Route(String laneKey, String action, String eventId) {}

    public MobileIngestHandler(IBucketStore bucketStore, ISensorHub hub, WebIdClient webIdClient) {
        this(bucketStore, hub, webIdClient,
                new MobileEventLedger(bucketStore),
                new IngestRateLimiter(LIVE_RATE_PER_SECOND, LIVE_BURST),
                new IngestRateLimiter(EVENT_RATE_PER_SECOND, EVENT_BURST));
    }

    MobileIngestHandler(IBucketStore bucketStore, ISensorHub hub, WebIdClient webIdClient,
                        MobileEventLedger ledger, IngestRateLimiter liveLimiter, IngestRateLimiter eventLimiter) {
        super(bucketStore);
        this.hub = hub;
        this.ledger = ledger != null ? ledger : new MobileEventLedger(bucketStore);
        this.webIdAnalyzer = new WebIdAnalyzer(webIdClient, hub);
        this.liveLimiter = liveLimiter != null ? liveLimiter : new IngestRateLimiter(LIVE_RATE_PER_SECOND, LIVE_BURST);
        this.eventLimiter = eventLimiter != null ? eventLimiter : new IngestRateLimiter(EVENT_RATE_PER_SECOND, EVENT_BURST);
        for (int i = 0; i < LOCK_STRIPES; i++)
            eventLocks[i] = new Object();
        this.webIdExecutor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(WEBID_QUEUE), task -> {
                    Thread t = new Thread(task, "mobile-webid");
                    t.setDaemon(true);
                    return t;
                });
        this.spoolSweepExecutor = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread t = new Thread(task, "mobile-spool-sweep");
            t.setDaemon(true);
            return t;
        });
        this.spoolSweepExecutor.scheduleWithFixedDelay(
                () -> {
                    try {
                        this.ledger.sweepExpiredLinkedN42(Instant.now());
                    } catch (Throwable t) {
                        logger.warn("Mobile spool sweep tick failed: {}", t.getMessage());
                    }
                },
                5L, 6L * 60L, TimeUnit.MINUTES);
    }

    /** Stops background workers; called when the handler is unregistered. */
    public void close() {
        webIdExecutor.shutdownNow();
        spoolSweepExecutor.shutdownNow();
    }

    /** Every request on the mobile bucket, whatever its query parameters. */
    @Override
    public boolean canHandleRequest(String bucketName, String objectKey, HttpServletRequest request) {
        return BUCKET.equals(bucketName);
    }

    @Override
    public boolean canHandleRequest(HttpServletRequest request) {
        if (request == null)
            return false;
        String pathInfo = request.getPathInfo();
        return pathInfo != null && pathInfo.startsWith("/" + BUCKET + "/");
    }

    /** Routed by {@code canHandleRequest} only: an object-key pattern cannot see the bucket. */
    @Override
    public String getObjectPattern() {
        return "(?!)";
    }

    // ------------------------------------------------------------------ GET

    @Override
    public void doGet(RequestContext ctx) throws IOException, SecurityException {
        BucketSecurity sec = ctx.getSecurityHandler();
        sec.checkPermission(sec.getBucketPermission(BUCKET).get);
        Route route = route(ctx);
        PhonePushSensor phone = authorizedPhone(ctx, route.laneKey());

        if (route.action() == null) {
            JsonObject body = new JsonObject();
            body.addProperty("laneUid", laneUid(phone));
            body.addProperty("laneKey", route.laneKey());
            body.addProperty("started", phone.isStarted());
            body.addProperty("connected", phone.isConnected());
            body.addProperty("serverTime", Instant.now().toString());
            long last = phone.lastPostMillis();
            if (last != Long.MIN_VALUE)
                body.addProperty("lastLiveAt", Instant.ofEpochMilli(last).toString());
            send(ctx, HttpServletResponse.SC_OK, body);
        } else if ("event".equals(route.action()) && route.eventId() != null) {
            Optional<MobileEventLedger.Entry> entry = ledger.get(route.laneKey(), route.eventId());
            if (entry.isEmpty())
                throw ServiceErrors.notFound("event " + route.eventId());
            send(ctx, HttpServletResponse.SC_OK, MobileEventLedger.toJson(entry.get()));
        } else {
            throw ServiceErrors.notFound(ctx.getObjectKey());
        }
    }

    // ------------------------------------------------------------------ POST

    @Override
    public void doPost(RequestContext ctx) throws IOException, SecurityException {
        rejectCrossSiteBrowserPost(ctx.getRequest());
        BucketSecurity sec = ctx.getSecurityHandler();
        sec.checkPermission(sec.getBucketPermission(BUCKET).create);
        Route route = route(ctx);
        if (route.action() == null || route.eventId() != null
                || !("live".equals(route.action()) || "event".equals(route.action())))
            throw ServiceErrors.notFound(ctx.getObjectKey());

        PhonePushSensor phone = authorizedPhone(ctx, route.laneKey());
        if (!phone.isStarted())
            throw ServiceErrors.notFound("phone lane " + route.laneKey() + " is stopped");

        if ("live".equals(route.action())) {
            enforceMobileRateLimit(ctx, route.laneKey(), "live", liveLimiter);
            handleLive(ctx, phone);
        } else {
            enforceMobileRateLimit(ctx, route.laneKey(), "event", eventLimiter);
            handleEvent(ctx, phone, route.laneKey());
        }
    }

    @Override
    public void doPut(RequestContext ctx) throws IOException, SecurityException {
        throw ServiceErrors.unsupportedOperation("Phone uploads use POST");
    }

    @Override
    public void doDelete(RequestContext ctx) throws IOException, SecurityException {
        throw ServiceErrors.unsupportedOperation("Deleting phone uploads is not supported");
    }

    private void handleLive(RequestContext ctx, PhonePushSensor phone) throws IOException {
        HttpServletRequest req = ctx.getRequest();
        long declared = req.getContentLengthLong();
        if (declared > MAX_LIVE_BYTES) {
            sendError(ctx, 413, "A live batch may be at most " + MAX_LIVE_BYTES / 1024 + " KiB");
            return;
        }
        byte[] body;
        try (InputStream in = req.getInputStream()) {
            body = readAtMost(in, MAX_LIVE_BYTES);
        }
        if (body == null) {
            sendError(ctx, 413, "A live batch may be at most " + MAX_LIVE_BYTES / 1024 + " KiB");
            return;
        }

        PhoneLiveBatch batch;
        try {
            batch = PhoneLiveBatch.parse(new String(body, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            throw ServiceErrors.badRequest(e.getMessage());
        }

        PhonePushSensor.LiveResult result = phone.ingestLive(batch);
        JsonObject reply = new JsonObject();
        reply.addProperty("accepted", result.accepted());
        reply.addProperty("dropped", result.dropped());
        reply.addProperty("serverTime", Instant.ofEpochMilli(result.serverTimeMillis()).toString());
        reply.addProperty("laneUid", laneUid(phone));
        send(ctx, HttpServletResponse.SC_OK, reply);
    }

    private void handleEvent(RequestContext ctx, PhonePushSensor phone, String laneKey) throws IOException {
        HttpServletRequest req = ctx.getRequest();
        if (!ctx.isMultipartRequest())
            throw ServiceErrors.badRequest("An event upload must be multipart/form-data");
        long declared = req.getContentLengthLong();
        if (declared > 2 * MAX_PART_BYTES) {
            sendError(ctx, 413, "An event upload may be at most " + (2 * MAX_PART_BYTES >> 20) + " MiB");
            return;
        }

        String eventJson;
        byte[] n42 = null;
        try (var parsed = MultipartRequestParser.parse(req, MAX_PART_BYTES, false)) {
            eventJson = parsed.formFields().get("event");
            if (eventJson != null && eventJson.getBytes(StandardCharsets.UTF_8).length > MAX_EVENT_JSON_BYTES) {
                sendError(ctx, 413, "The 'event' field may be at most " + (MAX_EVENT_JSON_BYTES / 1024) + " KiB");
                return;
            }
            for (var file : parsed.files()) {
                String field = file.fieldName() != null ? file.fieldName() : "";
                if ("event".equals(field) && eventJson == null) {
                    try (InputStream in = file.inputStream()) {
                        byte[] eventBytes = readAtMost(in, MAX_EVENT_JSON_BYTES);
                        if (eventBytes == null) {
                            sendError(ctx, 413, "The 'event' field may be at most " + (MAX_EVENT_JSON_BYTES / 1024) + " KiB");
                            return;
                        }
                        eventJson = new String(eventBytes, StandardCharsets.UTF_8);
                    }
                } else if ("foreground".equals(field) && n42 == null) {
                    try (InputStream in = file.inputStream()) {
                        n42 = in.readAllBytes();
                    }
                }
            }
        }

        PhoneEvent evt;
        try {
            evt = PhoneEvent.parse(eventJson);
        } catch (IllegalArgumentException e) {
            throw ServiceErrors.badRequest(e.getMessage());
        }
        if (n42 != null) {
            try {
                RADHelper.validateN42Xml(n42);
            } catch (IllegalArgumentException e) {
                throw ServiceErrors.badRequest("The 'foreground' file is not a valid N42 document: " + e.getMessage());
            }
        }

        synchronized (lockFor(laneKey, evt.eventId())) {
            processEvent(ctx, phone, laneKey, evt, n42);
        }
    }

    private void processEvent(RequestContext ctx, PhonePushSensor phone, String laneKey, PhoneEvent evt, byte[] n42)
            throws IOException {
        String hash = evt.contentHash();
        String laneUid = laneUid(phone);
        MobileEventLedger.Entry entry = ledger.get(laneKey, evt.eventId()).orElse(null);

        if (entry != null && entry.contentHash != null && !entry.contentHash.equals(hash)) {
            JsonObject conflict = new JsonObject();
            conflict.addProperty("status", "conflict");
            conflict.addProperty("eventId", evt.eventId());
            conflict.addProperty("message", "This lane already has a different event with this ID");
            if (entry.occupancyObsId != null)
                conflict.addProperty("occupancyObsId", entry.occupancyObsId);
            send(ctx, HttpServletResponse.SC_CONFLICT, conflict);
            return;
        }
        if (entry != null && MobileEventLedger.STATUS_LINKED.equals(entry.status) && entry.reply != null) {
            send(ctx, HttpServletResponse.SC_OK, entry.reply);
            return;
        }

        try {
            String now = Instant.now().toString();
            if (entry == null) {
                entry = new MobileEventLedger.Entry();
                entry.eventId = evt.eventId();
                entry.laneKey = laneKey;
                entry.receivedAt = now;
                entry.status = MobileEventLedger.STATUS_RECEIVED;
            }
            entry.contentHash = hash;
            entry.laneUid = laneUid;
            entry.event = evt.raw();
            entry.updatedAt = now;

            // 1. the raw file, as the phone sent it
            if (n42 != null)
                entry.n42Key = ledger.putN42(laneKey, evt.eventId(), n42);
            ledger.put(entry);

            // 2. the occupancy, once: after a crash it may already be in the database
            if (entry.occupancyObsId == null) {
                String existing = phone.findOccupancyObsId(evt.startTime(), evt.endTime());
                entry.occupancyObsId = existing != null ? existing : phone.insertOccupancy(evt);
                entry.status = MobileEventLedger.STATUS_OCCUPANCY;
                entry.updatedAt = Instant.now().toString();
                ledger.put(entry);
            }

            // 3. the spectrum, on the lane's N42 report, linked to that occupancy
            if (n42 == null) {
                entry.n42 = "none";
                entry.webId = "off";
            } else if (entry.n42 == null || "failed".equals(entry.n42)) {
                // External Web-ID transmission is strictly administrator-controlled on the lane
                // (never overridden by an untrusted client payload on air-gapped or restricted sites).
                boolean webId = phone.getConfiguration().autoWebId;
                if (webId && queueWebId(phone, laneKey, evt, entry.occupancyObsId, laneUid)) {
                    entry.n42 = "queued";
                    entry.webId = "queued";
                } else {
                    entry.n42 = attachN42(phone, evt.eventId(), n42, entry.occupancyObsId, laneUid) ? "attached" : "failed";
                    entry.webId = webId ? "failed" : "off";
                    if (webId)
                        entry.webIdError = "Web-ID queue full";
                }
            }

            // 4. linked: the reply a retry will get back
            JsonObject reply = new JsonObject();
            reply.addProperty("status", MobileEventLedger.STATUS_LINKED);
            reply.addProperty("eventId", evt.eventId());
            reply.addProperty("occupancyObsId", entry.occupancyObsId);
            reply.addProperty("laneUid", laneUid);
            reply.addProperty("n42", entry.n42);
            reply.addProperty("webId", entry.webId);
            entry.reply = reply;
            entry.status = MobileEventLedger.STATUS_LINKED;
            entry.linkedAt = Instant.now().toString();
            entry.updatedAt = entry.linkedAt;
            ledger.put(entry);
            send(ctx, HttpServletResponse.SC_CREATED, reply);
        } catch (DataStoreException e) {
            ServiceErrors.rethrowIfClientError(e);
            throw new IOException("Failed to record phone event " + evt.eventId(), e);
        } catch (SensorHubException e) {
            throw new IOException("Failed to store phone event " + evt.eventId() + " as an occupancy", e);
        }
    }

    /**
     * Publishes the N42 on the lane's {@code n42Report} output with the occupancy's ID, the way a
     * WebID upload does.
     */
    private boolean attachN42(PhonePushSensor phone, String eventId, byte[] n42, String occupancyObsId, String laneUid) {
        N42Output<?> output = laneN42Output(phone);
        if (output == null) {
            logger.warn("Phone lane {} has no n42Report output; spectrum of {} not attached", laneUid, eventId);
            return false;
        }
        return webIdAnalyzer.publishLocalN42Report(n42Context(eventId, n42, occupancyObsId, laneUid, null, false));
    }

    /**
     * Web-ID runs off the request thread; {@code processWebIdRequest} also publishes the N42.
     * Raw N42 bytes are read back from the ledger on the worker thread so queued jobs never pin
     * multi-MiB arrays in heap during a Web-ID outage.
     */
    private boolean queueWebId(PhonePushSensor phone, String laneKey, PhoneEvent evt,
                               String occupancyObsId, String laneUid) {
        String drf = phone.getConfiguration().webIdDrf;
        if (drf == null || drf.isBlank())
            drf = evt.webIdDrf();
        final String effectiveDrf = drf;
        final String eventId = evt.eventId();
        try {
            webIdExecutor.execute(() -> runWebId(phone, laneKey, eventId, occupancyObsId, laneUid, effectiveDrf));
            return true;
        } catch (RejectedExecutionException e) {
            logger.warn("Web-ID queue full; spectrum of phone event {} attached without identification", eventId);
            return false;
        }
    }

    private void runWebId(PhonePushSensor phone, String laneKey, String eventId,
                          String occupancyObsId, String laneUid, String drf) {
        String result;
        String error = null;
        boolean attached = false;
        byte[] n42 = ledger.getN42(laneKey, eventId).orElse(null);
        if (n42 == null) {
            result = "failed";
            error = "Stored N42 file unavailable";
        } else {
            WebIdRequestContext webIdCtx = n42Context(eventId, n42, occupancyObsId, laneUid, drf, true);
            try {
                attached = webIdAnalyzer.publishLocalN42Report(webIdCtx);
                var analysis = webIdAnalyzer.analyzeWithoutLocalPublish(webIdCtx);
                if (analysis != null && !analysis.hasError()) {
                    result = "done";
                } else {
                    result = "failed";
                    error = analysis != null ? analysis.getErrorMessage() : "Web-ID unavailable";
                }
            } catch (RuntimeException e) {
                logger.error("Web-ID of phone event {} failed", eventId, e);
                result = "failed";
                error = e.getMessage();
            }
        }
        synchronized (lockFor(laneKey, eventId)) {
            var entry = ledger.get(laneKey, eventId).orElse(null);
            if (entry == null)
                return;
            entry.webId = result;
            entry.webIdError = error;
            entry.n42 = attached ? "attached" : "failed";
            entry.updatedAt = Instant.now().toString();
            try {
                ledger.put(entry);
            } catch (DataStoreException e) {
                logger.warn("Could not record the Web-ID result of phone event {}", eventId, e);
            }
        }
    }

    private static WebIdRequestContext n42Context(String eventId, byte[] n42, String occupancyObsId, String laneUid,
                                                  String drf, boolean webIdEnabled) {
        return WebIdRequestContext.builder()
                .bucketName(BUCKET)
                .objectKey(eventId + ".n42")
                .directory("")
                .laneUid(laneUid)
                .occupancyObsId(occupancyObsId)
                .foregroundFile(eventId + ".n42", n42)
                .drf(drf)
                .webIdEnabled(webIdEnabled)
                .build();
    }

    // ------------------------------------------------------------------ helpers

    private static Route route(RequestContext ctx) throws IOException {
        String key = ctx.getObjectKey();
        if (key == null || key.isBlank())
            throw ServiceErrors.notFound(BUCKET);
        String[] parts = key.split("/", -1);
        if (parts.length > 3)
            throw ServiceErrors.notFound(key);
        String laneKey = parts[0];
        if (!PhonePushSensor.LANE_KEY.matcher(laneKey).matches())
            throw ServiceErrors.notFound(key);
        String action = parts.length > 1 ? parts[1] : null;
        String eventId = parts.length > 2 ? parts[2] : null;
        if (action != null && action.isEmpty())
            action = null;
        if (eventId != null && !PhoneEvent.EVENT_ID.matcher(eventId).matches())
            throw ServiceErrors.notFound(key);
        return new Route(laneKey, action, eventId);
    }

    /**
     * Defense-in-depth against browser CSRF if a site ever relaxes cookie SameSite policy.
     * Native clients (OSCAR-MIKE Android app, phone_mock.py) send neither Sec-Fetch-Site nor
     * Origin and pass straight through.
     */
    private static void rejectCrossSiteBrowserPost(HttpServletRequest req) throws IOException {
        if (req == null)
            return;
        String fetchSite = req.getHeader("Sec-Fetch-Site");
        if (fetchSite != null && "cross-site".equalsIgnoreCase(fetchSite.trim()))
            throw ServiceErrors.forbidden("Cross-site browser requests are not allowed");
        String origin = req.getHeader("Origin");
        if (origin != null && !origin.isBlank()) {
            String host = req.getHeader("Host");
            if (host == null || host.isBlank()) {
                host = req.getServerName()
                        + ((req.getServerPort() > 0 && req.getServerPort() != 80 && req.getServerPort() != 443)
                                ? ":" + req.getServerPort() : "");
            }
            String proto = req.getHeader("X-Forwarded-Proto");
            String scheme = (proto != null && !proto.isBlank()) ? proto.split(",")[0].trim() : req.getScheme();
            String expected = scheme + "://" + host.trim();
            if (!expected.equalsIgnoreCase(origin.trim()))
                throw ServiceErrors.forbidden("Cross-origin browser requests are not allowed");
        }
    }

    private void enforceMobileRateLimit(RequestContext ctx, String laneKey, String action, IngestRateLimiter limiter)
            throws IOException {
        String principal = ctx.getRequest() != null ? ctx.getRequest().getRemoteUser() : null;
        if (principal == null || principal.isBlank()) {
            principal = ctx.getRequest() != null && ctx.getRequest().getRemoteAddr() != null
                    ? ctx.getRequest().getRemoteAddr()
                    : "anonymous";
        }
        String key = principal.trim() + "|" + laneKey;
        IngestRateLimiter.Decision decision = limiter.tryAcquire(key);
        if (!decision.allowed()) {
            if (decision.shouldLogWarning()) {
                logger.warn("Rate-limited mobile {} upload for principal '{}' on lane '{}' (retryAfter={}s)",
                        action, principal, laneKey, decision.retryAfterSeconds());
            }
            throw ServiceErrors.tooManyRequests(
                    "Rate limit exceeded for mobile " + action + " uploads on lane '" + laneKey
                            + "'; retry after " + decision.retryAfterSeconds() + "s",
                    decision.retryAfterSeconds());
        }
    }

    private PhonePushSensor authorizedPhone(RequestContext ctx, String laneKey) throws IOException {
        PhonePushSensor phone = findPhone(laneKey);
        if (phone == null)
            throw ServiceErrors.notFound("phone lane " + laneKey);
        HttpServletRequest req = ctx.getRequest();
        Object tokenLane = req != null ? req.getAttribute(BasicSessionAuthenticator.ATTR_MOBILE_TOKEN_LANE_KEY) : null;
        if (tokenLane instanceof String boundLane && !boundLane.isBlank()) {
            if (laneKey.equals(boundLane)) {
                return phone;
            }
            throw ServiceErrors.forbidden("Mobile upload token is scoped to lane " + boundLane + ", not " + laneKey);
        }
        String user = req != null ? req.getRemoteUser() : null;
        if (user != null && (user.startsWith("svc-fed-") || user.startsWith("svc-mob-")))
            throw ServiceErrors.forbidden("Service accounts cannot post to phone lane " + laneKey);
        if (!phone.allowsUser(user)) {
            if (!phone.hasAllowedUsers()) {
                logger.warn("Phone lane {} has no bound device token or allowedUsers; upload from '{}' refused",
                        laneKey, user != null ? user : "anonymous");
            }
            throw ServiceErrors.forbidden("phone lane " + laneKey);
        }
        return phone;
    }

    /**
     * The phone driver of that lane. Lanes are top-level modules (as WebIdAnalyzer finds them),
     * but their drivers are system members the registry does not list, so members are searched too.
     */
    PhonePushSensor findPhone(String laneKey) {
        if (hub == null || hub.getModuleRegistry() == null)
            return null;
        for (IModule<?> module : hub.getModuleRegistry().getLoadedModules()) {
            PhonePushSensor phone = findPhone(module, laneKey, 0);
            if (phone != null)
                return phone;
        }
        return null;
    }

    private static PhonePushSensor findPhone(Object module, String laneKey, int depth) {
        if (module instanceof PhonePushSensor phone)
            return laneKey.equals(phone.laneKey()) ? phone : null;
        if (module instanceof SensorSystem system && depth < 3) {
            for (Object member : system.getMembers().values()) {
                PhonePushSensor phone = findPhone(member, laneKey, depth + 1);
                if (phone != null)
                    return phone;
            }
        }
        return null;
    }

    private static String laneUid(PhonePushSensor phone) {
        String lane = phone.laneUid();
        return lane != null ? lane : phone.getUniqueIdentifier();
    }

    private static N42Output<?> laneN42Output(PhonePushSensor phone) {
        var parent = phone.getParentSystem();
        if (parent instanceof IDataProducer producer
                && producer.getOutputs().get(N42Output.SENSOR_OUTPUT_NAME) instanceof N42Output<?> n42)
            return n42;
        return null;
    }

    private Object lockFor(String laneKey, String eventId) {
        return eventLocks[Math.floorMod((laneKey + '/' + eventId).hashCode(), LOCK_STRIPES)];
    }

    /** The whole stream, or null when it holds more than {@code limit} bytes. */
    static byte[] readAtMost(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(limit, 64 * 1024));
        byte[] buf = new byte[16 * 1024];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > limit)
                return null;
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static void send(RequestContext ctx, int status, JsonObject body) throws IOException {
        HttpServletResponse resp = ctx.getResponse();
        resp.setStatus(status);
        resp.setContentType("application/json");
        resp.setCharacterEncoding("UTF-8");
        resp.getWriter().write(body.toString());
        resp.getWriter().flush();
    }

    private static void sendError(RequestContext ctx, int status, String message) throws IOException {
        JsonObject body = new JsonObject();
        body.addProperty("status", status);
        body.addProperty("message", message);
        send(ctx, status, body);
    }
}
