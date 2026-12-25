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
package org.openhab.binding.unifi.internal.network.handler;

import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.unifi.internal.network.api.UniFiController;
import org.openhab.binding.unifi.internal.network.api.UniFiException;
import org.openhab.binding.unifi.internal.network.api.cache.UniFiControllerCache;
import org.openhab.binding.unifi.internal.network.api.dto.UniFiDevice;
import org.openhab.core.library.types.DateTimeType;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.types.Command;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Monitors one USP-PDU-Pro using the existing Network device snapshot.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
public final class UniFiPduThingHandler extends UniFiBaseThingHandler<Map<String, State>, UniFiPduThingHandler.Config> {
    private static final Pattern MAC = Pattern.compile("(?i)[a-f0-9]{2}(:[a-f0-9]{2}){5}");
    private String mac = "";

    public static class Config {
        public String macAddress = "";
    }

    public UniFiPduThingHandler(Thing thing) {
        super(thing);
    }

    @Override
    protected boolean initialize(Config config) {
        if (!MAC.matcher(config.macAddress).matches()) {
            updateStatus(ThingStatusDetail.CONFIGURATION_ERROR, "@text/error.thing.offline.configuration_error");
            return false;
        }
        mac = config.macAddress.toLowerCase(Locale.ROOT);
        return true;
    }

    static Map<String, State> snapshot(@Nullable UniFiDevice device, Instant now) {
        if (device == null || !"USPPDUP".equals(device.getModel())) {
            return unavailable("Not found");
        }
        Instant seen = device.getLastSeen();
        if (!Integer.valueOf(1).equals(device.getState()) || Boolean.TRUE.equals(device.isDisabled())) {
            return unavailable("Offline");
        }
        if (seen == null || seen.isBefore(now.minusSeconds(120)) || seen.isAfter(now.plusSeconds(10))) {
            return unavailable("Stale");
        }
        JsonElement table = device.getOutletTable();
        if (table == null || !table.isJsonArray() || table.getAsJsonArray().size() != 20) {
            return unavailable("Incomplete");
        }
        Map<String, State> result = new HashMap<>();
        result.put("seen", new DateTimeType(seen));
        result.put("total", reading(device.getOutletAcPowerConsumption(), "power"));
        result.put("budget", reading(device.getOutletAcPowerBudget(), "power"));
        for (JsonElement row : table.getAsJsonArray()) {
            if (!row.isJsonObject()) {
                return unavailable("Invalid outlet");
            }
            JsonObject outlet = row.getAsJsonObject();
            String number = value(outlet.get("index"));
            if (!number.matches("[1-9]|1[0-9]|20")) {
                return unavailable("Invalid index");
            }
            int index = Integer.parseInt(number);
            boolean usb = index <= 4;
            String prefix = "outlet" + (index < 10 ? "0" : "") + number + "-";
            if (result.containsKey(prefix + "relay") || !(usb ? "1" : "0").equals(value(outlet.get("outlet_type")))) {
                return unavailable("Invalid layout");
            }
            String label = value(outlet.get("name")).strip();
            result.put(prefix + "name", new StringType(label.isEmpty() ? (usb ? "USB " : "Outlet ") + number : label));
            result.put(prefix + "relay", switch (value(outlet.get("relay_state"))) {
                case "true" -> OnOffType.ON;
                case "false" -> OnOffType.OFF;
                default -> UnDefType.UNDEF;
            });
            if (!usb) {
                for (String key : new String[] { "power", "current", "voltage", "factor" }) {
                    result.put(prefix + key,
                            reading(outlet.get("outlet_" + ("factor".equals(key) ? "power_factor" : key)), key));
                }
            }
        }
        result.put("status", new StringType(result.containsValue(UnDefType.UNDEF) ? "Partial" : "Online"));
        return result;
    }

    private static Map<String, State> unavailable(String reason) {
        return Map.of("status", new StringType(reason));
    }

    private static String value(@Nullable JsonElement v) {
        return v != null && v.isJsonPrimitive() ? v.getAsString() : "";
    }

    private static State reading(@Nullable JsonElement v, String type) {
        try {
            double number = Double.parseDouble(value(v));
            if (!Double.isFinite(number) || number < 0) {
                return UnDefType.UNDEF;
            }
            return switch (type) {
                case "power" -> QuantityType.valueOf(number, Units.WATT);
                case "current" -> QuantityType.valueOf(number, Units.AMPERE);
                case "voltage" -> QuantityType.valueOf(number, Units.VOLT);
                case "factor" -> number <= 1 ? new DecimalType(number) : UnDefType.UNDEF;
                default -> UnDefType.UNDEF;
            };
        } catch (NumberFormatException e) {
            return UnDefType.UNDEF;
        }
    }

    @Override
    protected State getChannelState(Map<String, State> values, String channelId) {
        return values.getOrDefault(channelId, UnDefType.UNDEF);
    }

    private static final Pattern CONTROL = Pattern.compile("outlet(0[1-9]|1[0-9]|20)-(unlock|relay|cycle)");
    private int unlocked;
    private int pendingCycle;
    private String pendingName = "";
    private final Map<Integer, Instant> cooldowns = new HashMap<>();
    private Instant deadline = Instant.EPOCH;
    private String result = "Ready";

