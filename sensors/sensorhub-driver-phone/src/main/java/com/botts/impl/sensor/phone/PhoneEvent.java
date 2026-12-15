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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeMap;
import java.util.regex.Pattern;

import static com.botts.impl.sensor.phone.PhoneJson.*;

/**
 * The {@code event} field of a {@code POST …/event}: one phone alarm, summarized.
 * {@code {v, eventId, startTime, endTime, alarmKind, alarmLevel, maxGammaCps, maxNeutronCps,
 * neutronBackgroundCps, maxDoseUSvh, alarmFix{lat, lon}, nuclides[{name, category, confidence}],
 * webId{enabled, drf}}}; the phone also sends {@code peakSigma}, {@code model}, {@code serial}
 * and {@code identification}.
 */
public final class PhoneEvent {

    /** Event IDs as the phone makes them ({@code 20261126T120000Z-ab12}), or anything as safe in a path. */
    public static final Pattern EVENT_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
    static final int MAX_CANONICAL_DEPTH = 16;
    static final int MAX_NUCLIDES = 64;
    static final int MAX_DRF_LENGTH = 128;
    static final int MAX_TEXT_LENGTH = 256;

    public record Nuclide(String name, String category, Double confidence) {}

    private final JsonObject raw;
    private final String eventId;
    private final Instant startTime;
    private final Instant endTime;
    private final String alarmKind;
    private final Integer alarmLevel;
    private final Double maxGammaCps;
    private final Double maxNeutronCps;
    private final Double neutronBackgroundCps;
    private final Double maxDoseUSvh;
    private final Double alarmLat;
    private final Double alarmLon;
    private final List<Nuclide> nuclides;
    private final boolean webIdEnabled;
    private final String webIdDrf;
    private final String identification;

    private PhoneEvent(JsonObject raw) {
        this.raw = raw;
        Integer v = integer(raw, "v");
        if (v == null || v != 1)
            throw new IllegalArgumentException("Unsupported event version " + v + "; this node reads v 1");

        eventId = str(raw, "eventId");
        if (eventId == null || !EVENT_ID.matcher(eventId).matches())
            throw new IllegalArgumentException("'eventId' is missing or malformed");

        Instant start = time(raw, "startTime");
        if (start == null)
            throw new IllegalArgumentException("'startTime' is missing");
        Instant end = time(raw, "endTime");
        if (end == null)
            end = start;
        if (end.isBefore(start))
            throw new IllegalArgumentException("'endTime' is before 'startTime'");
        startTime = start;
        endTime = end;

        alarmKind = PhoneLiveBatch.normalizeKind(str(raw, "alarmKind"), true);
        alarmLevel = integer(raw, "alarmLevel");
        maxGammaCps = dbl(raw, "maxGammaCps");
        maxNeutronCps = dbl(raw, "maxNeutronCps");
        neutronBackgroundCps = dbl(raw, "neutronBackgroundCps");
        maxDoseUSvh = dbl(raw, "maxDoseUSvh");

        var fix = PhoneLiveBatch.fix(obj(raw, "alarmFix"), start);
        alarmLat = fix != null ? fix.lat() : null;
        alarmLon = fix != null ? fix.lon() : null;

        List<Nuclide> list = new ArrayList<>();
        JsonElement n = raw.get("nuclides");
        if (n != null && n.isJsonArray()) {
            JsonArray arr = n.getAsJsonArray();
            if (arr.size() > MAX_NUCLIDES)
                throw new IllegalArgumentException("Too many nuclides: " + arr.size() + " (at most " + MAX_NUCLIDES + ")");
            for (JsonElement e : arr) {
                if (e.isJsonObject()) {
                    JsonObject o = e.getAsJsonObject();
                    String name = strBounded(o, "name", MAX_TEXT_LENGTH);
                    if (name != null && !name.isBlank())
                        list.add(new Nuclide(name, strBounded(o, "category", MAX_TEXT_LENGTH), dbl(o, "confidence")));
                }
            }
        }
        nuclides = List.copyOf(list);

        JsonObject webId = obj(raw, "webId");
        webIdEnabled = bool(webId, "enabled", false);
        String rawDrf = strBounded(webId, "drf", MAX_DRF_LENGTH);
        if (rawDrf != null && rawDrf.chars().anyMatch(ch -> ch < 0x20 || ch == 0x7F))
            rawDrf = null;
        webIdDrf = rawDrf;
        identification = strBounded(raw, "identification", MAX_TEXT_LENGTH);
        // Validate nesting depth eagerly so malformed payloads fail cleanly as 400 in parse().
        checkDepth(raw, 0);
    }

