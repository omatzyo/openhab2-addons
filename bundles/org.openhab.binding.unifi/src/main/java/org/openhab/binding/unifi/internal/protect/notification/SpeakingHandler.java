/*
 * Copyright (c) 2010-2026 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.binding.unifi.internal.protect.notification;

import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.library.types.DateTimeType;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.storage.Storage;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.binding.BaseThingHandler;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.UnDefType;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * Publishes confirmed delivery settings. An Item command must agree with a fresh profile read.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
final class SpeakingHandler extends BaseThingHandler {
    private static final List<String> CHANNELS = List.of("paused", "paused-count", "camera-count", "recipient-count",
            "shared-restricted", "profile-active", "in-sync", "last-refresh");
    private final AtomicBoolean busy = new AtomicBoolean();
    private @Nullable ScheduledFuture<?> task;
    private volatile long generation;
    private volatile boolean running;

    private final Storage<String> saved;
    private static final List<String> DETECTORS = List.of("detection-paused", "detection-enabled-count",
            "detection-held-count");

    SpeakingHandler(Thing thing, Storage<String> saved) {
        super(thing);
        this.saved = saved;
    }

    private void stop() {
        running = false;
        generation++;
        ScheduledFuture<?> job = task;
        task = null;
        if (job != null) {
            job.cancel(false);
        }
    }

    @Override
    public synchronized void initialize() {
        stop();
        long token = generation;
        running = true;
        updateStatus(ThingStatus.UNKNOWN);
        task = scheduler.scheduleWithFixedDelay(() -> refresh(token, null, true, false), 0, 60, TimeUnit.SECONDS);
    }

    @Override
    public synchronized void dispose() {
        stop();
        super.dispose();
    }

    @Override
    public synchronized void bridgeStatusChanged(ThingStatusInfo info) {
        if (running) {
            initialize();
        }
    }

    @Override
    public void handleCommand(ChannelUID channel, Command command) {
        long token = generation;
        long sent = System.nanoTime();
        if (command == RefreshType.REFRESH) {
            scheduler.execute(() -> refresh(token, null, false, false));
        } else if (("paused".equals(channel.getId()) || "detection-paused".equals(channel.getId()))
                && command instanceof OnOffType target && Boolean.TRUE.equals(getConfig().get("allowCommands"))) {
            scheduler.execute(() -> {
                if (System.nanoTime() - sent < TimeUnit.SECONDS.toNanos(5)) {
                    refresh(token, target, false, "detection-paused".equals(channel.getId()));
                }
            });
        }
    }

    private boolean valid(long token) {
        Bridge bridge = getBridge();
        return running && token == generation && bridge != null && bridge.getStatus() == ThingStatus.ONLINE;
    }

    private String config(String key) {
        return String.valueOf(getConfig().get(key));
    }

    private void refresh(long token, @Nullable OnOffType command, boolean periodic, boolean detectionOnly) {
        if (!running || generation != token || !busy.compareAndSet(false, true)) {
            return;
        }
        try {
            Bridge bridge = getBridge();
            if (bridge == null || !valid(token)) {
                fail(token, ThingStatusDetail.BRIDGE_OFFLINE);
                return;
            }
            SpeakingPolicy policy = new SpeakingPolicy(config("profileId"), config("sharedRuleId"),
                    config("selectedCameras"), config("retainedCameras"));
            long start = System.nanoTime();
            SpeakingClient client = new SpeakingClient(bridge, config("certificate"),
                    () -> valid(token) && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(35));
            SpeakingPolicy.Snapshot snapshot = policy.inspect(client.rules());
            boolean active = policy.active(client.profiles(), snapshot.ids());
            if (Boolean.TRUE.equals(getConfig().get("manageDetection"))) {
                boolean write = Boolean.TRUE.equals(getConfig().get("allowCommands"))
                        && (periodic || (command != null && active == (command == OnOffType.ON)));
                detectors(token, client, policy, snapshot, active, write);
            }
            if (!detectionOnly && command != null && active == (command == OnOffType.ON) && !snapshot.matches(active)
                    && Boolean.TRUE.equals(getConfig().get("allowCommands"))) {
                var before = snapshot;
                for (var entry : before.paused().entrySet()) {
                    if (entry.getValue() != active) {
                        if (policy.active(client.profiles(), before.ids()) != active) {
                            throw new IllegalStateException();
                        }
                        client.pause(entry.getKey(), active);
                    }
                }
                snapshot = policy.inspect(client.rules());
                if (!snapshot.definitions().equals(before.definitions())) {
                    throw new IllegalStateException();
                }
                if (snapshot.restricted() != active) {
                    if (policy.active(client.profiles(), snapshot.ids()) != active) {
                        throw new IllegalStateException();
                    }
                    client.scope(snapshot.sharedId(), snapshot.sharedBody());
                    snapshot = policy.inspect(client.rules());
                }
                if (!snapshot.definitions().equals(before.definitions()) || !snapshot.matches(active)) {
                    throw new IllegalStateException();
                }
                active = policy.active(client.profiles(), snapshot.ids());
            }
            publish(token, snapshot, active);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail(token, ThingStatusDetail.COMMUNICATION_ERROR);
        } catch (IllegalArgumentException e) {
            fail(token, ThingStatusDetail.CONFIGURATION_ERROR);
        } catch (Exception e) {
            fail(token, ThingStatusDetail.COMMUNICATION_ERROR);
        } finally {
            busy.set(false);
        }
    }

    private void detectors(long token, SpeakingClient client, SpeakingPolicy policy, SpeakingPolicy.Snapshot snapshot,
            boolean active, boolean write) throws InterruptedException {
        try {
            var detection = new SpeakingDetection(saved, SpeakingPolicy.cameras(config("selectedCameras")));
            var result = detection.reconcile(new SpeakingDetection.Access() {
                @Override
                public JsonArray cameras() throws Exception {
                    return client.cameras();
                }

                @Override
                public boolean active() throws Exception {
                    return policy.active(client.profiles(), snapshot.ids());
                }

                @Override
                public void update(String id, JsonObject body) throws Exception {
                    if (!valid(token) || !Boolean.TRUE.equals(getConfig().get("manageDetection"))
                            || !Boolean.TRUE.equals(getConfig().get("allowCommands"))) {
                        throw new IllegalStateException();
                    }
                    client.detection(id, body);
                }
            }, active, write);
            if (valid(token)) {
                updateState("detection-enabled-count", new DecimalType(result.enabled()));
                updateState("detection-held-count", new DecimalType(result.held()));
                updateState("detection-paused", result.synced() ? OnOffType.from(active) : UnDefType.UNDEF);
            }
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            if (valid(token)) {
                DETECTORS.forEach(id -> updateState(id, UnDefType.UNDEF));
                org.slf4j.LoggerFactory.getLogger(SpeakingHandler.class).warn(
                        "Speaking detection unconfirmed for {} ({})", getThing().getUID(),
                        e.getClass().getSimpleName());
            }
        }
    }

    private synchronized void fail(long token, ThingStatusDetail detail) {
        if (running && token == generation) {
            DETECTORS.forEach(id -> updateState(id, UnDefType.UNDEF));
            CHANNELS.forEach(id -> updateState(id, UnDefType.UNDEF));
            updateStatus(detail);
        }
    }

    private synchronized void publish(long token, SpeakingPolicy.Snapshot snapshot, boolean active) {
        if (!valid(token)) {
            return;
        }
        updateState("paused-count", new DecimalType(snapshot.count()));
        updateState("camera-count", new DecimalType(snapshot.paused().size()));
        updateState("recipient-count", new DecimalType(snapshot.recipients()));
        updateState("shared-restricted", OnOffType.from(snapshot.restricted()));
        updateState("profile-active", OnOffType.from(active));
        updateState("paused",
                snapshot.matches(true) ? OnOffType.ON : snapshot.matches(false) ? OnOffType.OFF : UnDefType.UNDEF);
        updateState("in-sync", OnOffType.from(snapshot.matches(active)));
        updateState("last-refresh", new DateTimeType(java.time.Instant.now()));
        updateStatus(ThingStatus.ONLINE);
    }
}
