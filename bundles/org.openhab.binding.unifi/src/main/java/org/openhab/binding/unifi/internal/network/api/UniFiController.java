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
package org.openhab.binding.unifi.internal.network.api;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.http.HttpMethod;
import org.openhab.binding.unifi.internal.api.UniFiException.AuthState;
import org.openhab.binding.unifi.internal.api.UniFiSession;
import org.openhab.binding.unifi.internal.network.api.cache.UniFiControllerCache;
import org.openhab.binding.unifi.internal.network.api.dto.UnfiPortOverrideJsonObject;
import org.openhab.binding.unifi.internal.network.api.dto.UniFiClient;
import org.openhab.binding.unifi.internal.network.api.dto.UniFiDevice;
import org.openhab.binding.unifi.internal.network.api.dto.UniFiNetwork;
import org.openhab.binding.unifi.internal.network.api.dto.UniFiSite;
import org.openhab.binding.unifi.internal.network.api.dto.UniFiSwitchPorts;
import org.openhab.binding.unifi.internal.network.api.dto.UniFiUnknownClient;
import org.openhab.binding.unifi.internal.network.api.dto.UniFiVoucher;
import org.openhab.binding.unifi.internal.network.api.dto.UniFiWiredClient;
import org.openhab.binding.unifi.internal.network.api.dto.UniFiWirelessClient;
import org.openhab.binding.unifi.internal.network.api.dto.UniFiWlan;
import org.openhab.binding.unifi.internal.network.api.util.UnfiPortOverrideJsonElementDeserializer;
import org.openhab.binding.unifi.internal.network.api.util.UniFiClientDeserializer;
import org.openhab.binding.unifi.internal.network.api.util.UniFiClientInstanceCreator;
import org.openhab.binding.unifi.internal.network.api.util.UniFiDeviceInstanceCreator;
import org.openhab.binding.unifi.internal.network.api.util.UniFiNetworkInstanceCreator;
import org.openhab.binding.unifi.internal.network.api.util.UniFiSiteInstanceCreator;
import org.openhab.binding.unifi.internal.network.api.util.UniFiVoucherInstanceCreator;
import org.openhab.binding.unifi.internal.network.api.util.UniFiWlanInstanceCreator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * The {@link UniFiController} is the main communication point with a UniFi Network controller. It consumes a
 * {@link UniFiSession} published by the shared UniFi parent binding's controller bridge, so login, CSRF
 * rotation, session persistence, and rate limiting are delegated to the parent and shared across the UniFi
 * Network, Protect, and Access family bindings.
 *
 * @author Matthew Bowman - Initial contribution
 * @author Patrik Wimnell - Blocking / Unblocking client support
 * @author Jacob Laursen - Fix online/blocked channels (broken by UniFi Controller 5.12.35)
 * @author Hilbrand Bouwkamp - Added POEPort support, moved generic cache related code to cache object
 * @author Mark Herwege - Added guest vouchers
 * @author Dan Cunningham - Refactored onto shared parent bridge session
 * @author Joseph Matz - Add PDU outlet controls
 * @author Arne Seime - Retry GET requests once after a server error
 */
@NonNullByDefault
public class UniFiController {

    private static final int INSIGHT_WITHIN_HOURS = 7 * 24; // scurb: Changed to 7 days.

    static final Duration SERVER_ERROR_RETRY_DELAY = Duration.ofSeconds(1);

    private final Logger logger = LoggerFactory.getLogger(UniFiController.class);

    private final HttpClient httpClient;
    private final UniFiSession session;
    private final boolean unifios;
    private final int timeoutSeconds;
    // Replaced as a whole by each successful refresh, so readers never see a partly refreshed cache
    private volatile UniFiControllerCache cache = new UniFiControllerCache();
    // Used for commands; their responses are not parsed into cached entities
    private final Gson gson;
    private final Gson poeGson;

    public UniFiController(final HttpClient httpClient, final UniFiSession session, final boolean unifios,
            final int timeoutSeconds) {
        this.httpClient = httpClient;
        this.session = session;
        this.unifios = unifios;
        this.timeoutSeconds = timeoutSeconds;
        this.gson = createGson(cache);
        this.poeGson = new GsonBuilder()
                .registerTypeAdapter(UnfiPortOverrideJsonObject.class, new UnfiPortOverrideJsonElementDeserializer())
                .create();
    }

