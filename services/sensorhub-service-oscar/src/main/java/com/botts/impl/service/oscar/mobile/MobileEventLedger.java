/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 ******************************************************************************/

package com.botts.impl.service.oscar.mobile;

import com.botts.api.service.bucket.IBucketStore;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import org.sensorhub.api.datastore.DataStoreException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;

/**
 * What this node has done with each phone alarm, one JSON object per event in the {@code mobile}
 * bucket at {@code <lane>/events/<eventId>.json}, beside the raw N42 at
 * {@code <lane>/events/<eventId>.n42}. It makes uploads idempotent: a retry of an event that is
 * already linked gets the first reply back, a retry after a crash resumes where the first try
 * stopped, and the same ID with different content is refused.
 */
public class MobileEventLedger {

    public static final String BUCKET = "mobile";

    public static final String STATUS_RECEIVED = "received";
    public static final String STATUS_OCCUPANCY = "occupancy";
    public static final String STATUS_LINKED = "linked";

    private static final Logger logger = LoggerFactory.getLogger(MobileEventLedger.class);
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Map<String, String> JSON_METADATA = Map.of("Content-Type", "application/json");
    private static final Map<String, String> N42_METADATA = Map.of("Content-Type", "application/xml");

    /** One event's record. Field names are the JSON's. */
    public static class Entry {
        public int v = 1;
        public String eventId;
        public String laneKey;
        public String laneUid;
        public String contentHash;
        public String status;
        public String occupancyObsId;
        /** attached, none, failed, or queued (with Web-ID, which publishes it) */
        public String n42;
        public String n42Key;
        /** off, queued, done, failed */
        public String webId;
        public String webIdError;
        public String receivedAt;
        public String linkedAt;
        public String updatedAt;
        /** The body this node answered with when it linked the event; a retry gets it again. */
        public JsonObject reply;
        /** The event as the phone sent it. */
        public JsonObject event;
    }

    private final IBucketStore store;

    public MobileEventLedger(IBucketStore store) {
        this.store = store;
    }

    public static String entryKey(String laneKey, String eventId) {
        return laneKey + "/events/" + eventId + ".json";
    }

    public static String n42Key(String laneKey, String eventId) {
        return laneKey + "/events/" + eventId + ".n42";
    }

    /**
     * The record of this event, or empty when there is none. A record that cannot be read (a
     * write cut short) counts as none: the caller then looks for the occupancy by its window,
     * so a resumed upload still does not insert it twice.
     */
    public Optional<Entry> get(String laneKey, String eventId) {
        String key = entryKey(laneKey, eventId);
        if (!store.objectExists(BUCKET, key))
            return Optional.empty();
        try (InputStream in = store.getObject(BUCKET, key)) {
            Entry e = GSON.fromJson(new String(in.readAllBytes(), StandardCharsets.UTF_8), Entry.class);
            if (e == null || e.eventId == null)
                throw new JsonParseException("empty record");
            return Optional.of(e);
        } catch (IOException | DataStoreException | JsonParseException e) {
            logger.warn("Unreadable phone event record {}; treating it as absent", key, e);
            return Optional.empty();
        }
    }

    public void put(Entry entry) throws DataStoreException {
        byte[] json = GSON.toJson(entry).getBytes(StandardCharsets.UTF_8);
        store.putObject(BUCKET, entryKey(entry.laneKey, entry.eventId), new ByteArrayInputStream(json), JSON_METADATA);
    }

    /** Stores the phone's N42 as sent and returns its key in the bucket. */
    public String putN42(String laneKey, String eventId, byte[] n42) throws DataStoreException {
        String key = n42Key(laneKey, eventId);
        store.putObject(BUCKET, key, new ByteArrayInputStream(n42), N42_METADATA);
        return key;
    }

    /** Reads the raw N42 previously saved for this event, or empty when absent/unreadable. */
    public Optional<byte[]> getN42(String laneKey, String eventId) {
        String key = n42Key(laneKey, eventId);
        if (!store.objectExists(BUCKET, key))
            return Optional.empty();
        try (InputStream in = store.getObject(BUCKET, key)) {
            return Optional.of(in.readAllBytes());
        } catch (IOException | DataStoreException e) {
            logger.warn("Unreadable phone event N42 {}", key, e);
            return Optional.empty();
        }
    }

    public static JsonObject toJson(Entry entry) {
        return GSON.toJsonTree(entry).getAsJsonObject();
    }
}
