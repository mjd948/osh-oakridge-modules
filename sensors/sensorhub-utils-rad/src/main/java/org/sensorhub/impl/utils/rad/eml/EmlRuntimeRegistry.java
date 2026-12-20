package org.sensorhub.impl.utils.rad.eml;

import org.sensorhub.api.ISensorHub;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Hub-scoped registry managing dynamically uploaded EML runtime plugins.
 */
public final class EmlRuntimeRegistry {
    private static final Logger logger = LoggerFactory.getLogger(EmlRuntimeRegistry.class);
    private static final long MAX_ARCHIVE_BYTES = 256L * 1024L * 1024L;

    private static final Map<ISensorHub, EmlRuntimeRegistry> HUB_REGISTRIES = new WeakHashMap<>();
    private static final EmlRuntimeRegistry DEFAULT_REGISTRY = new EmlRuntimeRegistry();
    private static final AtomicLong EXTRACT_SEQUENCE = new AtomicLong();

    private final Object installLock = new Object();
    private final CopyOnWriteArrayList<Consumer<EmlRuntimeStatus>> listeners = new CopyOnWriteArrayList<>();
    private volatile EmlLoadedRuntime activeRuntime;
    private volatile EmlAlarmAssessmentAlgorithm activeBuiltInAlgorithm;
    private volatile EmlRuntimeStatus currentStatus = EmlRuntimeStatus.notLoaded("");

    EmlRuntimeRegistry() {}

    public static synchronized EmlRuntimeRegistry forHub(ISensorHub hub) {
        if (hub == null)
            return DEFAULT_REGISTRY;
        return HUB_REGISTRIES.computeIfAbsent(hub, ignored -> new EmlRuntimeRegistry());
    }

    public boolean isLoaded() {
        return (activeRuntime != null || activeBuiltInAlgorithm != null) && currentStatus.loaded();
    }

    public EmlRuntimeStatus getStatus() {
        return currentStatus;
    }

    public void addStatusListener(Consumer<EmlRuntimeStatus> listener) {
        if (listener != null)
            listeners.addIfAbsent(listener);
    }

    public void removeStatusListener(Consumer<EmlRuntimeStatus> listener) {
        if (listener != null)
            listeners.remove(listener);
    }

