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
import com.botts.impl.service.oscar.diagnostics.health.advisor.EquipmentProfile;

import java.util.List;

/**
 * Layer 1 pluggable assessment rule SPI allowing detector packs, research groups, and
 * third-party modules to register custom statistical or physics-based diagnostic detectors
 * via {@link SubsystemAssessmentRegistry} and {@link java.util.ServiceLoader}.
 *
 * <p>Built-in calibrated OSCAR rules register at {@link #BUILTIN_PRIORITY} ({@code 100}).
 * An external rule targeting the same {@link #targetDtc()} with a lower {@link #priority()}
 * number ({@code < 100}) overrides the built-in rule for every target whose
 * {@link EquipmentProfile} matches {@link #supports(EquipmentProfile)}, while distinct rules
 * for non-overlapping equipment families coexist cleanly.</p>
 */
public interface SubsystemAssessmentRule {

    int BUILTIN_PRIORITY = 100;

    String ruleId();

    String version();

    String displayName();

    String description();

    DtcCode targetDtc();

    default int priority() {
        return BUILTIN_PRIORITY;
    }

    List<String> supportedFamilies();

    boolean supports(EquipmentProfile profile);

    default List<RuleParameterDescriptor> parameterDescriptors() {
        return List.of();
    }

    List<TriggeredAssessment> evaluate(AssessmentContext ctx);
}
