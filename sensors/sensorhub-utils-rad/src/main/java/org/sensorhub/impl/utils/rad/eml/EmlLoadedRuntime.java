package org.sensorhub.impl.utils.rad.eml;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.CodeSigner;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.stream.Stream;

/**
 * Isolated dynamically loaded EML runtime backed by a dedicated URLClassLoader.
 * Supports both the public {@link EmlAlarmAssessmentAlgorithm} SPI (including
 * zero-dependency standalone assessment JARs) and the external LLNL ERNIE VM-250
 * runtime contract.
 */
public final class EmlLoadedRuntime implements AutoCloseable {
    private static final java.util.regex.Pattern ARCHIVE_VERSION_PATTERN = java.util.regex.Pattern.compile(
            "(?<![0-9A-Za-z])v?(\\d{1,6}\\.\\d{1,6}(?:\\.\\d{1,6})?(?:-[A-Za-z0-9._-]{1,48})?)");
    public static final String ENV_DISABLE_UNSIGNED_JARS = "OSCAR_DISABLE_UNSIGNED_JAR_EXTENSIONS";
    public static final String PROP_DISABLE_UNSIGNED_JARS = "oscar.extensions.disableUnsignedJars";
    public static final String ENV_ALLOW_UNSIGNED_EXTENSIONS = "OSCAR_ALLOW_UNSIGNED_EXTENSIONS";
    public static final String PROP_ALLOW_UNSIGNED_EXTENSIONS = "oscar.extensions.allowUnsigned";
    public static final String ENV_ALLOWED_EXTENSION_SHA256 = "OSCAR_ALLOWED_EXTENSION_SHA256";
    public static final String PROP_ALLOWED_EXTENSION_SHA256 = "oscar.extensions.allowedSha256";
    public static final String ENV_EML_ALLOWED_SHA256 = "OSCAR_EML_ALLOWED_SHA256";
    public static final String PROP_EML_ALLOWED_SHA256 = "oscar.eml.allowedSha256";
    public static final String ENV_EML_SIGNING_PUBKEY = "OSCAR_EML_SIGNING_PUBKEY";
    public static final String PROP_EML_SIGNING_PUBKEY = "oscar.eml.signingPubkey";
    public static final String ENV_EML_TRUSTED_CERT_SHA256 = "OSCAR_EML_TRUSTED_CERT_SHA256";
    public static final String PROP_EML_TRUSTED_CERT_SHA256 = "oscar.eml.trustedCertSha256";
    public static final String ENV_EML_POOL_TIMEOUT_MS = "OSCAR_EML_POOL_TIMEOUT_MS";
    public static final String PROP_EML_POOL_TIMEOUT_MS = "oscar.eml.poolTimeoutMs";
    public static final String ENV_EML_EVAL_TIMEOUT_MS = "OSCAR_EML_EVAL_TIMEOUT_MS";
    public static final String PROP_EML_EVAL_TIMEOUT_MS = "oscar.eml.evalTimeoutMs";

    private static final Logger logger = LoggerFactory.getLogger(EmlLoadedRuntime.class);
    private static final Object GLOBAL_INIT_LOCK = new Object();
    private static final int MAX_POOL_SIZE_PER_MODE = 4;
    private static final int MAX_SOURCES = 256;
    private static final long DEFAULT_POOL_TIMEOUT_MS = 5_000L;
    private static final long DEFAULT_EVAL_TIMEOUT_MS = 10_000L;

    private final Path extractedRoot;
    private final Path configDir;
    private final Path collimatedModelFile;
    private final Path uncollimatedModelFile;
    private final Path metricCsvFile;
    private final URLClassLoader classLoader;
    private final EmlRuntimeStatus status;
    private final EmlAlarmAssessmentAlgorithm customAlgorithm;

    private final Class<?> docReaderCls;
    private final Method createReaderMethod;
    private final Method loadFileMethod;
    private final Class<?> laneDbCls;
    private final Class<?> dailyLoaderCls;
    private final Constructor<?> dailyLoaderCtor;
    private final Method setDefaultIntervalsMethod;
    private final Method setDefaultOccupancyHoldinMethod;
    private final Method setBatchModeMethod;
    private final Method loadFirstOccupancyMethod;

    private final Class<?> analysisCls;
    private final Class<?> vm250AnalysisCls;
    private final Class<?> classifierCls;
    private final Constructor<?> classifierCtor;
    private final Method getFeatureNamesMethod;
    private final Method setClassifierMethod;
    private final Method processRecordMethod;
    private final Method allocateResultMethod;

    private final Class<?> internalRecordCls;
    private final Method getLaneMethod;
    private final Method setPanelsMethod;
    private final Method setLaneWidthMethod;
    private final Constructor<?> vm250RecordCtor;
    private final Constructor<?> resultsCtor;
    private final Method setPortIdMethod;
    private final Method setLaneIdLongMethod;
    private final Method setLaneIdIntMethod;

    private final Method getResultMethod;
    private final Method isFallbackMethod;
    private final Method getExceptionMethod;
    private final Method getReleaseProbabilityMethod;
    private final Method getInvestigateProbabilityMethod;
    private final Method getErnieGammaAlertMethod;
    private final Method getErnieNeutronAlertMethod;
    private final Method getVehicleClassMethod;
    private final Method getVehicleLengthMethod;
    private final Method getYellowLightMessageMethod;
    private final Method getVersionIdMethod;
    private final Method getModelIdMethod;
    private final Method getThresholdsMethod;
    private final Method getPortIdMethod;
    private final Method getLaneIdMethod;
    private final Method getDateTimeMethod;
    private final Method getSegmentIdMethod;
    private final Method getRpmResultMethod;
    private final Method getRpmGammaAlertMethod;
    private final Method getRpmNeutronAlertMethod;
    private final Method getRpmScanErrorMethod;
    private final Method getNumberOfSourcesMethod;
    private final Method getSourceMethod;
    private final Method getOverallSourceMethod;

    private final Object laneDatabase;
    private final Object collimatedLaneDef;
    private final Object uncollimatedLaneDef;

    private final ArrayBlockingQueue<Object> collimatedPool = new ArrayBlockingQueue<>(MAX_POOL_SIZE_PER_MODE);
    private final ArrayBlockingQueue<Object> uncollimatedPool = new ArrayBlockingQueue<>(MAX_POOL_SIZE_PER_MODE);
    private final AtomicInteger collimatedCreated = new AtomicInteger();
    private final AtomicInteger uncollimatedCreated = new AtomicInteger();

    private final long acquireTimeoutMs;
    private final long evalTimeoutMs;
    private final ExecutorService evalExecutor;

    private final ReentrantReadWriteLock lifecycleLock = new ReentrantReadWriteLock();
    private volatile boolean closed = false;