    public EmlRuntimeStatus installFromArchive(String fileName, Path archivePath) throws Exception {
        if (!EmlArchiveExtractor.isSupportedArchiveName(fileName)) {
            String msg = "Unsupported EML plugin file type: " + fileName;
            recordFailure(msg);
            throw new IllegalArgumentException(msg);
        }
        if (archivePath == null || !Files.isRegularFile(archivePath)) {
            String msg = "EML plugin archive does not exist: " + fileName;
            recordFailure(msg);
            throw new IOException(msg);
        }
        long size = Files.size(archivePath);
        if (size <= 0 || size > MAX_ARCHIVE_BYTES) {
            String msg = "Invalid EML plugin archive size (" + size + " bytes)";
            recordFailure(msg);
            throw new IOException(msg);
        }

        String sha256 = sha256Hex(archivePath);
        String archiveVerificationMode;
        try {
            archiveVerificationMode = EmlLoadedRuntime.verifyEmlArchiveSupplyChainPolicy(archivePath, fileName, sha256);
        } catch (Exception e) {
            recordFailure(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            throw e;
        }
        EmlRuntimeStatus activatedStatus;
        synchronized (installLock) {
            EmlLoadedRuntime current = activeRuntime;
            if (current != null && sha256.equals(current.getStatus().sha256())
                    && fileName.equals(current.getStatus().fileName())
                    && archiveVerificationMode.equals(current.getStatus().verificationMode())) {
                return current.getStatus();
            }

            String configuredDataTmp = System.getProperty("oscar.data.tmpdir");
            String baseTmpDir = (configuredDataTmp != null && !configuredDataTmp.isBlank())
                    ? configuredDataTmp
                    : System.getProperty("java.io.tmpdir");
            Path tempBase = Paths.get(baseTmpDir, "oscar-eml-runtime");
            EmlArchiveExtractor.ensurePrivateDirectory(tempBase);
            String dirToken = (sha256.length() >= 16 ? sha256.substring(0, 16) : sha256)
                    + "-" + EXTRACT_SEQUENCE.incrementAndGet();
            Path extractDir = tempBase.resolve(dirToken);

            EmlLoadedRuntime nextRuntime;
            try {
                var bundle = EmlArchiveExtractor.extract(archivePath, fileName, extractDir);
                nextRuntime = EmlLoadedRuntime.open(fileName, sha256, bundle, archiveVerificationMode);
            } catch (Exception e) {
                EmlArchiveExtractor.deleteRecursivelyQuietly(extractDir);
                recordFailure(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
                throw e;
            }

            EmlLoadedRuntime retired = activeRuntime;
            EmlAlarmAssessmentAlgorithm retiredBuiltIn = activeBuiltInAlgorithm;
            activeBuiltInAlgorithm = null;
            activeRuntime = nextRuntime;
            activatedStatus = nextRuntime.getStatus();
            currentStatus = activatedStatus;
            logger.info("Activated EML runtime plugin '{}' (version={}, model={}, sha256={}, verification={})",
                    fileName,
                    activatedStatus.versionId(),
                    activatedStatus.collimatedModelId(),
                    sha256,
                    activatedStatus.verificationMode());

            if (retired != null) {
                retired.close();
            }
            if (retiredBuiltIn != null) {
                retiredBuiltIn.close();
            }
        }
        notifyListeners(activatedStatus);
        return activatedStatus;
    }

    /**
     * Installs an in-memory {@link EmlAlarmAssessmentAlgorithm} (used by the ephemeral
     * Hands-On Training Sandbox when no external EML plugin archive has been uploaded).
     * Any subsequent {@link #installFromArchive(String, Path)} supersedes this instance.
     */
    public EmlRuntimeStatus installInMemoryAlgorithm(String fileName, EmlAlarmAssessmentAlgorithm algorithm) {
        if (algorithm == null) {
            throw new IllegalArgumentException("algorithm must not be null");
        }
        EmlRuntimeStatus activatedStatus;
        synchronized (installLock) {
            EmlLoadedRuntime retired = activeRuntime;
            EmlAlarmAssessmentAlgorithm retiredBuiltIn = activeBuiltInAlgorithm;
            activeRuntime = null;
            activeBuiltInAlgorithm = algorithm;
            activatedStatus = new EmlRuntimeStatus(
                    true,
                    fileName != null ? fileName : "sandbox-eml-assessor",
                    "0000000000000000000000000000000000000000000000000000000000000000",
                    algorithm.getVersionId(),
                    algorithm.getCollimatedModelId(),
                    algorithm.getUncollimatedModelId(),
                    java.time.Instant.now(),
                    "");
            currentStatus = activatedStatus;
            if (retired != null) {
                retired.close();
            }
            if (retiredBuiltIn != null) {
                retiredBuiltIn.close();
            }
        }
        notifyListeners(activatedStatus);
        return activatedStatus;
    }

    public EmlEvaluationResult evaluate(EmlLaneParameters params, Stream<String> occupancyLines) throws Exception {
        EmlLoadedRuntime runtime = activeRuntime;
        if (runtime != null) {
            return runtime.evaluate(params, occupancyLines);
        }
        EmlAlarmAssessmentAlgorithm builtIn = activeBuiltInAlgorithm;
        if (builtIn != null) {
            return builtIn.evaluate(params, occupancyLines);
        }
        return null;
    }

    public void unload() {
        EmlRuntimeStatus unloadedStatus;
        synchronized (installLock) {
            EmlLoadedRuntime retired = activeRuntime;
            EmlAlarmAssessmentAlgorithm retiredBuiltIn = activeBuiltInAlgorithm;
            activeRuntime = null;
            activeBuiltInAlgorithm = null;
            unloadedStatus = EmlRuntimeStatus.notLoaded("");
            currentStatus = unloadedStatus;
            if (retired != null)
                retired.close();
            if (retiredBuiltIn != null)
                retiredBuiltIn.close();
        }
        notifyListeners(unloadedStatus);
    }

    private void recordFailure(String message) {
        if (activeRuntime == null) {
            currentStatus = EmlRuntimeStatus.notLoaded(message);
        } else {
            EmlRuntimeStatus active = activeRuntime.getStatus();
            currentStatus = new EmlRuntimeStatus(
                    true,
                    active.fileName(),
                    active.sha256(),
                    active.versionId(),
                    active.collimatedModelId(),
                    active.uncollimatedModelId(),
                    active.loadedAt(),
                    "Reload rejected: " + message,
                    active.verificationMode());
        }
        notifyListeners(currentStatus);
    }

    private void notifyListeners(EmlRuntimeStatus status) {
        for (Consumer<EmlRuntimeStatus> listener : listeners) {
            try {
                listener.accept(status);
            } catch (Exception e) {
                logger.warn("EML status listener threw exception", e);
            }
        }
    }

    private static String sha256Hex(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[16_384];
        try (InputStream in = Files.newInputStream(file)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                digest.update(buf, 0, n);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
