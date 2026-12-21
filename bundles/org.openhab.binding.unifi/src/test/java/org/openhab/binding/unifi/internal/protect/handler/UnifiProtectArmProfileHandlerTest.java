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

import static org.junit.jupiter.api.Assertions.*;
import static org.openhab.binding.unifi.internal.protect.api.pub.dto.ExternalArmProfile.State.*;

import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.ExternalArmProfile;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.types.UnDefType;

/**
 * Alarm command guards and reported state conversion.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
class UnifiProtectArmProfileHandlerTest {
    private static final List<String> LINKS = List.of("door");
    private static final ExternalArmProfile HOME = new ExternalArmProfile("a", "Home", LINKS, DISARMED, false, null);
    private static final ExternalArmProfile AWAY = new ExternalArmProfile("b", "Away", LINKS, ARMED, false, null);

    @Test
    void delayIsNeverReportedAsDisarmed() {
        assertSame(UnDefType.UNDEF, UnifiProtectArmProfileHandler.armed(ARMING));
        assertSame(OnOffType.OFF, UnifiProtectArmProfileHandler.armed(DISARMED));
        for (var state : List.of(ARMED, BREACHING, BREACHED)) {
            assertSame(OnOffType.ON, UnifiProtectArmProfileHandler.armed(state));
        }
    }

    @Test
    void rejectsEmptyMissingOrProtectedProfiles() {
        for (var entry : List.of(new ExternalArmProfile("a", "Home", List.of(), DISARMED, false, null),
                new ExternalArmProfile("a", "Home", LINKS, DISARMED, null, null),
                new ExternalArmProfile("a", "Home", LINKS, DISARMED, true, null))) {
            assertFalse(UnifiProtectArmProfileHandler.permitted(List.of(entry), "a", OnOffType.ON));
        }
        assertFalse(UnifiProtectArmProfileHandler.permitted(List.of(AWAY), "a", OnOffType.OFF));
        assertFalse(UnifiProtectArmProfileHandler
                .permitted(List.of(new ExternalArmProfile("a", "Home", LINKS, ARMED, true, null)), "a", OnOffType.OFF));
    }

    @Test
    void commandsNeverImplicitlySwitchProfiles() {
        assertTrue(UnifiProtectArmProfileHandler.permitted(List.of(HOME), "a", OnOffType.ON));
        assertFalse(UnifiProtectArmProfileHandler.permitted(List.of(HOME), "a", OnOffType.OFF));
        assertFalse(UnifiProtectArmProfileHandler.permitted(List.of(HOME, AWAY), "a", OnOffType.ON));
        assertFalse(UnifiProtectArmProfileHandler.permitted(List.of(HOME, AWAY), "b", OnOffType.ON));
        assertTrue(UnifiProtectArmProfileHandler.permitted(List.of(HOME, AWAY), "b", OnOffType.OFF));
    }

    @org.junit.jupiter.api.Test
    void countDistinctProfileSensors() {
        org.junit.jupiter.api.Assertions.assertEquals(0,
                UnifiProtectArmProfileHandler.distinctSensors(java.util.List.of("", "")));
        org.junit.jupiter.api.Assertions.assertEquals(3,
                UnifiProtectArmProfileHandler.distinctSensors(java.util.List.of("a,b", "c", "c", "a,b,c")));
    }
}
