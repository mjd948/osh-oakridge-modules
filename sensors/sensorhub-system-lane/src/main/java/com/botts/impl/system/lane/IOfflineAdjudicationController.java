/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 Copyright (C) 2026 Oak Ridge National Laboratory. All Rights Reserved.

 ******************************************************************************/

package com.botts.impl.system.lane;

/**
 * Callback implemented by services (such as {@code OSCARServiceModule}) that maintain
 * fallback command receivers for offline, stopped, or retired {@code adjudicationControl}
 * command streams.
 *
 * <p>Invoked synchronously by {@link LaneSystem} prior to live driver registration so a
 * starting lane never collides with an active fallback receiver on the same EventBus topic.
 */
public interface IOfflineAdjudicationController {

    /**
     * Synchronously detaches any active offline adjudication fallback receiver for the
     * given system UID before a live driver registers on the EventBus.
     *
     * @param systemUid unique identifier of the system about to initialize or start
     */
    void releaseOfflineAdjudication(String systemUid);
}
