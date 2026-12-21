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

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.http.HttpMethod;
import org.openhab.binding.unifi.internal.protect.api.hybrid.UniFiProtectHybridClient;
import org.openhab.binding.unifi.internal.protect.api.priv.dto.devices.Sensor;
import org.openhab.binding.unifi.internal.protect.api.priv.dto.gson.JsonUtil;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.ExternalArmProfile;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.events.BaseEvent;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.events.SensorAlarmEvent;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.events.SensorClosedEvent;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.events.SensorExtremeValueEvent;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.events.SensorMotionEvent;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.events.SensorOpenEvent;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.events.SensorTamperEvent;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.events.SensorWaterLeakEvent;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.OpenClosedType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.type.ThingTypeRegistry;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;

import com.google.gson.JsonObject;

/**
 * Child handler for a UniFi Protect Sensor.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class UnifiProtectSensorHandler extends UnifiProtectAbstractDeviceHandler<Sensor> {

    private boolean smoke;
    private volatile boolean active;
    private final java.util.concurrent.atomic.AtomicBoolean acknowledging = new java.util.concurrent.atomic.AtomicBoolean();
    private long claimed;

    @Override
    public synchronized void initialize() {
        super.initialize();
        active = true;
    }

    @Override
    public synchronized void dispose() {
        active = false;
        super.dispose();
    }

    synchronized void observe(@Nullable JsonObject row, boolean full) {
        if (!active)
            return;
        if (row == null) {
            ProtectTelemetry.publish("sensor", new JsonObject(), true, smoke, this::changed);
            changed("last-refresh", UnDefType.UNDEF);
            updateStatus(org.openhab.core.thing.ThingStatusDetail.COMMUNICATION_ERROR, null);
            return;
        }
        if (full) {
            smoke = ProtectTelemetry.string(row, "type").startsWith("USL-Smoke")
                    || ProtectTelemetry.yes(row, "smokeStatus.enabled");
            Sensor decoded = JsonUtil.getGson().fromJson(row, Sensor.class);
            if (decoded != null && deviceId.equals(decoded.id)) {
                applyDeviceState(decoded);
                if ("CONNECTED".equals(ProtectTelemetry.string(row, "state"))) {
                    if (decoded.batteryStatus != null && decoded.batteryStatus.percentage != null)
                        changed("battery", new DecimalType(decoded.batteryStatus.percentage));
                    if (decoded.isOpened != null)
                        changed("contact", decoded.isOpened ? OpenClosedType.OPEN : OpenClosedType.CLOSED);
                    if (decoded.stats != null) {
                        reading("temperature", decoded.stats.temperature);
                        reading("illuminance", decoded.stats.light);
                        reading("humidity", decoded.stats.humidity);
                    }
                }
            }
        }
        ProtectTelemetry.publish("sensor", row, full, smoke, this::changed);
    }

    private void reading(String id, Sensor.@Nullable SensorValue value) {
        if (value != null && value.value != null)
            changed(id, new DecimalType(value.value));
    }

    private void changed(String id, State state) {
        if (!state.equals(stateCache.get(id)))
            updateState(id, state);
    }

    static boolean eligible(JsonObject d, String id, long event) {
        var stamp = d.get("tamperingDetectedAt");
        String type = ProtectTelemetry.string(d, "type");
        return ProtectTelemetry.matches(d, "sensor", id) && "CONNECTED".equals(ProtectTelemetry.string(d, "state"))
                && (type.startsWith("USL-Entry") || type.startsWith("USL-Motion") || type.startsWith("USL-GlassBreak"))
                && !ProtectTelemetry.yes(d, "isMountedIncorrectly") && !ProtectTelemetry.yes(d, "isTestModeActive")
                && (!type.startsWith("USL-Entry") || new com.google.gson.JsonPrimitive(false).equals(d.get("isOpened")))
                && stamp != null && stamp.isJsonPrimitive() && stamp.getAsJsonPrimitive().isNumber()
                && event >= 1000000000000L && stamp.getAsLong() == event;
    }

    private void acknowledge(UniFiProtectHybridClient api, long event) {
        if (!Boolean.TRUE.equals(getConfig().get("allowTamperAcknowledgement")) || !deviceId.matches("[a-zA-Z0-9_-]+")
                || !acknowledging.compareAndSet(false, true))
            return;
        String id = deviceId;
        long started = System.nanoTime();
        scheduler.execute(() -> {
            String outcome = "REFUSED";
            try {
                var priv = api.getPrivateClient();
                JsonObject current = priv.apiRequest(HttpMethod.GET, "sensors/" + id, null, JsonObject.class).get(4,
                        TimeUnit.SECONDS);
                var profiles = api.getPublicClient().listExternalArmProfiles();
                synchronized (this) {
                    if (!active || !id.equals(deviceId) || !api.equals(getApiClient()) || profiles.isEmpty()
                            || profiles.stream().anyMatch(p -> p.state() != ExternalArmProfile.State.DISARMED)
                            || System.nanoTime() - started > TimeUnit.SECONDS.toNanos(3)
                            || !eligible(current, id, event) || event <= claimed)
                        return;
                    claimed = event;
                }
                outcome = "UNCONFIRMED";
                try {
                    priv.clearSensorTamper(id).get(6, TimeUnit.SECONDS);
                } catch (ExecutionException | TimeoutException e) {
                    logger.debug("Checking sensor after uncertain acknowledgement");
                }
                var check = priv.apiRequest(HttpMethod.GET, "sensors/" + id, null, JsonObject.class).get(5,
                        TimeUnit.SECONDS);
                if (ProtectTelemetry.matches(check, "sensor", id)
                        && "CONNECTED".equals(ProtectTelemetry.string(check, "state"))) {
                    observe(check, true);
                    if (check.has("tamperingDetectedAt") && check.get("tamperingDetectedAt").isJsonNull())
                        outcome = "CLEARED";
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                logger.debug("Tamper verification unavailable: {}", e.getClass().getSimpleName());
            } finally {
                acknowledging.set(false);
                if (active && id.equals(deviceId))
                    updateState("tamper-result", new StringType(event + "|" + outcome));
            }
        });
    }

    public UnifiProtectSensorHandler(Thing thing, ThingTypeRegistry thingTypeRegistry) {
        super(thing, thingTypeRegistry);
    }

    @Override
    public void handleCommand(ChannelUID channelUID, Command command) {
        String id = channelUID.getId();
        if (command instanceof RefreshType) {
            refreshState(id);
            var parent = getBridge();
            if (parent != null && parent.getHandler() instanceof UnifiProtectNVRHandler nvr)
                nvr.requestTelemetry();
            return;
        }

        // Private API Commands
        UniFiProtectHybridClient api = getApiClient();
        if (api == null) {
            return;
        }

        switch (id) {
            case "acknowledge-tamper":
                if (command instanceof StringType text && text.toString().matches("[0-9]{13}"))
                    acknowledge(api, Long.parseLong(text.toString()));
                break;
            case CHANNEL_SENSOR_CLEAR_TAMPER:
                if (command == OnOffType.ON) {
                    logOnFailure(api.getPrivateClient().clearSensorTamper(deviceId), "clear sensor tamper");
                    updateState(channelUID, OnOffType.OFF);
                }
                break;
            case CHANNEL_DEVICE_REBOOT:
                if (command == OnOffType.ON) {
                    logOnFailure(api.getPrivateClient().rebootDevice("sensor", deviceId), "reboot sensor");
                    updateState(channelUID, OnOffType.OFF);
                }
                break;
            default:
                break;
        }
    }

    @Override
    public void handleEvent(BaseEvent event, WSEventType eventType) {
        if (event.type == null) {
            return;
        }

        switch (event.type) {
            case SENSOR_OPENED:
                if (eventType == WSEventType.ADD && event instanceof SensorOpenEvent e) {
                    String payload = e.metadata != null && e.metadata.sensorMountType != null
                            && e.metadata.sensorMountType.text != null ? e.metadata.sensorMountType.text.getApiValue()
                                    : "none";
                    triggerChannel(new ChannelUID(thing.getUID(), CHANNEL_OPENED), payload);
                    updateState(CHANNEL_CONTACT, OpenClosedType.OPEN);
                }
                break;
            case SENSOR_CLOSED:
                if (eventType == WSEventType.ADD && event instanceof SensorClosedEvent e) {
                    String payload = e.metadata != null && e.metadata.sensorMountType != null
                            && e.metadata.sensorMountType.text != null ? e.metadata.sensorMountType.text.getApiValue()
                                    : "none";
                    triggerChannel(new ChannelUID(thing.getUID(), CHANNEL_CLOSED), payload);
                    updateState(CHANNEL_CONTACT, OpenClosedType.CLOSED);
                }
                break;
            case SENSOR_MOTION:
                if (event instanceof SensorMotionEvent) {
                    triggerChannel(new ChannelUID(thing.getUID(), CHANNEL_SENSOR_MOTION));
                }
                break;
            case SENSOR_ALARM:
                if (event instanceof SensorAlarmEvent e) {
                    String payload = e.metadata != null && e.metadata.alarmType != null
                            && e.metadata.alarmType.text != null ? e.metadata.alarmType.text.getApiValue() : "";
                    if (payload.isEmpty()) {
                        triggerChannel(new ChannelUID(thing.getUID(), CHANNEL_ALARM));
                    } else {
                        triggerChannel(new ChannelUID(thing.getUID(), CHANNEL_ALARM), payload);
                    }
                    updateState(CHANNEL_ALARM_CONTACT,
                            eventType == WSEventType.ADD ? OpenClosedType.OPEN : OpenClosedType.CLOSED);
                }
                break;
            case SENSOR_WATER_LEAK:
                if (event instanceof SensorWaterLeakEvent e) {
                    String payload = e.metadata != null && e.metadata.sensorMountType != null
                            && e.metadata.sensorMountType.text != null ? e.metadata.sensorMountType.text.getApiValue()
                                    : "none";
                    if (hasChannel(CHANNEL_WATER_LEAK)) {
                        triggerChannel(new ChannelUID(thing.getUID(), CHANNEL_WATER_LEAK), payload);
                    }
                    updateState(CHANNEL_WATER_LEAK_CONTACT,
                            eventType == WSEventType.ADD ? OpenClosedType.OPEN : OpenClosedType.CLOSED);
                }
                break;
            case SENSOR_TAMPER:
                if (event instanceof SensorTamperEvent) {
                    if (hasChannel(CHANNEL_TAMPER)) {
                        triggerChannel(new ChannelUID(thing.getUID(), CHANNEL_TAMPER));
                    }
                    updateState(CHANNEL_TAMPER_CONTACT,
                            eventType == WSEventType.ADD ? OpenClosedType.OPEN : OpenClosedType.CLOSED);
                }
                break;
            case SENSOR_EXTREME_VALUES:
                if (event instanceof SensorExtremeValueEvent e && e.metadata != null && e.metadata.sensorType != null
                        && e.metadata.sensorValue != null) {
                    String type = e.metadata.sensorType.text;
                    Double value = e.metadata.sensorValue.text;
                    if (type != null && value != null) {
                        switch (type) {
                            case "temperature":
                                updateDecimalChannel(CHANNEL_TEMPERATURE, value);
                                break;
                            case "humidity":
                                updateDecimalChannel(CHANNEL_HUMIDITY, value);
                                break;
                            case "light":
                                updateDecimalChannel(CHANNEL_ILLUMINANCE, value);
                                break;
                            default:
                                break;
                        }
                    }
                }
                break;
            default:
                break;
        }
    }

    @Override
    public void refreshFromDevice(Sensor sensor) {
        super.refreshFromDevice(sensor);
        updateSensorChannels(sensor);
        // A full payload without isOpened means the sensor no longer reports contact state
        // (e.g. its mount type changed); a latched OPEN/CLOSED would be stale
        if (sensor.isOpened == null) {
            updateContactChannel(CHANNEL_CONTACT, UnDefType.UNDEF);
        }
    }

    /**
     * Channel updates shared by the full refresh and partial WebSocket deltas — a delta omits
     * unchanged fields, so absent values must leave channels alone.
     */
    void updateSensorChannels(Sensor sensor) {
        if (sensor.batteryStatus != null && sensor.batteryStatus.percentage != null) {
            updateDecimalChannel(CHANNEL_BATTERY, sensor.batteryStatus.percentage);
        }
        if (sensor.isOpened != null) {
            updateContactChannel(CHANNEL_CONTACT, sensor.isOpened ? OpenClosedType.OPEN : OpenClosedType.CLOSED);
        }
        if (sensor.stats != null) {
            if (sensor.stats.temperature != null) {
                updateDecimalChannel(CHANNEL_TEMPERATURE, sensor.stats.temperature.value);
            }
            if (sensor.stats.humidity != null) {
                updateDecimalChannel(CHANNEL_HUMIDITY, sensor.stats.humidity.value);
            }
            if (sensor.stats.light != null) {
                updateDecimalChannel(CHANNEL_ILLUMINANCE, sensor.stats.light.value);
            }
        }
    }
}
