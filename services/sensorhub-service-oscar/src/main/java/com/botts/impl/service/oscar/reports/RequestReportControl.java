/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 The Initial Developer is Botts Innovative Research Inc. Portions created by the Initial
 Developer are Copyright (C) 2025 the Initial Developer. All Rights Reserved.

 ******************************************************************************/

package com.botts.impl.service.oscar.reports;

import com.botts.api.service.bucket.IBucketService;
import com.botts.api.service.bucket.IBucketStore;
import com.botts.impl.service.oscar.OSCARServiceModule;
import com.botts.impl.service.oscar.OSCARSystem;
import com.botts.impl.service.oscar.reports.helpers.EventReportType;
import com.botts.impl.service.oscar.reports.helpers.ReportCmdType;
import com.botts.impl.service.oscar.reports.helpers.ReportFormat;
import com.botts.impl.service.oscar.reports.types.AdjudicationDetailsReport;
import com.botts.impl.service.oscar.reports.types.AdjudicationReport;
import com.botts.impl.service.oscar.reports.types.EventReport;
import com.botts.impl.service.oscar.reports.types.LaneReport;
import com.botts.impl.service.oscar.reports.types.OperationalAnalyticsReport;
import com.botts.impl.service.oscar.reports.types.OperatorAssessmentReport;
import com.botts.impl.service.oscar.reports.types.RDSReport;
import com.botts.impl.service.oscar.reports.types.Report;
import com.botts.impl.service.oscar.reports.types.SubsystemHealthReport;
import com.botts.impl.service.oscar.reports.types.VehicleIncidentReport;
import com.botts.impl.service.oscar.sandbox.TrainingSandboxEnvironment;
import com.botts.impl.service.oscar.security.OscarServletSecurity;
import com.botts.impl.service.oscar.vehicle.VehicleIncidentAggregator;
import net.opengis.swe.v20.DataBlock;
import net.opengis.swe.v20.DataComponent;
import net.opengis.swe.v20.DataRecord;
import org.sensorhub.api.ISensorHub;
import org.sensorhub.api.command.CommandResult;
import org.sensorhub.api.command.CommandStatus;
import org.sensorhub.api.command.ICommandData;
import org.sensorhub.api.command.ICommandResult;
import org.sensorhub.api.command.ICommandStatus;
import org.sensorhub.api.command.IStreamingControlInterfaceWithResult;
import org.sensorhub.api.datastore.DataStoreException;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.impl.command.AbstractControlInterface;
import org.vast.swe.SWEHelper;

import java.io.BufferedOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static com.botts.impl.service.oscar.Constants.REPORT_BUCKET;

public class RequestReportControl extends AbstractControlInterface<OSCARSystem> implements IStreamingControlInterfaceWithResult {

    public static final String NAME = "requestReport";
    public static final String LABEL = "Request Report";
    public static final String DESCRIPTION = "Control to request operations, performance, and maintenance reports";

    public static final int RETRY_COUNT = 3;
    private static final int REPORT_WORKER_THREADS = 2;
    private static final int FILE_LOCK_STRIPES = 64;
    private static final int STREAM_BUFFER_BYTES = 64 * 1024;
    private static final Set<PosixFilePermission> REPORT_FILE_PERMISSIONS =
            PosixFilePermissions.fromString("rw-------");

    DataRecord commandStructure;
    DataComponent resultStructure;
    SWEHelper fac;

    OSCARServiceModule module;
    IBucketService bucketService;

    DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);

    private final ExecutorService reportExecutor;
    private final Object[] fileWriteLocks = createLockStripes(FILE_LOCK_STRIPES);

    public RequestReportControl(OSCARSystem parent, OSCARServiceModule module) {
        super(NAME, parent);

        fac = new SWEHelper();
        this.module = module;
        this.bucketService = module.getBucketService();

        AtomicInteger workerSeq = new AtomicInteger(1);
        this.reportExecutor = Executors.newFixedThreadPool(REPORT_WORKER_THREADS, runnable -> {
            Thread thread = new Thread(runnable, "OSCAR-report-worker-" + workerSeq.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });

        commandStructure = fac.createRecord()
                .name(NAME)
                .label(LABEL)
                .description(DESCRIPTION)
                .addField("reportType", fac.createCategory()
                        .label("Report Type")
                        .definition(SWEHelper.getPropertyUri("ReportType"))
                        .description("Type of report to request")
                        .addAllowedValues(ReportCmdType.class))
                .addField("startDateTime", fac.createTime()
                        .definition(SWEHelper.getPropertyUri("StartDateTime"))
                        .withIso8601Format()
                        .description("Start datetime (ISO 8601)"))
                .addField("endDateTime", fac.createTime()
                        .definition(SWEHelper.getPropertyUri("EndDateTime"))
                        .withIso8601Format()
                        .description("End datetime (ISO 8601)"))
                .addField("laneUID", fac.createText()
                        .label("Lane Unique Identifier")
                        .optional(true)
                        .definition(SWEHelper.getPropertyUri("LaneUID"))
                        .description("Identifier of the lane(s) to request"))
                .addField("eventType", fac.createCategory()
                        .label("Event Type")
                        .optional(true)
                        .definition(SWEHelper.getPropertyUri("EventType"))
                        .description("Identifier of the event requested")
                        .addAllowedValues(EventReportType.class))
                .build();

        resultStructure = fac.createRecord().name("result")
                .addField("reportPath", fac.createText())
                .build();

        try {
            if (!bucketService.getBucketStore().bucketExists(REPORT_BUCKET))
                bucketService.getBucketStore().createBucket(REPORT_BUCKET);
        } catch (DataStoreException e) {
            module.getLogger().error("Bucket already exists.", e);
        }
    }

    @Override
    public DataComponent getCommandDescription() {
        return commandStructure;
    }

    @Override
    public CompletableFuture<ICommandStatus> submitCommand(ICommandData command) {
        try {
            return CompletableFuture.supplyAsync(() -> executeReportCommand(command), reportExecutor);
        } catch (RejectedExecutionException rejected) {
            return CompletableFuture.completedFuture(
                    CommandStatus.failed(command.getID(), "Report worker pool is shutting down"));
        }
    }

    private ICommandStatus executeReportCommand(ICommandData command) {
        DataBlock paramData = command.getParams();

        ReportCmdType requestedType = ReportCmdType.valueOf(paramData.getStringValue(0));
        ReportCmdType type = requestedType.baseType();
        if (type == ReportCmdType.OPERATOR_ASSESSMENT) {
            String denyReason = checkOperatorAssessmentReportAuthorization(command);
            if (denyReason != null) {
                return CommandStatus.failed(command.getID(), denyReason);
            }
        }
        Instant start = paramData.getTimeStamp(1);
        Instant end = paramData.getTimeStamp(2);
        String laneUIDs = paramData.getStringValue(3);
        EventReportType eventType = parseEventType(paramData.getStringValue(4));
        if (type == ReportCmdType.EVENT && (eventType == null || eventType == EventReportType.NONE)) {
            eventType = EventReportType.ALARMS_OCCUPANCIES;
        }
        ReportFormat format = requestedType.defaultFormat().effectiveFor(type);

        String resourceURI = null;
        String filePath = null;
        IReportHandler reportHandler = null;
        try {
            filePath = buildPath(type, start, end, laneUIDs, eventType, format);
            reportHandler = getReportHandler(type, start, end, laneUIDs, eventType, format);
        } catch (DataStoreException | RuntimeException e) {
            module.getLogger().error("Failed to build report {}", type, e);
        }

        String lastFailureMessage = null;
        for (int retryAttempt = 0; retryAttempt < RETRY_COUNT; retryAttempt++) {
            if (Thread.currentThread().isInterrupted()) {
                break;
            }
            try {
                resourceURI = handleReportGeneration(reportHandler, filePath);

                if (resourceURI != null) {
                    module.getLogger().info("Successfully generated report {}", resourceURI);
                    break;
                }
            } catch (DataStoreException | IOException | RuntimeException e) {
                lastFailureMessage = e.getMessage() != null && !e.getMessage().isBlank()
                        ? e.getMessage()
                        : e.getClass().getSimpleName();
                module.getLogger().error("Failed to build report {} (attempt {}/{})",
                        type, retryAttempt + 1, RETRY_COUNT, e);
                if (retryAttempt + 1 < RETRY_COUNT) {
                    try {
                        Thread.sleep(1000L * (retryAttempt + 1));
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }

        DataBlock resultData = resultStructure.createDataBlock();
        resultData.setStringValue(resourceURI);
        ICommandResult result = CommandResult.withData(resultData);

        CommandStatus.Builder statusBuilder = new CommandStatus.Builder()
                .withCommand(command.getID())
                .withStatusCode(resourceURI == null ? ICommandStatus.CommandStatusCode.FAILED : ICommandStatus.CommandStatusCode.ACCEPTED)
                .withResult(result);
        if (resourceURI == null && lastFailureMessage != null) {
            statusBuilder.withMessage("Report generation failed: " + lastFailureMessage);
        }
        return statusBuilder.build();
    }

    private static EventReportType parseEventType(String raw) {
        if (raw == null || raw.isBlank()) {
            return EventReportType.NONE;
        }
        try {
            return EventReportType.valueOf(raw.trim());
        } catch (IllegalArgumentException e) {
            return EventReportType.NONE;
        }
    }

    @Override
    public DataComponent getResultDescription() {
        return resultStructure;
    }

    public void requestStop() {
        reportExecutor.shutdownNow();
    }

    public void awaitStop(long timeout, TimeUnit unit) {
        try {
            reportExecutor.awaitTermination(Math.max(1L, timeout), unit);
        } catch (InterruptedException e) {
            reportExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private IReportHandler getReportHandler(
            ReportCmdType type,
            Instant start,
            Instant end,
            String laneUIDs,
            EventReportType eventType,
            ReportFormat format
    ) throws DataStoreException {
        if (type == ReportCmdType.LANE) {
            return out -> new LaneReport(out, start, end, laneUIDs, format, module);
        } else if (type == ReportCmdType.EVENT) {
            return out -> new EventReport(out, start, end, eventType, laneUIDs, format, module);
        } else if (type == ReportCmdType.ADJUDICATION) {
            return out -> new AdjudicationReport(out, start, end, laneUIDs, format, module);
        } else if (type == ReportCmdType.ADJUDICATION_DETAILS) {
            return out -> new AdjudicationDetailsReport(out, start, end, laneUIDs, format, module);
        } else if (type == ReportCmdType.VEHICLE_INCIDENT) {
            return out -> new VehicleIncidentReport(out, start, end, laneUIDs, format, module);
        } else if (type == ReportCmdType.RDS_SITE) {
            return out -> new RDSReport(out, start, end, laneUIDs, format, module);
        } else if (type == ReportCmdType.SUBSYSTEM_HEALTH) {
            return out -> new SubsystemHealthReport(out, start, end, laneUIDs, format, module);
        } else if (type == ReportCmdType.OPERATOR_ASSESSMENT) {
            return out -> new OperatorAssessmentReport(out, start, end, laneUIDs, format, module);
        } else if (type == ReportCmdType.OPERATIONAL_ANALYTICS) {
            return out -> new OperationalAnalyticsReport(out, start, end, laneUIDs, format, module);
        }
        return null;
    }

    private String checkOperatorAssessmentReportAuthorization(ICommandData command) {
        ISensorHub hub = module != null ? module.getParentHub() : null;
        ISecurityManager sm = hub != null ? hub.getSecurityManager() : null;
        if (sm == null) {
            return null;
        }
        String sender = command != null ? command.getSenderID() : null;
        if (sender == null || sender.isBlank()) {
            try {
                if (sm.isAccessControlEnabled()) {
                    return "Administrator role required to generate Operator Assessment reports";
                }
            } catch (RuntimeException ignored) {
                // Embedded stubs may not implement isAccessControlEnabled
            }
            return null;
        }
        try {
            sm.getUserInfo(sender);
        } catch (IllegalStateException noUserRegistry) {
            // Embedded SensorHub without IUserRegistry module
            return null;
        }
        if (!OscarServletSecurity.isAdmin(hub, null, sender)) {
            return "Administrator role required to generate Operator Assessment reports";
        }
        return null;
    }

    String handleReportGeneration(IReportHandler reportHandler, String filePath) throws DataStoreException, IOException {
        if (reportHandler == null || filePath == null || filePath.isBlank()) {
            return null;
        }
        IBucketStore bucketStore = bucketService.getBucketStore();
        Path targetPath = resolveLocalWritablePath(bucketStore, filePath);
        if (targetPath != null && targetPath.getParent() != null && targetPath.getFileName() != null) {
            Path partialPath = targetPath.getParent().resolve(
                    targetPath.getFileName().toString() + ".partial-" + UUID.randomUUID());
            boolean moved = false;
            try {
                try (OutputStream rawOut = Files.newOutputStream(
                             partialPath,
                             StandardOpenOption.CREATE_NEW,
                             StandardOpenOption.WRITE);
                     OutputStream buffered = new BufferedOutputStream(rawOut, STREAM_BUFFER_BYTES);
                     OutputStream targetOut = wrapWithSandboxWatermarkIfNeeded(filePath, buffered)) {
                    Report report = reportHandler.createReport(targetOut);
                    report.generate();
                }
                applyReportFilePermissions(partialPath);
                synchronized (lockForFilePath(filePath)) {
                    moveAtomicallyWithFallback(partialPath, targetPath);
                    moved = true;
                }
            } finally {
                if (!moved) {
                    try {
                        Files.deleteIfExists(partialPath);
                    } catch (IOException ignored) {
                    }
                }
            }
        } else {
            synchronized (lockForFilePath(filePath)) {
                try (OutputStream rawOut = bucketStore.putObject(REPORT_BUCKET, filePath, Collections.emptyMap())) {
                    if (rawOut == null) {
                        return null;
                    }
                    try (OutputStream buffered = new BufferedOutputStream(rawOut, STREAM_BUFFER_BYTES);
                         OutputStream targetOut = wrapWithSandboxWatermarkIfNeeded(filePath, buffered)) {
                        Report report = reportHandler.createReport(targetOut);
                        report.generate();
                    }
                }
            }
        }
        return bucketStore.getRelativeResourceURI(REPORT_BUCKET, filePath);
    }

    private static Object[] createLockStripes(int count) {
        Object[] locks = new Object[count];
        for (int i = 0; i < count; i++) {
            locks[i] = new Object();
        }
        return locks;
    }

    private Object lockForFilePath(String filePath) {
        int h = filePath != null ? filePath.hashCode() : 0;
        h ^= (h >>> 16);
        return fileWriteLocks[h & (fileWriteLocks.length - 1)];
    }

    private static Path resolveLocalWritablePath(IBucketStore bucketStore, String filePath) {
        if (bucketStore == null || filePath == null || filePath.isBlank()) {
            return null;
        }
        try {
            String uri = bucketStore.getWritableResourceURI(REPORT_BUCKET, filePath);
            if (uri == null || uri.isBlank()) {
                return null;
            }
            String trimmed = uri.trim();
            if (trimmed.regionMatches(true, 0, "file:", 0, 5)) {
                return Path.of(URI.create(trimmed));
            }
            if (trimmed.contains("://")) {
                return null;
            }
            return Path.of(trimmed);
        } catch (DataStoreException | IllegalArgumentException | UnsupportedOperationException e) {
            return null;
        }
    }

    private static void applyReportFilePermissions(Path path) throws IOException {
        try {
            if (Files.getFileStore(path).supportsFileAttributeView("posix")) {
                Files.setPosixFilePermissions(path, REPORT_FILE_PERMISSIONS);
            } else {
                path.toFile().setExecutable(false, false);
            }
        } catch (UnsupportedOperationException ignored) {
            path.toFile().setExecutable(false, false);
        }
    }

    private static void moveAtomicallyWithFallback(Path partialPath, Path targetPath) throws IOException {
        try {
            Files.move(partialPath, targetPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(partialPath, targetPath, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    static OutputStream wrapWithSandboxWatermarkIfNeeded(String filePath, OutputStream delegate) {
        if (!TrainingSandboxEnvironment.isSandboxMode() || filePath == null || delegate == null) {
            return delegate;
        }
        String lower = filePath.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".csv")) {
            byte[] banner = ("# " + TrainingSandboxEnvironment.WATERMARK_BANNER + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            return new SandboxWatermarkOutputStream(delegate, SandboxWatermarkOutputStream.Mode.CSV_PREFIX, banner);
        }
        if (lower.endsWith(".json")) {
            byte[] injection = ("\"sandboxMode\":true,\"sandboxWatermark\":\""
                    + escapeJsonString(TrainingSandboxEnvironment.WATERMARK_TEXT) + "\",")
                    .getBytes(StandardCharsets.UTF_8);
            return new SandboxWatermarkOutputStream(
                    delegate, SandboxWatermarkOutputStream.Mode.JSON_AFTER_FIRST_BRACE, injection);
        }
        return delegate;
    }

    private static String escapeJsonString(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' || c == '"') {
                sb.append('\\').append(c);
            } else if (c == '\n') {
                sb.append("\\n");
            } else if (c == '\r') {
                sb.append("\\r");
            } else if (c == '\t') {
                sb.append("\\t");
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * {@code O(1)}-memory streaming {@link FilterOutputStream} that injects the Training Sandbox
     * watermark into CSV (comment banner before the first byte) or JSON (fields immediately after
     * the opening {@code '{'}) without buffering report payloads in heap memory.
     */
    static final class SandboxWatermarkOutputStream extends FilterOutputStream {

        enum Mode {
            CSV_PREFIX,
            JSON_AFTER_FIRST_BRACE
        }

        private final Mode mode;
        private final byte[] injectionBytes;
        private boolean injected;
        private boolean closed;

        SandboxWatermarkOutputStream(OutputStream out, Mode mode, byte[] injectionBytes) {
            super(Objects.requireNonNull(out, "delegate OutputStream must not be null"));
            this.mode = Objects.requireNonNull(mode, "mode must not be null");
            this.injectionBytes = Objects.requireNonNull(injectionBytes, "injectionBytes must not be null");
        }

        @Override
        public void write(int b) throws IOException {
            if (!injected) {
                if (mode == Mode.CSV_PREFIX) {
                    out.write(injectionBytes);
                    injected = true;
                    out.write(b);
                    return;
                }
                if ((b & 0xFF) == '{') {
                    out.write(b);
                    out.write(injectionBytes);
                    injected = true;
                    return;
                }
            }
            out.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            Objects.checkFromIndexSize(off, len, b.length);
            if (len == 0) {
                return;
            }
            if (injected) {
                out.write(b, off, len);
                return;
            }
            if (mode == Mode.CSV_PREFIX) {
                out.write(injectionBytes);
                injected = true;
                out.write(b, off, len);
                return;
            }
            int end = off + len;
            for (int i = off; i < end; i++) {
                if (b[i] == '{') {
                    int upToBrace = (i - off) + 1;
                    out.write(b, off, upToBrace);
                    out.write(injectionBytes);
                    injected = true;
                    int remaining = end - (i + 1);
                    if (remaining > 0) {
                        out.write(b, i + 1, remaining);
                    }
                    return;
                }
            }
            out.write(b, off, len);
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            super.close();
        }
    }

    String buildPath(ReportCmdType type, Instant start, Instant end, String laneUIDs, EventReportType eventType) {
        return buildPath(type, start, end, laneUIDs, eventType, ReportFormat.PDF);
    }

    String buildPath(
            ReportCmdType type,
            Instant start,
            Instant end,
            String laneUIDs,
            EventReportType eventType,
            ReportFormat format
    ) {
        ReportCmdType normalizedType = type.baseType();
        String startTime = DateTimeFormatter.ISO_INSTANT.format(start).replace(":", "-");
        String endTime = DateTimeFormatter.ISO_INSTANT.format(end).replace(":", "-");
        String scope = normalizedType == ReportCmdType.VEHICLE_INCIDENT
                ? buildVehicleIncidentScopeToken(laneUIDs)
                : buildScopeToken(laneUIDs);
        ReportFormat effectiveFormat = (format != null ? format : type.defaultFormat()).effectiveFor(normalizedType);

        String typeToken = (normalizedType == ReportCmdType.EVENT && eventType != null && eventType != EventReportType.NONE)
                ? normalizedType.name().toLowerCase(Locale.ROOT) + "-" + eventType.name().toLowerCase(Locale.ROOT)
                : normalizedType.name().toLowerCase(Locale.ROOT);

        Instant shardAnchor = end != null ? end : (start != null ? start : Instant.now());
        YearMonth ym = YearMonth.from(shardAnchor.atZone(ZoneOffset.UTC));
        String fileName = String.format(
                Locale.ROOT,
                "%s_%s_%s_%s_%s%s",
                module.getOSCARSystem().getNodeId(),
                typeToken,
                scope,
                startTime,
                endTime,
                effectiveFormat.extension()
        ).toLowerCase(Locale.ROOT);
        return String.format(Locale.ROOT, "%04d/%02d/%s", ym.getYear(), ym.getMonthValue(), fileName);
    }

    private String buildVehicleIncidentScopeToken(String rawSpec) {
        VehicleIncidentAggregator.VehicleIncidentSpec parsed = VehicleIncidentAggregator.parseRequestSpec(rawSpec);
        String normVeh = parsed.normalizedVehicleId();
        String vehToken = normVeh.isEmpty()
                ? "all"
                : normVeh.substring(0, Math.min(16, normVeh.length())).toLowerCase(Locale.ROOT);
        String canonicalInput = rawSpec == null ? "" : rawSpec.trim();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonicalInput.getBytes(StandardCharsets.UTF_8));
            return "veh-" + vehToken + "-" + HexFormat.of().formatHex(digest, 0, 6);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private String buildScopeToken(String laneUIDs) {
        if (laneUIDs == null || laneUIDs.isBlank() || laneUIDs.equals("NONE"))
            return "all";

        String canonicalScope = Arrays.stream(laneUIDs.split(","))
                .map(String::trim)
                .filter(value -> !value.isBlank())
                .distinct()
                .sorted()
                .collect(Collectors.joining(","));
        if (canonicalScope.isEmpty())
            return "all";
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonicalScope.getBytes(StandardCharsets.UTF_8));
            return "scope-" + HexFormat.of().formatHex(digest, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