    /**
     * @throws IllegalArgumentException when the field is not an event this node can read; the
     * message is safe to return to the phone
     */
    public static PhoneEvent parse(String json) {
        if (json == null || json.isBlank())
            throw new IllegalArgumentException("The 'event' field is missing");
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(json);
        } catch (JsonParseException e) {
            throw new IllegalArgumentException("The 'event' field is not valid JSON");
        }
        if (!parsed.isJsonObject())
            throw new IllegalArgumentException("The 'event' field must be a JSON object");
        return new PhoneEvent(parsed.getAsJsonObject());
    }

    public String eventId() { return eventId; }
    public Instant startTime() { return startTime; }
    public Instant endTime() { return endTime; }
    public String alarmKind() { return alarmKind; }
    public Integer alarmLevel() { return alarmLevel; }
    public Double maxGammaCps() { return maxGammaCps; }
    public Double maxNeutronCps() { return maxNeutronCps; }
    public Double neutronBackgroundCps() { return neutronBackgroundCps; }
    public Double maxDoseUSvh() { return maxDoseUSvh; }
    public Double alarmLat() { return alarmLat; }
    public Double alarmLon() { return alarmLon; }
    public boolean hasAlarmFix() { return alarmLat != null && alarmLon != null; }
    public List<Nuclide> nuclides() { return nuclides; }
    public boolean webIdEnabled() { return webIdEnabled; }
    public String webIdDrf() { return webIdDrf; }
    public String identification() { return identification; }

    public boolean gammaAlarm() {
        return !PhoneLiveBatch.KIND_NEUTRON.equals(alarmKind);
    }

    public boolean neutronAlarm() {
        return PhoneLiveBatch.KIND_NEUTRON.equals(alarmKind) || PhoneLiveBatch.KIND_GAMMA_NEUTRON.equals(alarmKind);
    }

    /** The category stored on the occupancy: Gamma, Neutron or Gamma-Neutron. */
    public String alarmCategory() {
        return switch (alarmKind) {
            case PhoneLiveBatch.KIND_NEUTRON -> "Neutron";
            case PhoneLiveBatch.KIND_GAMMA_NEUTRON -> "Gamma-Neutron";
            default -> "Gamma";
        };
    }

    /** The event as the phone sent it. */
    public JsonObject raw() {
        return raw.deepCopy();
    }

    /** The event with every object's members in name order, so two sends of one event compare equal. */
    public String canonicalJson() {
        return canonical(raw, 0).toString();
    }

    /**
     * What makes a retry "the same content": a SHA-256 of {@link #canonicalJson()}. The N42 is
     * left out on purpose: the phone writes a fresh {@code n42DocUUID} into it on every send,
     * and the operator's notes (its Remarks) may change between a lost reply and the retry.
     */
    public String contentHash() {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonicalJson().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void checkDepth(JsonElement e, int depth) {
        if (depth > MAX_CANONICAL_DEPTH)
            throw new IllegalArgumentException("The 'event' JSON nesting depth exceeds " + MAX_CANONICAL_DEPTH);
        if (e.isJsonObject()) {
            for (var entry : e.getAsJsonObject().entrySet())
                checkDepth(entry.getValue(), depth + 1);
        } else if (e.isJsonArray()) {
            for (JsonElement x : e.getAsJsonArray())
                checkDepth(x, depth + 1);
        }
    }

    private static JsonElement canonical(JsonElement e, int depth) {
        if (depth > MAX_CANONICAL_DEPTH)
            throw new IllegalArgumentException("The 'event' JSON nesting depth exceeds " + MAX_CANONICAL_DEPTH);
        if (e.isJsonObject()) {
            TreeMap<String, JsonElement> sorted = new TreeMap<>();
            for (var entry : e.getAsJsonObject().entrySet())
                sorted.put(entry.getKey(), canonical(entry.getValue(), depth + 1));
            JsonObject out = new JsonObject();
            sorted.forEach(out::add);
            return out;
        }
        if (e.isJsonArray()) {
            JsonArray out = new JsonArray();
            for (JsonElement x : e.getAsJsonArray())
                out.add(canonical(x, depth + 1));
            return out;
        }
        return e;
    }

    double startEpochSeconds() { return epochSeconds(startTime); }
    double endEpochSeconds() { return epochSeconds(endTime); }
}
