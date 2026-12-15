/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 ******************************************************************************/

package com.botts.impl.sensor.phone;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import static com.botts.impl.sensor.phone.PhoneJson.*;

/**
 * One {@code POST …/live} body from the phone:
 * {@code {v, device{appVersion, batteryPct}, detector{kind, manufacturer, model, serial, firmware,
 * batteryPct, neutronCapable, spectrum, channels}, samples[{t, gCps, nCps?, doseUSvh?, sigma?,
 * alarm{active, kind, level}, fix?{lat, lon, alt, hAcc, t}}]}}.
 * Times are ISO-8601 instants (epoch seconds are accepted too).
 */
public final class PhoneLiveBatch {

    public static final int MAX_SAMPLES = 600;
    static final int MAX_TEXT_LENGTH = 256;

    public static final String KIND_NONE = "NONE";
    public static final String KIND_GAMMA = "GAMMA";
    public static final String KIND_NEUTRON = "NEUTRON";
    public static final String KIND_GAMMA_NEUTRON = "GAMMA_NEUTRON";

    public record Device(String appVersion, Integer batteryPct) {}

    public record Detector(String kind, String manufacturer, String model, String serial, String firmware,
                           Integer batteryPct, boolean neutronCapable, boolean spectrum, int channels) {}

    public record Fix(double lat, double lon, Double alt, Double hAcc, Instant time) {}

    public record Sample(Instant time, Double gammaCps, Double neutronCps, Double doseUSvh, Double sigma,
                         boolean alarmActive, String alarmKind, Integer alarmLevel, Fix fix) {

        public boolean gammaAlarm() {
            return alarmActive && (KIND_GAMMA.equals(alarmKind) || KIND_GAMMA_NEUTRON.equals(alarmKind));
        }

        public boolean neutronAlarm() {
            return alarmActive && (KIND_NEUTRON.equals(alarmKind) || KIND_GAMMA_NEUTRON.equals(alarmKind));
        }
    }

    private final int version;
    private final Device device;
    private final Detector detector;
    private final List<Sample> samples;

    public PhoneLiveBatch(int version, Device device, Detector detector, List<Sample> samples) {
        this.version = version;
        this.device = device;
        this.detector = detector;
        this.samples = Collections.unmodifiableList(new ArrayList<>(samples));
    }

    public int version() { return version; }
    public Device device() { return device; }
    public Detector detector() { return detector; }
    public List<Sample> samples() { return samples; }

    /**
     * @throws IllegalArgumentException when the body is not a batch this node can read; the
     * message is safe to return to the phone
     */
    public static PhoneLiveBatch parse(String json) {
        JsonObject root;
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonObject())
                throw new IllegalArgumentException("Body must be a JSON object");
            root = parsed.getAsJsonObject();
        } catch (JsonParseException e) {
            throw new IllegalArgumentException("Body is not valid JSON");
        }

        Integer v = integer(root, "v");
        if (v == null || v != 1)
            throw new IllegalArgumentException("Unsupported batch version " + v + "; this node reads v 1");

        JsonObject d = obj(root, "device");
        Device device = d == null ? null : new Device(strBounded(d, "appVersion", MAX_TEXT_LENGTH), integer(d, "batteryPct"));

        JsonObject det = obj(root, "detector");
        Detector detector = det == null ? null : new Detector(
                strBounded(det, "kind", MAX_TEXT_LENGTH), strBounded(det, "manufacturer", MAX_TEXT_LENGTH),
                strBounded(det, "model", MAX_TEXT_LENGTH), strBounded(det, "serial", MAX_TEXT_LENGTH),
                strBounded(det, "firmware", MAX_TEXT_LENGTH), integer(det, "batteryPct"), bool(det, "neutronCapable", false),
                bool(det, "spectrum", false), integer(det, "channels") != null ? integer(det, "channels") : 0);

        JsonElement s = root.get("samples");
        if (s == null || !s.isJsonArray())
            throw new IllegalArgumentException("'samples' must be an array");
        JsonArray array = s.getAsJsonArray();
        if (array.size() > MAX_SAMPLES)
            throw new IllegalArgumentException("Too many samples: " + array.size() + " (at most " + MAX_SAMPLES + ")");

        List<Sample> samples = new ArrayList<>(array.size());
        for (int i = 0; i < array.size(); i++) {
            JsonElement e = array.get(i);
            if (!e.isJsonObject())
                throw new IllegalArgumentException("samples[" + i + "] is not an object");
            samples.add(sample(e.getAsJsonObject(), i));
        }
        return new PhoneLiveBatch(v, device, detector, samples);
    }

    private static Sample sample(JsonObject o, int i) {
        Instant t;
        try {
            t = time(o, "t");
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("samples[" + i + "]: " + e.getMessage());
        }
        if (t == null)
            throw new IllegalArgumentException("samples[" + i + "] has no time 't'");

        JsonObject alarm = obj(o, "alarm");
        boolean active = bool(alarm, "active", false);
        String kind = normalizeKind(str(alarm, "kind"), active);
        Integer level = integer(alarm, "level");

        return new Sample(t, nonNegative(dbl(o, "gCps")), nonNegative(dbl(o, "nCps")),
                nonNegative(dbl(o, "doseUSvh")), dbl(o, "sigma"), active, kind, level, fix(obj(o, "fix"), t));
    }

    private static Double nonNegative(Double v) {
        return v != null && v >= 0 ? v : null;
    }

    static Fix fix(JsonObject f, Instant fallbackTime) {
        if (f == null)
            return null;
        Double lat = dbl(f, "lat");
        Double lon = dbl(f, "lon");
        if (lat == null || lon == null || Math.abs(lat) > 90 || Math.abs(lon) > 180 || (lat == 0.0 && lon == 0.0))
            return null;
        Instant ft;
        try {
            ft = time(f, "t");
        } catch (IllegalArgumentException e) {
            ft = null;
        }
        return new Fix(lat, lon, dbl(f, "alt"), dbl(f, "hAcc"), ft != null ? ft : fallbackTime);
    }

    /** NONE, GAMMA, NEUTRON or GAMMA_NEUTRON; an alarm of an unknown kind counts as gamma. */
    public static String normalizeKind(String kind, boolean active) {
        String k = kind == null ? "" : kind.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        switch (k) {
            case KIND_GAMMA:
            case KIND_NEUTRON:
            case KIND_GAMMA_NEUTRON:
                return k;
            case "NEUTRON_GAMMA":
                return KIND_GAMMA_NEUTRON;
            default:
                return active ? KIND_GAMMA : KIND_NONE;
        }
    }
}