    private EmlLoadedRuntime(
            String archiveFileName,
            String sha256,
            EmlArchiveExtractor.ExtractedBundle bundle,
            String archiveVerificationMode) throws Exception {
        this.extractedRoot = bundle.rootDir();
        this.configDir = bundle.configDir();

        // Initialize timeouts from system properties / environment variables with safe defaults
        this.acquireTimeoutMs = getTimeoutProperty(ENV_EML_POOL_TIMEOUT_MS, PROP_EML_POOL_TIMEOUT_MS, DEFAULT_POOL_TIMEOUT_MS);
        this.evalTimeoutMs = getTimeoutProperty(ENV_EML_EVAL_TIMEOUT_MS, PROP_EML_EVAL_TIMEOUT_MS, DEFAULT_EVAL_TIMEOUT_MS);
        AtomicInteger evalThreadSeq = new AtomicInteger(1);
        this.evalExecutor = new ThreadPoolExecutor(
                0,
                MAX_POOL_SIZE_PER_MODE * 2 + 4,
                60L,
                TimeUnit.SECONDS,
                new SynchronousQueue<>(),
                r -> {
                    Thread t = new Thread(r, "eml-eval-" + evalThreadSeq.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                });

        String effectiveVerificationMode;
        try {
            effectiveVerificationMode = verifyJarExtensionPolicy(
                    bundle.jarFiles(), archiveFileName, sha256, archiveVerificationMode);
        } catch (Throwable t) {
            this.evalExecutor.shutdownNow();
            throw t;
        }

        URL[] urls = new URL[bundle.jarFiles().size()];
        for (int i = 0; i < bundle.jarFiles().size(); i++) {
            urls[i] = bundle.jarFiles().get(i).toUri().toURL();
        }
        this.classLoader = new URLClassLoader(urls, EmlLoadedRuntime.class.getClassLoader());

        ClassLoader prev = Thread.currentThread().getContextClassLoader();
        Thread.currentThread().setContextClassLoader(this.classLoader);
        try {
            synchronized (GLOBAL_INIT_LOCK) {
                EmlAlarmAssessmentAlgorithm discoveredCustom = discoverCustomAlgorithm(classLoader, extractedRoot, configDir);
                if (discoveredCustom != null) {
                    this.customAlgorithm = discoveredCustom;
                    this.customAlgorithm.initialize(extractedRoot);
                    String ver = safeString(this.customAlgorithm.getVersionId()).trim();
                    if (ver.isEmpty()) {
                        ver = "1.0.0";
                    }
                    String collModel = safeString(this.customAlgorithm.getCollimatedModelId()).trim();
                    if (collModel.isEmpty()) {
                        collModel = this.customAlgorithm.getClass().getSimpleName();
                    }
                    String uncollModel = safeString(this.customAlgorithm.getUncollimatedModelId()).trim();
                    if (uncollModel.isEmpty()) {
                        uncollModel = collModel;
                    }
                    this.collimatedModelFile = null;
                    this.uncollimatedModelFile = null;
                    this.metricCsvFile = null;
                    this.docReaderCls = null;
                    this.createReaderMethod = null;
                    this.loadFileMethod = null;
                    this.laneDbCls = null;
                    this.dailyLoaderCls = null;
                    this.dailyLoaderCtor = null;
                    this.setDefaultIntervalsMethod = null;
                    this.setDefaultOccupancyHoldinMethod = null;
                    this.setBatchModeMethod = null;
                    this.loadFirstOccupancyMethod = null;
                    this.analysisCls = null;
                    this.vm250AnalysisCls = null;
                    this.classifierCls = null;
                    this.classifierCtor = null;
                    this.getFeatureNamesMethod = null;
                    this.setClassifierMethod = null;
                    this.processRecordMethod = null;
                    this.allocateResultMethod = null;
                    this.internalRecordCls = null;
                    this.getLaneMethod = null;
                    this.setPanelsMethod = null;
                    this.setLaneWidthMethod = null;
                    this.vm250RecordCtor = null;
                    this.resultsCtor = null;
                    this.setPortIdMethod = null;
                    this.setLaneIdLongMethod = null;
                    this.setLaneIdIntMethod = null;
                    this.getResultMethod = null;
                    this.isFallbackMethod = null;
                    this.getExceptionMethod = null;
                    this.getReleaseProbabilityMethod = null;
                    this.getInvestigateProbabilityMethod = null;
                    this.getErnieGammaAlertMethod = null;
                    this.getErnieNeutronAlertMethod = null;
                    this.getVehicleClassMethod = null;
                    this.getVehicleLengthMethod = null;
                    this.getYellowLightMessageMethod = null;
                    this.getVersionIdMethod = null;
                    this.getModelIdMethod = null;
                    this.getThresholdsMethod = null;
                    this.getPortIdMethod = null;
                    this.getLaneIdMethod = null;
                    this.getDateTimeMethod = null;
                    this.getSegmentIdMethod = null;
                    this.getRpmResultMethod = null;
                    this.getRpmGammaAlertMethod = null;
                    this.getRpmNeutronAlertMethod = null;
                    this.getRpmScanErrorMethod = null;
                    this.getNumberOfSourcesMethod = null;
                    this.getSourceMethod = null;
                    this.getOverallSourceMethod = null;
                    this.laneDatabase = null;
                    this.collimatedLaneDef = null;
                    this.uncollimatedLaneDef = null;
                    this.status = new EmlRuntimeStatus(
                            true,
                            archiveFileName,
                            sha256,
                            ver,
                            collModel,
                            uncollModel,
                            Instant.now(),
                            "",
                            effectiveVerificationMode);
                } else {
                    this.customAlgorithm = null;
                    this.collimatedModelFile = resolveModelFile(configDir, true);
                    this.uncollimatedModelFile = resolveModelFile(configDir, false);
                    this.metricCsvFile = configDir.resolve("CMU_metric.csv");
                    if (!Files.isRegularFile(metricCsvFile)) {
                        throw new IOException("EML config directory is missing CMU_metric.csv");
                    }
                    if (!Files.isRegularFile(configDir.resolve("vm250LaneDatabase.xml"))) {
                        throw new IOException("EML config directory is missing vm250LaneDatabase.xml");
                    }

                    // Fail-closed XML pre-scan to reject DOCTYPE/ENTITY before invoking LLNL DocumentReader
                    EmlArchiveExtractor.rejectXmlEntityDeclarations(configDir.resolve("vm250LaneDatabase.xml"));

                    this.docReaderCls = Class.forName("gov.llnl.utility.xml.bind.DocumentReader", true, classLoader);
                    this.createReaderMethod = docReaderCls.getMethod("create", Class.class);
                    this.loadFileMethod = docReaderCls.getMethod("loadFile", Path.class);

                    this.laneDbCls = Class.forName("gov.llnl.ernie.data.LaneDatabase", true, classLoader);
                    Class<?> vm250LaneDbCls = Class.forName("gov.llnl.ernie.vm250.VM250LaneDatabase", true, classLoader);
                    Class<?> laneDefCls = Class.forName("gov.llnl.ernie.data.LaneDefinition", true, classLoader);

                    Object laneDbReader = createReaderMethod.invoke(null, laneDbCls);
                    this.laneDatabase = loadFileMethod.invoke(laneDbReader, configDir.resolve("vm250LaneDatabase.xml"));

                    Object foundCollimated = null;
                    Object foundUncollimated = null;
                    Iterable<?> defs = (Iterable<?>) vm250LaneDbCls.getMethod("getDefaultLanes").invoke(laneDatabase);
                    Method isCollMethod = laneDefCls.getMethod("isCollimated");
                    for (Object def : defs) {
                        boolean coll = (boolean) isCollMethod.invoke(def);
                        if (coll && foundCollimated == null)
                            foundCollimated = def;
                        else if (!coll && foundUncollimated == null)
                            foundUncollimated = def;
                    }
                    if (foundCollimated == null && foundUncollimated == null) {
                        throw new IllegalStateException("vm250LaneDatabase.xml defined no default lanes");
                    }
                    this.collimatedLaneDef = foundCollimated != null ? foundCollimated : foundUncollimated;
                    this.uncollimatedLaneDef = foundUncollimated != null ? foundUncollimated : foundCollimated;

                    this.dailyLoaderCls = Class.forName("gov.llnl.ernie.vm250.tools.DailyFileLoader", true, classLoader);
                    this.dailyLoaderCtor = dailyLoaderCls.getConstructor(laneDbCls);
                    this.setDefaultIntervalsMethod = dailyLoaderCls.getMethod("setDefaultIntervals", int.class);
                    this.setDefaultOccupancyHoldinMethod = dailyLoaderCls.getMethod("setDefaultOccupancyHoldin", int.class);
                    this.setBatchModeMethod = dailyLoaderCls.getMethod("setBatchMode", boolean.class);
                    this.loadFirstOccupancyMethod = dailyLoaderCls.getMethod("loadFirstOccupancy", Stream.class);

                    this.analysisCls = Class.forName("gov.llnl.ernie.Analysis", true, classLoader);
                    this.vm250AnalysisCls = Class.forName("gov.llnl.ernie.vm250.VM250Analysis", true, classLoader);
                    this.classifierCls = Class.forName("gov.llnl.ernie.classifier.Classifier", true, classLoader);
                    this.classifierCtor = classifierCls.getConstructor(String.class, String.class);
                    this.getFeatureNamesMethod = findOptionalMethod(classifierCls, "getFeatureNames");
                    this.setClassifierMethod = vm250AnalysisCls.getMethod("setClassifier", classifierCls);

                    Class<?> recordIface = Class.forName("gov.llnl.ernie.data.Record", true, classLoader);
                    Class<?> analysisResultCls = Class.forName("gov.llnl.ernie.AnalysisResult", true, classLoader);
                    this.processRecordMethod = analysisCls.getMethod("processRecord", recordIface);
                    this.allocateResultMethod = analysisCls.getMethod("allocateResult");

                    this.internalRecordCls = Class.forName("gov.llnl.ernie.vm250.data.VM250RecordInternal", true, classLoader);
                    Class<?> laneImplCls = Class.forName("gov.llnl.ernie.data.LaneImpl", true, classLoader);
                    Class<?> vm250RecordCls = Class.forName("gov.llnl.ernie.vm250.data.VM250Record", true, classLoader);
                    this.getLaneMethod = internalRecordCls.getMethod("getLane");
                    this.setPanelsMethod = laneImplCls.getMethod("setPanels", int.class);
                    this.setLaneWidthMethod = laneImplCls.getMethod("setLaneWidth", double.class);
                    this.vm250RecordCtor = vm250RecordCls.getConstructor(internalRecordCls);

                    Class<?> resultsCls = Class.forName("gov.llnl.ernie.api.Results", true, classLoader);
                    this.resultsCtor = resultsCls.getDeclaredConstructor(analysisCls, analysisResultCls);
                    this.resultsCtor.setAccessible(true);
                    this.setPortIdMethod = findOptionalMethod(resultsCls, "setPortID", String.class);
                    this.setLaneIdLongMethod = findOptionalMethod(resultsCls, "setLaneID", long.class);
                    this.setLaneIdIntMethod = findOptionalMethod(resultsCls, "setLaneID", int.class);

                    this.getResultMethod = resultsCls.getMethod("getResult");
                    this.isFallbackMethod = resultsCls.getMethod("isFallback");
                    this.getExceptionMethod = resultsCls.getMethod("getException");
                    this.getReleaseProbabilityMethod = resultsCls.getMethod("getReleaseProbability");
                    this.getInvestigateProbabilityMethod = resultsCls.getMethod("getInvestigateProbability");
                    this.getErnieGammaAlertMethod = resultsCls.getMethod("getERNIEGammaAlert");
                    this.getErnieNeutronAlertMethod = resultsCls.getMethod("getERNIENeutronAlert");
                    this.getVehicleClassMethod = resultsCls.getMethod("getVehicleClass");
                    this.getVehicleLengthMethod = resultsCls.getMethod("getVehicleLength");
                    this.getYellowLightMessageMethod = resultsCls.getMethod("getYellowLightMessage");
                    this.getVersionIdMethod = resultsCls.getMethod("getVersionID");
                    this.getModelIdMethod = resultsCls.getMethod("getModelID");
                    this.getThresholdsMethod = findOptionalMethod(resultsCls, "getThresholds");
                    this.getPortIdMethod = resultsCls.getMethod("getPortID");
                    this.getLaneIdMethod = resultsCls.getMethod("getLaneID");
                    this.getDateTimeMethod = resultsCls.getMethod("getDateTime");
                    this.getSegmentIdMethod = resultsCls.getMethod("getSegmentId");
                    this.getRpmResultMethod = resultsCls.getMethod("getRPMResult");
                    this.getRpmGammaAlertMethod = resultsCls.getMethod("getRPMGammaAlert");
                    this.getRpmNeutronAlertMethod = resultsCls.getMethod("getRPMNeutronAlert");
                    this.getRpmScanErrorMethod = resultsCls.getMethod("getRPMScanError");
                    this.getNumberOfSourcesMethod = resultsCls.getMethod("getNumberOfSources");
                    this.getSourceMethod = resultsCls.getMethod("getSource", int.class);
                    this.getOverallSourceMethod = resultsCls.getMethod("getOverallSource");

                    // Pre-warm one collimated analyzer immediately to validate XML + classifier weights on upload
                    Object initialAnalyzer = createAnalyzerInstance(true);
                    String detectedVersion = detectVersionId(initialAnalyzer, archiveFileName);
                    String detectedCollimatedModel = detectModelId(initialAnalyzer, collimatedModelFile);
                    String uncollimatedModelHint = stripExtension(uncollimatedModelFile.getFileName().toString());
                    collimatedCreated.set(1);
                    collimatedPool.offer(initialAnalyzer);

                    this.status = new EmlRuntimeStatus(
                            true,
                            archiveFileName,
                            sha256,
                            detectedVersion,
                            detectedCollimatedModel,
                            uncollimatedModelHint,
                            Instant.now(),
                            "",
                            effectiveVerificationMode);
                }
            }
        } catch (Throwable t) {
            this.evalExecutor.shutdownNow();
            try {
                this.classLoader.close();
            } catch (IOException ignored) {
            }
            EmlArchiveExtractor.deleteRecursivelyQuietly(this.extractedRoot);
            if (t instanceof InvocationTargetException ite && ite.getCause() instanceof Exception cause)
                throw cause;
            if (t instanceof Exception ex)
                throw ex;
            throw new RuntimeException(t);
        } finally {
            Thread.currentThread().setContextClassLoader(prev);
        }
    }

    public static EmlLoadedRuntime open(String archiveFileName, String sha256, EmlArchiveExtractor.ExtractedBundle bundle)
            throws Exception {
        return new EmlLoadedRuntime(archiveFileName, sha256, bundle, EmlRuntimeStatus.MODE_AUDIT_ONLY);
    }

    public static EmlLoadedRuntime open(
            String archiveFileName,
            String sha256,
            EmlArchiveExtractor.ExtractedBundle bundle,
            String verificationMode) throws Exception {
        return new EmlLoadedRuntime(archiveFileName, sha256, bundle, verificationMode);
    }

    public EmlRuntimeStatus getStatus() {
        return status;
    }

    public EmlEvaluationResult evaluate(EmlLaneParameters params, Stream<String> occupancyLines) throws Exception {
        lifecycleLock.readLock().lock();
        try {
            if (closed)
                throw new IllegalStateException("EML runtime has been closed");

            if (customAlgorithm != null) {
                return runBoundedEvaluation(params, () -> customAlgorithm.evaluate(params, occupancyLines), null, false);
            }

            // Acquire pooled analyzer with bounded wait so a slow occupancy never deadlocks other lanes
            final Object analyzer;
            try {
                analyzer = borrowAnalyzer(params.collimated());
            } catch (TimeoutException te) {
                logger.warn("EML analyzer pool acquisition timed out after {}ms on lane {}: failing closed to INVESTIGATE",
                        acquireTimeoutMs, params.portId());
                return fallbackInvestigateResult(params, te.toString());
            } catch (LinkageError | AssertionError | StackOverflowError err) {
                logger.warn("EML analyzer initialization failed with non-fatal error on lane {}: {}",
                        params.portId(), err.getMessage());
                return fallbackInvestigateResult(params, err.toString());
            }

            return runBoundedEvaluation(params, () -> evaluateWithAnalyzer(params, occupancyLines, analyzer), analyzer, params.collimated());
        } finally {
            lifecycleLock.readLock().unlock();
        }
    }

    private EmlEvaluationResult runBoundedEvaluation(
            EmlLaneParameters params,
            Callable<EmlEvaluationResult> task,
            Object borrowedAnalyzer,
            boolean collimated) throws Exception {
        AtomicBoolean timedOut = new AtomicBoolean(false);
        Future<EmlEvaluationResult> future;
        try {
            future = evalExecutor.submit(() -> {
                ClassLoader prev = Thread.currentThread().getContextClassLoader();
                Thread.currentThread().setContextClassLoader(classLoader);
                try {
                    return task.call();
                } finally {
                    if (borrowedAnalyzer != null) {
                        if (timedOut.get()) {
                            AtomicInteger created = collimated ? collimatedCreated : uncollimatedCreated;
                            created.decrementAndGet();
                        } else {
                            returnAnalyzer(collimated, borrowedAnalyzer);
                        }
                    }
                    Thread.currentThread().setContextClassLoader(prev);
                }
            });
        } catch (RejectedExecutionException ree) {
            if (borrowedAnalyzer != null) {
                returnAnalyzer(collimated, borrowedAnalyzer);
            }
            logger.warn("EML evaluation executor saturated on lane {}: failing closed to INVESTIGATE", params.portId());
            return fallbackInvestigateResult(params, ree.toString());
        }

        try {
            return future.get(evalTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException te) {
            timedOut.set(true);
            future.cancel(true);
            logger.warn("EML evaluation timed out after {}ms on lane {}: failing closed to INVESTIGATE",
                    evalTimeoutMs, params.portId());
            return fallbackInvestigateResult(params, "EML evaluation timed out after " + evalTimeoutMs + " ms");
        } catch (ExecutionException ee) {
            Throwable cause = ee.getCause() != null ? ee.getCause() : ee;
            if (cause instanceof InvocationTargetException ite && ite.getCause() != null) {
                cause = ite.getCause();
            }
            if (cause instanceof LinkageError || cause instanceof AssertionError || cause instanceof StackOverflowError) {
                logger.warn("EML evaluation failed with non-fatal error on lane {}: {}", params.portId(), cause.getMessage());
                return fallbackInvestigateResult(params, cause.toString());
            }
            if (cause instanceof Exception ex) {
                throw ex;
            }
            if (cause instanceof Error err) {
                throw err;
            }
            throw new RuntimeException(cause);
        } catch (InterruptedException ie) {
            timedOut.set(true);
            future.cancel(true);
            Thread.currentThread().interrupt();
            return fallbackInvestigateResult(params, "EML evaluation interrupted");
        }
    }

    private EmlEvaluationResult evaluateWithAnalyzer(
            EmlLaneParameters params,
            Stream<String> occupancyLines,
            Object analyzer) throws Exception {
        try {
            Object loader = dailyLoaderCtor.newInstance(laneDatabase);
            setDefaultIntervalsMethod.invoke(loader, params.intervals());
            setDefaultOccupancyHoldinMethod.invoke(loader, params.occupancyHoldin());
            setBatchModeMethod.invoke(loader, false);

            Object internal = loadFirstOccupancyMethod.invoke(loader, occupancyLines);
            if (internal == null) {
                return null;
            }

            Object lane = getLaneMethod.invoke(internal);
            setPanelsMethod.invoke(lane, 4);
            Object laneDef = params.collimated() ? collimatedLaneDef : uncollimatedLaneDef;
            invokeAssignLane(lane, laneDef);
            setLaneWidthMethod.invoke(lane, params.laneWidth());

            Object vm250Rec = vm250RecordCtor.newInstance(internal);
            Object analysisRes;
            synchronized (analyzer) {
                try {
                    analysisRes = processRecordMethod.invoke(analyzer, vm250Rec);
                } catch (InvocationTargetException ite) {
                    Throwable cause = ite.getCause() != null ? ite.getCause() : ite;
                    logger.debug("EML processRecord reported analysis fallback on lane {}: {}",
                            params.portId(), cause.getMessage());
                    return fallbackInvestigateResult(params, cause.toString());
                }
                Object results = resultsCtor.newInstance(analyzer, analysisRes);
                if (setPortIdMethod != null)
                    setPortIdMethod.invoke(results, params.portId());
                if (setLaneIdLongMethod != null)
                    setLaneIdLongMethod.invoke(results, (long) params.laneId());
                else if (setLaneIdIntMethod != null)
                    setLaneIdIntMethod.invoke(results, params.laneId());
                return toPureResult(results, params);
            }
        } catch (InvocationTargetException ite) {
            Throwable cause = ite.getCause();
            if (cause instanceof LinkageError || cause instanceof AssertionError || cause instanceof StackOverflowError) {
                logger.warn("EML evaluation failed with non-fatal error on lane {}: {}", params.portId(), cause.getMessage());
                return fallbackInvestigateResult(params, cause.toString());
            }
            if (cause instanceof Exception ex)
                throw ex;
            throw ite;
        }
    }

    private EmlEvaluationResult fallbackInvestigateResult(EmlLaneParameters params, String errorMessage) {
        String versionId = status != null ? status.versionId() : "unknown";
        String modelUsed = status != null
                ? (params.collimated() ? status.collimatedModelId() : status.uncollimatedModelId())
                : "EML";
        return new EmlEvaluationResult(
                versionId,
                modelUsed,
                0.05,
                params.portId(),
                params.laneId(),
                System.currentTimeMillis(),
                0L,
                "ALARM",
                false,
                false,
                false,
                "INVESTIGATE",
                true,
                errorMessage != null ? errorMessage : "",
                1.0,
                0.0,
                false,
                false,
                0,
                0.0,
                "",
                List.of(),
                null);
    }

    private Object borrowAnalyzer(boolean collimated) throws Exception {
        ArrayBlockingQueue<Object> pool = collimated ? collimatedPool : uncollimatedPool;
        AtomicInteger created = collimated ? collimatedCreated : uncollimatedCreated;

        Object existing = pool.poll();
        if (existing != null)
            return existing;

        while (true) {
            int current = created.get();
            if (current >= MAX_POOL_SIZE_PER_MODE) {
                Object pooled = pool.poll(acquireTimeoutMs, TimeUnit.MILLISECONDS);
                if (pooled == null) {
                    throw new TimeoutException("Timed out waiting " + acquireTimeoutMs + " ms for EML analyzer pool");
                }
                return pooled;
            }
            if (created.compareAndSet(current, current + 1)) {
                try {
                    return createAnalyzerInstance(collimated);
                } catch (Throwable e) {
                    created.decrementAndGet();
                    throw e;
                }
            }
        }
    }

    private void returnAnalyzer(boolean collimated, Object analyzer) {
        ArrayBlockingQueue<Object> pool = collimated ? collimatedPool : uncollimatedPool;
        pool.offer(analyzer);
    }

    private Object createAnalyzerInstance(boolean collimated) throws Exception {
        synchronized (GLOBAL_INIT_LOCK) {
            // Fail-closed XML pre-scan to reject DOCTYPE/ENTITY before invoking LLNL DocumentReader
            EmlArchiveExtractor.rejectXmlEntityDeclarations(configDir.resolve("vm250Analysis.xml"));

            Object analysisReader = createReaderMethod.invoke(null, analysisCls);
            Object analysis = loadFileMethod.invoke(analysisReader, configDir.resolve("vm250Analysis.xml"));
            Path modelFile = collimated ? collimatedModelFile : uncollimatedModelFile;
            Object classifier = classifierCtor.newInstance(
                    modelFile.toAbsolutePath().toString(),
                    metricCsvFile.toAbsolutePath().toString());
            if (getFeatureNamesMethod != null) {
                getFeatureNamesMethod.invoke(classifier);
            }
            setClassifierMethod.invoke(analysis, classifier);
            return analysis;
        }
    }

    private String detectVersionId(Object initialAnalyzer, String archiveFileName) {
        try {
            Class<?> ctxImplCls = Class.forName("gov.llnl.ernie.data.AnalysisContextualInfoImpl", true, classLoader);
            Object ctx = ctxImplCls.getConstructor().newInstance();
            Method verMethod = findOptionalDeclaredOrPublic(ctxImplCls, "getVersionID");
            if (verMethod != null) {
                String ver = safeString(verMethod.invoke(ctx)).trim();
                if (!ver.isEmpty())
                    return ver;
            }
        } catch (Throwable ignored) {
        }
        try {
            Object emptyResults = resultsCtor.newInstance(initialAnalyzer, allocateResultMethod.invoke(initialAnalyzer));
            String ver = safeString(getVersionIdMethod.invoke(emptyResults)).trim();
            if (!ver.isEmpty())
                return ver;
        } catch (Throwable ignored) {
        }
        if (archiveFileName != null) {
            java.util.regex.Matcher m = ARCHIVE_VERSION_PATTERN.matcher(archiveFileName);
            if (m.find())
                return m.group(1);
        }
        return "unknown";
    }

    private String detectModelId(Object initialAnalyzer, Path modelFile) {
        try {
            Method getModelName = findOptionalDeclaredOrPublic(initialAnalyzer.getClass(), "getModelName");
            if (getModelName != null) {
                String model = safeString(getModelName.invoke(initialAnalyzer)).trim();
                if (!model.isEmpty())
                    return model;
            }
        } catch (Throwable ignored) {
        }
        try {
            Object emptyResults = resultsCtor.newInstance(initialAnalyzer, allocateResultMethod.invoke(initialAnalyzer));
            String model = safeString(getModelIdMethod.invoke(emptyResults)).trim();
            if (!model.isEmpty())
                return model;
        } catch (Throwable ignored) {
        }
        return stripExtension(modelFile.getFileName().toString());
    }

    private EmlEvaluationResult toPureResult(Object results, EmlLaneParameters params) throws Exception {
        String versionId = safeString(getVersionIdMethod.invoke(results));
        String modelId = safeString(getModelIdMethod.invoke(results));
        double primaryThreshold = extractPrimaryThreshold(results);

        String portId = safeString(getPortIdMethod.invoke(results));
        if (portId.isEmpty())
            portId = params.portId();
        long laneId = toLong(getLaneIdMethod.invoke(results), params.laneId());
        long dateTimeMillis = extractEpochMillis(getDateTimeMethod.invoke(results));
        long segmentId = toLong(getSegmentIdMethod.invoke(results), 0L);

        Object rpmResObj = getRpmResultMethod.invoke(results);
        String rpmResult = rpmResObj != null ? rpmResObj.toString() : "NONE";
        boolean rpmGamma = Boolean.TRUE.equals(getRpmGammaAlertMethod.invoke(results));
        boolean rpmNeutron = Boolean.TRUE.equals(getRpmNeutronAlertMethod.invoke(results));
        boolean rpmScanError = Boolean.TRUE.equals(getRpmScanErrorMethod.invoke(results));

        Object resObj = getResultMethod.invoke(results);
        String action = resObj != null ? resObj.toString() : "NONE";
        boolean fallback = Boolean.TRUE.equals(isFallbackMethod.invoke(results));
        Object excObj = getExceptionMethod.invoke(results);
        String excMessage = excObj != null ? excObj.toString() : "";

        double releaseProb = toDouble(getReleaseProbabilityMethod.invoke(results), 0.0);
        double investigateProb = toDouble(getInvestigateProbabilityMethod.invoke(results), 0.0);
        boolean ernieGamma = Boolean.TRUE.equals(getErnieGammaAlertMethod.invoke(results));
        boolean ernieNeutron = Boolean.TRUE.equals(getErnieNeutronAlertMethod.invoke(results));
        int vehicleClass = (int) toLong(getVehicleClassMethod.invoke(results), 0L);
        double vehicleLength = toDouble(getVehicleLengthMethod.invoke(results), 0.0);
        String yellowLightMsg = safeString(getYellowLightMessageMethod.invoke(results));

        long rawNumSources = toLong(getNumberOfSourcesMethod.invoke(results), 0L);
        int numSources;
        if (rawNumSources < 0L) {
            logger.warn("EML reported negative source count ({}), clamping to 0", rawNumSources);
            numSources = 0;
        } else if (rawNumSources > MAX_SOURCES) {
            logger.warn("EML reported {} sources, clamping to maximum of {}", rawNumSources, MAX_SOURCES);
            numSources = MAX_SOURCES;
        } else {
            numSources = (int) rawNumSources;
        }
        List<EmlSourceBreakdown> sources = new ArrayList<>(numSources);
        for (int i = 0; i < numSources; i++) {
            Object src = getSourceMethod.invoke(results, i);
            if (src != null)
                sources.add(extractSource(src, modelId));
        }

        Object overallObj = getOverallSourceMethod.invoke(results);
        EmlSourceBreakdown overall = overallObj != null ? extractSource(overallObj, modelId) : null;

        return new EmlEvaluationResult(
                versionId,
                modelId,
                primaryThreshold,
                portId,
                laneId,
                dateTimeMillis,
                segmentId,
                rpmResult,
                rpmGamma,
                rpmNeutron,
                rpmScanError,
                action,
                fallback,
                excMessage,
                investigateProb,
                releaseProb,
                ernieGamma,
                ernieNeutron,
                vehicleClass,
                vehicleLength,
                yellowLightMsg,
                sources,
                overall);
    }

    private EmlSourceBreakdown extractSource(Object src, String fallbackModelId) throws Exception {
        Class<?> cls = src.getClass();
        String sourceType = safeString(invokeDeclaredOrPublic(src, cls, "getSourceType"));
        Method classifierMethod = findOptionalDeclaredOrPublic(cls, "getClassifierUsed");
        String classifierUsed = classifierMethod != null ? safeString(classifierMethod.invoke(src)) : fallbackModelId;
        if (classifierUsed.isEmpty())
            classifierUsed = fallbackModelId;

        double x1 = toDouble(invokeDeclaredOrPublic(src, cls, "getxLocation1"), 0.0);
        double x2 = toDouble(invokeDeclaredOrPublic(src, cls, "getxLocation2"), 0.0);
        double y = toDouble(invokeDeclaredOrPublic(src, cls, "getyLocation"), 0.0);
        double z = toDouble(invokeDeclaredOrPublic(src, cls, "getzLocation"), 0.0);
        double nonEmit = toDouble(invokeDeclaredOrPublic(src, cls, "getProbabilityNonEmitting"), 0.0);
        double norm = toDouble(invokeDeclaredOrPublic(src, cls, "getProbabilityNORM"), 0.0);
        double threat = toDouble(invokeDeclaredOrPublic(src, cls, "getProbabilityThreat"), 0.0);

        return new EmlSourceBreakdown(sourceType, classifierUsed, x1, x2, y, z, nonEmit, norm, threat);
    }

    private double extractPrimaryThreshold(Object results) {
        if (getThresholdsMethod == null)
            return 0.05;
        try {
            Object thresholds = getThresholdsMethod.invoke(results);
            if (thresholds == null)
                return 0.05;
            Method getPrimary = findOptionalDeclaredOrPublic(thresholds.getClass(), "getPrimary");
            if (getPrimary != null)
                return toDouble(getPrimary.invoke(thresholds), 0.05);
        } catch (Exception ignored) {
        }
        return 0.05;
    }

    private static long extractEpochMillis(Object dateTimeObj) {
        if (dateTimeObj == null)
            return System.currentTimeMillis();
        if (dateTimeObj instanceof Instant instant)
            return instant.toEpochMilli();
        if (dateTimeObj instanceof Number num)
            return num.longValue();
        try {
            Method toEpochMilli = dateTimeObj.getClass().getMethod("toEpochMilli");
            return toLong(toEpochMilli.invoke(dateTimeObj), System.currentTimeMillis());
        } catch (Exception ignored) {
            return System.currentTimeMillis();
        }
    }

    private static void invokeAssignLane(Object lane, Object laneDef) throws Exception {
        for (Method m : lane.getClass().getMethods()) {
            if ("assign".equals(m.getName()) && m.getParameterCount() == 1
                    && m.getParameterTypes()[0].isInstance(laneDef)) {
                m.invoke(lane, laneDef);
                return;
            }
        }
    }

    private static Object invokeDeclaredOrPublic(Object target, Class<?> cls, String name) throws Exception {
        Method m = findOptionalDeclaredOrPublic(cls, name);
        return m != null ? m.invoke(target) : null;
    }

    private static Method findOptionalDeclaredOrPublic(Class<?> cls, String name, Class<?>... params) {
        try {
            Method m = cls.getDeclaredMethod(name, params);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException ignored) {
            try {
                Method m = cls.getMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored2) {
                return null;
            }
        }
    }

    private static Method findOptionalMethod(Class<?> cls, String name, Class<?>... params) {
        try {
            return cls.getMethod(name, params);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    private static Path resolveModelFile(Path configDir, boolean collimated) throws IOException {
        List<String> candidates = collimated
                ? List.of("multi_site_collimated.txt", "uber_SSL_model_collimated.txt")
                : List.of("multi_site_uncollimated.txt", "uber_SSL_model_uncollimated.txt");
        for (String name : candidates) {
            Path p = configDir.resolve(name);
            if (Files.isRegularFile(p))
                return p;
        }
        String suffix = collimated ? "_collimated.txt" : "_uncollimated.txt";
        try (Stream<Path> list = Files.list(configDir)) {
            Path dynamic = list.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(suffix))
                    .findFirst()
                    .orElse(null);
            if (dynamic != null)
                return dynamic;
        }
        throw new IOException("EML config directory is missing " + (collimated ? "collimated" : "uncollimated") + " classifier model");
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static String safeString(Object o) {
        return o == null ? "" : o.toString();
    }

    private static double toDouble(Object o, double fallback) {
        if (o instanceof Number n)
            return n.doubleValue();
        return fallback;
    }

    private static long toLong(Object o, long fallback) {
        if (o instanceof Number n)
            return n.longValue();
        return fallback;
    }

    private static EmlAlarmAssessmentAlgorithm discoverCustomAlgorithm(
            URLClassLoader classLoader,
            Path extractedRoot,
            Path configDir) throws Exception {
        ServiceLoader<EmlAlarmAssessmentAlgorithm> loader = ServiceLoader.load(EmlAlarmAssessmentAlgorithm.class, classLoader);
        for (EmlAlarmAssessmentAlgorithm impl : loader) {
            return impl;
        }

        String className = resolveCustomAlgorithmClassName(classLoader, extractedRoot, configDir);
        if (className == null || className.isBlank()) {
            return null;
        }
        Class<?> rawCls = Class.forName(className.trim(), true, classLoader);
        Object instance = rawCls.getDeclaredConstructor().newInstance();
        if (instance instanceof EmlAlarmAssessmentAlgorithm typed) {
            return typed;
        }
        return new ReflectiveCustomAlgorithmAdapter(instance);
    }

    private static String resolveCustomAlgorithmClassName(
            URLClassLoader classLoader,
            Path extractedRoot,
            Path configDir) throws IOException {
        List<Path> propCandidates = List.of(
                configDir.resolve(EmlAlarmAssessmentAlgorithm.DESCRIPTOR_FILENAME),
                extractedRoot.resolve(EmlAlarmAssessmentAlgorithm.DESCRIPTOR_FILENAME),
                extractedRoot.resolve("META-INF").resolve(EmlAlarmAssessmentAlgorithm.DESCRIPTOR_FILENAME));
        for (Path p : propCandidates) {
            if (Files.isRegularFile(p)) {
                Properties props = new Properties();
                try (InputStream in = Files.newInputStream(p)) {
                    props.load(in);
                }
                String cls = props.getProperty("class");
                if (cls != null && !cls.isBlank()) {
                    return cls.trim();
                }
            }
        }

        URL propUrl = classLoader.findResource("META-INF/" + EmlAlarmAssessmentAlgorithm.DESCRIPTOR_FILENAME);
        if (propUrl == null) {
            propUrl = classLoader.findResource(EmlAlarmAssessmentAlgorithm.DESCRIPTOR_FILENAME);
        }
        if (propUrl != null) {
            Properties props = new Properties();
            try (InputStream in = propUrl.openStream()) {
                props.load(in);
            }
            String cls = props.getProperty("class");
            if (cls != null && !cls.isBlank()) {
                return cls.trim();
            }
        }

        Path extractedSpi = extractedRoot.resolve("META-INF").resolve("services")
                .resolve(EmlAlarmAssessmentAlgorithm.class.getName());
        if (Files.isRegularFile(extractedSpi)) {
            for (String line : Files.readAllLines(extractedSpi, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                    return trimmed;
                }
            }
        }

        Enumeration<URL> manifests = classLoader.findResources("META-INF/MANIFEST.MF");
        while (manifests.hasMoreElements()) {
            URL url = manifests.nextElement();
            try (InputStream in = url.openStream()) {
                Manifest mf = new Manifest(in);
                String attr = mf.getMainAttributes().getValue(EmlAlarmAssessmentAlgorithm.MANIFEST_CLASS_ATTRIBUTE);
                if (attr != null && !attr.isBlank()) {
                    return attr.trim();
                }
            } catch (IOException ignored) {
            }
        }
        Path extractedManifest = extractedRoot.resolve("META-INF").resolve("MANIFEST.MF");
        if (Files.isRegularFile(extractedManifest)) {
            try (InputStream in = Files.newInputStream(extractedManifest)) {
                Manifest mf = new Manifest(in);
                String attr = mf.getMainAttributes().getValue(EmlAlarmAssessmentAlgorithm.MANIFEST_CLASS_ATTRIBUTE);
                if (attr != null && !attr.isBlank()) {
                    return attr.trim();
                }
            }
        }
        return null;
    }

    private static final class ReflectiveCustomAlgorithmAdapter implements EmlAlarmAssessmentAlgorithm {
        private final Object delegate;
        private final Method initMethod;
        private final Method versionMethod;
        private final Method collModelMethod;
        private final Method uncollModelMethod;
        private final Method evalTypedMethod;
        private final Method evalMapMethod;
        private final Method closeMethod;

        ReflectiveCustomAlgorithmAdapter(Object delegate) throws NoSuchMethodException {
            this.delegate = delegate;
            Class<?> cls = delegate.getClass();
            this.initMethod = findOptionalDeclaredOrPublic(cls, "initialize", Path.class);
            this.versionMethod = findOptionalDeclaredOrPublic(cls, "getVersionId");
            this.collModelMethod = findOptionalDeclaredOrPublic(cls, "getCollimatedModelId");
            this.uncollModelMethod = findOptionalDeclaredOrPublic(cls, "getUncollimatedModelId");
            this.evalTypedMethod = findOptionalDeclaredOrPublic(cls, "evaluate", EmlLaneParameters.class, List.class);
            this.evalMapMethod = findOptionalDeclaredOrPublic(cls, "evaluate", Map.class, List.class);
            this.closeMethod = findOptionalDeclaredOrPublic(cls, "close");
            if (this.evalTypedMethod == null && this.evalMapMethod == null) {
                throw new NoSuchMethodException(cls.getName()
                        + " must implement EmlAlarmAssessmentAlgorithm or define evaluate(Map<String,Object>, List<String>)");
            }
        }

        @Override
        public void initialize(Path extractedPluginRoot) throws Exception {
            if (initMethod != null) {
                initMethod.invoke(delegate, extractedPluginRoot);
            }
        }

        @Override
        public String getVersionId() {
            if (versionMethod != null) {
                try {
                    return safeString(versionMethod.invoke(delegate));
                } catch (Exception ignored) {
                }
            }
            return "1.0.0";
        }

        @Override
        public String getCollimatedModelId() {
            if (collModelMethod != null) {
                try {
                    return safeString(collModelMethod.invoke(delegate));
                } catch (Exception ignored) {
                }
            }
            return delegate.getClass().getSimpleName();
        }

        @Override
        public String getUncollimatedModelId() {
            if (uncollModelMethod != null) {
                try {
                    return safeString(uncollModelMethod.invoke(delegate));
                } catch (Exception ignored) {
                }
            }
            return getCollimatedModelId();
        }

        @Override
        @SuppressWarnings("unchecked")
        public EmlEvaluationResult evaluate(EmlLaneParameters laneParameters, List<String> dailyFileLines) throws Exception {
            Object raw;
            if (evalTypedMethod != null) {
                raw = evalTypedMethod.invoke(delegate, laneParameters, dailyFileLines);
            } else {
                Map<String, Object> paramMap = new LinkedHashMap<>();
                paramMap.put("portId", laneParameters.portId());
                paramMap.put("laneId", laneParameters.laneId());
                paramMap.put("collimated", laneParameters.collimated());
                paramMap.put("laneWidth", laneParameters.laneWidth());
                paramMap.put("intervals", laneParameters.intervals());
                paramMap.put("occupancyHoldin", laneParameters.occupancyHoldin());
                raw = evalMapMethod.invoke(delegate, paramMap, dailyFileLines);
            }
            if (raw == null) {
                return null;
            }
            if (raw instanceof EmlEvaluationResult eval) {
                return eval;
            }
            if (raw instanceof Map<?, ?> map) {
                return mapToEvaluationResult((Map<String, Object>) map, laneParameters);
            }
            throw new IllegalStateException("Unsupported return type from custom alarm assessment algorithm: " + raw.getClass());
        }

        private EmlEvaluationResult mapToEvaluationResult(Map<String, Object> m, EmlLaneParameters params) {
            String ver = safeString(m.getOrDefault("versionId", getVersionId()));
            String defaultModel = params.collimated() ? getCollimatedModelId() : getUncollimatedModelId();
            String model = safeString(m.getOrDefault("modelId", defaultModel));
            double threshold = toDouble(m.get("primaryThreshold"), 0.05);
            String portId = safeString(m.getOrDefault("portId", params.portId()));
            long laneId = toLong(m.get("laneId"), params.laneId());
            long dtMillis = toLong(m.get("dateTimeEpochMillis"), System.currentTimeMillis());
            long segId = toLong(m.get("segmentId"), 0L);
            String rpmRes = safeString(m.getOrDefault("rpmResult", "ALARM"));
            boolean rpmGamma = Boolean.TRUE.equals(m.get("rpmGammaAlert"));
            boolean rpmNeutron = Boolean.TRUE.equals(m.get("rpmNeutronAlert"));
            boolean rpmScanErr = Boolean.TRUE.equals(m.get("rpmScanError"));
            String decision = safeString(m.getOrDefault("result", m.getOrDefault("decision", "INVESTIGATE")));
            boolean fallback = Boolean.TRUE.equals(m.get("fallback"));
            String excMsg = safeString(m.get("exceptionMessage"));
            double relProb = toDouble(m.get("releaseProbability"), "RELEASE".equalsIgnoreCase(decision) ? 1.0 : 0.0);
            double invProb = toDouble(m.get("investigateProbability"), Math.max(0.0, 1.0 - relProb));
            boolean ernieGamma = Boolean.TRUE.equals(m.get("ernieGammaAlert"));
            boolean ernieNeutron = Boolean.TRUE.equals(m.get("ernieNeutronAlert"));
            int vehClass = (int) toLong(m.get("vehicleClass"), 0L);
            double vehLen = toDouble(m.get("vehicleLength"), 0.0);
            String yellowMsg = safeString(m.get("yellowLightMessage"));

            String overallSourceType = safeString(m.getOrDefault("overallSourceType",
                    "RELEASE".equalsIgnoreCase(decision) ? "NORM" : "Threat"));
            double probNonEmit = toDouble(m.get("probabilityNonEmitting"), 0.0);
            double probNorm = toDouble(m.get("probabilityNORM"), "RELEASE".equalsIgnoreCase(decision) ? relProb : 0.0);
            double probThreat = toDouble(m.get("probabilityThreat"), invProb);
            EmlSourceBreakdown overall = new EmlSourceBreakdown(
                    overallSourceType, model, 0.0, 0.0, 0.0, 0.0, probNonEmit, probNorm, probThreat);
            return new EmlEvaluationResult(
                    ver, model, threshold, portId, laneId, dtMillis, segId,
                    rpmRes, rpmGamma, rpmNeutron, rpmScanErr, decision, fallback, excMsg,
                    invProb, relProb, ernieGamma, ernieNeutron, vehClass, vehLen, yellowMsg,
                    List.of(overall), overall);
        }

        @Override
        public void close() {
            if (closeMethod != null) {
                try {
                    closeMethod.invoke(delegate);
                } catch (Exception ignored) {
                }
            }
        }
    }

    @Override
    public void close() {
        lifecycleLock.writeLock().lock();
        try {
            if (closed)
                return;
            closed = true;
            evalExecutor.shutdownNow();
            collimatedPool.clear();
            uncollimatedPool.clear();
            if (customAlgorithm != null) {
                try {
                    customAlgorithm.close();
                } catch (Exception e) {
                    logger.debug("Error closing custom alarm assessment algorithm", e);
                }
            }
            try {
                classLoader.close();
            } catch (IOException e) {
                logger.debug("Error closing retired EML URLClassLoader", e);
            }
            EmlArchiveExtractor.deleteRecursivelyQuietly(extractedRoot);
        } finally {
            lifecycleLock.writeLock().unlock();
        }
    }

    /**
     * Returns {@code true} when unsigned runtime JAR extensions are explicitly disabled by
     * {@code OSCAR_DISABLE_UNSIGNED_JAR_EXTENSIONS=true} (or {@code OSCAR_ALLOW_UNSIGNED_EXTENSIONS=false}).
     */
    public static boolean isUnsignedJarExtensionsDisabled() {
        String disableProp = System.getProperty(PROP_DISABLE_UNSIGNED_JARS);
        if (disableProp != null && !disableProp.isBlank()) {
            return Boolean.parseBoolean(disableProp.trim());
        }
        String disableEnv = System.getenv(ENV_DISABLE_UNSIGNED_JARS);
        if (disableEnv != null && !disableEnv.isBlank()) {
            return Boolean.parseBoolean(disableEnv.trim());
        }
        String allowProp = System.getProperty(PROP_ALLOW_UNSIGNED_EXTENSIONS);
        if (allowProp != null && !allowProp.isBlank()) {
            return "false".equalsIgnoreCase(allowProp.trim()) || "0".equals(allowProp.trim());
        }
        String allowEnv = System.getenv(ENV_ALLOW_UNSIGNED_EXTENSIONS);
        if (allowEnv != null && !allowEnv.isBlank()) {
            return "false".equalsIgnoreCase(allowEnv.trim()) || "0".equals(allowEnv.trim());
        }
        return false;
    }

    /**
     * Returns the optional SHA-256 allowlist configured via {@code OSCAR_ALLOWED_EXTENSION_SHA256}
     * (or {@code -Doscar.extensions.allowedSha256}). When non-empty, only JAR extensions whose
     * archive or JAR SHA-256 matches an entry in this set may be uploaded or loaded.
     */
    public static Set<String> configuredAllowedExtensionSha256() {
        return parseSha256Set(System.getProperty(PROP_ALLOWED_EXTENSION_SHA256), System.getenv(ENV_ALLOWED_EXTENSION_SHA256));
    }

    /**
     * Returns the EML-specific SHA-256 allowlist ({@code OSCAR_EML_ALLOWED_SHA256}) merged with
     * any global extension allowlist ({@code OSCAR_ALLOWED_EXTENSION_SHA256}).
     */
    public static Set<String> configuredAllowedEmlSha256() {
        Set<String> merged = new LinkedHashSet<>(configuredAllowedExtensionSha256());
        merged.addAll(parseSha256Set(System.getProperty(PROP_EML_ALLOWED_SHA256), System.getenv(ENV_EML_ALLOWED_SHA256)));
        return merged;
    }

    /**
     * Returns the optional Ed25519 public key file path configured via {@code OSCAR_EML_SIGNING_PUBKEY}
     * (or {@code -Doscar.eml.signingPubkey}), or {@code null} when Ed25519 signature pinning is not enabled.
     */
    public static Path configuredEmlSigningPubkeyPath() {
        String raw = System.getProperty(PROP_EML_SIGNING_PUBKEY);
        if (raw == null || raw.isBlank()) {
            raw = System.getenv(ENV_EML_SIGNING_PUBKEY);
        }
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return Paths.get(raw.trim()).toAbsolutePath().normalize();
    }

    /**
     * Returns the optional X.509 certificate SHA-256 fingerprints configured via {@code OSCAR_EML_TRUSTED_CERT_SHA256}
     * (or {@code -Doscar.eml.trustedCertSha256}). Comma or whitespace separated list of 64-hex digests matching
     * either the signer X.509 certificate DER SHA-256 or its SPKI SHA-256.
     */
    public static Set<String> configuredTrustedCertSha256() {
        return parseSha256Set(System.getProperty(PROP_EML_TRUSTED_CERT_SHA256), System.getenv(ENV_EML_TRUSTED_CERT_SHA256));
    }

    private static Set<String> parseSha256Set(String propVal, String envVal) {
        String raw = (propVal != null && !propVal.isBlank()) ? propVal : envVal;
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        Set<String> allowed = new LinkedHashSet<>();
        for (String tok : raw.split("[,\\s;]+")) {
            String clean = tok.trim().toLowerCase(Locale.ROOT);
            if (clean.matches("^[0-9a-f]{64}$")) {
                allowed.add(clean);
            }
        }
        return allowed;
    }

    /**
     * Enforces optional fail-closed EML archive supply-chain controls BEFORE extraction or classloading:
     * <ul>
     *   <li>When {@code OSCAR_EML_SIGNING_PUBKEY} is configured, verifies the detached Ed25519 signature
     *       at {@code <archivePath>.sig} (raw 64-byte or base64).</li>
     *   <li>When {@code OSCAR_EML_ALLOWED_SHA256} (or {@code OSCAR_ALLOWED_EXTENSION_SHA256}) is configured,
     *       requires the archive SHA-256 to match an approved digest.</li>
     * </ul>
     *
     * @return the achieved verification mode ({@code ed25519-signed}, {@code sha256-allowlist}, or {@code audit-only}).
     */
    public static String verifyEmlArchiveSupplyChainPolicy(Path archivePath, String archiveName, String archiveSha256)
            throws IOException {
        String normSha = archiveSha256 != null ? archiveSha256.trim().toLowerCase(Locale.ROOT) : sha256Hex(archivePath);
        boolean ed25519Verified = false;
        Path pubKeyPath = configuredEmlSigningPubkeyPath();
        if (pubKeyPath != null) {
            Path sigPath = archivePath.resolveSibling(archivePath.getFileName().toString() + ".sig");
            verifyDetachedEd25519Signature(archivePath, sigPath, pubKeyPath, archiveName);
            ed25519Verified = true;
            logger.info("[SECURITY AUDIT] Verified Ed25519 signature for EML plugin '{}' (sha256={}).",
                    archiveName, normSha);
        }

        Set<String> allowedDigests = configuredAllowedEmlSha256();
        boolean allowlisted = !allowedDigests.isEmpty() && allowedDigests.contains(normSha);
        if (!allowedDigests.isEmpty() && !allowlisted) {
            throw new SecurityException("EML plugin archive '" + archiveName
                    + "' (sha256=" + normSha + ") is not in " + ENV_EML_ALLOWED_SHA256
                    + " / " + ENV_ALLOWED_EXTENSION_SHA256 + " allowlist.");
        }
        if (ed25519Verified) {
            return EmlRuntimeStatus.MODE_ED25519_SIGNED;
        }
        if (allowlisted) {
            return EmlRuntimeStatus.MODE_SHA256_ALLOWLIST;
        }
        return EmlRuntimeStatus.MODE_AUDIT_ONLY;
    }

    private static void verifyDetachedEd25519Signature(
            Path archivePath, Path sigPath, Path pubKeyPath, String archiveName) throws IOException {
        if (!Files.isRegularFile(pubKeyPath)) {
            throw new SecurityException("Configured " + ENV_EML_SIGNING_PUBKEY
                    + " file does not exist: " + pubKeyPath);
        }
        if (!Files.isRegularFile(sigPath)) {
            throw new SecurityException("EML plugin archive '" + archiveName
                    + "' is missing required detached Ed25519 signature '" + sigPath.getFileName()
                    + "' (required by " + ENV_EML_SIGNING_PUBKEY + ").");
        }
        try {
            PublicKey pubKey = loadEd25519PublicKey(pubKeyPath);
            byte[] rawSig = Files.readAllBytes(sigPath);
            byte[] sigBytes = decodeEd25519SignatureBytes(rawSig);
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(pubKey);
            byte[] buf = new byte[65_536];
            try (InputStream in = Files.newInputStream(archivePath)) {
                int n;
                while ((n = in.read(buf)) >= 0) {
                    verifier.update(buf, 0, n);
                }
            }
            if (!verifier.verify(sigBytes)) {
                throw new SecurityException("Ed25519 signature verification FAILED for EML plugin archive '"
                        + archiveName + "' (" + ENV_EML_SIGNING_PUBKEY + ").");
            }
        } catch (SecurityException se) {
            throw se;
        } catch (Exception e) {
            throw new SecurityException("Ed25519 signature verification failed for EML plugin archive '"
                    + archiveName + "': " + e.getMessage(), e);
        }
    }

    private static PublicKey loadEd25519PublicKey(Path pubKeyPath) throws Exception {
        String pem = Files.readString(pubKeyPath, StandardCharsets.UTF_8);
        String body = pem
                .replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replaceAll("\\s+", "");
        byte[] der = Base64.getDecoder().decode(body);
        return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(der));
    }

    private static byte[] decodeEd25519SignatureBytes(byte[] raw) {
        if (raw.length == 64) {
            return raw;
        }
        String text = new String(raw, StandardCharsets.UTF_8).trim().replaceAll("\\s+", "");
        byte[] decoded = Base64.getDecoder().decode(text);
        if (decoded.length != 64) {
            throw new SecurityException("Invalid Ed25519 signature length (" + decoded.length + " bytes; expected 64)");
        }
        return decoded;
    }

    /**
     * Enforces JAR integrity, entry path safety, optional SHA-256 allowlisting, and the
     * {@code OSCAR_DISABLE_UNSIGNED_JAR_EXTENSIONS} kill-switch before loading extension JARs
     * into a {@link URLClassLoader}.
     */
    public static void verifyJarExtensionPolicy(List<Path> jarFiles, String archiveName, String archiveSha256)
            throws IOException {
        verifyJarExtensionPolicy(jarFiles, archiveName, archiveSha256, EmlRuntimeStatus.MODE_AUDIT_ONLY);
    }

    private static String verifyJarExtensionPolicy(
            List<Path> jarFiles, String archiveName, String archiveSha256, String archiveVerificationMode)
            throws IOException {
        if (jarFiles == null || jarFiles.isEmpty()) {
            return archiveVerificationMode != null ? archiveVerificationMode : EmlRuntimeStatus.MODE_AUDIT_ONLY;
        }
        boolean disableUnsigned = isUnsignedJarExtensionsDisabled();
        Set<String> allowedDigests = configuredAllowedEmlSha256();
        Set<String> trustedCertFingerprints = configuredTrustedCertSha256();
        boolean trustCertsEnabled = !trustedCertFingerprints.isEmpty();
        String normArchiveSha = archiveSha256 != null ? archiveSha256.trim().toLowerCase(Locale.ROOT) : "";
        boolean archiveAllowlisted = !normArchiveSha.isEmpty() && allowedDigests.contains(normArchiveSha);
        boolean ed25519Verified = EmlRuntimeStatus.MODE_ED25519_SIGNED.equals(archiveVerificationMode);
        boolean allJarsSigned = true;
        boolean allJarsTrustedByCert = trustCertsEnabled;

        for (Path jarPath : jarFiles) {
            String jarSha = sha256Hex(jarPath);
            boolean jarAllowlisted = archiveAllowlisted || allowedDigests.contains(jarSha);
            if (!allowedDigests.isEmpty() && !jarAllowlisted) {
                throw new SecurityException("Runtime extension JAR '" + jarPath.getFileName()
                        + "' (sha256=" + jarSha + ") is not in " + ENV_EML_ALLOWED_SHA256
                        + " / " + ENV_ALLOWED_EXTENSION_SHA256 + " allowlist.");
            }
            JarSignatureStatus sigStatus = inspectAndVerifyJarEntries(jarPath, trustedCertFingerprints);
            if (!sigStatus.allCodeSigned()) {
                allJarsSigned = false;
            }
            if (!sigStatus.allCodeTrustedByPinnedCert()) {
                allJarsTrustedByCert = false;
            }
            if (trustCertsEnabled && !sigStatus.allCodeTrustedByPinnedCert() && !jarAllowlisted && !ed25519Verified) {
                throw new SecurityException("Runtime extension JAR '" + jarPath.getFileName()
                        + "' is not signed by a certificate pinned in " + ENV_EML_TRUSTED_CERT_SHA256 + ".");
            }
            if (disableUnsigned) {
                boolean anchored = ed25519Verified || jarAllowlisted
                        || (trustCertsEnabled && sigStatus.allCodeTrustedByPinnedCert());
                if (!anchored) {
                    if (sigStatus.allCodeSigned()) {
                        throw new SecurityException("Signed runtime extension JAR '" + jarPath.getFileName()
                                + "' is rejected because " + ENV_DISABLE_UNSIGNED_JARS
                                + "=true requires a pinned trust anchor (" + ENV_EML_TRUSTED_CERT_SHA256 + ", "
                                + ENV_EML_SIGNING_PUBKEY + ", " + ENV_EML_ALLOWED_SHA256 + ", or "
                                + ENV_ALLOWED_EXTENSION_SHA256 + "); arbitrary self-signed certificates are not trusted.");
                    }
                    throw new SecurityException("Unsigned runtime extension JAR '" + jarPath.getFileName()
                            + "' is rejected because unsigned JAR extensions are disabled ("
                            + ENV_DISABLE_UNSIGNED_JARS + "=true). Sign the JAR with a certificate pinned in "
                            + ENV_EML_TRUSTED_CERT_SHA256 + ", verify via " + ENV_EML_SIGNING_PUBKEY
                            + ", or pin its SHA-256 in " + ENV_ALLOWED_EXTENSION_SHA256 + ".");
                }
            }
            if (!sigStatus.allCodeSigned()) {
                logger.warn("[SECURITY AUDIT] Loading unsigned runtime extension JAR '{}' from '{}' (sha256={}). "
                                + "Set {}=true with {}, {}, or {} to restrict unsigned JAR loading.",
                        jarPath.getFileName(), archiveName, jarSha,
                        ENV_DISABLE_UNSIGNED_JARS, ENV_EML_TRUSTED_CERT_SHA256,
                        ENV_EML_ALLOWED_SHA256, ENV_ALLOWED_EXTENSION_SHA256);
            }
        }
        if (ed25519Verified) {
            return EmlRuntimeStatus.MODE_ED25519_SIGNED;
        }
        if (archiveAllowlisted || !allowedDigests.isEmpty()) {
            return EmlRuntimeStatus.MODE_SHA256_ALLOWLIST;
        }
        if (allJarsSigned && (!trustCertsEnabled || allJarsTrustedByCert)) {
            return EmlRuntimeStatus.MODE_JAR_SIGNED;
        }
        return EmlRuntimeStatus.MODE_AUDIT_ONLY;
    }

    /**
     * Enforces extension JAR policy on an uploaded staging file (`.jar` directly, or a `.zip`
     * archive containing `.jar` / `.class` bytecode entries) before activation.
     */
    public static void enforceUploadedArtifactJarPolicy(String fileName, Path stagedFile) throws IOException {
        if (fileName == null || stagedFile == null || !Files.isRegularFile(stagedFile)) {
            return;
        }
        String lower = fileName.trim().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".jar")) {
            verifyJarExtensionPolicy(List.of(stagedFile), fileName, sha256Hex(stagedFile));
            return;
        }
        if (lower.endsWith(".zip") || lower.endsWith(".tar")
                || lower.endsWith(".tar.gz") || lower.endsWith(".tgz")) {
            String archiveSha = sha256Hex(stagedFile);
            boolean containsExecutableBytecode = false;
            for (String entryName : EmlArchiveExtractor.listArchiveEntryNames(stagedFile, fileName)) {
                validateSafeArchiveEntryName(entryName, fileName);
                String entryLower = entryName.toLowerCase(Locale.ROOT);
                if (entryLower.endsWith(".jar") || entryLower.endsWith(".class")) {
                    containsExecutableBytecode = true;
                }
            }
            if (!containsExecutableBytecode) {
                return;
            }
            Set<String> allowedDigests = configuredAllowedExtensionSha256();
            boolean allowlisted = allowedDigests.contains(archiveSha);
            if (!allowedDigests.isEmpty() && !allowlisted) {
                throw new SecurityException("Runtime extension archive '" + fileName
                        + "' containing JVM bytecode (sha256=" + archiveSha
                        + ") is not in " + ENV_ALLOWED_EXTENSION_SHA256 + " allowlist.");
            }
            if (isUnsignedJarExtensionsDisabled() && !allowlisted) {
                throw new SecurityException("Unsigned runtime extension archive '" + fileName
                        + "' containing JVM bytecode is rejected because "
                        + ENV_DISABLE_UNSIGNED_JARS + "=true.");
            }
            logger.warn("Accepting runtime extension archive '{}' containing JVM bytecode (sha256={}).",
                    fileName, archiveSha);
        }
    }

    private record JarSignatureStatus(boolean allCodeSigned, boolean allCodeTrustedByPinnedCert) {}

    private static JarSignatureStatus inspectAndVerifyJarEntries(Path jarPath, Set<String> trustedCertFingerprints)
            throws IOException {
        boolean sawClassOrCode = false;
        boolean allCodeSigned = true;
        boolean trustCertsEnabled = trustedCertFingerprints != null && !trustedCertFingerprints.isEmpty();
        boolean allCodeTrusted = trustCertsEnabled;
        byte[] drainBuf = new byte[8192];
        try (JarFile jarFile = new JarFile(jarPath.toFile(), true)) {
            Enumeration<JarEntry> entries = jarFile.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String name = entry.getName();
                validateSafeArchiveEntryName(name, jarPath.getFileName().toString());
                if (entry.isDirectory()) {
                    continue;
                }
                // Stream entry completely so JarFile verifies manifest/signature digests
                try (InputStream is = jarFile.getInputStream(entry)) {
                    while (is.read(drainBuf) >= 0) {
                        // consume to trigger JCA JAR signature verification
                    }
                }
                String upper = name.toUpperCase(Locale.ROOT);
                if (upper.startsWith("META-INF/")) {
                    continue;
                }
                sawClassOrCode = true;
                CodeSigner[] signers = entry.getCodeSigners();
                if (signers == null || signers.length == 0) {
                    allCodeSigned = false;
                    allCodeTrusted = false;
                } else if (trustCertsEnabled) {
                    boolean signerMatches = false;
                    for (CodeSigner cs : signers) {
                        if (matchesTrustedCertFingerprint(cs, trustedCertFingerprints)) {
                            signerMatches = true;
                            break;
                        }
                    }
                    if (!signerMatches) {
                        allCodeTrusted = false;
                    }
                }
            }
        }
        return new JarSignatureStatus(
                sawClassOrCode && allCodeSigned,
                sawClassOrCode && allCodeSigned && allCodeTrusted);
    }