    /**
     * @return a parser that creates the entities for the given cache
     */
    private static Gson createGson(final UniFiControllerCache cache) {
        final UniFiSiteInstanceCreator siteInstanceCreator = new UniFiSiteInstanceCreator(cache);
        final UniFiNetworkInstanceCreator networkInstanceCreator = new UniFiNetworkInstanceCreator(cache);
        final UniFiWlanInstanceCreator wlanInstanceCreator = new UniFiWlanInstanceCreator(cache);
        final UniFiDeviceInstanceCreator deviceInstanceCreator = new UniFiDeviceInstanceCreator(cache);
        final UniFiClientInstanceCreator clientInstanceCreator = new UniFiClientInstanceCreator(cache);
        final UniFiVoucherInstanceCreator voucherInstanceCreator = new UniFiVoucherInstanceCreator(cache);
        return new GsonBuilder().setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
                .registerTypeAdapter(UniFiSite.class, siteInstanceCreator)
                .registerTypeAdapter(UniFiNetwork.class, networkInstanceCreator)
                .registerTypeAdapter(UniFiWlan.class, wlanInstanceCreator)
                .registerTypeAdapter(UniFiDevice.class, deviceInstanceCreator)
                .registerTypeAdapter(UniFiClient.class, new UniFiClientDeserializer())
                .registerTypeAdapter(UniFiUnknownClient.class, clientInstanceCreator)
                .registerTypeAdapter(UniFiWiredClient.class, clientInstanceCreator)
                .registerTypeAdapter(UniFiWirelessClient.class, clientInstanceCreator)
                .registerTypeAdapter(UniFiVoucher.class, voucherInstanceCreator).create();
    }

    // Public API

    public void refresh() throws UniFiException {
        synchronized (this) {
            // Readers keep using the last complete cache until all requests succeeded. Entities refer to the cache
            // they were created for, so the new cache gets its own parser.
            final UniFiControllerCache previous = cache;
            final UniFiControllerCache target = new UniFiControllerCache();
            final Gson parser = createGson(target);
            final Collection<UniFiSite> sites = refreshSites(target, parser);
            refreshNetworks(sites, target, parser);
            refreshWlans(sites, target, parser);
            refreshDevices(sites, target, previous, parser);
            refreshClients(sites, target, parser);
            refreshInsights(sites, target, parser);
            refreshVouchers(sites, target, parser);
            cache = target;
        }
    }

    public UniFiControllerCache getCache() {
        return cache;
    }

    public @Nullable UniFiSwitchPorts getSwitchPorts(@Nullable final String deviceId) {
        return cache.getSwitchPorts(deviceId);
    }

    public void block(final UniFiClient client, final boolean blocked) throws UniFiException {
        final UniFiControllerRequest<Void> req = newRequest(Void.class, HttpMethod.POST, gson);
        req.setAPIPath(String.format("/api/s/%s/cmd/stamgr", client.getSite().getName()));
        req.setBodyParameter("cmd", blocked ? "block-sta" : "unblock-sta");
        req.setBodyParameter("mac", client.getMac());
        executeRequest(req);
        refresh();
    }

    public void reconnect(final UniFiClient client) throws UniFiException {
        final UniFiControllerRequest<Void> req = newRequest(Void.class, HttpMethod.POST, gson);
        req.setAPIPath(String.format("/api/s/%s/cmd/stamgr", client.getSite().getName()));
        req.setBodyParameter("cmd", "kick-sta");
        req.setBodyParameter("mac", client.getMac());
        executeRequest(req);
        refresh();
    }

    /**
     * Re-read the complete device before changing a single override. Never replay a PUT,
     * including when the controller did not return a usable response.
     */
    public boolean setPduOutlet(UniFiDevice expected, int index, boolean on, Instant deadline) throws UniFiException {
        return controlOutlet(expected, index, on, false, deadline);
    }

