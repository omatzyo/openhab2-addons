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
    private static final List<String> CHANNELS = List.of("state", "armed", "linked-alarms", "has-pin",
            "transition-due");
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

    private void publish(ExternalArmProfile profile) {
        updateState("state", new StringType(profile.state().name()));
        updateState("armed", armed(profile.state()));
        updateState("linked-alarms", new DecimalType(profile.alarmIds().size()));
        Boolean pin = profile.hasPin();
        updateState("has-pin", pin == null ? UnDefType.UNDEF : pin ? OnOffType.ON : OnOffType.OFF);
        String due = profile.statePromotionDueAt();
        updateState("transition-due", due == null || due.isBlank() ? UnDefType.UNDEF : new StringType(due));
        updateStatus(ThingStatus.ONLINE);
    }

    private void unavailable(ThingStatusDetail detail) {
        for (String channel : CHANNELS) {
            updateState(channel, UnDefType.UNDEF);
        }
        updateStatus(detail);
    }
}