    @Override
    protected synchronized @Nullable Map<String, State> getEntity(UniFiControllerCache cache) {
        Map<String, State> current = new HashMap<>(snapshot(cache.getDevice(mac), Instant.now()));
        if (!Instant.now().isBefore(deadline) || !"Online".equals(String.valueOf(current.get("status")))) {
            unlocked = 0;
            pendingCycle = 0;
        }
        for (int i = 1; i <= 20; i++) {
            String prefix = "outlet" + (i < 10 ? "0" : "") + i + "-";
            if ((unlocked == i || pendingCycle == i) && (current.get(prefix + "relay") != OnOffType.ON
                    || !pendingName.equals(String.valueOf(current.get(prefix + "name"))))) {
                unlocked = 0;
                pendingCycle = 0;
            }
            current.put(prefix + "unlock", OnOffType.from(unlocked == i));
            current.put(prefix + "cycle", new StringType(pendingCycle == i ? "CONFIRM" : "READY"));
        }
        current.put("result", new StringType(result));
        return current;
    }

    private void lock() {
        if (pendingCycle != 0) {
            int i = pendingCycle;
            pendingCycle = 0;
            updateState("outlet" + (i < 10 ? "0" : "") + i + "-cycle", new StringType("READY"));
        }
        if (unlocked != 0) {
            int i = unlocked;
            unlocked = 0;
            updateState("outlet" + (i < 10 ? "0" : "") + i + "-unlock", OnOffType.OFF);
        }
    }

    private void report(String text) {
        result = text;
        updateState("result", new StringType(text));
    }

    @Override
    protected synchronized boolean handleCommand(UniFiController controller, Map<String, State> entity,
            ChannelUID channelUID, Command command) {
        var match = CONTROL.matcher(channelUID.getId());
        if (!match.matches()) {
            return false;
        }
        int index = Integer.parseInt(match.group(1));

        String prefix = "outlet" + match.group(1) + "-";
        String name = String.valueOf(entity.get(prefix + "name"));
        boolean valid = Instant.now().isBefore(deadline) && pendingName.equals(name);
        boolean authorized = unlocked == index && valid;
        boolean cycleAuthorized = pendingCycle == index && valid;
        lock();
        UniFiDevice device = controller.getCache().getDevice(mac);
        if (device == null || device.getLastSeen() == null || !"Online".equals(String.valueOf(entity.get("status")))
                || !entity.getOrDefault("seen", UnDefType.UNDEF).equals(new DateTimeType(device.getLastSeen()))) {
            report("Unavailable. Check UniFi");
            return false;
        }
        if ("cycle".equals(match.group(2)) && command instanceof StringType action) {
            return cycle(controller, device, channelUID, index, entity.get(prefix + "relay") == OnOffType.ON, name,
                    cycleAuthorized, action.toString());
        }
        if ("cycle".equals(match.group(2)) || !(command instanceof OnOffType power)) {
            return false;
        }
        boolean on = power == OnOffType.ON;
        if ("unlock".equals(match.group(2))) {
            if (on && entity.get(prefix + "relay") == OnOffType.ON) {
                pendingName = name;
                unlocked = index;
                deadline = Instant.now().plusSeconds(30);
                updateState(channelUID, OnOffType.ON);
                report("Confirm off for " + index + " within 30 seconds");
            } else {
                report("Locked");
            }
            return true;
        }
        if (!on && !authorized) {
            report("Off blocked. Unlock outlet " + index + " first");
            return false;
        }
        if (entity.get(prefix + "relay") == power) {
            report(index + " already " + power);
            return true;
        }
        try {
            Instant limit = on ? Instant.now().plusSeconds(12) : deadline;
            boolean sent = controller.setPduOutlet(device, index, on, limit);
            report(sent ? index + " " + power + " sent. Check outlet state"
                    : "No change. Refresh UniFi and check outlet");
            return sent;
        } catch (UniFiException | RuntimeException e) {
            report("Unconfirmed. Check outlet " + index + " in UniFi");
            return false;
        }
    }

    private boolean cycle(UniFiController controller, UniFiDevice device, ChannelUID channel, int index,
            boolean powered, String name, boolean authorized, String action) {
        Instant now = Instant.now();
        if ("CANCEL".equals(action)) {
            report("Cycle canceled");
            return true;
        }
        if (!powered || now.isBefore(cooldowns.getOrDefault(index, Instant.EPOCH))) {
            report("Cycle unavailable for outlet " + index);
            return false;
        }
        if ("REQUEST".equals(action)) {
            pendingName = name;
            pendingCycle = index;
            deadline = now.plusSeconds(30);
            updateState(channel, new StringType("CONFIRM"));
            report("Confirm cycle for " + index + " within 30 seconds");
            return true;
        }
        if (!authorized || !"CONFIRM".equals(action)) {
            report("Request a cycle for " + index + " first");
            return false;
        }
        // A lost HTTP response can mean that the outlet supporting this connection is already cycling.
        cooldowns.put(index, now.plusSeconds(60));
        try {
            boolean sent = controller.cyclePduOutlet(device, index, deadline);
            report(sent ? "Cycle sent for " + index + ". Check outlet state" : "Cycle blocked. Check outlet " + index);
            return sent;
        } catch (UniFiException | RuntimeException e) {
            report("Cycle unconfirmed. Check " + index + " in UniFi");
            return false;
        }
    }
}
