/*******************************************************************************
 * Copyright (c) 2026 Oak Ridge National Laboratory / Botts Innovative Research, Inc.
 * All rights reserved.
 *******************************************************************************/
package com.botts.impl.service.oscar.admin.siteref;

import com.botts.impl.service.oscar.admin.ModuleI18nResolver;
import com.botts.impl.service.oscar.admin.siteref.SiteReferenceModels.AssetCounts;
import com.botts.impl.service.oscar.admin.siteref.SiteReferenceModels.OperationalViewGroup;

import java.util.List;
import java.util.Locale;

/**
 * Pure-Java accessible SVG Site Topology Diagram generator for Level 1 of the
 * Site Architecture &amp; Network Reference document. Scales deterministically
 * from 1-lane training sites up to 50+ lane operational deployments by grouping
 * lanes by operational view/gate in a clean multi-column grid with WCAG 2.1 AA
 * high-contrast colors and full LTR/RTL awareness.
 */
public final class SiteTopologySvgGenerator {

    private static final int CANVAS_WIDTH = 960;
    private static final int PAD_X = 24;
    private static final int CARD_GAP = 16;
    private static final int MAX_COLS = 3;

    private SiteTopologySvgGenerator() {
    }

    public static String generate(
            String siteName,
            String oscarVersion,
            String deploymentMode,
            AssetCounts counts,
            List<OperationalViewGroup> viewGroups,
            Locale locale
    ) {
        Locale norm = ModuleI18nResolver.normalizeLocale(locale);
        boolean rtl = ModuleI18nResolver.isRtl(norm);
        String dir = rtl ? "rtl" : "ltr";

        int groupCount = viewGroups != null ? viewGroups.size() : 0;
        int cols = Math.max(1, Math.min(MAX_COLS, groupCount));
        int rows = groupCount == 0 ? 1 : (int) Math.ceil((double) groupCount / cols);

        int topTierY = 64;
        int topTierH = 74;
        int coreTierY = topTierY + topTierH + 34;
        int coreTierH = 78;
        int viewsTierY = coreTierY + coreTierH + 44;
        int viewCardH = 92;
        int viewGridH = rows * viewCardH + Math.max(0, rows - 1) * CARD_GAP;
        int canvasHeight = viewsTierY + viewGridH + 34;

        String title = escapeXml(safe(siteName, "OSCAR Site") + " — Site Network Topology");
        String desc = escapeXml("OSCAR " + safe(oscarVersion, "")
                + " (" + safe(deploymentMode, "MODE_1_AIR_GAPPED") + "): "
                + (counts != null ? counts.lanes() : 0) + " lanes, "
                + (counts != null ? counts.rpms() : 0) + " RPMs, "
                + (counts != null ? counts.cameras() : 0) + " cameras, "
                + (counts != null ? counts.webRelaysEnabled() : 0) + " active WebRelays.");

        StringBuilder svg = new StringBuilder(4096);
        svg.append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 ")
                .append(CANVAS_WIDTH).append(' ').append(canvasHeight)
                .append("\" width=\"100%\" role=\"img\" aria-labelledby=\"oscar-topo-title oscar-topo-desc\" dir=\"")
                .append(dir).append("\" style=\"max-width:960px;height:auto;font-family:system-ui,-apple-system,Segoe UI,Roboto,sans-serif;\">");
        svg.append("<title id=\"oscar-topo-title\">").append(title).append("</title>");
        svg.append("<desc id=\"oscar-topo-desc\">").append(desc).append("</desc>");

        // Background + crisp border for light & print rendering
        svg.append("<rect x=\"1\" y=\"1\" width=\"").append(CANVAS_WIDTH - 2)
                .append("\" height=\"").append(canvasHeight - 2)
                .append("\" rx=\"10\" fill=\"#f8fafc\" stroke=\"#cbd5e1\" stroke-width=\"1.5\"/>");

        // Header bar
        svg.append("<rect x=\"1\" y=\"1\" width=\"").append(CANVAS_WIDTH - 2)
                .append("\" height=\"44\" rx=\"10\" fill=\"#0f172a\"/>");
        svg.append("<rect x=\"1\" y=\"30\" width=\"").append(CANVAS_WIDTH - 2)
                .append("\" height=\"15\" fill=\"#0f172a\"/>");
        svg.append("<text x=\"").append(rtl ? CANVAS_WIDTH - 20 : 20)
                .append("\" y=\"28\" fill=\"#ffffff\" font-size=\"14\" font-weight=\"700\" text-anchor=\"")
                .append(rtl ? "end" : "start").append("\">")
                .append(escapeXml(safe(siteName, "OSCAR Deployment")))
                .append("  |  OSCAR ").append(escapeXml(safe(oscarVersion, "4.5.0")))
                .append("</text>");
        svg.append("<text x=\"").append(rtl ? 20 : CANVAS_WIDTH - 20)
                .append("\" y=\"28\" fill=\"#cbd5e1\" font-size=\"12\" font-weight=\"600\" text-anchor=\"")
                .append(rtl ? "start" : "end").append("\">")
                .append(escapeXml(formatDeploymentModeBadge(deploymentMode)))
                .append("</text>");

        // Tier 1: Operator Stations -> HTTPS Gateway -> Optional Federation / Cargo NAS
        int boxW = 280;
        int leftX = PAD_X;
        int midX = (CANVAS_WIDTH - boxW) / 2;
        int rightX = CANVAS_WIDTH - PAD_X - boxW;

        drawNodeCard(svg, leftX, topTierY, boxW, topTierH, "#eff6ff", "#1d4ed8",
                "Operator & Admin Workstations",
                "Viewer /admin & /health over HTTPS :443",
                (counts != null ? counts.accountsTotal() : 0) + " accounts configured", rtl);

        drawNodeCard(svg, midX, topTierY, boxW, topTierH, "#ecfdf5", "#047857",
                "Nginx TLS Gateway (Zero-Trust Edge)",
                "HTTPS :443 / :8443 -> OSCAR :8282",
                "CSP + HSTS + Admin RBAC/CSRF", rtl);

        String externalTitle = counts != null && counts.cargoUffShares() > 0
                ? "Cargo UFF SMBv3 NAS / Federation"
                : "Federation & External Services";
        String externalSub = counts != null && counts.cargoUffShares() > 0
                ? counts.cargoUffShares() + " UFF share(s) + " + formatDeploymentModeBadge(deploymentMode)
                : formatDeploymentModeBadge(deploymentMode);
        drawNodeCard(svg, rightX, topTierY, boxW, topTierH, "#f5f3ff", "#6d28d9",
                externalTitle,
                externalSub,
                (counts != null ? counts.mobileDetectors() : 0) + " mobile detector(s)", rtl);

        // Connectors Tier 1 horizontal
        int midY1 = topTierY + topTierH / 2;
        drawLine(svg, leftX + boxW, midY1, midX, midY1, "#475569");
        drawLine(svg, midX + boxW, midY1, rightX, midY1, "#475569");

        // Tier 2: OSCAR Core JVM + PostgreSQL 19 + Parquet Primary Storage
        int coreBoxW = 436;
        int coreLeftX = PAD_X;
        int coreRightX = CANVAS_WIDTH - PAD_X - coreBoxW;

        drawNodeCard(svg, coreLeftX, coreTierY, coreBoxW, coreTierH, "#ffffff", "#0f172a",
                "OSCAR Core Engine (OpenSensorHub + MediaMTX)",
                (counts != null ? counts.totalModules() : 0) + " modules | "
                        + (counts != null ? counts.lanes() : 0) + " lanes | "
                        + (counts != null ? counts.rpms() : 0) + " RPMs | "
                        + (counts != null ? counts.cameras() : 0) + " cameras",
                (counts != null ? counts.ocrEnabledLanes() : 0) + " OCR lane(s) | "
                        + (counts != null ? counts.webRelaysEnabled() : 0) + " active WebRelay(s)", rtl);

        drawNodeCard(svg, coreRightX, coreTierY, coreBoxW, coreTierH, "#fffbeb", "#b45309",
                "PostgreSQL 19 + PostGIS & Parquet Primary Archive",
                "Hot SQL (:5432 internal) + Cold Parquet + Sharded Media v2",
                "Zero docker.sock | Read-only Host/UPS Health Bridges", rtl);

        // Connector Gateway -> Core JVM and Core JVM <-> Storage
        drawLine(svg, CANVAS_WIDTH / 2, topTierY + topTierH, coreLeftX + coreBoxW / 2, coreTierY, "#047857");
        drawLine(svg, coreLeftX + coreBoxW, coreTierY + coreTierH / 2, coreRightX, coreTierY + coreTierH / 2, "#b45309");

        // Tier 3: Operational Views / Gates & Field Lanes
        int busY = viewsTierY - 18;
        drawLine(svg, coreLeftX + coreBoxW / 2, coreTierY + coreTierH, coreLeftX + coreBoxW / 2, busY, "#334155");
        drawLine(svg, PAD_X + 40, busY, CANVAS_WIDTH - PAD_X - 40, busY, "#334155");

        if (groupCount == 0) {
            int emptyW = CANVAS_WIDTH - 2 * PAD_X;
            drawLine(svg, CANVAS_WIDTH / 2, busY, CANVAS_WIDTH / 2, viewsTierY, "#334155");
            drawNodeCard(svg, PAD_X, viewsTierY, emptyW, viewCardH, "#ffffff", "#64748b",
                    "Field Lanes & Sensors",
                    "No fixed RPM lanes configured yet",
                    "Add lanes in /admin -> Lanes or import a CSV spreadsheet", rtl);
        } else {
            int totalGap = (cols - 1) * CARD_GAP;
            int cardW = (CANVAS_WIDTH - 2 * PAD_X - totalGap) / cols;
            for (int i = 0; i < groupCount; i++) {
                OperationalViewGroup g = viewGroups.get(i);
                int r = i / cols;
                int c = i % cols;
                int drawCol = rtl ? (cols - 1 - c) : c;
                int x = PAD_X + drawCol * (cardW + CARD_GAP);
                int y = viewsTierY + r * (viewCardH + CARD_GAP);

                if (r == 0) {
                    drawLine(svg, x + cardW / 2, busY, x + cardW / 2, y, "#334155");
                }
                boolean hasFaults = g.faultCount() > 0;
                String border = hasFaults ? "#b91c1c" : "#0369a1";
                String fill = hasFaults ? "#fef2f2" : "#ffffff";
                String heading = "unassigned".equals(g.viewKey())
                        ? "Unassigned Lanes"
                        : "View: " + g.viewKey();
                String line1 = g.laneCount() + " lane(s) | " + g.rpmCount() + " RPM | " + g.cameraCount() + " cam";
                String line2 = g.webRelayEnabledCount() + " WebRelay | " + g.ocrEnabledCount() + " OCR | "
                        + g.onlineCount() + "/" + g.laneCount() + " running";
                drawNodeCard(svg, x, y, cardW, viewCardH, fill, border, heading, line1, line2, rtl);
            }
        }

        svg.append("</svg>");
        return svg.toString();
    }