    private static boolean matchesTrustedCertFingerprint(CodeSigner signer, Set<String> trustedCertFingerprints) {
        if (signer == null || signer.getSignerCertPath() == null) {
            return false;
        }
        List<? extends Certificate> certs = signer.getSignerCertPath().getCertificates();
        if (certs == null || certs.isEmpty()) {
            return false;
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (Certificate cert : certs) {
                if (cert instanceof X509Certificate x509) {
                    String certSha256 = HexFormat.of().formatHex(md.digest(x509.getEncoded()));
                    if (trustedCertFingerprints.contains(certSha256)) {
                        return true;
                    }
                    md.reset();
                    byte[] spki = x509.getPublicKey() != null ? x509.getPublicKey().getEncoded() : null;
                    if (spki != null) {
                        String spkiSha256 = HexFormat.of().formatHex(md.digest(spki));
                        if (trustedCertFingerprints.contains(spkiSha256)) {
                            return true;
                        }
                    }
                    md.reset();
                }
            }
        } catch (Exception ignored) {
            return false;
        }
        return false;
    }

    private static void validateSafeArchiveEntryName(String entryName, String archiveLabel) {
        if (entryName == null || entryName.isEmpty()
                || entryName.indexOf('\0') >= 0
                || entryName.startsWith("/")
                || entryName.startsWith("\\")
                || entryName.contains("..")) {
            throw new SecurityException("Unsafe archive entry name in '" + archiveLabel + "': " + entryName);
        }
    }

    private static String sha256Hex(Path path) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65_536];
            try (InputStream in = Files.newInputStream(path)) {
                int n;
                while ((n = in.read(buf)) >= 0) {
                    md.update(buf, 0, n);
                }
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (Exception e) {
            throw new IOException("Unable to compute SHA-256 for " + path, e);
        }
    }

    private static long getTimeoutProperty(String envVar, String sysProp, long defaultMs) {
        String val = System.getProperty(sysProp);
        if (val == null || val.isBlank()) {
            val = System.getenv(envVar);
        }
        if (val == null || val.isBlank()) {
            return defaultMs;
        }
        try {
            long ms = Long.parseLong(val.trim());
            if (ms <= 0) {
                logger.warn("Invalid timeout value for {} / {} ({}), using default {}ms", envVar, sysProp, val, defaultMs);
                return defaultMs;
            }
            return ms;
        } catch (NumberFormatException e) {
            logger.warn("Invalid timeout value for {} / {} ({}), using default {}ms", envVar, sysProp, val, defaultMs);
            return defaultMs;
        }
    }
}