    /** Submit a single device-managed outlet cycle. Never emulate this with separate off and on writes. */
    public boolean cyclePduOutlet(UniFiDevice expected, int index, Instant deadline) throws UniFiException {
        return controlOutlet(expected, index, false, true, deadline);
    }

    private synchronized boolean controlOutlet(UniFiDevice expected, int index, boolean on, boolean cycle,
            Instant deadline) throws UniFiException {
        var site = expected.getSite();
        if (site == null || !site.getName().matches("[a-zA-Z0-9_-]+") || !Instant.now().isBefore(deadline)) {
            return false;
        }
        String prefix = "/api/s/" + site.getName();
        UniFiControllerRequest<JsonObject[]> read = newRequest(JsonObject[].class, HttpMethod.GET, gson);
        read.setAPIPath(prefix + "/stat/device");
        JsonObject[] devices = executeRequest(read);
        if (devices == null) {
            return false;
        }
        JsonObject selected = null;
        for (JsonObject dev : devices) {
            if (dev != null && dev.has("mac") && expected.getMac().equalsIgnoreCase(dev.get("mac").getAsString())) {
                if (selected != null) {
                    return false;
                }
                selected = dev;
            }
        }
        if (selected == null) {
            return false;
        }
        JsonArray overrides = preparePduChange(expected, selected, index, on, Instant.now());
        if (overrides == null || !Instant.now().isBefore(deadline)) {
            return false;
        }
        if (cycle) {
            // The Network app addresses the PDU by MAC and the outlet by its one-based table index.
            UniFiControllerRequest<Void> request = newRequest(Void.class, HttpMethod.POST, gson);
            request.setAPIPath(prefix + "/cmd/devmgr");
            request.setBodyParameter("cmd", "outlet-ctl");
            request.setBodyParameter("mac", expected.getMac());
            request.setBodyParameter("outlet_table", List.of(Map.of("index", index)));
            request.execute();
            return true;
        }
        UniFiControllerRequest<Void> write = newRequest(Void.class, HttpMethod.PUT, gson);
        write.setAPIPath(prefix + "/rest/device/" + expected.getId());
        write.setBodyParameter("outlet_overrides", overrides);
        write.execute();
        return true;
    }

    static @Nullable JsonArray preparePduChange(UniFiDevice expected, JsonObject dev, int index, boolean on,
            Instant now) {
        try {
            if (!dev.keySet()
                    .containsAll(List.of("model", "mac", "_id", "adopted", "state", "outlet_enabled", "last_seen",
                            "outlet_table", "outlet_overrides"))
                    || !dev.get("outlet_table").isJsonArray() || !dev.get("outlet_overrides").isJsonArray()) {
                return null;
            }
            if (index < 1 || index > 20 || !"USPPDUP".equals(expected.getModel())
                    || !expected.getModel().equals(dev.get("model").getAsString())
                    || !expected.getMac().equalsIgnoreCase(dev.get("mac").getAsString())
                    || !expected.getId().matches("[0-9a-f]{24}")
                    || !expected.getId().equals(dev.get("_id").getAsString()) || !dev.get("adopted").getAsBoolean()
                    || dev.get("state").getAsInt() != 1 || (dev.has("disabled") && dev.get("disabled").getAsBoolean())
                    || !dev.get("outlet_enabled").getAsBoolean()) {
                return null;
            }
            long age = now.getEpochSecond() - dev.get("last_seen").getAsLong();
            JsonArray table = dev.getAsJsonArray("outlet_table");
            JsonArray overrides = dev.getAsJsonArray("outlet_overrides").deepCopy();
            if (age < -5 || age > 90 || table.size() != 20 || overrides.size() != 20
                    || !overrides.equals(expected.getOutletOverrides())) {
                return null;
            }
            Map<Integer, JsonObject> actual = new HashMap<>();
            for (var element : table) {
                JsonObject row = element.getAsJsonObject();
                if (!row.keySet()
                        .containsAll(List.of("index", "outlet_type", "relay_state", "cycle_enabled", "name"))) {
                    return null;
                }
                int id = Integer.parseInt(row.get("index").getAsString());
                if (id < 1 || id > 20 || row.get("outlet_type").getAsInt() != (id <= 4 ? 1 : 0)
                        || actual.put(id, row) != null) {
                    return null;
                }
            }
            JsonObject target = null;
            for (var element : overrides) {
                JsonObject setting = element.getAsJsonObject();
                if (!setting.keySet().containsAll(List.of("index", "relay_state", "cycle_enabled", "name"))) {
                    return null;
                }
                int id = Integer.parseInt(setting.get("index").getAsString());
                JsonObject outlet = actual.remove(id);
                if (outlet == null || !setting.get("name").equals(outlet.get("name"))
                        || !setting.get("relay_state").getAsJsonPrimitive().isBoolean()
                        || !setting.get("relay_state").equals(outlet.get("relay_state"))
                        || !setting.get("cycle_enabled").equals(outlet.get("cycle_enabled"))) {
                    return null;
                }
                if (id == index) {
                    target = setting;
                }
            }
            if (!actual.isEmpty() || target == null || target.get("relay_state").getAsBoolean() == on) {
                return null;
            }
            target.addProperty("relay_state", on);
            return overrides;
        } catch (IllegalStateException | IllegalArgumentException | UnsupportedOperationException
                | ClassCastException e) {
            return null;
        }
    }

