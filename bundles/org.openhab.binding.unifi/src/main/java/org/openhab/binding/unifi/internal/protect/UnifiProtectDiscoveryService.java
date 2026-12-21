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
package org.openhab.binding.unifi.internal.protect;

import static org.openhab.binding.unifi.internal.protect.UnifiProtectBindingConstants.*;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.http.HttpMethod;
import org.openhab.binding.unifi.internal.protect.api.hybrid.UniFiProtectHybridClient;
import org.openhab.binding.unifi.internal.protect.api.priv.dto.system.Bootstrap;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.Camera;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.Light;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.Sensor;
import org.openhab.binding.unifi.internal.protect.handler.UnifiProtectNVRHandler;
import org.openhab.core.config.discovery.AbstractThingHandlerDiscoveryService;
import org.openhab.core.config.discovery.DiscoveryResult;
import org.openhab.core.config.discovery.DiscoveryResultBuilder;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.ThingHandler;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ServiceScope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.JsonArray;

/**
 * Discovery service for UniFi Access Door things.
 * 
 * @author Dan Cunningham - Initial contribution
 */
@Component(scope = ServiceScope.PROTOTYPE, service = UnifiProtectDiscoveryService.class)
@NonNullByDefault
public class UnifiProtectDiscoveryService extends AbstractThingHandlerDiscoveryService<UnifiProtectNVRHandler> {

    private final Logger logger = LoggerFactory.getLogger(UnifiProtectDiscoveryService.class);

    public UnifiProtectDiscoveryService() {
        super(UnifiProtectNVRHandler.class,
                Set.of(THING_TYPE_FOB, THING_TYPE_FOB_LEGACY, THING_TYPE_SIREN, THING_TYPE_SIREN_LEGACY,
                        THING_TYPE_LINKSTATION, THING_TYPE_LINKSTATION_LEGACY, THING_TYPE_RADIO,
                        THING_TYPE_RADIO_LEGACY, THING_TYPE_VIEWER, THING_TYPE_VIEWER_LEGACY, THING_TYPE_ARM_PROFILE,
                        THING_TYPE_ARM_PROFILE_LEGACY, THING_TYPE_CAMERA, THING_TYPE_LIGHT, THING_TYPE_SENSOR,
                        THING_TYPE_DOORLOCK, THING_TYPE_CHIME, THING_TYPE_CAMERA_LEGACY, THING_TYPE_LIGHT_LEGACY,
                        THING_TYPE_SENSOR_LEGACY, THING_TYPE_DOORLOCK_LEGACY, THING_TYPE_CHIME_LEGACY),
                30, false);
    }

    /**
     * Remaps a canonical {@code unifi:*} thing type to the binding ID of this NVR bridge, so a
     * discovered child stays in the same namespace as its parent (legacy {@code unifiprotect:*}
     * children under a legacy NVR, {@code unifi:*} children under a new NVR).
     */
    private ThingTypeUID forBridge(ThingTypeUID canonical) {
        return new ThingTypeUID(thingHandler.getThing().getThingTypeUID().getBindingId(), canonical.getId());
    }

    @Override
    public void setThingHandler(ThingHandler handler) {
        logger.debug("setThingHandler {}", handler);
        if (handler instanceof UnifiProtectNVRHandler childDiscoveryHandler) {
            childDiscoveryHandler.setDiscoveryService(this);
            this.thingHandler = childDiscoveryHandler;
        }
    }

