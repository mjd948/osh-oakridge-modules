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

import java.util.Locale;

/**
 * Equipment identification profile supplied to Layer 2 {@link EquipmentDiagnosticAdvisor} plugins.
 */
public record EquipmentProfile(
        String equipmentFamily,
        String driverClass,
        String modelName,
        String subsystemType,
        String targetUid,
        String targetLabel
) {
    public String normalizedSearchText() {
        StringBuilder sb = new StringBuilder();
        appendToken(sb, equipmentFamily);
        appendToken(sb, driverClass);
        appendToken(sb, modelName);
        appendToken(sb, subsystemType);
        appendToken(sb, targetUid);
        appendToken(sb, targetLabel);
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    private static void appendToken(StringBuilder sb, String value) {
        if (value != null && !value.isBlank()) {
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(value.trim());
        }
    }
}
