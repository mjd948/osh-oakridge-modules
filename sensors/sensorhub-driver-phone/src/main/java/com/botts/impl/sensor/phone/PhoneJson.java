/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 ******************************************************************************/

package com.botts.impl.sensor.phone;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.time.Instant;
import java.time.format.DateTimeParseException;

/** Lenient readers for the phone's JSON: a missing or null member reads as absent. */
final class PhoneJson {

    private PhoneJson() {
    }

    static JsonObject obj(JsonObject o, String key) {
        JsonElement e = o != null ? o.get(key) : null;
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    static String str(JsonObject o, String key) {
        JsonElement e = o != null ? o.get(key) : null;
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive())
            return null;
        return e.getAsString();
    }

    static Double dbl(JsonObject o, String key) {
        JsonElement e = o != null ? o.get(key) : null;
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive())
            return null;
        JsonPrimitive p = e.getAsJsonPrimitive();
        try {
            double v = p.isNumber() ? p.getAsDouble() : Double.parseDouble(p.getAsString());
            return Double.isFinite(v) ? v : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static Integer integer(JsonObject o, String key) {
        Double d = dbl(o, key);
        return d != null ? (int) Math.round(d) : null;
    }

    static boolean bool(JsonObject o, String key, boolean fallback) {
        JsonElement e = o != null ? o.get(key) : null;
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive())
            return fallback;
        JsonPrimitive p = e.getAsJsonPrimitive();
        if (p.isBoolean())
            return p.getAsBoolean();
        return "true".equalsIgnoreCase(p.getAsString());
    }

    /**
     * A time the phone sent: an ISO-8601 instant ({@code 2026-11-26T12:00:00.000Z}) or epoch
     * seconds. Null when absent.
     *
     * @throws IllegalArgumentException when present but unreadable
     */
    static Instant time(JsonObject o, String key) {
        JsonElement e = o != null ? o.get(key) : null;
        if (e == null || e.isJsonNull())
            return null;
        if (!e.isJsonPrimitive())
            throw new IllegalArgumentException("'" + key + "' is not a time");
        JsonPrimitive p = e.getAsJsonPrimitive();
        if (p.isNumber()) {
            double s = p.getAsDouble();
            if (!Double.isFinite(s))
                throw new IllegalArgumentException("'" + key + "' is not a time");
            return Instant.ofEpochMilli(Math.round(s * 1000.0));
        }
        try {
            return Instant.parse(p.getAsString().trim());
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException("'" + key + "' is not an ISO-8601 time: " + p.getAsString());
        }
    }

    static double epochSeconds(Instant t) {
        return t.toEpochMilli() / 1000.0;
    }
}
