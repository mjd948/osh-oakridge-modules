/*******************************************************************************

 The contents of this file are subject to the Mozilla Public License, v. 2.0.
 If a copy of the MPL was not distributed with this file, You can obtain one
 at http://mozilla.org/MPL/2.0/.

 Software distributed under the License is distributed on an "AS IS" basis,
 WITHOUT WARRANTY OF ANY KIND, either express or implied. See the License
 for the specific language governing rights and limitations under the License.

 ******************************************************************************/

package com.botts.impl.sensor.phone;

import com.botts.impl.sensor.phone.output.PhoneConnectionStatusOutput;
import com.botts.impl.sensor.phone.output.PhoneDailyFileOutput;
import com.botts.impl.sensor.phone.output.PhoneGammaOutput;
import com.botts.impl.sensor.phone.output.PhoneLocationOutput;
import com.botts.impl.sensor.phone.output.PhoneNeutronOutput;
import com.botts.impl.sensor.phone.output.PhoneOccupancyOutput;
import com.botts.impl.sensor.phone.output.PhoneStatusOutput;
import net.opengis.swe.v20.DataBlock;
import org.sensorhub.api.common.BigId;
import org.sensorhub.api.common.SensorHubException;
import org.sensorhub.api.database.IObsSystemDatabase;
import org.sensorhub.api.datastore.TemporalFilter;
import org.sensorhub.api.datastore.obs.DataStreamFilter;
import org.sensorhub.api.datastore.obs.DataStreamKey;
import org.sensorhub.api.datastore.obs.ObsFilter;
import org.sensorhub.impl.sensor.AbstractSensorModule;
import org.sensorhub.impl.system.SystemDatabaseTransactionHandler;
import org.sensorhub.impl.utils.rad.model.Occupancy;
import org.sensorhub.impl.utils.rad.model.OccupancyExtended;
import org.sensorhub.impl.utils.rad.output.OccupancyOutput;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * A phone running OSCAR-MIKE, as the RPM of a Mobile Detector System lane. Nothing is dialled:
 * the phone posts its readings to the node's {@code mobile} bucket and the OSCAR service hands them
 * here ({@link #ingestLive}, {@link #insertOccupancy}). The phone is "connected" while live posts
 * keep arriving; a watchdog marks it offline after {@link PhonePushConfig#silenceTimeoutSeconds}.
 *
 * <p>Silence is not a module failure: the module stays STARTED and never reports an error for it,
 * so the lane's {@code RpmRecoverySupervisor} has nothing to restart.</p>
 *
 * <p>Every output is registered whatever the detector, because the viewer discovers a system's
 * datastreams once.</p>
 */
public class PhonePushSensor extends AbstractSensorModule<PhonePushConfig> {

    public static final String UID_PREFIX = "urn:osh:sensor:phone:";
    static final String LANE_UID_PREFIX = "urn:osh:system:lane:";
    /** Lane keys as they appear in {@code /buckets/mobile/<laneKey>}. */
    public static final Pattern LANE_KEY = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");
    /** Samples further ahead of this node's clock than this are dropped. */
    public static final long MAX_FUTURE_SKEW_MILLIS = 5 * 60_000L;
    static final long WATCHDOG_PERIOD_MILLIS = 1_000L;

    /** What a live post did: samples kept, samples dropped (repeats, or too far in the future). */
    public record LiveResult(int accepted, int dropped, long serverTimeMillis) {}

    private PhoneGammaOutput gammaOutput;
    private PhoneNeutronOutput neutronOutput;
    private PhoneLocationOutput locationOutput;
    private PhoneConnectionStatusOutput connectionStatusOutput;
    private PhoneStatusOutput statusOutput;
    private PhoneDailyFileOutput dailyFileOutput;
    private PhoneOccupancyOutput occupancyOutput;

    private final Object ingestLock = new Object();
    private final Object occupancyLock = new Object();
    private volatile LongSupplier clock = System::currentTimeMillis;
    private ScheduledExecutorService watchdog;
    private volatile boolean connected;
    private volatile long lastPostMillis = Long.MIN_VALUE;
    private long lastAcceptedMillis = Long.MIN_VALUE;
    private long lastFixMillis = Long.MIN_VALUE;
    private boolean alarming;
    private long alarmStartMillis;
    private final Map<LocalDate, Integer> dailyOccupancyCounts = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<LocalDate, Integer> eldest) {
            return size() > 32;
        }
    };

    /** {@code serialNumber} without a lane URN prefix, or null. */
    public static String laneKeyOf(String serialNumber) {
        if (serialNumber == null)
            return null;
        String key = serialNumber.trim();
        if (key.startsWith(LANE_UID_PREFIX))
            key = key.substring(LANE_UID_PREFIX.length());
        return key;
    }

    @Override
    protected void doInit() throws SensorHubException {
        super.doInit();

        String laneKey = laneKeyOf(config.serialNumber);
        if (laneKey == null || !LANE_KEY.matcher(laneKey).matches())
            throw new SensorHubException("Phone lane key must be 1-64 letters, digits, '.', '_' or '-': " + config.serialNumber);

        generateUniqueID(UID_PREFIX, laneKey);
        generateXmlID("PHONE_", laneKey);

        gammaOutput = new PhoneGammaOutput(this);
        gammaOutput.init();
        addOutput(gammaOutput, false);

        neutronOutput = new PhoneNeutronOutput(this);
        neutronOutput.init();
        addOutput(neutronOutput, false);

        locationOutput = new PhoneLocationOutput(this);
        locationOutput.init();
        addOutput(locationOutput, false);

        connectionStatusOutput = new PhoneConnectionStatusOutput(this);
        connectionStatusOutput.init();
        addOutput(connectionStatusOutput, false);

        statusOutput = new PhoneStatusOutput(this);
        statusOutput.init();
        addOutput(statusOutput, false);

        dailyFileOutput = new PhoneDailyFileOutput(this);
        dailyFileOutput.init();
        addOutput(dailyFileOutput, false);

        occupancyOutput = new PhoneOccupancyOutput(this);
        addOutput(occupancyOutput, false);
    }

    @Override
    protected void doStart() throws SensorHubException {
        synchronized (ingestLock) {
            connected = false;
            lastPostMillis = Long.MIN_VALUE;
            alarming = false;
        }
        connectionStatusOutput.publish(false, clock.getAsLong());

        ScheduledExecutorService prev = watchdog;
        watchdog = null;
        if (prev != null)
            prev.shutdownNow();

        String laneKey = laneKey();
        watchdog = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread t = new Thread(task, "phone-watchdog-" + laneKey);
            t.setDaemon(true);
            return t;
        });
        watchdog.scheduleWithFixedDelay(this::checkSilenceSafely,
                WATCHDOG_PERIOD_MILLIS, WATCHDOG_PERIOD_MILLIS, TimeUnit.MILLISECONDS);
    }

    @Override
    protected void doStop() throws SensorHubException {
        ScheduledExecutorService w = watchdog;
        watchdog = null;
        if (w != null)
            w.shutdownNow();
        connected = false;
    }

    @Override
    public boolean isConnected() {
        return connected;
    }

    public String laneKey() {
        return laneKeyOf(config != null ? config.serialNumber : null);
    }

    /** The lane this phone belongs to, or null when it runs on its own. */
    public String laneUid() {
        var parent = getParentSystem();
        return parent != null ? parent.getUniqueIdentifier() : null;
    }

    /** Returns true when this lane explicitly names at least one local user in {@code allowedUsers}. */
    public boolean hasAllowedUsers() {
        List<String> allowed = config != null ? config.allowedUsers : null;
        return allowed != null && allowed.stream().anyMatch(u -> u != null && !u.isBlank());
    }

    /**
     * May this local user post to this lane via HTTP Basic / interactive auth?
     * Fails closed when {@code allowedUsers} is empty: unpaired lanes must use a lane-bound
     * {@code oscar_mob_*} device token or list an explicit user ID.
     */
    public boolean allowsUser(String userId) {
        List<String> allowed = config != null ? config.allowedUsers : null;
        if (allowed == null || allowed.stream().allMatch(u -> u == null || u.isBlank()))
            return false;
        if (userId == null)
            return false;
        String trimmed = userId.trim();
        if (trimmed.isEmpty())
            return false;
        return allowed.stream().anyMatch(u -> u != null && u.trim().equalsIgnoreCase(trimmed));
    }

    public long lastPostMillis() {
        return lastPostMillis;
    }

    /**
     * Publishes a live batch: gamma, neutron, location and occupancy state per sample, the status
     * block once, and marks the phone connected. Samples at or before the last accepted one (a
     * retried batch) and samples more than {@link #MAX_FUTURE_SKEW_MILLIS} ahead are dropped.
     */
    public LiveResult ingestLive(PhoneLiveBatch batch) {
        synchronized (ingestLock) {
            long now = clock.getAsLong();
            lastPostMillis = now;
            connected = true;
            connectionStatusOutput.publish(true, now);
            statusOutput.publish(batch.device(), batch.detector(), now);

            int accepted = 0;
            int dropped = 0;
            long horizon = now + MAX_FUTURE_SKEW_MILLIS;
            for (PhoneLiveBatch.Sample s : batch.samples()) {
                long t = s.time().toEpochMilli();
                if (t <= lastAcceptedMillis || t > horizon) {
                    dropped++;
                    continue;
                }
                publishSample(s, t, horizon);
                lastAcceptedMillis = t;
                accepted++;
            }
            return new LiveResult(accepted, dropped, now);
        }
    }

    private void publishSample(PhoneLiveBatch.Sample s, long t, long horizon) {
        if (s.gammaCps() != null)
            gammaOutput.publish(s);
        if (s.neutronCps() != null)
            neutronOutput.publish(s);
        var fix = s.fix();
        if (fix != null) {
            long fixMs = fix.time().toEpochMilli();
            if (fixMs > lastFixMillis && fixMs <= horizon && fixMs >= t - 86_400_000L) {
                locationOutput.publish(fix);
                lastFixMillis = fixMs;
            }
        }
        if (s.alarmActive() && !alarming)
            alarmStartMillis = t;
        alarming = s.alarmActive();
        dailyFileOutput.publish(t, alarming, alarmStartMillis);
    }

    private void checkSilenceSafely() {
        try {
            checkSilence();
        } catch (Throwable e) {
            getLogger().error("Phone silence check failed", e);
        }
    }

    /** One watchdog pass. Package-private so tests can drive it with their own clock. */
    void checkSilence() {
        synchronized (ingestLock) {
            if (!connected)
                return;
            long now = clock.getAsLong();
            long timeoutMillis = config.effectiveSilenceTimeoutSeconds() * 1000L;
            if (now - lastPostMillis <= timeoutMillis)
                return;
            connected = false;
            connectionStatusOutput.publish(false, now);
            // An alarm the phone never closed: the lane cannot know it is still on
            if (alarming) {
                alarming = false;
                dailyFileOutput.publish(Math.max(now, lastAcceptedMillis + 1), false, 0);
            }
            getLogger().info("Phone {} silent for {} s; shown offline", laneKey(), timeoutMillis / 1000);
        }
    }

    /**
     * Writes one phone alarm as an occupancy, straight into the lane database, and returns the new
     * observation's encoded ID. The insert is synchronous (as {@code WebIdAnalyzer} stores its
     * analyses), so the ID is known before the N42 report is attached; the store's event still
     * reaches live subscribers (MQTT, dashboard, EML) first.
     */
    public String insertOccupancy(PhoneEvent evt) throws SensorHubException {
        synchronized (occupancyLock) {
            IObsSystemDatabase db = database();
            BigId dsId = occupancyDataStreamId(db);
            OccupancyExtended occupancy = toOccupancy(evt, nextOccupancyCount(evt.endTime(), db, dsId));
            DataBlock block = OccupancyExtended.fromOccupancy(occupancy);
            BigId obsId = new SystemDatabaseTransactionHandler(getParentHub().getEventBus(), db)
                    .getDataStreamHandler(dsId)
                    .addObs(block);
            if (obsId == null)
                throw new SensorHubException("The database did not return an ID for the new occupancy");
            occupancyOutput.recordInserted(block, clock.getAsLong());
            String encoded = encodeObsId(obsId);
            getLogger().info("Phone {} alarm {} stored as occupancy {}", laneKey(), evt.eventId(), encoded);
            return encoded;
        }
    }

    /**
     * The encoded ID of an occupancy already stored for exactly this alarm window, or null. Used
     * to make a retried upload idempotent after a crash between the insert and the reply.
     */
    public String findOccupancyObsId(Instant start, Instant end) throws SensorHubException {
        IObsSystemDatabase db = database();
        BigId dsId = occupancyDataStreamId(db);
        double startS = start.toEpochMilli() / 1000.0;
        double endS = end.toEpochMilli() / 1000.0;
        var filter = new ObsFilter.Builder()
                .withDataStreams(dsId)
                .withPhenomenonTimeDuring(end, end)
                .withLimit(16)
                .build();
        try (var entries = db.getObservationStore().selectEntries(filter)) {
            for (var it = entries.iterator(); it.hasNext(); ) {
                var entry = it.next();
                Occupancy occ = OccupancyExtended.toOccupancy(entry.getValue().getResult());
                if (Math.abs(occ.getStartTime() - startS) < 0.0005 && Math.abs(occ.getEndTime() - endS) < 0.0005)
                    return encodeObsId(entry.getKey());
            }
        }
        return null;
    }

    static OccupancyExtended toOccupancy(PhoneEvent evt, int count) {
        var builder = new OccupancyExtended.Builder();
        // alarmCategory and location first: they return the base builder (OccupancyExtended's caveat)
        builder.alarmCategory(evt.alarmCategory());
        builder.location(evt.hasAlarmFix() ? evt.alarmLat() : 0.0, evt.hasAlarmFix() ? evt.alarmLon() : 0.0);
        return (OccupancyExtended) builder
                .samplingTime(evt.endEpochSeconds())
                .occupancyCount(count)
                .startTime(evt.startEpochSeconds())
                .endTime(evt.endEpochSeconds())
                .neutronBackground(evt.neutronBackgroundCps() != null && evt.neutronBackgroundCps() > 0.0
                        ? evt.neutronBackgroundCps() : 0.0)
                // one of the two must be set, or the event never reaches the alarm table
                .gammaAlarm(evt.gammaAlarm())
                .neutronAlarm(evt.neutronAlarm())
                .maxGammaCount(roundedCount(evt.maxGammaCps()))
                .maxNeutronCount(roundedCount(evt.maxNeutronCps()))
                .adjudicatedIds(new ArrayList<>())
                .videoPaths(new ArrayList<>())
                .webIdObsIds(new ArrayList<>())
                .build();
    }

    private static int roundedCount(Double cps) {
        if (cps == null || !(cps > 0))
            return 0;
        return (int) Math.min(Integer.MAX_VALUE, Math.round(cps));
    }

    private int nextOccupancyCount(Instant end, IObsSystemDatabase db, BigId dsId) {
        LocalDate day = LocalDate.ofInstant(end, ZoneOffset.UTC);
        Integer existing = dailyOccupancyCounts.get(day);
        int base;
        if (existing != null) {
            base = existing;
        } else {
            LocalDate todayUtc = LocalDate.ofInstant(Instant.ofEpochMilli(clock.getAsLong()), ZoneOffset.UTC);
            base = day.equals(todayUtc) ? seedTodayOccupancyCount(db, dsId, day) : 0;
        }
        int next = base + 1;
        dailyOccupancyCounts.put(day, next);
        return next;
    }

    private int seedTodayOccupancyCount(IObsSystemDatabase db, BigId dsId, LocalDate day) {
        if (db == null || dsId == null)
            return 0;
        try {
            Instant start = day.atStartOfDay(ZoneOffset.UTC).toInstant();
            Instant end = day.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().minusNanos(1);
            var filter = new ObsFilter.Builder()
                    .withDataStreams(dsId)
                    .withPhenomenonTime(new TemporalFilter.Builder()
                            .withRange(start, end)
                            .descendingOrder(true)
                            .build())
                    .withLimit(64)
                    .build();
            int maxCount = 0;
            try (var obs = db.getObservationStore().select(filter)) {
                for (var it = obs.iterator(); it.hasNext(); ) {
                    Occupancy occ = OccupancyExtended.toOccupancy(it.next().getResult());
                    if (occ.getOccupancyCount() > maxCount)
                        maxCount = occ.getOccupancyCount();
                }
            }
            return maxCount;
        } catch (RuntimeException e) {
            getLogger().debug("Could not seed today's phone occupancy count for {}", laneKey(), e);
            return 0;
        }
    }

    private IObsSystemDatabase database() throws SensorHubException {
        var registry = getParentHub().getSystemDriverRegistry();
        IObsSystemDatabase db = registry.getDatabase(getUniqueIdentifier());
        if (db == null && laneUid() != null)
            db = registry.getDatabase(laneUid());
        if (db == null)
            throw new SensorHubException("No database holds phone lane " + laneKey());
        return db;
    }

    private BigId occupancyDataStreamId(IObsSystemDatabase db) throws SensorHubException {
        var filter = new DataStreamFilter.Builder()
                .withSystems().withUniqueIDs(getUniqueIdentifier()).done()
                .withOutputNames(OccupancyOutput.NAME)
                .withCurrentVersion()
                .withLimit(1)
                .build();
        try (var keys = db.getDataStreamStore().selectKeys(filter)) {
            return keys.findFirst()
                    .map(DataStreamKey::getInternalID)
                    .orElseThrow(() -> new SensorHubException(
                            "Phone lane " + laneKey() + " has no occupancy datastream yet (is it started?)"));
        }
    }

    private String encodeObsId(BigId id) {
        var encoders = getParentHub().getIdEncoders();
        return encoders != null ? encoders.getObsIdEncoder().encodeID(id) : id.toString();
    }

    /** Replaces the wall clock (tests). */
    void setClock(LongSupplier clock) {
        this.clock = clock;
    }
}
