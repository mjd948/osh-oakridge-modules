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

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import org.eclipse.jetty.util.security.Credential;

/**
 * Generates and verifies OSCAR PBKDF2 password credentials.
 *
 * <p>All newly hashed and rotated passwords use {@code PBKDF2WithHmacSHA256} with
 * {@code 310,000} iterations and 256-bit derived keys
 * ({@code PBKDF2WithHmacSHA256:310000:<base64Salt>:<base64Hash>}), while transparently
 * verifying legacy {@code PBKDF2WithHmacSHA1:<strength>:<base64Salt>:<base64Hash>}
 * hashes so existing deployments upgrade seamlessly on next successful sign-in.</p>
 */
public final class PasswordHasher {
    public static final String ALGORITHM = "PBKDF2WithHmacSHA256";
    public static final int DEFAULT_ITERATIONS = 310_000;
    public static final int MIN_ITERATIONS = 10_000;
    public static final int MAX_ITERATIONS = 2_000_000;
    public static final int HASH_BITS = 256;
    public static final int SALT_BYTES = 16;
    public static final String PREFIX = ALGORITHM + ":";

    public static final String LEGACY_SHA1_ALGORITHM = "PBKDF2WithHmacSHA1";
    public static final String LEGACY_SHA1_PREFIX = LEGACY_SHA1_ALGORITHM + ":";
    public static final int DEFAULT_STRENGTH = 16;
    public static final int MIN_LEGACY_STRENGTH = 10;
    public static final int MAX_LEGACY_STRENGTH = 24;
    public static final int LEGACY_SHA1_HASH_BITS = 128;

