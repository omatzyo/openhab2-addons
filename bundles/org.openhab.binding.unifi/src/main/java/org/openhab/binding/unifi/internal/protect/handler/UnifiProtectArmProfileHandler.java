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
package org.openhab.binding.unifi.internal.protect.handler;

import static org.openhab.binding.unifi.internal.protect.UnifiProtectBindingConstants.*;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.unifi.internal.protect.api.hybrid.UniFiProtectHybridClient;
import org.openhab.binding.unifi.internal.protect.api.pub.client.UniFiProtectPublicClient;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.ExternalArmProfile;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.ExternalArmProfile.State;
import org.openhab.core.library.types.DateTimeType;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.StringType;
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

/**
 * A single external Alarm Security profile. Only explicit commands can change the armed state.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
public class UnifiProtectArmProfileHandler extends BaseThingHandler {
    private static final List<String> CHANNELS = List.of("state", "armed", "linked-alarms", "has-pin", "transition-due",
            "title", "state-since", "entry-delay", "exit-delay", "arm-without-pin", "last-refresh",
            "alarm-feed-connected", "last-breach");
    private static final List<String> MONITORING = List.of("monitoring-status", "monitoring-mode", "monitoring-linked",
            "monitoring-refresh", "dispatch-pending", "smoke-dispatch-count", "smoke-dispatch-delay",
            "smoke-no-response", "co-dispatch-count", "co-dispatch-delay", "co-no-response");
    private static final List<String> CAMERAS = List.of("paired-cameras", "paired-camera-count", "trigger-cameras",
            "trigger-camera-count", "camera-zones", "camera-triggers");
    private final AtomicBoolean busy = new AtomicBoolean();
    private @Nullable ScheduledFuture<?> job;
    private long generation;
    private boolean running;

    public UnifiProtectArmProfileHandler(Thing thing) {
        super(thing);
    }

    @Override
    public synchronized void initialize() {
        stopPolling();
        Object id = getConfig().get(DEVICE_ID);
        if (!(id instanceof String profileId) || !profileId.matches("[A-Za-z0-9_-]+")) {
            updateStatus(ThingStatusDetail.CONFIGURATION_ERROR);
            return;
        }
        running = true;
        updateStatus(ThingStatus.UNKNOWN);
        long token = generation;
        job = scheduler.scheduleWithFixedDelay(() -> refresh(token, null, true), 0, 3, TimeUnit.SECONDS);
    }

    private void stopPolling() {
        running = false;
        generation++;
        ScheduledFuture<?> task = job;
        job = null;
        if (task != null) {
            task.cancel(false);
        }
    }

    @Override
    public synchronized void dispose() {
        stopPolling();
        super.dispose();
    }

    @Override
    public synchronized void bridgeStatusChanged(ThingStatusInfo info) {
        if (!running) {
            return;
        }
        if (info.getStatus() == ThingStatus.ONLINE) {
            initialize();
        } else {
            stopPolling();
            unavailable(ThingStatusDetail.BRIDGE_OFFLINE);
            running = true;
        }
    }

    @Override
    public synchronized void handleCommand(ChannelUID channel, Command command) {
        if (!running || job == null) {
            return;
        }
        long token = generation;
        if (command == RefreshType.REFRESH) {
            scheduler.execute(() -> refresh(token, null, false));
        } else if ("armed".equals(channel.getId()) && command instanceof OnOffType target
                && Boolean.TRUE.equals(getConfig().get("allowCommands"))) {
            long start = System.nanoTime();
            scheduler.execute(() -> {
                if (System.nanoTime() - start < TimeUnit.SECONDS.toNanos(3)) {
                    refresh(token, target, false);
                }
            });
        }
    }

    private @Nullable UniFiProtectPublicClient client() {
        Bridge bridge = getBridge();
        if (bridge != null && bridge.getStatus() == ThingStatus.ONLINE
                && bridge.getHandler() instanceof UnifiProtectNVRHandler nvr) {
            UniFiProtectHybridClient hybrid = nvr.getApiClient();
            if (hybrid != null) {
                return hybrid.getPublicClient();
            }
        }
        return null;
    }

    private void refresh(long token, @Nullable OnOffType target, boolean scheduled) {
        if (!busy.compareAndSet(false, true)) {
            return;
        }
        try {
            UniFiProtectPublicClient api;
            String profileId;
            synchronized (this) {
                if (!running || generation != token) {
                    return;
                }
                UniFiProtectPublicClient current = client();
                if (current == null) {
                    unavailable(ThingStatusDetail.BRIDGE_OFFLINE);
                    return;
                }
                api = current;
                profileId = String.valueOf(getConfig().get(DEVICE_ID));
            }
            if (target != null) {
                long start = System.nanoTime();
                List<ExternalArmProfile> profiles = api.listExternalArmProfiles();
                synchronized (this) {
                    if (!running || generation != token || !api.equals(client())
                            || !Boolean.TRUE.equals(getConfig().get("allowCommands"))
                            || System.nanoTime() - start > TimeUnit.SECONDS.toNanos(4)) {
                        return;
                    }
                }
                if (permitted(profiles, profileId, target)) {
                    if (target == OnOffType.ON) {
                        api.armExternalArmProfile(profileId);
                    } else {
                        api.disarmExternalArmProfile(profileId);
                    }
                }
            }
            ExternalArmProfile profile = scheduled ? api.pollExternalArmProfile(profileId)
                    : api.getExternalArmProfile(profileId);
            synchronized (this) {
                if (running && generation == token && api.equals(client())) {
                    publish(profile);
                    if (isLinked("alarm-feed-connected") || isLinked("last-breach")) {
                        var stream = api.alarmUpdates();
                        updateState("alarm-feed-connected", OnOffType.from(stream.connected()));
                        if (profile.id().equals(stream.profile()) && stream.breachedAt() > 0) {
                            updateState("last-breach",
                                    new DateTimeType(java.time.Instant.ofEpochMilli(stream.breachedAt())));
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            synchronized (this) {
                if (running && generation == token) {
                    unavailable(ThingStatusDetail.COMMUNICATION_ERROR);
                }
            }
        } finally {
            busy.set(false);
        }
    }

    static boolean permitted(List<ExternalArmProfile> profiles, String id, OnOffType target) {
        ExternalArmProfile selected = profiles.stream().filter(p -> id.equals(p.id())).findFirst().orElse(null);
        if (selected == null || !Boolean.FALSE.equals(selected.hasPin())
                || profiles.stream().anyMatch(p -> !id.equals(p.id()) && p.state() != State.DISARMED)) {
            return false;
        }
        return target == OnOffType.ON ? selected.state() == State.DISARMED && !selected.alarmIds().isEmpty()
                : selected.state() != State.DISARMED;
    }

    static org.openhab.core.types.State armed(State state) {
        return switch (state) {
            case DISARMED -> OnOffType.OFF;
            case ARMING -> UnDefType.UNDEF;
            case ARMED, BREACHING, BREACHED -> OnOffType.ON;
        };
    }

    private List<String> linked = List.of();
    private volatile long validUntil;

    boolean needsCoverage(long now) {
        return validUntil == 0 || now > validUntil;
    }

    private void noCoverage() {
        CAMERAS.forEach(k -> updateState(k, UnDefType.UNDEF));
        validUntil = 0;
        updateState("sensor-count", UnDefType.UNDEF);
        for (var kind : List.of("entry", "motion", "glass-break", "tamper")) {
            updateState(kind + "-count", UnDefType.UNDEF);
        }
        for (var kind : List.of("entry", "motion", "glass-break", "tamper"))
            updateState(kind + "-sensors", UnDefType.UNDEF);
        updateState("coverage-refresh", UnDefType.UNDEF);
        updateState("coverage-valid", OnOffType.OFF);
    }

    static int distinctSensors(java.util.Collection<String> groups) {
        return (int) groups.stream().flatMap(group -> java.util.Arrays.stream(group.split(",")))
                .filter(id -> !id.isBlank()).distinct().count();
    }

    boolean readsMonitoring() {
        return MONITORING.stream().anyMatch(this::isLinked);
    }

    synchronized void monitoring(ProtectAlarmDiagnostics.Snapshot snapshot) {
        if (!running)
            return;
        var values = getThing().getStatus() == ThingStatus.ONLINE
                ? snapshot.states(String.valueOf(getConfig().get(DEVICE_ID)))
                : java.util.Map.<String, org.openhab.core.types.State> of();
        MONITORING.forEach(k -> updateState(k, values.getOrDefault(k, UnDefType.UNDEF)));
    }

    synchronized void coverage(ProtectAlarmDiagnostics.@Nullable Coverage data) {
        if (!running)
            return;
        try {
            if (data == null || getThing().getStatus() != ThingStatus.ONLINE) {
                noCoverage();
                return;
            }
            var values = ProtectTelemetry.scope(data.rules(), linked, data.devices());
            values.forEach((k, v) -> {
                updateState(k, new StringType(v));
                updateState(k.replace("-sensors", "-count"), new DecimalType(distinctSensors(List.of(v))));
            });
            updateState("sensor-count", new DecimalType(distinctSensors(values.values())));
            var cameras = data.cameras(linked, values);
            CAMERAS.forEach(k -> updateState(k, cameras.getOrDefault(k, UnDefType.UNDEF)));
            validUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(130);
            updateState("coverage-refresh", new DateTimeType(java.time.Instant.now()));
            updateState("coverage-valid", OnOffType.ON);
        } catch (RuntimeException e) {
            noCoverage();
        }
    }

    private void publish(ExternalArmProfile profile) {
        // Protect can reorder the same alarm IDs on arm and disarm. A different ID, missing
        // ID or changed multiplicity invalidates coverage. Reordering alone does not.
        if (!linked.stream().sorted().toList().equals(profile.alarmIds().stream().sorted().toList())
                || validUntil != 0 && System.nanoTime() > validUntil) {
            linked = profile.alarmIds();
            noCoverage();
        }
        updateState("title", new StringType(profile.title()));
        var since = profile.since();
        updateState("state-since", since == null ? UnDefType.UNDEF : new StringType(since));
        var entry = profile.entryDelay();
        var exit = profile.exitDelay();
        var without = profile.armWithoutPin();
        updateState("arm-without-pin", without == null ? UnDefType.UNDEF : OnOffType.from(without));
        updateState("entry-delay", entry == null ? UnDefType.UNDEF : new DecimalType(entry));
        updateState("exit-delay", exit == null ? UnDefType.UNDEF : new DecimalType(exit));
        updateState("state", new StringType(profile.state().name()));
        updateState("armed", armed(profile.state()));
        updateState("linked-alarms", new DecimalType(profile.alarmIds().size()));
        Boolean pin = profile.hasPin();
        updateState("has-pin", pin == null ? UnDefType.UNDEF : pin ? OnOffType.ON : OnOffType.OFF);
        String due = profile.statePromotionDueAt();
        updateState("transition-due", due == null || due.isBlank() ? UnDefType.UNDEF : new StringType(due));
        updateState("last-refresh", new DateTimeType(java.time.Instant.now()));
        updateStatus(ThingStatus.ONLINE);
    }

    private void unavailable(ThingStatusDetail detail) {
        noCoverage();
        MONITORING.forEach(k -> updateState(k, UnDefType.UNDEF));
        for (String channel : CHANNELS) {
            updateState(channel, UnDefType.UNDEF);
        }
        updateStatus(detail);
    }
}