    @Override
    protected void startScan() {
        removeOlderResults(getTimestampOfLastScan());
        final UniFiProtectHybridClient client = thingHandler.getApiClient();
        if (client == null) {
            return;
        }
        try {
            Bootstrap bootstrap = client.getPrivateClient().getBootstrap().get(30, TimeUnit.SECONDS);
            bootstrap.cameras.forEach((id, camera) -> {
                discoverDevice(id, camera.name, camera.type, THING_TYPE_CAMERA, "Camera");
            });
            bootstrap.lights.forEach((id, light) -> {
                discoverDevice(id, light.name, light.type, THING_TYPE_LIGHT, "Light");
            });
            bootstrap.sensors.forEach((id, sensor) -> {
                discoverDevice(id, sensor.name, sensor.type, THING_TYPE_SENSOR, "Sensor");
            });
            bootstrap.doorlocks.forEach((id, doorlock) -> {
                discoverDevice(id, doorlock.name, doorlock.type, THING_TYPE_DOORLOCK, "Doorlock");
            });
            bootstrap.viewers.forEach((id, viewer) -> {
                if ("UA-Intercom-Viewer".equals(viewer.type) && viewer.isAdoptedByUs()) {
                    discoverDevice(id, viewer.name, viewer.type, THING_TYPE_VIEWER, "Intercom Viewer");
                }
            });
            bootstrap.chimes.forEach((id, chime) -> {
                discoverDevice(id, chime.name, chime.type, THING_TYPE_CHIME, "Chime");
            });
        } catch (Exception e) {
            logger.trace("Discovery scan failed", e);
        }
        try {
            for (var value : client.getPrivateClient().apiRequest(HttpMethod.GET, "sirens", null, JsonArray.class)
                    .get(6, TimeUnit.SECONDS)) {
                var d = value.getAsJsonObject();
                if (d.has("isAdopted") && d.get("isAdopted").getAsBoolean()
                        && (!d.has("isAdoptedByOther") || !d.get("isAdoptedByOther").getAsBoolean())
                        && "siren".equals(d.get("modelKey").getAsString()))
                    discoverDevice(d.get("id").getAsString(),
                            d.has("name") && !d.get("name").isJsonNull() ? d.get("name").getAsString() : null,
                            d.get("type").getAsString(), THING_TYPE_SIREN, "Siren");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return;
        } catch (Exception ex) {
            logger.debug("Optional Siren discovery unavailable");
        }
        try {
            for (var value : client.getPrivateClient().apiRequest(HttpMethod.GET, "linkstations", null, JsonArray.class)
                    .get(6, TimeUnit.SECONDS)) {
                var d = value.getAsJsonObject();
                if (d.has("isAdopted") && d.get("isAdopted").getAsBoolean()
                        && (!d.has("isAdoptedByOther") || !d.get("isAdoptedByOther").getAsBoolean())
                        && "linkstation".equals(d.get("modelKey").getAsString()))
                    discoverDevice(d.get("id").getAsString(),
                            d.has("name") && !d.get("name").isJsonNull() ? d.get("name").getAsString() : null,
                            d.get("type").getAsString(), THING_TYPE_LINKSTATION, "Link Station");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return;
        } catch (Exception ex) {
            logger.debug("Optional Link Station discovery unavailable");
        }
        try {
            for (var value : client.getPrivateClient().apiRequest(HttpMethod.GET, "bridges", null, JsonArray.class)
                    .get(6, TimeUnit.SECONDS)) {
                var d = value.getAsJsonObject();
                if (d.has("isAdopted") && d.get("isAdopted").getAsBoolean()
                        && (!d.has("isAdoptedByOther") || !d.get("isAdoptedByOther").getAsBoolean())
                        && "bridge".equals(d.get("modelKey").getAsString()))
                    discoverDevice(d.get("id").getAsString(),
                            d.has("name") && !d.get("name").isJsonNull() ? d.get("name").getAsString() : null,
                            d.get("type").getAsString(), THING_TYPE_RADIO, "Radio Bridge");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return;
        } catch (Exception ex) {
            logger.debug("Optional Radio Bridge discovery unavailable");
        }
        try {
            for (var entry : client.getPublicClient().listFobs()) {
                var row = entry.getAsJsonObject();
                if ("fob".equals(row.get("modelKey").getAsString()))
                    discoverDevice(row.get("id").getAsString(),
                            row.has("name") && !row.get("name").isJsonNull() ? row.get("name").getAsString() : null,
                            null, THING_TYPE_FOB, "Keypad or Key Fob");
            }
        } catch (java.io.IOException | RuntimeException e) {
            logger.debug("Optional keypad and key fob discovery unavailable");
        }
        // External Alarm Security profiles are an optional public API capability.
        try {
            for (var profile : client.getPublicClient().listExternalArmProfiles()) {
                discoverDevice(profile.id(), profile.title(), null, THING_TYPE_ARM_PROFILE, "Alarm Profile");
            }
        } catch (java.io.IOException | RuntimeException e) {
            logger.debug("External alarm profile discovery unavailable");
        }
    }

    public void discoverDevice(String id, @Nullable String name, @Nullable String type, ThingTypeUID thingTypeUID,
            String label) {
        ThingTypeUID actualType = forBridge(thingTypeUID);
        ThingUID uid = new ThingUID(actualType, thingHandler.getThing().getUID(), id);
        Map<String, Object> props = Map.of(DEVICE_ID, id);
        DiscoveryResult result = DiscoveryResultBuilder.create(uid).withBridge(thingHandler.getThing().getUID())
                .withThingType(actualType).withProperties(props).withRepresentationProperty(DEVICE_ID)
                .withLabel("UniFi Protect " + label + ": " + (name != null ? name : type != null ? type : id)).build();
        thingDiscovered(result);
    }

    public void discoverCamera(Camera c) {
        ThingTypeUID actualType = forBridge(THING_TYPE_CAMERA);
        ThingUID uid = new ThingUID(actualType, thingHandler.getThing().getUID(), c.id);
        Map<String, Object> props = Map.of(DEVICE_ID, c.id);
        DiscoveryResult result = DiscoveryResultBuilder.create(uid).withBridge(thingHandler.getThing().getUID())
                .withThingType(actualType).withProperties(props).withRepresentationProperty(DEVICE_ID)
                .withLabel("UniFi Protect Camera: " + c.name).build();
        thingDiscovered(result);
    }

    public void discoverLight(Light l) {
        ThingTypeUID actualType = forBridge(THING_TYPE_LIGHT);
        ThingUID uid = new ThingUID(actualType, thingHandler.getThing().getUID(), l.id);
        Map<String, Object> props = Map.of(DEVICE_ID, l.id);
        DiscoveryResult result = DiscoveryResultBuilder.create(uid).withBridge(thingHandler.getThing().getUID())
                .withThingType(actualType).withProperties(props).withRepresentationProperty(DEVICE_ID)
                .withLabel("UniFi Protect Light: " + l.name).build();
        thingDiscovered(result);
    }

    public void discoverSensor(Sensor s) {
        ThingTypeUID actualType = forBridge(THING_TYPE_SENSOR);
        ThingUID uid = new ThingUID(actualType, thingHandler.getThing().getUID(), s.id);
        Map<String, Object> props = Map.of(DEVICE_ID, s.id);
        DiscoveryResult result = DiscoveryResultBuilder.create(uid).withBridge(thingHandler.getThing().getUID())
                .withThingType(actualType).withProperties(props).withRepresentationProperty(DEVICE_ID)
                .withLabel("UniFi Protect Sensor: " + s.name).build();
        thingDiscovered(result);
    }
}
