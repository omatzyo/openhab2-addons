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
package org.openhab.binding.unifi.internal.protect.api.pub.dto;

import java.util.List;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

import com.google.gson.annotations.SerializedName;

/**
 * Alarm profile reported by Protect's external alarm manager.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
public record ExternalArmProfile(String id, String title, @SerializedName("alarm_ids") List<String> alarmIds,
        State state, @SerializedName("has_pin") @Nullable Boolean hasPin,
        @SerializedName("state_promotion_due_at") @Nullable String statePromotionDueAt,
        @SerializedName("activation_delay") @Nullable Integer exitDelay,
        @SerializedName("deactivation_delay") @Nullable Integer entryDelay,
        @SerializedName("state_set_at") @Nullable String since,
        @SerializedName("arms_without_pin") @Nullable Boolean armWithoutPin) {
    public ExternalArmProfile(String id, String title, List<String> alarmIds, State state, @Nullable Boolean hasPin,
            @Nullable String due) {
        this(id, title, alarmIds, state, hasPin, due, null, null, null, null);
    }

    public enum State {
        @SerializedName("disarmed")
        DISARMED,
        @SerializedName("arming")
        ARMING,
        @SerializedName("armed")
        ARMED,
        @SerializedName("breaching")
        BREACHING,
        @SerializedName("breached")
        BREACHED
    }

    public ExternalArmProfile {
        if (!id.matches("[A-Za-z0-9_-]+") || title.isBlank() || alarmIds.stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("Invalid Protect arm profile");
        }
        alarmIds = List.copyOf(alarmIds);
        Objects.requireNonNull(state);
    }

    @Override
    public String toString() {
        return "ExternalArmProfile[state=" + state + "]";
    }
}
