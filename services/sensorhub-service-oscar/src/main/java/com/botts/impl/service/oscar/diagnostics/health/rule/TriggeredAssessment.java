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

package com.botts.impl.service.oscar.diagnostics.health.rule;

import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.Severity;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.SparklineSeries;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable Layer 1 diagnostic finding emitted by a {@link SubsystemAssessmentRule}
 * before Layer 2 advisor enrichment and Smart Re-Arming state transitions.
 */
public record TriggeredAssessment(
        DtcCode code,
        Severity severity,
        String targetUid,
        String targetLabel,
        String operationalView,
        String equipmentFamily,
        String driverModel,
        int occurrenceCount,
        int windowDays,
        double currentRateMetric,
        String observedText,
        Map<String, Object> metrics,
        SparklineSeries sparkline,
        List<String> recentFaultTimestamps,
        String ruleId,
        String ruleVersion,
        String advisorId
) {
    public TriggeredAssessment {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(targetUid, "targetUid");
        metrics = metrics == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(metrics));
        recentFaultTimestamps = recentFaultTimestamps == null
                ? List.of()
                : List.copyOf(recentFaultTimestamps);
    }

    public String key() {
        return code.code() + "|" + targetUid;
    }

    public TriggeredAssessment withRuleProvenance(String fallbackRuleId, String fallbackRuleVersion) {
        String resolvedRuleId = (ruleId != null && !ruleId.isBlank()) ? ruleId.trim() : fallbackRuleId;
        String resolvedVersion = (ruleVersion != null && !ruleVersion.isBlank()) ? ruleVersion.trim() : fallbackRuleVersion;
        if (Objects.equals(resolvedRuleId, ruleId) && Objects.equals(resolvedVersion, ruleVersion)) {
            return this;
        }
        return new TriggeredAssessment(
                code,
                severity,
                targetUid,
                targetLabel,
                operationalView,
                equipmentFamily,
                driverModel,
                occurrenceCount,
                windowDays,
                currentRateMetric,
                observedText,
                metrics,
                sparkline,
                recentFaultTimestamps,
                resolvedRuleId,
                resolvedVersion,
                advisorId
        );
    }
}
