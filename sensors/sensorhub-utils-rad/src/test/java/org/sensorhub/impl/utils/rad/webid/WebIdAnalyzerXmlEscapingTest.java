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

package org.sensorhub.impl.utils.rad.webid;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class WebIdAnalyzerXmlEscapingTest {

    @Test
    public void c3ConvertRadSamplerDataEscapesXmlMetacharactersInChannelData() {
        String samplerXml = """
                <RadSamplerData>
                  <ChannelDataString>10 20 &amp; <InjectedTag>evil</InjectedTag> 30</ChannelDataString>
                  <AcquisitionTime>60</AcquisitionTime>
                  <Neutrons>5</Neutrons>
                  <SerialNumber>SYC-01</SerialNumber>
                </RadSamplerData>
                """;
        String converted = WebIdAnalyzer.convertRadSamplerDataToN42(samplerXml);
        assertNotNull(converted);
        assertFalse("Raw unescaped XML tag must not be injected into ChannelData",
                converted.contains("<InjectedTag>"));
        assertTrue(converted.contains("&lt;InjectedTag&gt;"));
    }
}
