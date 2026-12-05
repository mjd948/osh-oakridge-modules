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

package com.botts.impl.service.oscar.diagnostics.health.advisor;

import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DiagnosticDomain;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.Severity;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.SubsystemType;

import java.util.Collections;
import java.util.Map;

/**
 * Evidence context handed from the Layer 1 statistical/physics evaluator to Layer 2
 * {@link EquipmentDiagnosticAdvisor} implementations.
 */
public record DiagnosticContext(
        String dtcCode,
        DiagnosticDomain domain,
        Severity severity,
        SubsystemType subsystemType,
        EquipmentProfile profile,
        String observedText,
        Map<String, Object> metrics
) {
    public DiagnosticContext {
        metrics = metrics != null ? Collections.unmodifiableMap(metrics) : Map.of();
    }

    public boolean flag(String key) {
        Object val = metrics.get(key);
        return Boolean.TRUE.equals(val);
    }

    public String stringMetric(String key, String defaultValue) {
        Object val = metrics.get(key);
        return val != null ? String.valueOf(val) : defaultValue;
    }

    public double doubleMetric(String key, double defaultValue) {
        Object val = metrics.get(key);
        if (val instanceof Number n) {
            return n.doubleValue();
        }
        return defaultValue;
    }
}