    private static final char[] UNAMBIGUOUS_ALPHABET =
            "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private PasswordHasher() {
    }

    public static String hashPassword(String password) {
        return hashPasswordWithIterations(password, DEFAULT_ITERATIONS);
    }

    public static String hashPassword(String password, int iterationsOrStrength) {
        if (iterationsOrStrength >= MIN_ITERATIONS && iterationsOrStrength <= MAX_ITERATIONS) {
            return hashPasswordWithIterations(password, iterationsOrStrength);
        }
        if (iterationsOrStrength >= MIN_LEGACY_STRENGTH && iterationsOrStrength <= MAX_LEGACY_STRENGTH) {
            int mapped = Math.min(MAX_ITERATIONS, Math.max(DEFAULT_ITERATIONS, 1 << iterationsOrStrength));
            return hashPasswordWithIterations(password, mapped);
        }
        throw new IllegalArgumentException("Invalid PBKDF2 iteration count/strength: " + iterationsOrStrength);
    }

    public static String hashPasswordWithIterations(String password, int iterations) {
        if (password == null || password.isEmpty())
            throw new IllegalArgumentException("Password must not be empty");
        if (iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS)
            throw new IllegalArgumentException("Invalid PBKDF2 iteration count");
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        char[] passwordChars = password.toCharArray();
        PBEKeySpec spec = new PBEKeySpec(passwordChars, salt, iterations, HASH_BITS);
        try {
            SecretKeyFactory skf = SecretKeyFactory.getInstance(ALGORITHM);
            byte[] hash = skf.generateSecret(spec).getEncoded();
            Base64.Encoder b64 = Base64.getEncoder();
            return PREFIX + iterations + ":" + b64.encodeToString(salt) + ":" + b64.encodeToString(hash);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot hash password with " + ALGORITHM, e);
        } finally {
            spec.clearPassword();
            Arrays.fill(passwordChars, '\0');
        }
    }

    static String hashLegacySha1(String password, int strength) {
        if (password == null || password.isEmpty())
            throw new IllegalArgumentException("Password must not be empty");
        if (strength < MIN_LEGACY_STRENGTH || strength > MAX_LEGACY_STRENGTH)
            throw new IllegalArgumentException("Invalid legacy PBKDF2 strength");
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        char[] passwordChars = password.toCharArray();
        PBEKeySpec spec = new PBEKeySpec(passwordChars, salt, 1 << strength, LEGACY_SHA1_HASH_BITS);
        try {
            SecretKeyFactory skf = SecretKeyFactory.getInstance(LEGACY_SHA1_ALGORITHM);
            byte[] hash = skf.generateSecret(spec).getEncoded();
            Base64.Encoder b64 = Base64.getEncoder();
            return LEGACY_SHA1_PREFIX + strength + ":" + b64.encodeToString(salt) + ":" + b64.encodeToString(hash);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot hash password with " + LEGACY_SHA1_ALGORITHM, e);
        } finally {
            spec.clearPassword();
            Arrays.fill(passwordChars, '\0');
        }
    }

    public static boolean isSupportedPbkdf2Hash(String storedCredential) {
        if (storedCredential == null || storedCredential.isEmpty())
            return false;
        if (storedCredential.startsWith(PREFIX)) {
            return parseSha256Params(storedCredential) != null;
        }
        if (storedCredential.startsWith(LEGACY_SHA1_PREFIX)) {
            return parseLegacySha1Params(storedCredential) != null;
        }
        return false;
    }

    public static boolean needsRehash(String storedCredential) {
        if (storedCredential == null || !storedCredential.startsWith(PREFIX)) {
            return true;
        }
        ParsedPbkdf2 parsed = parseSha256Params(storedCredential);
        if (parsed == null) {
            return true;
        }
        return parsed.iterations() < DEFAULT_ITERATIONS || parsed.expectedHash().length < (HASH_BITS / 8);
    }

    public static boolean verifyPassword(String storedCredential, String candidatePassword) {
        if (storedCredential == null || storedCredential.isEmpty() || candidatePassword == null)
            return false;
        if (storedCredential.startsWith(PREFIX)) {
            ParsedPbkdf2 parsed = parseSha256Params(storedCredential);
            if (parsed == null)
                return false;
            return verifyPbkdf2(ALGORITHM, parsed, candidatePassword);
        }
        if (storedCredential.startsWith(LEGACY_SHA1_PREFIX)) {
            ParsedPbkdf2 parsed = parseLegacySha1Params(storedCredential);
            if (parsed == null)
                return false;
            return verifyPbkdf2(LEGACY_SHA1_ALGORITHM, parsed, candidatePassword);
        }
        try {
            Credential cred = Credential.getCredential(storedCredential);
            return cred != null && cred.check(candidatePassword);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private record ParsedPbkdf2(int iterations, byte[] salt, byte[] expectedHash) {}

    private static ParsedPbkdf2 parseSha256Params(String storedCredential) {
        try {
            String rest = storedCredential.substring(PREFIX.length());
            int firstSep = rest.indexOf(':');
            if (firstSep <= 0)
                return null;
            int iterations = Integer.parseInt(rest.substring(0, firstSep));
            if (iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS)
                return null;
            String saltAndHash = rest.substring(firstSep + 1);
            int secondSep = saltAndHash.indexOf(':');
            if (secondSep <= 0)
                return null;
            byte[] salt = Base64.getDecoder().decode(saltAndHash.substring(0, secondSep));
            byte[] expectedHash = Base64.getDecoder().decode(saltAndHash.substring(secondSep + 1));
            if (salt.length < 8 || expectedHash.length < 16 || expectedHash.length > 64)
                return null;
            return new ParsedPbkdf2(iterations, salt, expectedHash);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static ParsedPbkdf2 parseLegacySha1Params(String storedCredential) {
        try {
            String rest = storedCredential.substring(LEGACY_SHA1_PREFIX.length());
            int firstSep = rest.indexOf(':');
            if (firstSep <= 0)
                return null;
            int strength = Integer.parseInt(rest.substring(0, firstSep));
            if (strength < MIN_LEGACY_STRENGTH || strength > MAX_LEGACY_STRENGTH)
                return null;
            String saltAndHash = rest.substring(firstSep + 1);
            int secondSep = saltAndHash.indexOf(':');
            if (secondSep <= 0)
                return null;
            byte[] salt = Base64.getDecoder().decode(saltAndHash.substring(0, secondSep));
            byte[] expectedHash = Base64.getDecoder().decode(saltAndHash.substring(secondSep + 1));
            if (salt.length < 8 || expectedHash.length < 16 || expectedHash.length > 64)
                return null;
            return new ParsedPbkdf2(1 << strength, salt, expectedHash);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static boolean verifyPbkdf2(String algorithm, ParsedPbkdf2 parsed, String candidatePassword) {
        char[] passwordChars = candidatePassword.toCharArray();
        PBEKeySpec spec = new PBEKeySpec(
                passwordChars, parsed.salt(), parsed.iterations(), parsed.expectedHash().length * 8);
        try {
            SecretKeyFactory skf = SecretKeyFactory.getInstance(algorithm);
            byte[] actualHash = skf.generateSecret(spec).getEncoded();
            return MessageDigest.isEqual(parsed.expectedHash(), actualHash);
        } catch (RuntimeException | GeneralSecurityException e) {
            return false;
        } finally {
            spec.clearPassword();
            Arrays.fill(passwordChars, '\0');
        }
    }

    public static String sha256Hex(String input) {
        byte[] digest = sha256(input.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(Character.forDigit((b >> 4) & 0x0f, 16));
            sb.append(Character.forDigit(b & 0x0f, 16));
        }
        return sb.toString();
    }

    public static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static String randomBase64Url(int numBytes) {
        byte[] bytes = new byte[numBytes];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String randomHex(int numBytes) {
        byte[] bytes = new byte[numBytes];
        RANDOM.nextBytes(bytes);
        StringBuilder sb = new StringBuilder(numBytes * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0x0f, 16));
            sb.append(Character.forDigit(b & 0x0f, 16));
        }
        return sb.toString();
    }

    /**
     * Generates a readable 19-character temporary password formatted as
     * {@code xxxx-xxxx-xxxx-xxxx} using unambiguous alphanumeric characters
     * suitable for phone-free / SCIF workstation entry.
     */
    public static String generateTemporaryPassword() {
        StringBuilder sb = new StringBuilder(19);
        for (int group = 0; group < 4; group++) {
            if (group > 0)
                sb.append('-');
            for (int i = 0; i < 4; i++) {
                sb.append(UNAMBIGUOUS_ALPHABET[RANDOM.nextInt(UNAMBIGUOUS_ALPHABET.length)]);
            }
        }
        return sb.toString();
    }

    public static boolean isValidUnpaddedBase64Url(String value) {
        if (value == null || value.isEmpty() || value.length() > 2048 || value.length() % 4 == 1)
            return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '-' || c == '_';
            if (!ok)
                return false;
        }
        return true;
    }

    public static byte[] decodeBase64Url(String value) {
        if (!isValidUnpaddedBase64Url(value))
            throw new IllegalArgumentException("Invalid unpadded Base64URL value");
        return Base64.getUrlDecoder().decode(value);
    }

    public static String encodeBase64Url(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
