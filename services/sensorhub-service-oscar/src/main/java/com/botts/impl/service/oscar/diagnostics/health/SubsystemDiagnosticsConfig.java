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

package com.botts.impl.service.oscar.diagnostics.health;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.sensorhub.api.config.DisplayInfo;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Configuration for OSCAR's long-term predictive subsystem health ("Status of Health")
 * rollup store, statistical anomaly evaluator, and host health telemetry inspector.
 */
public class SubsystemDiagnosticsConfig {

    @DisplayInfo(
            label = "Enable Predictive Subsystem Health",
            desc = "Continuously aggregate bounded O(1) hourly health rollups and evaluate long-term subsystem diagnostics"
    )
    public boolean enabled = true;

    @DisplayInfo(
            label = "Hot RAM Ring Retention (days)",
            desc = "Trailing days of hourly health rollups kept in bounded hot memory; older history remains in compressed monthly shards on disk"
    )
    public int hotRingDays = 90;

    @DisplayInfo(
            label = "Evaluation Interval (minutes)",
            desc = "Interval in minutes between periodic diagnostic trouble code evaluations and host telemetry checks"
    )
    public int evaluationIntervalMinutes = 15;

    @DisplayInfo(
            label = "Rollup Flush Interval (minutes)",
            desc = "Interval in minutes between atomic flushes of updated monthly NDJSON rollup shards"
    )
    public int flushIntervalMinutes = 5;

    @DisplayInfo(
            label = "Host Health Status File Path",
            desc = "Optional override path for the read-only host SMART/thermal/NIC/NTP JSON snapshot (defaults to /run/oscar-host-health/status.json)"
    )
    public String hostHealthStatusPath = "";

    @DisplayInfo(
            label = "Minimum Peer Lanes",
            desc = "Minimum active lanes required for cross-lane peer-median normalization before automatically falling back to trailing self-baseline"
    )
    public int peerNormalizationMinLanes = 4;

    @DisplayInfo(
            label = "Diurnal Swing Threshold (%)",
            desc = "Peak-to-mean diurnal gamma background oscillation percentage that triggers maintenance review"
    )
    public double diurnalAmplitudeThresholdPct = 20.0;

    @DisplayInfo(
            label = "Detector Alignment Divergence (%)",
            desc = "Percentage divergence of a single gamma detector or pillar from sibling channels that triggers alignment review"
    )
    public double gammaAlignmentDivergencePct = 20.0;

    @DisplayInfo(
            label = "Modal Vehicle Speed Threshold (kph)",
            desc = "Modal transit speed in kph (excluding >100 kph photo-beam artifacts) above which MDQ sensitivity degradation is flagged"
    )
    public double modalSpeedThresholdKph = 16.0;

    @DisplayInfo(
            label = "Gamma Alarm Rate Threshold (%)",
            desc = "Percentage of vehicle occupancies triggering gamma alarms above which nSigma/background review is advised"
    )
    public double gammaAlarmRateThresholdPct = 3.0;

    @DisplayInfo(
            label = "Enable Historical Rollup Backfill",
            desc = "Automatically backfill historical hourly health rollups newest-first from sealed Parquet archives in a bounded single-threaded background worker"
    )
    public boolean backfillEnabled = true;

    @DisplayInfo(
            label = "Historical Backfill Max Months",
            desc = "Maximum number of calendar months (newest-first) scanned during automatic or operator-triggered historical rollup backfill (default 120 = 10 years)"
    )
    public int backfillMaxMonths = 120;

    @DisplayInfo(
            label = "Backfill Initial Delay (seconds)",
            desc = "Startup delay in seconds before beginning background historical rollup backfill so interactive startup warmup completes first"
    )
    public int backfillInitialDelaySeconds = 45;

    @DisplayInfo(
            label = "Backfill Inter-Batch Pause (ms)",
            desc = "Pause in milliseconds between bounded Parquet file batches so background historical backfill never competes with live telemetry or operator queries"
    )
    public int backfillInterBatchPauseMs = 750;

    @DisplayInfo(
            label = "Disabled Assessment Rule IDs",
            desc = "Optional comma-separated list of Layer 1 SubsystemAssessmentRule IDs to disable at runtime (for example, oscar.builtin.gamma.diurnal-oscillation)"
    )
    public String disabledRuleIds = "";

    @DisplayInfo(
            label = "Assessment Rule Parameter Overrides (JSON)",
            desc = "Optional JSON object mapping Layer 1 rule IDs to validated parameter overrides, e.g. {\"oscar.builtin.gamma.baseline-drift\":{\"longTermRampThresholdPct\":10.0}}"
    )
    public String ruleParameterOverridesJson = "";

    public int effectiveHotRingDays() {
        return Math.max(7, Math.min(365, hotRingDays));
    }

    public int effectiveEvaluationIntervalMinutes() {
        return Math.max(1, Math.min(180, evaluationIntervalMinutes));
    }

    public int effectiveFlushIntervalMinutes() {
        return Math.max(1, Math.min(60, flushIntervalMinutes));
    }

    public int effectivePeerNormalizationMinLanes() {
        return Math.max(2, Math.min(20, peerNormalizationMinLanes));
    }