    public boolean poeMode(final UniFiDevice device, final List<JsonObject> data) throws UniFiException {
        // Safety check to make sure no empty data is send to avoid corrupting override data on the device.
        if (data.isEmpty() || data.stream().anyMatch(p -> p.entrySet().isEmpty())) {
            logger.debug("Not overriding port for '{}', because port data contains empty JSON: {}", device.getName(),
                    poeGson.toJson(data));
            return false;
        } else {
            final UniFiControllerRequest<Void> req = newRequest(Void.class, HttpMethod.PUT, poeGson);
            req.setAPIPath(String.format("/api/s/%s/rest/device/%s", device.getSite().getName(), device.getId()));
            req.setBodyParameter("port_overrides", data);
            executeRequest(req);
            return true;
        }
    }

    public void poePowerCycle(final UniFiDevice device, final Integer portIdx) throws UniFiException {
        final UniFiControllerRequest<Void> req = newRequest(Void.class, HttpMethod.POST, gson);
        req.setAPIPath(String.format("/api/s/%s/cmd/devmgr", device.getSite().getName()));
        req.setBodyParameter("cmd", "power-cycle");
        req.setBodyParameter("mac", device.getMac());
        req.setBodyParameter("port_idx", portIdx);
        executeRequest(req);
        refresh();
    }

    public void enableNetwork(final UniFiNetwork network, final boolean enable) throws UniFiException {
        final UniFiControllerRequest<Void> req = newRequest(Void.class, HttpMethod.PUT, gson);
        req.setAPIPath(String.format("/api/s/%s/group/networkconf", network.getSite().getName()));
        req.setBodyParameter("data", Map.of("enabled", enable));
        req.setBodyParameter("id", new String[] { network.getId() });
        executeRequest(req);
        refresh();
    }

    public void enableWifi(final UniFiWlan wlan, final boolean enable) throws UniFiException {
        final UniFiControllerRequest<Void> req = newRequest(Void.class, HttpMethod.PUT, gson);
        req.setAPIPath(String.format("/api/s/%s/rest/wlanconf/%s", wlan.getSite().getName(), wlan.getId()));
        req.setBodyParameter("_id", wlan.getId());
        req.setBodyParameter("enabled", enable ? "true" : "false");
        executeRequest(req);
        refresh();
    }

    public void disableAccessPoint(final UniFiDevice device, final boolean disable) throws UniFiException {
        final UniFiControllerRequest<Void> req = newRequest(Void.class, HttpMethod.PUT, gson);
        req.setAPIPath(String.format("/api/s/%s/rest/device/%s", device.getSite().getName(), device.getId()));
        req.setBodyParameter("_id", device.getId());
        req.setBodyParameter("disabled", disable ? "true" : "false");
        executeRequest(req);
        refresh();
    }

