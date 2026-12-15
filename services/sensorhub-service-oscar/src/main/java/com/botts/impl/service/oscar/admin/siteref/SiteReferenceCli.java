/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.admin.siteref;

import com.botts.impl.service.oscar.admin.ModuleI18nResolver;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.util.Locale;

/**
 * Standalone CLI entrypoint packaged inside {@code sensorhub-service-oscar.jar}
 * so {@code oscar.sh site-reference} and {@code oscar.bat site-reference}
 * generate the exact same 4-level Zero-Secret Site Architecture &amp; Network
 * Reference (JSON or printable HTML/SVG) in offline or container-exec modes
 * without duplicating rendering or secret-redaction logic in shell scripts.
 */
public final class SiteReferenceCli {

    private static final Gson PRETTY_GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .setPrettyPrinting()
            .serializeNulls()
            .create();

    private SiteReferenceCli() {
    }

    public static void main(String[] args) {
        int code = run(args);
        if (code != 0) {
            System.exit(code);
        }
    }

    public static int run(String[] args) {
        Path configPath = null;
        String format = "html";
        String lang = "en";
        Path outputPath = null;
        Path stateDir = null;
        Path archiveDir = null;
        Path logDir = null;
        Path hostHealthPath = null;
        Path upsPath = null;
        Path tlsCertPath = null;
        Path uffConfigPath = null;
        String versionOverride = null;
        String deploymentModeOverride = null;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--config" -> configPath = Path.of(requireNext(args, ++i, "--config"));
                case "--format" -> format = requireNext(args, ++i, "--format").trim().toLowerCase(Locale.ROOT);
                case "--lang" -> lang = requireNext(args, ++i, "--lang").trim();
                case "--output", "-o" -> outputPath = Path.of(requireNext(args, ++i, arg));
                case "--state-dir" -> stateDir = Path.of(requireNext(args, ++i, "--state-dir"));
                case "--archive-dir" -> archiveDir = Path.of(requireNext(args, ++i, "--archive-dir"));
                case "--log-dir" -> logDir = Path.of(requireNext(args, ++i, "--log-dir"));
                case "--host-health" -> hostHealthPath = Path.of(requireNext(args, ++i, "--host-health"));
                case "--ups-status" -> upsPath = Path.of(requireNext(args, ++i, "--ups-status"));
                case "--tls-cert" -> tlsCertPath = Path.of(requireNext(args, ++i, "--tls-cert"));
                case "--uff-config" -> uffConfigPath = Path.of(requireNext(args, ++i, "--uff-config"));
                case "--version" -> versionOverride = requireNext(args, ++i, "--version");
                case "--deployment-mode" -> deploymentModeOverride = requireNext(args, ++i, "--deployment-mode");
                case "--help", "-h" -> {
                    printUsage();
                    return 0;
                }
                default -> {
                    System.err.println("Unknown option: " + arg);
                    printUsage();
                    return 2;
                }
            }
        }

        if (configPath == null) {
            Path defaultCfg = Path.of(System.getProperty("oscar.state.dir", ".")).resolve("config.json");
            if (Files.isRegularFile(defaultCfg)) {
                configPath = defaultCfg;
            } else {
                System.err.println("Error: --config <path/to/config.json> is required");
                return 2;
            }
        }
        if (!"json".equals(format) && !"html".equals(format)) {
            System.err.println("Error: --format must be 'json' or 'html'");
            return 2;
        }

        try {
            SiteReferenceCollector.CollectorPaths defaults = SiteReferenceCollector.CollectorPaths.defaults();
            Path resolvedState = stateDir != null ? stateDir
                    : (configPath.toAbsolutePath().getParent() != null ? configPath.toAbsolutePath().getParent() : defaults.stateDir());
            SiteReferenceCollector.CollectorPaths paths = new SiteReferenceCollector.CollectorPaths(
                    resolvedState,
                    archiveDir != null ? archiveDir : defaults.archiveDir(),
                    logDir != null ? logDir : defaults.logDir(),
                    hostHealthPath != null ? hostHealthPath : defaults.hostHealthStatusFile(),
                    upsPath != null ? upsPath : defaults.upsStatusFile(),
                    tlsCertPath != null ? tlsCertPath : defaults.tlsCertFile(),
                    uffConfigPath != null ? uffConfigPath : resolvedState.resolve("uff").resolve("uff-config.json")
            );

            Locale locale = ModuleI18nResolver.normalizeLocale(lang);
            SiteReferenceCollector collector = new SiteReferenceCollector(Clock.systemUTC(), paths);
            SiteReferenceCollector.CollectedSiteReference collected = collector.collectOffline(
                    configPath, locale, versionOverride, deploymentModeOverride);

            if (!collected.document().redactionVerification().verifiedZeroSecrets()) {
                System.err.println("Security gate failure: unredacted secret pattern detected in output");
                return 3;
            }

            String rendered = "json".equals(format)
                    ? PRETTY_GSON.toJson(collected.redactedJson()) + "\n"
                    : SiteReferenceHtmlRenderer.renderHtml(collected.document(), locale);

            if (outputPath != null) {
                Path abs = outputPath.toAbsolutePath().normalize();
                if (Files.isSymbolicLink(abs)) {
                    System.err.println("Refusing to write site reference to symbolic link: " + abs);
                    return 2;
                }
                if (Files.exists(abs, LinkOption.NOFOLLOW_LINKS)
                        && !Files.isRegularFile(abs, LinkOption.NOFOLLOW_LINKS)) {
                    System.err.println("Refusing to write site reference to non-regular file: " + abs);
                    return 2;
                }
                Path parent = abs.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Path realParent = parent != null ? parent.toRealPath() : Path.of(".").toRealPath();
                Path target = realParent.resolve(abs.getFileName());
                if (Files.isSymbolicLink(target)) {
                    System.err.println("Refusing to write site reference to symbolic link: " + abs);
                    return 2;
                }
                Path tmp = Files.createTempFile(realParent, ".oscar-siteref-", ".tmp");
                try {
                    Files.writeString(tmp, rendered, StandardCharsets.UTF_8);
                    try {
                        Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (Exception writeEx) {
                    Files.deleteIfExists(tmp);
                    throw writeEx;
                }
            } else {
                System.out.print(rendered);
            }
            return 0;
        } catch (Exception e) {
            System.err.println("Site reference generation failed: " + e.getMessage());
            return 1;
        }
    }

    private static String requireNext(String[] args, int idx, String flag) {
        if (idx >= args.length) {
            throw new IllegalArgumentException("Missing value for " + flag);
        }
        return args[idx];
    }

    private static void printUsage() {
        System.out.println("""
                Usage: java -cp ... com.botts.impl.service.oscar.admin.siteref.SiteReferenceCli [options]
                  --config <path>          Path to OSCAR config.json
                  --format <html|json>     Output format (default: html)
                  --lang <code|en..ur>     Locale code across 11 supported languages (default: en)
                  --output, -o <path>      Destination file (default: stdout)
                  --host-health <path>     Optional host-health status.json path
                  --ups-status <path>      Optional UPS status.json path
                  --tls-cert <path>        Optional public TLS certificate PEM path
                  --uff-config <path>      Optional Cargo UFF uff-config.json path
                  --version <ver>          Optional OSCAR version override
                  --deployment-mode <mode> Optional deployment mode override (MODE_1_AIR_GAPPED|MODE_2_LAN_FEDERATION|MODE_3_ZERO_TRUST)
                """);
    }
}
