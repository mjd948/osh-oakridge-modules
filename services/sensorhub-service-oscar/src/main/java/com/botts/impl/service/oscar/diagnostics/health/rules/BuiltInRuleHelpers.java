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

package com.botts.impl.service.oscar.diagnostics.health.rules;

import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.LaneHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.MobileHourRollup;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.SparklineSeries;
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentProfile;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shared pure-math, channel-validation, sparkline, and equipment-matching helpers used across
 * OSCAR's 20 built-in Layer 1 {@link com.botts.impl.service.oscar.diagnostics.health.rule.SubsystemAssessmentRule}
 * implementations.
 */
public final class BuiltInRuleHelpers {

    private BuiltInRuleHelpers() {
    }

    public static boolean isPortalOrAny(EquipmentProfile profile) {
        if (profile == null || profile.subsystemType() == null || profile.subsystemType().isBlank()) {
            return true;
        }
        return !"MOBILE".equalsIgnoreCase(profile.subsystemType());
    }

    public static boolean hasValid4Channels(double[] ch) {
        if (ch == null || ch.length != 4) {
            return false;
        }
        for (double v : ch) {
            if (!Double.isFinite(v) || v <= 0.0) {
                return false;
            }
        }
        return true;
    }

    public static String dominantPortalFamily(Map<String, List<LaneHourRollup>> lanes) {
        Map<String, Integer> counts = new HashMap<>();
        for (List<LaneHourRollup> list : lanes.values()) {
            if (list != null && !list.isEmpty()) {
                counts.merge(safeFamily(list.get(list.size() - 1).equipmentFamily), 1, Integer::sum);
            }
        }
        return counts.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey)
                .orElse("HOST_SERVER");
    }

    public static SparklineSeries buildNeutronSparkline(List<LaneHourRollup> series, int maxPoints) {
        if (series == null || series.isEmpty()) {
            return new SparklineSeries(List.of(), List.of(), List.of());
        }
        int start = Math.max(0, series.size() - maxPoints);
        List<String> ts = new ArrayList<>();
        List<Double> vals = new ArrayList<>();
        for (int i = start; i < series.size(); i++) {
            LaneHourRollup r = series.get(i);
            ts.add(SubsystemHealthModels.hourIso(r.bucketHourEpochSec));
            vals.add(SubsystemHealthModels.round3(r.neutronBgMean));
        }
        return new SparklineSeries(ts, vals, List.of());
    }

    public static double gammaBidirectionalHighThreshold(double mean) {
        return mean + Math.max(mean * 0.5, 5.5 * Math.sqrt(mean));
    }

    public static double gammaBidirectionalLowThreshold(double mean) {
        return Math.max(0.0, mean - Math.max(mean * 0.5, 4.5 * Math.sqrt(mean)));
    }

    public static double neutronSingleChannelSpikeThreshold(double siblingAvg) {
        double safeSib = Math.max(0.0, siblingAvg);
        return Math.max(8.0, Math.max(safeSib * 5.0, safeSib + 7.0 * Math.sqrt(Math.max(safeSib, 1.0))));
    }

    private static final Pattern LANE_SLUG_PATTERN = Pattern.compile("^(?i)lane[-_ ]?(\\d+)$");
    private static final Pattern DIGITS_ONLY_PATTERN = Pattern.compile("^\\d+$");

    /**
     * Returns {@code true} when {@code value} is a raw URN identifier (starts with {@code urn:},
     * case-insensitive) rather than a human-readable display label.
     */
    public static boolean isUrnLabel(String value) {
        return value != null && value.trim().toLowerCase(Locale.ROOT).startsWith("urn:");
    }

    /**
     * Converts a raw URN target identifier into a concise human-readable label when no explicit
     * module display name is available (for example, {@code urn:osh:system:lane:lane-09} -&gt;
     * {@code Lane09}, {@code urn:osh:system:lane:lane-44} -&gt; {@code Lane44},
     * {@code urn:osh:sensor:rs350:mobile-backpack-01} -&gt; {@code mobile-backpack-01}).
     */
    public static String formatReadableUrnLabel(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (!isUrnLabel(trimmed)) {
            return trimmed;
        }
        String[] parts = trimmed.split(":");
        int tailIdx = parts.length - 1;
        while (tailIdx >= 0 && parts[tailIdx].trim().isEmpty()) {
            tailIdx--;
        }
        if (tailIdx <= 0) {
            return trimmed;
        }
        String tail = parts[tailIdx].trim();
        Matcher laneMatcher = LANE_SLUG_PATTERN.matcher(tail);
        if (laneMatcher.matches()) {
            return "Lane" + laneMatcher.group(1);
        }
        if (DIGITS_ONLY_PATTERN.matcher(tail).matches() && tailIdx >= 1
                && "lane".equalsIgnoreCase(parts[tailIdx - 1].trim())) {
            return "Lane" + tail;
        }
        return tail;
    }

    /**
     * Resolves a human-readable display label, preferring any non-blank, non-URN {@code label}
     * or {@code fallback} and cleanly formatting raw {@code urn:...} identifiers when offline or
     * historical targets lack an active OSH module name.
     */
    public static String safeLabel(String label, String fallback) {
        String trimmedLabel = label != null ? label.trim() : "";
        String trimmedFallback = fallback != null ? fallback.trim() : "";
        if (!trimmedLabel.isEmpty() && !isUrnLabel(trimmedLabel)) {
            return trimmedLabel;
        }
        if (!trimmedFallback.isEmpty() && !isUrnLabel(trimmedFallback)) {
            return trimmedFallback;
        }
        String candidate = !trimmedLabel.isEmpty() ? trimmedLabel : trimmedFallback;
        return isUrnLabel(candidate) ? formatReadableUrnLabel(candidate) : candidate;
    }

    /**
     * Resolves the best human-readable label for a lane rollup series by preferring the most recent
     * persisted non-URN {@code laneLabel} across the series before formatting {@code laneUid}.
     */
    public static String resolveLaneLabel(List<LaneHourRollup> series, String laneUid) {
        if (series != null) {
            for (int i = series.size() - 1; i >= 0; i--) {
                LaneHourRollup r = series.get(i);
                if (r != null && r.laneLabel != null && !r.laneLabel.isBlank() && !isUrnLabel(r.laneLabel)) {
                    return r.laneLabel.trim();
                }
            }
            for (int i = series.size() - 1; i >= 0; i--) {
                LaneHourRollup r = series.get(i);
                if (r != null && r.laneLabel != null && !r.laneLabel.isBlank()) {
                    return safeLabel(r.laneLabel, laneUid);
                }
            }
        }
        return safeLabel(null, laneUid);
    }

    /**
     * Resolves the best human-readable label for a mobile unit rollup series by preferring the most
     * recent persisted non-URN {@code label} across the series before formatting {@code deviceUid}.
     */
    public static String resolveMobileLabel(List<MobileHourRollup> series, String deviceUid) {
        if (series != null) {
            for (int i = series.size() - 1; i >= 0; i--) {
                MobileHourRollup r = series.get(i);
                if (r != null && r.label != null && !r.label.isBlank() && !isUrnLabel(r.label)) {
                    return r.label.trim();
                }
            }
            for (int i = series.size() - 1; i >= 0; i--) {
                MobileHourRollup r = series.get(i);
                if (r != null && r.label != null && !r.label.isBlank()) {
                    return safeLabel(r.label, deviceUid);
                }
            }
        }
        return safeLabel(null, deviceUid);
    }

    public static String safeFamily(String family) {
        return (family != null && !family.isBlank()) ? family.trim() : "GENERIC_RPM";
    }

    public static String safeStr(String s) {
        return s != null ? s : "";
    }

    public static List<String> tailList(List<String> list, int max) {
        if (list == null || list.isEmpty()) return List.of();
        if (list.size() <= max) return new ArrayList<>(list);
        return new ArrayList<>(list.subList(list.size() - max, list.size()));
    }
}
