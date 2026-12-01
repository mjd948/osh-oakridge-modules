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

package org.sensorhub.impl.security.session;

import org.eclipse.jetty.util.security.Credential;
import org.eclipse.jetty.util.security.CredentialProvider;
import org.eclipse.jetty.util.security.Password;

/**
 * Jetty {@link CredentialProvider} for {@code PBKDF2WithHmacSHA256:<iterations>:<salt>:<hash>}
 * credentials so Jetty {@code Credential.getCredential(...)} callers (such as HiveMQ MQTT
 * authentication and {@code OshLoginService}) transparently verify SHA-256 PBKDF2 hashes.
 */
public final class Pbkdf2Sha256CredentialProvider implements CredentialProvider {

    @Override
    public Credential getCredential(String credential) {
        if (credential == null || !credential.startsWith(PasswordHasher.PREFIX)) {
            return null;
        }
        return new Pbkdf2Sha256Credential(credential);
    }

    @Override
    public String getPrefix() {
        return PasswordHasher.PREFIX;
    }

    private static final class Pbkdf2Sha256Credential extends Credential {
        private static final long serialVersionUID = 1L;
        private final String encoded;

        private Pbkdf2Sha256Credential(String encoded) {
            this.encoded = encoded;
        }

        @Override
        public boolean check(Object credentials) {
            if (credentials == null) {
                return false;
            }
            if (credentials instanceof String s) {
                return PasswordHasher.verifyPassword(encoded, s);
            }
            if (credentials instanceof Password p) {
                return PasswordHasher.verifyPassword(encoded, p.toString());
            }
            if (credentials instanceof char[] chars) {
                return PasswordHasher.verifyPassword(encoded, new String(chars));
            }
            return false;
        }

        @Override
        public String toString() {
            return encoded;
        }
    }
}