    public void setLedOverride(final UniFiDevice device, final String override) throws UniFiException {
        final UniFiControllerRequest<Void> req = newRequest(Void.class, HttpMethod.PUT, gson);
        req.setAPIPath(String.format("/api/s/%s/rest/device/%s", device.getSite().getName(), device.getId()));
        req.setBodyParameter("_id", device.getId());
        if (!override.isEmpty()) {
            req.setBodyParameter("led_override", override);
        }
        executeRequest(req);
        refresh();
    }

    public void generateVouchers(final UniFiSite site, final int count, final int expiration, final int users,
            @Nullable Integer upLimit, @Nullable Integer downLimit, @Nullable Integer dataQuota) throws UniFiException {
        final UniFiControllerRequest<Void> req = newRequest(Void.class, HttpMethod.POST, gson);
        req.setAPIPath(String.format("/api/s/%s/cmd/hotspot", site.getName()));
        req.setBodyParameter("cmd", "create-voucher");
        req.setBodyParameter("expire", expiration);
        req.setBodyParameter("n", count);
        req.setBodyParameter("quota", users);
        if (upLimit != null) {
            req.setBodyParameter("up", upLimit);
        }
        if (downLimit != null) {
            req.setBodyParameter("down", downLimit);
        }
        if (dataQuota != null) {
            req.setBodyParameter("bytes", dataQuota);
        }
        executeRequest(req);
        refresh();
    }

    public void revokeVouchers(final UniFiSite site, final List<UniFiVoucher> vouchers) throws UniFiException {
        for (UniFiVoucher voucher : vouchers) {
            final UniFiControllerRequest<Void> req = newRequest(Void.class, HttpMethod.POST, gson);
            req.setAPIPath(String.format("/api/s/%s/cmd/hotspot", site.getName()));
            req.setBodyParameter("cmd", "delete-voucher");
            req.setBodyParameter("_id", voucher.getId());
            executeRequest(req);
        }
        refresh();
    }

    // Internal API

    private <T> UniFiControllerRequest<T> newRequest(final Class<T> responseType, final HttpMethod method,
            final Gson gson) {
        return new UniFiControllerRequest<>(responseType, gson, httpClient, session, method, unifios, timeoutSeconds);
    }

    /**
     * Executes the request. A GET request that the controller answers with a server error is retried once after
     * {@link #SERVER_ERROR_RETRY_DELAY}: some consoles occasionally fail a single request, e.g. the client list,
     * with HTTP 500. Other requests are not retried, as they may change state on the controller.
     */
    private <T> @Nullable T executeRequest(final UniFiControllerRequest<T> request) throws UniFiException {
        try {
            return executeWithSessionRenewal(request);
        } catch (final UniFiServerException e) {
            if (request.getMethod() != HttpMethod.GET) {
                throw e;
            }
            logger.debug("Controller returned HTTP {} for {}; retrying in {} ms", e.getStatus(), request.getPath(),
                    SERVER_ERROR_RETRY_DELAY.toMillis());
            try {
                Thread.sleep(SERVER_ERROR_RETRY_DELAY.toMillis());
            } catch (final InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new UniFiCommunicationException(ie);
            }
            return executeWithSessionRenewal(request);
        }
    }

    private <T> @Nullable T executeWithSessionRenewal(final UniFiControllerRequest<T> request) throws UniFiException {
        try {
            return (T) request.execute();
        } catch (final UniFiExpiredSessionException e) {
            logger.debug("Session expired; triggering re-authentication");
            try {
                session.reauthenticate().join();
            } catch (CompletionException ce) {
                if (ce.getCause() instanceof org.openhab.binding.unifi.internal.api.UniFiException ue
                        && ue.getAuthState() == AuthState.REJECTED) {
                    // keep the rejection distinguishable from communication errors, so that it is reported directly
                    throw new UniFiInvalidCredentialsException(String.valueOf(ue.getMessage()));
                }
                throw new UniFiCommunicationException(ce);
            }
            return (T) request.execute();
        } catch (final UniFiNotAuthorizedException e) {
            logger.debug("Not Authorized. Please make sure your controller credentials have administrator rights");
            return null;
        }
    }

