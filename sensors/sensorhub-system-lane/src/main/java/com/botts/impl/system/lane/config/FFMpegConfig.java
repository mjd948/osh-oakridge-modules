package com.botts.impl.system.lane.config;

import org.sensorhub.api.config.DisplayInfo;

/**
 * Configuration for FFMpeg driver (endpoints) based on camera manufacturer
 * @author Kyle Fitzpatrick, Kalyn Stricklin
 * @since May 2025
 */
public class FFMpegConfig extends ConnectionConfig {

    @DisplayInfo(label = "Username")
    public String username;

    @DisplayInfo.FieldType(DisplayInfo.FieldType.Type.PASSWORD)
    @DisplayInfo(label = "Password")
    public String password;

    @DisplayInfo(label = "Camera Video Buffer Length")
    public int bufferSize = 0;

    @DisplayInfo(label = "Low-Bandwidth Substream Path (Optional)", desc = "Optional relative RTSP path resolved against this camera's host, port, and credentials (for example /cam_01_low or /h264Preview_01_sub), or a full rtsp:// URL for Adaptive Bitrate (ABR) live HLS playback on cellular/WAN links. Opened on demand only during live viewing; leave blank to disable.")
    public String lowBitrateStreamPath;
}