    private static void drawNodeCard(
            StringBuilder svg,
            int x,
            int y,
            int w,
            int h,
            String fill,
            String stroke,
            String title,
            String subtitle,
            String detail,
            boolean rtl
    ) {
        svg.append("<rect x=\"").append(x).append("\" y=\"").append(y)
                .append("\" width=\"").append(w).append("\" height=\"").append(h)
                .append("\" rx=\"8\" fill=\"").append(fill)
                .append("\" stroke=\"").append(stroke).append("\" stroke-width=\"1.75\"/>");
        // Accent side stripe
        int stripeX = rtl ? (x + w - 5) : x;
        svg.append("<rect x=\"").append(stripeX).append("\" y=\"").append(y)
                .append("\" width=\"5\" height=\"").append(h)
                .append("\" rx=\"2\" fill=\"").append(stroke).append("\"/>");

        int textX = rtl ? (x + w - 14) : (x + 14);
        String anchor = rtl ? "end" : "start";
        int maxChars = Math.max(18, (w - 28) / 7);

        svg.append("<text x=\"").append(textX).append("\" y=\"").append(y + 24)
                .append("\" fill=\"#0f172a\" font-size=\"13\" font-weight=\"700\" text-anchor=\"")
                .append(anchor).append("\">")
                .append(escapeXml(truncate(title, maxChars))).append("</text>");

        svg.append("<text x=\"").append(textX).append("\" y=\"").append(y + 45)
                .append("\" fill=\"#334155\" font-size=\"11\" font-weight=\"500\" text-anchor=\"")
                .append(anchor).append("\">")
                .append(escapeXml(truncate(subtitle, maxChars + 6))).append("</text>");

        svg.append("<text x=\"").append(textX).append("\" y=\"").append(y + 65)
                .append("\" fill=\"#475569\" font-size=\"10.5\" text-anchor=\"")
                .append(anchor).append("\">")
                .append(escapeXml(truncate(detail, maxChars + 8))).append("</text>");
    }

    private static void drawLine(StringBuilder svg, int x1, int y1, int x2, int y2, String color) {
        svg.append("<line x1=\"").append(x1).append("\" y1=\"").append(y1)
                .append("\" x2=\"").append(x2).append("\" y2=\"").append(y2)
                .append("\" stroke=\"").append(color).append("\" stroke-width=\"1.5\"/>");
    }

    private static String formatDeploymentModeBadge(String mode) {
        if (mode == null) {
            return "Mode 1: Air-Gapped / Offline";
        }
        return switch (mode) {
            case "MODE_3_ZERO_TRUST" -> "Mode 3: Zero-Trust Federation Hub";
            case "MODE_2_LAN_FEDERATION" -> "Mode 2: LAN Multi-Site Federation";
            default -> "Mode 1: Air-Gapped / Offline";
        };
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, Math.max(1, max - 1)) + "...";
    }

    private static String safe(String v, String fallback) {
        return (v != null && !v.isBlank()) ? v : fallback;
    }

    static String escapeXml(String input) {
        if (input == null) {
            return "";
        }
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
}