    private List<UniFiSite> refreshSites(final UniFiControllerCache target, final Gson parser) throws UniFiException {
        final UniFiControllerRequest<UniFiSite[]> req = newRequest(UniFiSite[].class, HttpMethod.GET, parser);
        req.setAPIPath("/api/self/sites");
        return target.setSites(executeRequest(req));
    }

    private void refreshNetworks(final Collection<UniFiSite> sites, final UniFiControllerCache target,
            final Gson parser) throws UniFiException {
        for (final UniFiSite site : sites) {
            target.putNetworks(getNetworks(site, parser));
        }
    }

    private UniFiNetwork @Nullable [] getNetworks(final UniFiSite site, final Gson parser) throws UniFiException {
        final UniFiControllerRequest<UniFiNetwork[]> req = newRequest(UniFiNetwork[].class, HttpMethod.GET, parser);
        req.setAPIPath(String.format("/api/s/%s/rest/networkconf", site.getName()));
        return executeRequest(req);
    }

    private void refreshWlans(final Collection<UniFiSite> sites, final UniFiControllerCache target, final Gson parser)
            throws UniFiException {
        for (final UniFiSite site : sites) {
            target.putWlans(getWlans(site, parser));
        }
    }

    private UniFiWlan @Nullable [] getWlans(final UniFiSite site, final Gson parser) throws UniFiException {
        final UniFiControllerRequest<UniFiWlan[]> req = newRequest(UniFiWlan[].class, HttpMethod.GET, parser);
        req.setAPIPath(String.format("/api/s/%s/rest/wlanconf", site.getName()));
        return executeRequest(req);
    }

    private void refreshDevices(final Collection<UniFiSite> sites, final UniFiControllerCache target,
            final UniFiControllerCache previous, final Gson parser) throws UniFiException {
        for (final UniFiSite site : sites) {
            target.putDevices(getDevices(site, parser), previous);
        }
    }

    private UniFiDevice @Nullable [] getDevices(final UniFiSite site, final Gson parser) throws UniFiException {
        final UniFiControllerRequest<UniFiDevice[]> req = newRequest(UniFiDevice[].class, HttpMethod.GET, parser);
        req.setAPIPath(String.format("/api/s/%s/stat/device", site.getName()));
        return executeRequest(req);
    }

    private void refreshClients(final Collection<UniFiSite> sites, final UniFiControllerCache target, final Gson parser)
            throws UniFiException {
        for (final UniFiSite site : sites) {
            target.putClients(getClients(site, parser));
        }
    }

    private UniFiClient @Nullable [] getClients(final UniFiSite site, final Gson parser) throws UniFiException {
        final UniFiControllerRequest<UniFiClient[]> req = newRequest(UniFiClient[].class, HttpMethod.GET, parser);
        req.setAPIPath(String.format("/api/s/%s/stat/sta", site.getName()));
        return executeRequest(req);
    }

    private void refreshVouchers(final Collection<UniFiSite> sites, final UniFiControllerCache target,
            final Gson parser) throws UniFiException {
        for (final UniFiSite site : sites) {
            target.putVouchers(getVouchers(site, parser));
        }
    }

    private UniFiVoucher @Nullable [] getVouchers(final UniFiSite site, final Gson parser) throws UniFiException {
        final UniFiControllerRequest<UniFiVoucher[]> req = newRequest(UniFiVoucher[].class, HttpMethod.GET, parser);
        req.setAPIPath(String.format("/api/s/%s/stat/voucher", site.getName()));
        return executeRequest(req);
    }

    private void refreshInsights(final Collection<UniFiSite> sites, final UniFiControllerCache target,
            final Gson parser) throws UniFiException {
        for (final UniFiSite site : sites) {
            target.putInsights(getInsights(site, parser));
        }
    }

    private UniFiClient @Nullable [] getInsights(final UniFiSite site, final Gson parser) throws UniFiException {
        final UniFiControllerRequest<UniFiClient[]> req = newRequest(UniFiClient[].class, HttpMethod.GET, parser);
        req.setAPIPath(String.format("/api/s/%s/stat/alluser", site.getName()));
        req.setQueryParameter("within", INSIGHT_WITHIN_HOURS);
        return executeRequest(req);
    }
}