    public double effectiveDiurnalAmplitudeThresholdPct() {
        return (Double.isFinite(diurnalAmplitudeThresholdPct) && diurnalAmplitudeThresholdPct > 1.0)
                ? diurnalAmplitudeThresholdPct
                : 20.0;
    }

    public double effectiveGammaAlignmentDivergencePct() {
        return (Double.isFinite(gammaAlignmentDivergencePct) && gammaAlignmentDivergencePct > 1.0)
                ? gammaAlignmentDivergencePct
                : 20.0;
    }

    public double effectiveModalSpeedThresholdKph() {
        return (Double.isFinite(modalSpeedThresholdKph) && modalSpeedThresholdKph > 1.0)
                ? modalSpeedThresholdKph
                : 16.0;
    }

    public double effectiveGammaAlarmRateThresholdPct() {
        return (Double.isFinite(gammaAlarmRateThresholdPct) && gammaAlarmRateThresholdPct > 0.1)
                ? gammaAlarmRateThresholdPct
                : 3.0;
    }

    public int effectiveBackfillMaxMonths() {
        return Math.max(1, Math.min(240, backfillMaxMonths));
    }

    public int effectiveBackfillInitialDelaySeconds() {
        int resolved = backfillInitialDelaySeconds;
        String override = System.getProperty("oscar.subsystem.backfill.delay.sec");
        if (override == null || override.isBlank()) {
            override = System.getenv("OSCAR_SUBSYSTEM_BACKFILL_DELAY_SEC");
        }
        if (override != null && !override.isBlank()) {
            try {
                resolved = Integer.parseInt(override.trim());
            } catch (NumberFormatException ignored) {
                // Keep configured value when environment override is malformed.
            }
        }
        return Math.max(0, Math.min(3600, resolved));
    }

    public int effectiveBackfillInterBatchPauseMs() {
        return Math.max(0, Math.min(10_000, backfillInterBatchPauseMs));
    }

    /**
     * Parses {@link #disabledRuleIds} into a normalized lowercase set of disabled rule identifiers.
     */
    public Set<String> parseDisabledRuleIds() {
        if (disabledRuleIds == null || disabledRuleIds.isBlank()) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String part : disabledRuleIds.split("[,;\\s]+")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                out.add(trimmed.toLowerCase(Locale.ROOT));
            }
        }
        return out.isEmpty() ? Set.of() : Collections.unmodifiableSet(out);
    }

    public boolean isRuleDisabled(String ruleId) {
        if (ruleId == null || ruleId.isBlank()) {
            return false;
        }
        return parseDisabledRuleIds().contains(ruleId.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * Parses {@link #ruleParameterOverridesJson} into a bounded map of {@code ruleId -> (paramName -> primitive)}.
     * Never throws on malformed or non-object JSON; invalid entries are ignored gracefully.
     */
    public Map<String, Map<String, Object>> parseRuleParameterOverrides() {
        if (ruleParameterOverridesJson == null || ruleParameterOverridesJson.isBlank()) {
            return Map.of();
        }
        try {
            JsonElement parsed = JsonParser.parseString(ruleParameterOverridesJson.trim());
            if (parsed == null || !parsed.isJsonObject()) {
                return Map.of();
            }
            JsonObject root = parsed.getAsJsonObject();
            Map<String, Map<String, Object>> result = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
                String ruleId = entry.getKey() != null ? entry.getKey().trim() : "";
                JsonElement val = entry.getValue();
                if (ruleId.isEmpty() || val == null || !val.isJsonObject()) {
                    continue;
                }
                Map<String, Object> params = new LinkedHashMap<>();
                for (Map.Entry<String, JsonElement> pEntry : val.getAsJsonObject().entrySet()) {
                    String pName = pEntry.getKey() != null ? pEntry.getKey().trim() : "";
                    JsonElement pVal = pEntry.getValue();
                    if (pName.isEmpty() || pVal == null || !pVal.isJsonPrimitive()) {
                        continue;
                    }
                    JsonPrimitive prim = pVal.getAsJsonPrimitive();
                    if (prim.isBoolean()) {
                        params.put(pName, prim.getAsBoolean());
                    } else if (prim.isNumber()) {
                        double d = prim.getAsDouble();
                        if (Double.isFinite(d)) {
                            params.put(pName, d);
                        }
                    } else if (prim.isString()) {
                        params.put(pName, prim.getAsString());
                    }
                }
                if (!params.isEmpty()) {
                    result.put(ruleId, Collections.unmodifiableMap(params));
                }
            }
            return result.isEmpty() ? Map.of() : Collections.unmodifiableMap(result);
        } catch (RuntimeException ignored) {
            return Map.of();
        }
    }

    /**
     * Returns {@code true} if {@link #ruleParameterOverridesJson} is blank or parses cleanly as a JSON object.
     */
    public boolean isRuleParameterOverridesValid() {
        if (ruleParameterOverridesJson == null || ruleParameterOverridesJson.isBlank()) {
            return true;
        }
        try {
            JsonElement parsed = JsonParser.parseString(ruleParameterOverridesJson.trim());
            return parsed != null && parsed.isJsonObject();
        } catch (RuntimeException ignored) {
            return false;
        }
    }
}
