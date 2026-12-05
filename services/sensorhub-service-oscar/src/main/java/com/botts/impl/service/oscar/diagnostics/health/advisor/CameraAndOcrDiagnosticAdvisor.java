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

import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.DtcCode;
import com.botts.impl.service.oscar.diagnostics.health.SubsystemHealthModels.SubsystemType;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Built-in Layer 2 diagnostic advisor for RTSP/FFmpeg cameras, PP-OCRv3/PARSeq vehicle OCR,
 * and per-lane WebRelay-Quad hardware controllers.
 */
public final class CameraAndOcrDiagnosticAdvisor implements EquipmentDiagnosticAdvisor {

    public static final String ADVISOR_ID = "camera-ocr";

    @Override
    public String advisorId() {
        return ADVISOR_ID;
    }

    @Override
    public String displayName() {
        return "Camera, Optics, OCR & WebRelay Advisor";
    }

    @Override
    public List<String> supportedFamilies() {
        return List.of("CAMERA_RTSP", "OCR_ENGINE", "WEBRELAY");
    }

    @Override
    public int priority() {
        return 40;
    }

    @Override
    public boolean supports(EquipmentProfile profile) {
        if (profile == null) {
            return false;
        }
        if ("CAMERA".equalsIgnoreCase(profile.subsystemType())) {
            return true;
        }
        String text = profile.normalizedSearchText();
        return text.contains("camera")
                || text.contains("ffmpeg")
                || text.contains("rtsp")
                || text.contains("ocr")
                || text.contains("webrelay");
    }

    @Override
    public Optional<AdvisorGuidance> advise(DiagnosticContext ctx) {
        if (ctx == null || ctx.dtcCode() == null) {
            return Optional.empty();
        }
        DtcCode code = DtcCode.fromCode(ctx.dtcCode());
        if (code != DtcCode.DIAG_CAM_OPTICS_OCR && ctx.subsystemType() != SubsystemType.CAMERA) {
            return Optional.empty();
        }

        List<String> causes = new ArrayList<>();
        List<String> checks = new ArrayList<>();
        List<String> tags = new ArrayList<>();

        if (ctx.flag("nightLowLuma")) {
            causes.add("Possible failed IR illuminator, dirty/fogged camera housing glass, or physical obstruction");
            checks.add("Visually check nighttime lane illumination and IR illuminator operation, and clean the exterior housing glass/lens when safely accessible.");
            tags.add("OPTICS-AND-ILLUMINATION");
        }
        if (ctx.flag("ocrConfidenceDrop")) {
            causes.add("Possible camera mount movement, focus drift, glare, or lighting change reducing OCR readability");
            checks.add("Review recent container/plate captures for glare, blur, or framing shift, and check camera mount stability and lane lighting.");
            tags.add("VEHICLE-OCR");
        }
        if (ctx.flag("rtspChurn") || ctx.flag("webrelayErrors")) {
            causes.add("Possible PoE switch port instability, outdoor Ethernet cabling degradation, or WebRelay controller network/power error");
            checks.add("Check the PoE switch port power budget, external Ethernet cabling/connectors, and WebRelay controller reachability.");
            tags.add("CAMERA-LINK-AND-POWER");
            if (ctx.flag("webrelayErrors")) {
                tags.add("WEBRELAY-STATUS");
            }
        }
        if (causes.isEmpty()) {
            causes.add("Possible camera stream instability, optical fouling, or OCR/relay degradation");
        }
        if (checks.isEmpty()) {
            checks.add("Inspect camera PoE link, exterior optics/IR illuminator, OCR confidence trend, and WebRelay status.");
        }
        if (tags.isEmpty()) {
            tags.add("OPTICS-AND-ILLUMINATION");
        }

        return Optional.of(new AdvisorGuidance(
                ADVISOR_ID,
                "Degraded camera uptime, nighttime optics, or OCR confidence can reduce evidentiary frame quality and automated vehicle ID capture; radiation detection remains independent.",
                causes,
                checks,
                ctx.stringMetric("detail", "Inspect RTSP reconnect counts, nighttime luminance, OCR P50 confidence, and WebRelay error logs."),
                tags
        ));
    }
}
