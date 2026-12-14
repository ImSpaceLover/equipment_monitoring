package ru.electroshop.monitoring.collector.service;

import java.time.Instant;

/** Live state of one channel (updated from OPC UA threads, read by supervision and REST). */
public class ChannelState {
    private volatile Instant lastReceivedAt;
    private volatile Double lastValue;
    private volatile String lastText;
    private volatile String opcStatus;
    private volatile Instant lastSourceTs;
    private boolean eventInitialized;
    private String lastEvent;

    public void received(Instant wallNow, Double value, String text, String status, Instant sourceTs) {
        this.lastValue = value;
        this.lastText = text;
        this.opcStatus = status;
        this.lastSourceTs = sourceTs;
        this.lastReceivedAt = wallNow;
    }

    /**
     * Event (text) channels: the first notification after startup only remembers the current text (an old event
     * must not be reported again); later notifications are reported only if non-empty and different from the last.
     */
    public synchronized boolean acceptEvent(String text) {
        if (!eventInitialized) {
            eventInitialized = true;
            lastEvent = text;
            return false;
        }
        if (text == null || text.isBlank() || text.equals(lastEvent)) {
            return false;
        }
        lastEvent = text;
        return true;
    }

    public Instant lastReceivedAt() { return lastReceivedAt; }
    public Double lastValue() { return lastValue; }
    public String lastText() { return lastText; }
    public String opcStatus() { return opcStatus; }
    public Instant lastSourceTs() { return lastSourceTs; }
}
