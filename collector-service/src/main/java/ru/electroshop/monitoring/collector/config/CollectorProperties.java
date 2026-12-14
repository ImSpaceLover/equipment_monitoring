package ru.electroshop.monitoring.collector.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the collector (prefix "collector").
 *
 * @param opcua       OPC UA client settings
 * @param supervision data supervision settings
 */
@ConfigurationProperties("collector")
public record CollectorProperties(@DefaultValue Opcua opcua, @DefaultValue Supervision supervision) {

    /**
     * @param enabled             start OPC UA clients at startup
     * @param addressOverride     if not blank, used instead of asutp_connection.address for every connection
     * @param reconnectDelayMs    delay between connection attempts
     * @param publishingMs        subscription publishing interval and sampling interval
     * @param requestTimeoutMs    OPC UA request timeout
     * @param resetAfterInactiveS full client re-creation when the session stays inactive that long
     */
    public record Opcua(@DefaultValue("true") boolean enabled,
                        @DefaultValue("") String addressOverride,
                        @DefaultValue("3000") long reconnectDelayMs,
                        @DefaultValue("1000") double publishingMs,
                        @DefaultValue("5000") long requestTimeoutMs,
                        @DefaultValue("30") long resetAfterInactiveS) {
    }

    /**
     * @param periodMs       supervision period
     * @param groupWindowS   if all channels of an equipment are silent for at least max_delay_s - groupWindowS, the
     *                       collector waits (at most groupWindowS) for them to become late together and then opens one
     *                       'connection' failure for the equipment instead of one failure per channel
     * @param sessionFlushMs how often comm_session.last_packet_at / packets_received are written
     */
    public record Supervision(@DefaultValue("500") long periodMs,
                              @DefaultValue("2") long groupWindowS,
                              @DefaultValue("5000") long sessionFlushMs) {
    }
}
