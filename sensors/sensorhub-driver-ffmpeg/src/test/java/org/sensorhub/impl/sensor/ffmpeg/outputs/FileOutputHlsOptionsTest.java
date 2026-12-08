package org.sensorhub.impl.sensor.ffmpeg.outputs;

import org.junit.Test;

import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class FileOutputHlsOptionsTest {

    @Test
    public void usesRfc8216CompliantPlaylistDepthAndDeleteThresholdForRemoteTunnelViewers() {
        Map<String, String> options = FileOutput.hlsMuxerOptionValues();

        int listSize = Integer.parseInt(options.get("hls_list_size"));
        int deleteThreshold = Integer.parseInt(options.get("hls_delete_threshold"));
        int segmentTime = Integer.parseInt(options.get("hls_time"));

        assertEquals("Cellular/WAN HLS playlist must retain 12 segments (12s live window)", 12, listSize);
        assertEquals("hls_delete_threshold must retain 6 grace segments (18s total retention)", 6, deleteThreshold);
        assertEquals(1, segmentTime);
        assertEquals("mpegts", options.get("hls_segment_type"));

        String flags = options.get("hls_flags");
        assertTrue(flags.contains("delete_segments"));
        assertTrue(flags.contains("independent_segments"));
        assertTrue("program_date_time is required so hls.js and iOS Safari align ABR variants by wall-clock time",
                flags.contains("program_date_time"));
        assertTrue(flags.contains("temp_file"));
        assertFalse("append_list must stay omitted so restarted streams do not serve stale media",
                flags.contains("append_list"));
    }
}
