/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.admin.siteref;

import com.botts.impl.service.oscar.admin.ModuleI18nResolver;
import com.botts.impl.service.oscar.admin.siteref.SiteReferenceModels.*;

import java.text.DecimalFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.MissingResourceException;
import java.util.ResourceBundle;

/**
 * Self-contained offline printable HTML5 renderer for OSCAR's 4-level
 * Zero-Secret Site Architecture &amp; Network Reference document across all
 * 11 supported languages (including full CSS logical-property RTL for
 * {@code ar} and {@code ur}) with zero external network dependencies.
 */
public final class SiteReferenceHtmlRenderer {

    public static final String BUNDLE_NAME =
            "com.botts.impl.service.oscar.admin.siteref.i18n.SiteReferenceMessages";

    private static final ResourceBundle.Control NO_FALLBACK_CONTROL =
            ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES);

    private SiteReferenceHtmlRenderer() {
    }

    public static String renderHtml(SiteReferenceDocument doc, Locale locale) {
        Locale norm = ModuleI18nResolver.normalizeLocale(locale);
        String lang = norm.getLanguage();
        String dir = ModuleI18nResolver.textDirection(norm);

        Level1Overview l1 = doc.level1Overview();
        Level3DeviceInventory l3 = doc.level3DeviceInventory();
        Level4Infrastructure l4 = doc.level4Infrastructure();
        RedactionVerification rv = doc.redactionVerification();

        StringBuilder h = new StringBuilder(32_768);
        h.append("<!DOCTYPE html>\n<html lang=\"").append(esc(lang)).append("\" dir=\"").append(esc(dir)).append("\">\n<head>\n");
        h.append("<meta charset=\"UTF-8\">\n");
        h.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n");
        h.append("<title>").append(esc(tr(norm, "doc.title"))).append(" — ").append(esc(l1.siteName())).append("</title>\n");
        h.append("<style>\n").append(CSS).append("\n</style>\n");
        h.append("</head>\n<body>\n");

        // Header banner
        h.append("<header class=\"doc-header\">\n");
        h.append("  <div class=\"header-main\">\n");
        h.append("    <p class=\"eyebrow\">").append(esc(tr(norm, "doc.eyebrow"))).append("</p>\n");
        h.append("    <h1>").append(esc(l1.siteName())).append(" — ").append(esc(tr(norm, "doc.title"))).append("</h1>\n");
        h.append("    <p class=\"meta\">OSCAR ").append(esc(l1.oscarVersion()))
                .append(" &middot; ").append(esc(l1.deploymentModeDetail()))
                .append(" &middot; ").append(esc(tr(norm, "meta.generated"))).append(": ").append(esc(doc.generatedAt()))
                .append("</p>\n");
        h.append("  </div>\n");
        h.append("  <div class=\"security-badge\" role=\"status\">")
                .append(esc(tr(norm, "badge.zeroSecrets"))).append("</div>\n");
        h.append("</header>\n\n<main>\n");

        // =====================================================================
        // LEVEL 1: Site & Executive Overview
        // =====================================================================
        h.append("<section id=\"level-1\" class=\"level-section\">\n");
        h.append("  <h2>1. ").append(esc(tr(norm, "level1.title"))).append("</h2>\n");
        h.append("  <p class=\"level-subtitle\">").append(esc(tr(norm, "level1.subtitle"))).append("</p>\n");

        AssetCounts ac = l1.assetCounts();
        HealthPosture hp = l1.healthPosture();
        h.append("  <div class=\"kpi-grid\">\n");
        appendKpi(h, tr(norm, "kpi.lanes"), String.valueOf(ac.lanes()), ac.operationalViews() + " " + tr(norm, "kpi.views"));
        appendKpi(h, tr(norm, "kpi.rpms"), String.valueOf(ac.rpms()), tr(norm, "kpi.ocrLanes") + ": " + ac.ocrEnabledLanes());
        appendKpi(h, tr(norm, "kpi.cameras"), String.valueOf(ac.cameras()), tr(norm, "kpi.webRelays") + ": " + ac.webRelaysEnabled() + "/" + ac.webRelaysTotal());
        appendKpi(h, tr(norm, "kpi.mobile"), String.valueOf(ac.mobileDetectors()), tr(norm, "kpi.cargoUff") + ": " + ac.cargoUffShares());
        appendKpi(h, tr(norm, "kpi.modules"), hp.modulesRunning() + "/" + ac.totalModules(), tr(norm, "kpi.errors") + ": " + hp.modulesWithErrors());
        appendKpi(h, tr(norm, "kpi.accounts"), String.valueOf(ac.accountsTotal()), tr(norm, "kpi.posture") + ": " + hp.overallStatus());
        h.append("  </div>\n");

        // Health posture bar
        h.append("  <div class=\"posture-strip\">\n");
        appendPosturePill(h, tr(norm, "posture.overall"), hp.overallStatus());
        appendPosturePill(h, tr(norm, "posture.host"), hp.hostStatus());
        appendPosturePill(h, tr(norm, "posture.storage"), hp.storageStatus());
        appendPosturePill(h, tr(norm, "posture.backup"), hp.backupStatus());
        appendPosturePill(h, tr(norm, "posture.ups"), hp.upsStatus());
        String tlsLabel = hp.tlsDaysRemaining() != null ? hp.tlsStatus() + " (" + hp.tlsDaysRemaining() + "d)" : hp.tlsStatus();
        appendPosturePill(h, tr(norm, "posture.tls"), tlsLabel);
        h.append("  </div>\n");

        // Topology SVG
        h.append("  <figure class=\"topology-figure\">\n");
        h.append("    <figcaption>").append(esc(tr(norm, "level1.topologyCaption"))).append("</figcaption>\n");
        h.append("    <div class=\"svg-wrap\">").append(l1.topologySvg() != null ? l1.topologySvg() : "").append("</div>\n");
        h.append("  </figure>\n");
        h.append("</section>\n\n");

        // =====================================================================
        // LEVEL 2: Operational Views / Gates & Lanes
        // =====================================================================
        h.append("<section id=\"level-2\" class=\"level-section\">\n");
        h.append("  <h2>2. ").append(esc(tr(norm, "level2.title"))).append("</h2>\n");
        h.append("  <p class=\"level-subtitle\">").append(esc(tr(norm, "level2.subtitle"))).append("</p>\n");
        if (doc.level2OperationalViews() == null || doc.level2OperationalViews().isEmpty()) {
            h.append("  <p class=\"empty-note\">").append(esc(tr(norm, "empty.lanes"))).append("</p>\n");
        } else {
            for (OperationalViewGroup group : doc.level2OperationalViews()) {
                h.append("  <div class=\"view-block\">\n");
                h.append("    <h3>").append(esc(tr(norm, "level2.viewHeading"))).append(": ")
                        .append(esc(group.viewKey()))
                        .append(" <span class=\"count-chip\">").append(group.laneCount()).append(" ")
                        .append(esc(tr(norm, "kpi.lanes"))).append(" &middot; ")
                        .append(group.cameraCount()).append(" ").append(esc(tr(norm, "kpi.cameras")))
                        .append("</span></h3>\n");
                h.append("    <div class=\"table-wrap\"><table>\n");
                h.append("      <caption class=\"sr-only\">").append(esc(group.viewKey())).append("</caption>\n");
                h.append("      <thead><tr>")
                        .append(th(tr(norm, "col.lane")))
                        .append(th(tr(norm, "col.rpm")))
                        .append(th(tr(norm, "col.endpoint")))
                        .append(th(tr(norm, "col.cameras")))
                        .append(th(tr(norm, "col.webrelay")))
                        .append(th(tr(norm, "col.ocr")))
                        .append(th(tr(norm, "col.eml")))
                        .append(th(tr(norm, "col.status")))
                        .append("</tr></thead>\n      <tbody>\n");
                for (LaneOperationalRow row : group.lanes()) {
                    h.append("        <tr>")
                            .append(tdStrong(row.laneName()))
                            .append(td(row.rpmType()))
                            .append(tdCode(row.rpmEndpoint()))
                            .append(td(row.cameraCount() + (row.cameraSummary().isBlank() ? "" : " (" + row.cameraSummary() + ")")))
                            .append(td(row.webRelayEnabled() ? row.webRelayMode() : "-"))
                            .append(td(row.ocrEnabled() ? tr(norm, "val.enabled") : "-"))
                            .append(td(row.emlEnabled() ? tr(norm, "val.enabled") : "-"))
                            .append(tdStatus(row.operationalHealth()))
                            .append("</tr>\n");
                }
                h.append("      </tbody>\n    </table></div>\n");
                h.append("  </div>\n");
            }
        }
        h.append("</section>\n\n");

        // =====================================================================
        // LEVEL 3: Detailed Network, Sensor & Peripheral Inventory
        // =====================================================================
        h.append("<section id=\"level-3\" class=\"level-section\">\n");
        h.append("  <h2>3. ").append(esc(tr(norm, "level3.title"))).append("</h2>\n");
        h.append("  <p class=\"level-subtitle\">").append(esc(tr(norm, "level3.subtitle"))).append("</p>\n");

        // 3.1 RPMs
        h.append("  <h3>3.1 ").append(esc(tr(norm, "level3.rpms"))).append(" (").append(l3.rpms().size()).append(")</h3>\n");
        if (l3.rpms().isEmpty()) {
            h.append("  <p class=\"empty-note\">").append(esc(tr(norm, "empty.rpms"))).append("</p>\n");
        } else {
            h.append("  <div class=\"table-wrap\"><table>\n");
            h.append("    <caption class=\"sr-only\">").append(esc(tr(norm, "level3.rpms"))).append("</caption>\n");
            h.append("    <thead><tr>")
                    .append(th(tr(norm, "col.lane"))).append(th(tr(norm, "col.views")))
                    .append(th(tr(norm, "col.driverModel"))).append(th(tr(norm, "col.hostPort")))
                    .append(th(tr(norm, "col.protocol"))).append(th(tr(norm, "col.eml")))
                    .append(th(tr(norm, "col.status"))).append("</tr></thead>\n    <tbody>\n");
            for (RpmDeviceEntry r : l3.rpms()) {
                String hpStr = formatHostPort(r.host(), r.port());
                h.append("      <tr>")
                        .append(tdStrong(r.laneName()))
                        .append(td(joinList(r.operationalViews())))
                        .append(td(r.model() + " / " + r.driver()))
                        .append(tdCode(hpStr))
                        .append(td(r.protocol()))
                        .append(td(r.emlEnabled() ? tr(norm, "val.enabled") : "-"))
                        .append(tdStatus(r.liveStatus()))
                        .append("</tr>\n");
            }
            h.append("    </tbody>\n  </table></div>\n");
        }

        // 3.2 Cameras
        h.append("  <h3>3.2 ").append(esc(tr(norm, "level3.cameras"))).append(" (").append(l3.cameras().size()).append(")</h3>\n");
        if (l3.cameras().isEmpty()) {
            h.append("  <p class=\"empty-note\">").append(esc(tr(norm, "empty.cameras"))).append("</p>\n");
        } else {
            h.append("  <div class=\"table-wrap\"><table>\n");
            h.append("    <caption class=\"sr-only\">").append(esc(tr(norm, "level3.cameras"))).append("</caption>\n");
            h.append("    <thead><tr>")
                    .append(th(tr(norm, "col.camera"))).append(th(tr(norm, "col.lane")))
                    .append(th(tr(norm, "col.type"))).append(th(tr(norm, "col.streamUrl")))
                    .append(th(tr(norm, "col.auth"))).append(th(tr(norm, "col.relay")))
                    .append(th(tr(norm, "col.ocr"))).append(th(tr(norm, "col.codecFps")))
                    .append(th(tr(norm, "col.status"))).append("</tr></thead>\n    <tbody>\n");
            for (CameraDeviceEntry c : l3.cameras()) {
                String codecMeta = formatCodecMeta(c.liveCodec(), c.liveResolution(), c.liveFps());
                h.append("      <tr>")
                        .append(tdStrong(c.cameraName()))
                        .append(td(c.parentLaneName()))
                        .append(td(c.cameraType()))
                        .append(tdCode(nonEmptyOrDash(c.sanitizedStreamUrl())))
                        .append(td(c.authConfigured() ? tr(norm, "val.configured") : tr(norm, "val.none")))
                        .append(tdCode(nonEmptyOrDash(c.mediaMtxRelayPath())))
                        .append(td(c.ocrAttached() ? tr(norm, "val.yes") : "-"))
                        .append(td(codecMeta))
                        .append(tdStatus(c.streamingHealth()))
                        .append("</tr>\n");
            }
            h.append("    </tbody>\n  </table></div>\n");
        }

        // 3.3 WebRelays
        h.append("  <h3>3.3 ").append(esc(tr(norm, "level3.webrelays"))).append(" (").append(l3.webRelays().size()).append(")</h3>\n");
        if (l3.webRelays().isEmpty()) {
            h.append("  <p class=\"empty-note\">").append(esc(tr(norm, "empty.webrelays"))).append("</p>\n");
        } else {
            h.append("  <div class=\"table-wrap\"><table>\n");
            h.append("    <caption class=\"sr-only\">").append(esc(tr(norm, "level3.webrelays"))).append("</caption>\n");
            h.append("    <thead><tr>")
                    .append(th(tr(norm, "col.lane"))).append(th(tr(norm, "col.mode")))
                    .append(th(tr(norm, "col.primaryHost"))).append(th(tr(norm, "col.ancillaryHost")))
                    .append(th(tr(norm, "col.channels"))).append(th(tr(norm, "col.auth")))
                    .append(th(tr(norm, "col.status"))).append("</tr></thead>\n    <tbody>\n");
            for (WebRelayDeviceEntry w : l3.webRelays()) {
                String status = !w.enabled() ? "DISABLED"
                        : Boolean.TRUE.equals(w.primaryReachable()) ? "ONLINE"
                        : Boolean.FALSE.equals(w.primaryReachable()) ? "OFFLINE" : "CONFIGURED";
                h.append("      <tr>")
                        .append(tdStrong(w.laneName()))
                        .append(td(w.mode()))
                        .append(tdCode(formatHostPort(w.primaryHost(), w.primaryPort())))
                        .append(tdCode(w.ancillaryEnabled() ? formatHostPort(w.ancillaryHost(), w.ancillaryPort()) : "-"))
                        .append(td(w.channelMap()))
                        .append(td(w.authConfigured() ? tr(norm, "val.configured") : tr(norm, "val.none")))
                        .append(tdStatus(status))
                        .append("</tr>\n");
            }
            h.append("    </tbody>\n  </table></div>\n");
        }

        // 3.4 Mobile & Secondary Detectors
        h.append("  <h3>3.4 ").append(esc(tr(norm, "level3.mobile"))).append(" (").append(l3.mobileAndSecondary().size()).append(")</h3>\n");
        if (l3.mobileAndSecondary().isEmpty()) {
            h.append("  <p class=\"empty-note\">").append(esc(tr(norm, "empty.mobile"))).append("</p>\n");
        } else {
            h.append("  <div class=\"table-wrap\"><table>\n");
            h.append("    <caption class=\"sr-only\">").append(esc(tr(norm, "level3.mobile"))).append("</caption>\n");
            h.append("    <thead><tr>")
                    .append(th(tr(norm, "col.name"))).append(th(tr(norm, "col.driverModel")))
                    .append(th(tr(norm, "col.endpoint"))).append(th(tr(norm, "col.gps")))
                    .append(th(tr(norm, "col.status"))).append("</tr></thead>\n    <tbody>\n");
            for (MobileSecondaryEntry m : l3.mobileAndSecondary()) {
                h.append("      <tr>")
                        .append(tdStrong(m.name()))
                        .append(td(m.model() + " (" + m.driver() + ")"))
                        .append(tdCode(nonEmptyOrDash(m.sanitizedEndpoint())))
                        .append(td(m.gpsLocationEnabled() ? tr(norm, "val.enabled") : "-"))
                        .append(tdStatus(m.state()))
                        .append("</tr>\n");
            }
            h.append("    </tbody>\n  </table></div>\n");
        }

        // 3.5 Cargo UFF SMB Shares
        h.append("  <h3>3.5 ").append(esc(tr(norm, "level3.cargoUff"))).append(" (").append(l3.cargoUffShares().size()).append(")</h3>\n");
        if (l3.cargoUffShares().isEmpty()) {
            h.append("  <p class=\"empty-note\">").append(esc(tr(norm, "empty.cargoUff"))).append("</p>\n");
        } else {
            h.append("  <div class=\"table-wrap\"><table>\n");
            h.append("    <caption class=\"sr-only\">").append(esc(tr(norm, "level3.cargoUff"))).append("</caption>\n");
            h.append("    <thead><tr>")
                    .append(th(tr(norm, "col.protocol"))).append(th(tr(norm, "col.sharePath")))
                    .append(th(tr(norm, "col.auth"))).append(th(tr(norm, "col.indexedCount")))
                    .append(th(tr(norm, "col.status"))).append("</tr></thead>\n    <tbody>\n");
            for (CargoUffShareEntry u : l3.cargoUffShares()) {
                String path = u.sanitizedSharePath() + (u.subPath() != null && !u.subPath().isBlank() ? " / " + u.subPath() : "");
                h.append("      <tr>")
                        .append(td(u.protocol()))
                        .append(tdCode(nonEmptyOrDash(path)))
                        .append(td(u.authConfigured() ? tr(norm, "val.configured") : tr(norm, "val.none")))
                        .append(td(u.indexedFileCount() != null ? String.valueOf(u.indexedFileCount()) : "-"))
                        .append(tdStatus(u.indexHealth()))
                        .append("</tr>\n");
            }
            h.append("    </tbody>\n  </table></div>\n");
        }

        // 3.6 Generic ModuleRegistry Catch-All Sensors & Services
        h.append("  <h3>3.6 ").append(esc(tr(norm, "level3.generic"))).append(" (").append(l3.genericSensorsAndModules().size()).append(")</h3>\n");
        h.append("  <div class=\"table-wrap\"><table>\n");
        h.append("    <caption class=\"sr-only\">").append(esc(tr(norm, "level3.generic"))).append("</caption>\n");
        h.append("    <thead><tr>")
                .append(th(tr(norm, "col.name"))).append(th(tr(norm, "col.category")))
                .append(th(tr(norm, "col.driverClass"))).append(th(tr(norm, "col.endpoints")))
                .append(th(tr(norm, "col.status"))).append("</tr></thead>\n    <tbody>\n");
        for (GenericModuleEntry g : l3.genericSensorsAndModules()) {
            h.append("      <tr>")
                    .append(tdStrong(g.name()))
                    .append(td(g.category()))
                    .append(tdCode(shortClassName(g.moduleClass())))
                    .append(tdCode(joinList(g.sanitizedEndpoints())))
                    .append(tdStatus(g.state()))
                    .append("</tr>\n");
        }
        h.append("    </tbody>\n  </table></div>\n");
        h.append("</section>\n\n");

        // =====================================================================
        // LEVEL 4: Infrastructure, Storage, Port Boundary & Accounts
        // =====================================================================
        h.append("<section id=\"level-4\" class=\"level-section\">\n");
        h.append("  <h2>4. ").append(esc(tr(norm, "level4.title"))).append("</h2>\n");
        h.append("  <p class=\"level-subtitle\">").append(esc(tr(norm, "level4.subtitle"))).append("</p>\n");

        HostEnvironment he = l4.host();
        StorageAndProtection sp = l4.storage();
        h.append("  <div class=\"two-col\">\n");
        h.append("    <div class=\"info-card\">\n");
        h.append("      <h3>4.1 ").append(esc(tr(norm, "level4.host"))).append("</h3>\n");
        h.append("      <dl>\n");
        appendDl(h, tr(norm, "host.os"), nonEmptyOrDash(he.osPrettyName()));
        appendDl(h, tr(norm, "host.arch"), nonEmptyOrDash(he.architecture()));
        appendDl(h, tr(norm, "host.runtime"), nonEmptyOrDash(he.runtimeMode()));
        appendDl(h, tr(norm, "host.cpu"), (he.cpuModel() != null ? he.cpuModel() + " " : "")
                + (he.cpuCores() != null ? "(" + he.cpuCores() + " cores)" : "-"));
        appendDl(h, tr(norm, "host.memory"), formatBytes(he.memoryTotalBytes()));
        appendDl(h, "/dev/shm", formatBytes(he.shmBytes()));
        h.append("      </dl>\n    </div>\n");

        h.append("    <div class=\"info-card\">\n");
        h.append("      <h3>4.2 ").append(esc(tr(norm, "level4.storage"))).append("</h3>\n");
        h.append("      <dl>\n");
        appendDl(h, tr(norm, "storage.engine"), sp.databaseEngine() + " / " + sp.storageMode());
        appendDl(h, tr(norm, "storage.hotRetention"), sp.hotRetentionDays() != null ? sp.hotRetentionDays() + " d" : "-");
        appendDl(h, tr(norm, "storage.videoRetention"), sp.videoRetentionDays() != null ? sp.videoRetentionDays() + " d" : "-");
        appendDl(h, tr(norm, "storage.backup"), sp.usbBackupStatus()
                + (sp.usbBackupTargetLabel() != null ? " (" + sp.usbBackupTargetLabel() + ")" : ""));
        appendDl(h, tr(norm, "storage.ups"), sp.upsStatus()
                + (sp.upsBatteryPct() != null ? " (" + Math.round(sp.upsBatteryPct()) + "%)" : ""));
        appendDl(h, tr(norm, "storage.tls"), sp.tlsStatus()
                + (sp.tlsDaysRemaining() != null ? " (" + sp.tlsDaysRemaining() + " d)" : ""));
        h.append("      </dl>\n    </div>\n");
        h.append("  </div>\n");

        // 4.3 Service Port & Network Boundary Matrix
        h.append("  <h3>4.3 ").append(esc(tr(norm, "level4.ports"))).append("</h3>\n");
        h.append("  <div class=\"table-wrap\"><table>\n");
        h.append("    <caption class=\"sr-only\">").append(esc(tr(norm, "level4.ports"))).append("</caption>\n");
        h.append("    <thead><tr>")
                .append(th(tr(norm, "col.service"))).append(th(tr(norm, "col.port")))
                .append(th(tr(norm, "col.protocol"))).append(th(tr(norm, "col.direction")))
                .append(th(tr(norm, "col.boundary"))).append(th(tr(norm, "col.purpose")))
                .append("</tr></thead>\n    <tbody>\n");
        for (PortBoundaryEntry p : l4.portBoundaryMatrix()) {
            h.append("      <tr>")
                    .append(tdStrong(p.service()))
                    .append(tdCode(String.valueOf(p.port())))
                    .append(td(p.protocol()))
                    .append(td(p.direction()))
                    .append(td(p.networkBoundary()))
                    .append(td(p.purpose()))
                    .append("</tr>\n");
        }
        h.append("    </tbody>\n  </table></div>\n");

        // 4.4 Accounts by Role (usernames + roles only)
        h.append("  <h3>4.4 ").append(esc(tr(norm, "level4.accounts"))).append(" (").append(l4.accounts().size()).append(")</h3>\n");
        h.append("  <p class=\"note\">").append(esc(tr(norm, "level4.accountsNote"))).append("</p>\n");
        if (l4.accounts().isEmpty()) {
            h.append("  <p class=\"empty-note\">").append(esc(tr(norm, "empty.accounts"))).append("</p>\n");
        } else {
            h.append("  <div class=\"table-wrap\"><table>\n");
            h.append("    <caption class=\"sr-only\">").append(esc(tr(norm, "level4.accounts"))).append("</caption>\n");
            h.append("    <thead><tr>")
                    .append(th(tr(norm, "col.username"))).append(th(tr(norm, "col.displayName")))
                    .append(th(tr(norm, "col.roles"))).append(th(tr(norm, "col.accountType")))
                    .append("</tr></thead>\n    <tbody>\n");
            for (AccountRoleEntry a : l4.accounts()) {
                h.append("      <tr>")
                        .append(tdCode(a.username()))
                        .append(td(nonEmptyOrDash(a.displayName())))
                        .append(td(joinList(a.roles())))
                        .append(td(a.accountType()))
                        .append("</tr>\n");
            }
            h.append("    </tbody>\n  </table></div>\n");
        }
        h.append("</section>\n\n");

        // =====================================================================
        // LEVEL 4.5: Tear-Off 1-Page Operator & Field Technician Quick-Reference
        // =====================================================================
        QuickReference qr = l4.quickReference();
        h.append("<section id=\"quick-reference\" class=\"level-section quick-ref-page\">\n");
        h.append("  <h2>4.5 ").append(esc(tr(norm, "quickref.title"))).append("</h2>\n");
        h.append("  <p class=\"level-subtitle\">").append(esc(tr(norm, "quickref.subtitle"))).append("</p>\n");
        h.append("  <div class=\"two-col\">\n");
        h.append("    <div class=\"info-card\">\n");
        h.append("      <h3>").append(esc(tr(norm, "quickref.urls"))).append("</h3>\n");
        h.append("      <dl>\n");
        appendDlCode(h, tr(norm, "quickref.viewer"), qr.viewerUrl());
        appendDlCode(h, tr(norm, "quickref.admin"), qr.adminUrl());
        appendDlCode(h, tr(norm, "quickref.health"), qr.healthUrl());
        appendDlCode(h, tr(norm, "quickref.users"), qr.usersUrl());
        h.append("      </dl>\n    </div>\n");
        h.append("    <div class=\"info-card\">\n");
        h.append("      <h3>").append(esc(tr(norm, "quickref.cli"))).append("</h3>\n");
        h.append("      <dl>\n");
        appendDlCode(h, tr(norm, "quickref.cmdStatus"), qr.cliStatusCommand());
        appendDlCode(h, tr(norm, "quickref.cmdSiteRef"), qr.cliSiteReferenceCommand());
        appendDlCode(h, tr(norm, "quickref.cmdSupport"), qr.cliSupportBundleCommand());
        appendDlCode(h, tr(norm, "quickref.cmdBackup"), qr.cliBackupCommand());
        h.append("      </dl>\n    </div>\n");
        h.append("  </div>\n");
        h.append("  <div class=\"info-card emergency-box\">\n");
        h.append("    <h3>").append(esc(tr(norm, "quickref.checklistTitle"))).append("</h3>\n");
        h.append("    <ol>\n");
        h.append("      <li>").append(esc(tr(norm, "quickref.step1"))).append("</li>\n");
        h.append("      <li>").append(esc(tr(norm, "quickref.step2"))).append("</li>\n");
        h.append("      <li>").append(esc(tr(norm, "quickref.step3"))).append("</li>\n");
        h.append("      <li>").append(esc(tr(norm, "quickref.step4"))).append("</li>\n");
        h.append("    </ol>\n");
        h.append("  </div>\n");
        h.append("</section>\n\n</main>\n");

        h.append("<footer class=\"doc-footer\">\n");
        h.append("  <span>OSCAR ").append(esc(l1.oscarVersion())).append(" &middot; ")
                .append(esc(tr(norm, "footer.redactionSummary"))).append(": ")
                .append(rv != null ? rv.totalRedactions() : 0).append(" &middot; ")
                .append(esc(tr(norm, "footer.verified"))).append(": ")
                .append(rv != null && rv.verifiedZeroSecrets() ? "PASS (0 leaks)" : "CHECK")
                .append("</span>\n");
        h.append("</footer>\n</body>\n</html>\n");
        return h.toString();
    }

    public static String tr(Locale locale, String key) {
        Locale norm = ModuleI18nResolver.normalizeLocale(locale);
        String val = lookupKey(norm, key);
        if (val != null && !val.isBlank()) {
            return val;
        }
        String en = lookupKey(Locale.ENGLISH, key);
        return en != null ? en : key;
    }

    private static String lookupKey(Locale locale, String key) {
        try {
            ResourceBundle bundle = ResourceBundle.getBundle(
                    BUNDLE_NAME, locale, SiteReferenceHtmlRenderer.class.getClassLoader(), NO_FALLBACK_CONTROL);
            return bundle.containsKey(key) ? bundle.getString(key) : null;
        } catch (MissingResourceException ignored) {
            return null;
        }
    }

    private static void appendKpi(StringBuilder h, String label, String value, String sub) {
        h.append("    <div class=\"kpi-card\"><div class=\"kpi-label\">").append(esc(label))
                .append("</div><div class=\"kpi-value\">").append(esc(value))
                .append("</div><div class=\"kpi-sub\">").append(esc(sub)).append("</div></div>\n");
    }

    private static void appendPosturePill(StringBuilder h, String label, String value) {
        String cls = statusClass(value);
        h.append("    <span class=\"pill ").append(cls).append("\"><strong>").append(esc(label))
                .append(":</strong> ").append(esc(value)).append("</span>\n");
    }

    private static void appendDl(StringBuilder h, String term, String value) {
        h.append("        <dt>").append(esc(term)).append("</dt><dd>").append(esc(value)).append("</dd>\n");
    }

    private static void appendDlCode(StringBuilder h, String term, String value) {
        h.append("        <dt>").append(esc(term)).append("</dt><dd><code>").append(esc(value)).append("</code></dd>\n");
    }

    private static String th(String label) {
        return "<th scope=\"col\">" + esc(label) + "</th>";
    }

    private static String td(String value) {
        return "<td>" + esc(nonEmptyOrDash(value)) + "</td>";
    }

    private static String tdStrong(String value) {
        return "<td><strong>" + esc(nonEmptyOrDash(value)) + "</strong></td>";
    }

    private static String tdCode(String value) {
        return "<td><code>" + esc(nonEmptyOrDash(value)) + "</code></td>";
    }

    private static String tdStatus(String status) {
        String norm = nonEmptyOrDash(status);
        return "<td><span class=\"status-tag " + statusClass(norm) + "\">" + esc(norm) + "</span></td>";
    }

    private static String statusClass(String status) {
        if (status == null) return "st-neutral";
        String u = status.toUpperCase(Locale.ROOT);
        if (u.contains("OK") || u.contains("ONLINE") || u.contains("STREAMING") || u.contains("STARTED") || u.contains("HEALTHY")) {
            return "st-ok";
        }
        if (u.contains("FAULT") || u.contains("ERROR") || u.contains("CRITICAL") || u.contains("EXPIRED") || u.contains("LOW_BATTERY")) {
            return "st-err";
        }
        if (u.contains("WARN") || u.contains("STALE") || u.contains("ON_BATTERY") || u.contains("OFFLINE") || u.contains("STOPPED")) {
            return "st-warn";
        }
        return "st-neutral";
    }

    private static String formatHostPort(String host, Integer port) {
        if (host == null || host.isBlank()) return "-";
        return port != null && port > 0 ? host + ":" + port : host;
    }

    private static String formatCodecMeta(String codec, String res, Double fps) {
        StringBuilder sb = new StringBuilder();
        if (codec != null && !codec.isBlank()) sb.append(codec);
        if (res != null && !res.isBlank()) {
            if (!sb.isEmpty()) sb.append(" ");
            sb.append(res);
        }
        if (fps != null && fps > 0) {
            if (!sb.isEmpty()) sb.append(" @ ");
            sb.append(new DecimalFormat("0.#").format(fps)).append(" fps");
        }
        return sb.isEmpty() ? "-" : sb.toString();
    }

    private static String formatBytes(Long bytes) {
        if (bytes == null || bytes < 0L) return "-";
        double gb = bytes / (1024.0 * 1024.0 * 1024.0);
        if (gb >= 1.0) return new DecimalFormat("0.0").format(gb) + " GiB";
        double mb = bytes / (1024.0 * 1024.0);
        return new DecimalFormat("0.0").format(mb) + " MiB";
    }

    private static String joinList(List<String> items) {
        if (items == null || items.isEmpty()) return "-";
        return String.join(", ", items);
    }

    private static String shortClassName(String fqn) {
        if (fqn == null || fqn.isBlank()) return "-";
        int dot = fqn.lastIndexOf('.');
        return dot >= 0 ? fqn.substring(dot + 1) : fqn;
    }

    private static String nonEmptyOrDash(String s) {
        return (s != null && !s.isBlank()) ? s : "-";
    }

    static String esc(String input) {
        if (input == null) return "";
        StringBuilder out = new StringBuilder(input.length() + 16);
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    private static final String CSS = """
            @page { size: letter portrait; margin: 14mm; }
            * { box-sizing: border-box; }
            body {
              margin: 0; padding: 24px; background: #f8fafc; color: #0f172a;
              font-family: system-ui, -apple-system, 'Segoe UI', Roboto, Arial, sans-serif;
              font-size: 13px; line-height: 1.45;
            }
            .sr-only { position: absolute; width: 1px; height: 1px; overflow: hidden; clip: rect(0,0,0,0); }
            .doc-header {
              display: flex; flex-wrap: wrap; justify-content: space-between; align-items: flex-start; gap: 12px;
              background: #0f172a; color: #ffffff; padding: 18px 22px; border-radius: 10px; margin-bottom: 20px;
            }
            .doc-header h1 { margin: 4px 0; font-size: 20px; line-height: 1.25; }
            .eyebrow { margin: 0; font-size: 11px; letter-spacing: 0.08em; text-transform: uppercase; color: #93c5fd; font-weight: 700; }
            .meta { margin: 4px 0 0; font-size: 12px; color: #cbd5e1; }
            .security-badge {
              background: #065f46; color: #ecfdf5; border: 1px solid #34d399;
              padding: 6px 12px; border-radius: 999px; font-weight: 700; font-size: 11px; white-space: nowrap;
            }
            .level-section {
              background: #ffffff; border: 1px solid #cbd5e1; border-radius: 10px;
              padding: 18px 20px; margin-bottom: 18px;
            }
            h2 { margin: 0 0 4px; font-size: 16px; color: #0f172a; border-bottom: 2px solid #e2e8f0; padding-bottom: 6px; }
            h3 { margin: 16px 0 8px; font-size: 14px; color: #1e293b; }
            .level-subtitle { margin: 0 0 14px; color: #475569; font-size: 12.5px; }
            .kpi-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(145px, 1fr)); gap: 10px; margin-bottom: 14px; }
            .kpi-card {
              background: #f8fafc; border: 1px solid #cbd5e1; border-inline-start: 4px solid #1d4ed8;
              border-radius: 8px; padding: 10px 12px;
            }
            .kpi-label { font-size: 11px; font-weight: 600; color: #475569; text-transform: uppercase; }
            .kpi-value { font-size: 22px; font-weight: 800; color: #0f172a; margin: 2px 0; }
            .kpi-sub { font-size: 11px; color: #475569; }
            .posture-strip { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 14px; }
            .pill, .status-tag {
              display: inline-block; padding: 3px 9px; border-radius: 999px; font-size: 11px; font-weight: 700;
              border: 1px solid transparent;
            }
            .st-ok { background: #dcfce7; color: #166534; border-color: #86efac; }
            .st-warn { background: #fef3c7; color: #92400e; border-color: #fcd34d; }
            .st-err { background: #fee2e2; color: #991b1b; border-color: #fca5a5; }
            .st-neutral { background: #f1f5f9; color: #334155; border-color: #cbd5e1; }
            .topology-figure { margin: 12px 0 0; }
            .topology-figure figcaption { font-size: 12px; font-weight: 600; color: #334155; margin-bottom: 8px; }
            .svg-wrap { overflow-x: auto; }
            .table-wrap { overflow-x: auto; margin-bottom: 10px; }
            table { width: 100%; border-collapse: collapse; font-size: 12px; }
            th, td {
              text-align: start; padding: 7px 9px; border-bottom: 1px solid #e2e8f0; vertical-align: top;
            }
            thead th {
              background: #f1f5f9; color: #0f172a; font-weight: 700; border-bottom: 2px solid #cbd5e1;
              white-space: nowrap;
            }
            tbody tr:nth-child(even) { background: #f8fafc; }
            code {
              font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
              font-size: 11.5px; background: #f1f5f9; padding: 1px 4px; border-radius: 4px;
              word-break: break-word;
            }
            .count-chip { font-size: 11.5px; font-weight: 600; color: #475569; margin-inline-start: 6px; }
            .two-col { display: grid; grid-template-columns: repeat(auto-fit, minmax(300px, 1fr)); gap: 14px; }
            .info-card { background: #f8fafc; border: 1px solid #cbd5e1; border-radius: 8px; padding: 12px 14px; }
            .info-card h3 { margin-top: 0; }
            dl { display: grid; grid-template-columns: minmax(110px, 40%) 1fr; gap: 6px 10px; margin: 0; }
            dt { font-weight: 700; color: #334155; }
            dd { margin: 0; color: #0f172a; word-break: break-word; }
            .note, .empty-note { color: #475569; font-size: 12px; font-style: italic; margin: 4px 0 10px; }
            .emergency-box { margin-top: 14px; border-inline-start: 4px solid #b45309; background: #fffbeb; }
            .emergency-box ol { margin: 6px 0 0; padding-inline-start: 20px; }
            .emergency-box li { margin-bottom: 5px; }
            .doc-footer { text-align: center; color: #475569; font-size: 11.5px; margin-top: 14px; }
            .quick-ref-page { break-before: page; page-break-before: always; }
            @media print {
              body { background: #ffffff; padding: 0; font-size: 11px; }
              .level-section { border-color: #94a3b8; break-inside: avoid-page; }
              .doc-header { -webkit-print-color-adjust: exact; print-color-adjust: exact; }
              .pill, .status-tag, .security-badge { -webkit-print-color-adjust: exact; print-color-adjust: exact; }
              table { page-break-inside: auto; }
              tr { page-break-inside: avoid; }
            }
            @media (forced-colors: active) {
              .level-section, .kpi-card, .info-card, .pill, .status-tag, .security-badge {
                border: 1px solid CanvasText;
              }
            }
            """;
}
