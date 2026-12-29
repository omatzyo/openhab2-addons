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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.storage.StorageService;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.binding.BaseThingHandlerFactory;
import org.openhab.core.thing.binding.ThingHandler;
import org.openhab.core.thing.binding.ThingHandlerFactory;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * Registers the opt-in Protect notification group on the existing controller.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
@Component(service = ThingHandlerFactory.class)
public class SpeakingHandlerFactory extends BaseThingHandlerFactory {
    private static final ThingTypeUID TYPE = new ThingTypeUID("unifi", "protectSpeaking");

    private final StorageService storage;

    @Activate
    public SpeakingHandlerFactory(@Reference StorageService storage) {
        this.storage = storage;
    }

    @Override
    public boolean supportsThingType(ThingTypeUID type) {
        return TYPE.equals(type);
    }

    @Override
    protected @Nullable ThingHandler createHandler(Thing thing) {
        return supportsThingType(thing.getThingTypeUID())
                ? new SpeakingHandler(thing, storage.getStorage(
                        "unifi_speaking_" + thing.getUID().toString().replace(':', '_'), getClass().getClassLoader()))
                : null;
    }
}
