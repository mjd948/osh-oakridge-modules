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

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Self-describing tunable parameter metadata exposed by a Layer 1
 * {@link SubsystemAssessmentRule} for validated runtime overrides and
 * {@code GET /sensorhub/oscar/diagnostics/rules} introspection.
 */
public record RuleParameterDescriptor(
        String name,
        String type,
        Object defaultValue,
        Double minValue,
        Double maxValue,
        String unit,
        String description
) {
    public static final String TYPE_DOUBLE = "DOUBLE";
    public static final String TYPE_INT = "INT";
    public static final String TYPE_BOOLEAN = "BOOLEAN";

    public RuleParameterDescriptor {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
    }

    public static RuleParameterDescriptor ofDouble(
            String name,
            double defaultValue,
            double minValue,
            double maxValue,
            String unit,
            String description
    ) {
        return new RuleParameterDescriptor(name, TYPE_DOUBLE, defaultValue, minValue, maxValue, unit, description);
    }

    public static RuleParameterDescriptor ofInt(
            String name,
            int defaultValue,
            int minValue,
            int maxValue,
            String unit,
            String description
    ) {
        return new RuleParameterDescriptor(
                name,
                TYPE_INT,
                defaultValue,
                (double) minValue,
                (double) maxValue,
                unit,
                description
        );
    }

    public static RuleParameterDescriptor ofBoolean(
            String name,
            boolean defaultValue,
            String description
    ) {
        return new RuleParameterDescriptor(name, TYPE_BOOLEAN, defaultValue, null, null, "", description);
    }

    public Map<String, Object> toMap(Object effectiveValue) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("type", type);
        m.put("defaultValue", defaultValue);
        m.put("effectiveValue", effectiveValue != null ? effectiveValue : defaultValue);
        m.put("minValue", minValue);
        m.put("maxValue", maxValue);
        m.put("unit", unit != null ? unit : "");
        m.put("description", description != null ? description : "");
        return m;
    }
}
