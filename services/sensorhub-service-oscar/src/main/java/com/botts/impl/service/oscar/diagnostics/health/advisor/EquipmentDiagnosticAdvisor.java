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

import java.util.List;
import java.util.Optional;

/**
 * Layer 2 modular SPI allowing per-driver and third-party equipment packs to attach
 * hardware-aware, evidence-first maintenance guidance to Layer 1 Diagnostic Trouble Codes
 * via {@link EquipmentDiagnosticAdvisorRegistry} and {@link java.util.ServiceLoader}.
 */
public interface EquipmentDiagnosticAdvisor {

    String advisorId();

    String displayName();

    List<String> supportedFamilies();

    int priority();

    boolean supports(EquipmentProfile profile);

    Optional<AdvisorGuidance> advise(DiagnosticContext ctx);
}
