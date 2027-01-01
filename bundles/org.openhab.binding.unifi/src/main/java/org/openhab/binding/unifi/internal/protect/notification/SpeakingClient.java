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

import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.client.CompletableResponseListener;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.Request;
import org.eclipse.jetty.client.StringRequestContent;
import org.openhab.binding.unifi.internal.api.UniFiSession;
import org.openhab.binding.unifi.internal.handler.UniFiControllerBridgeHandler;
import org.openhab.core.thing.Bridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Uses the existing UniFi controller for speech notifications and audio detection.
 *
 * @author Joseph Matz - Initial contribution
 */
@NonNullByDefault
final class SpeakingClient {
    private static final String ROOT = "/api/v2/alarms/protect";
    private final HttpClient client;
    private final UniFiSession session;
    private final String certificate;
    private final BooleanSupplier valid;

    SpeakingClient(Bridge bridge, String certificate, BooleanSupplier valid) {
        if (!(bridge.getHandler() instanceof UniFiControllerBridgeHandler controller)
                || !certificate.matches("[0-9a-f]{64}")) {
            throw new IllegalStateException();
        }
        client = controller.getHttpClient();
        session = Objects.requireNonNull(controller.getSession());
        this.certificate = certificate;
        this.valid = valid;
    }

    JsonArray profiles() throws Exception {
        return request("GET", "/api/v2/alarms/profiles", null);
    }

    JsonArray rules() throws Exception {
        return request("GET", ROOT, null);
    }

    JsonArray cameras() throws Exception {
        return request("GET", "/proxy/protect/api/bootstrap", null);
    }

    void detection(String id, JsonObject data) throws Exception {
        if (!id.matches("[a-f0-9]{24}")) {
            throw new IllegalArgumentException();
        }
        request("PATCH", "/proxy/protect/api/cameras/" + id, data);
    }

    void pause(String id, boolean paused) throws Exception {
        JsonObject data = new JsonObject();
        data.addProperty("paused", paused);
        request("PUT", rulePath(id) + "/paused", data);
    }

    void scope(String id, JsonObject data) throws Exception {
        request("PATCH", rulePath(id), data);
    }

    private static String rulePath(String id) {
        if (!id.matches(SpeakingPolicy.UUID_PATTERN)) {
            throw new IllegalArgumentException();
        }
        return ROOT + "/" + id;
    }

    private JsonArray request(String method, String path, @Nullable JsonObject body) throws Exception {
        String base = session.getBaseUrl();
        if (!valid.getAsBoolean() || !base.startsWith("https://")) {
            throw new IOException();
        }
        Request request = client.newRequest(base + path).method(method).followRedirects(false).timeout(6,
                TimeUnit.SECONDS);
        session.addAuthHeaders(request);
        if (body != null) {
            request.headers(h -> h.add("Content-Type", "application/json"));
            request.body(new StringRequestContent(body.toString()));
        }
        request.onRequestBegin(req -> {
            try {
                var connection = req.getConnection();
                if (connection != null) {
                    var ssl = connection.getSslSessionData();
                    if (ssl != null) {
                        var cert = ssl.sslSession().getPeerCertificates()[0].getEncoded();
                        if (valid.getAsBoolean() && certificate.equals(java.util.HexFormat.of()
                                .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(cert)))) {
                            return;
                        }
                    }
                }
            } catch (Exception e) {
                // A missing peer is not eligible.
            }
            req.abort(new IOException());
        });
        var response = new CompletableResponseListener(request, 8 * 1024 * 1024).send().get(7, TimeUnit.SECONDS);
        String next = response.getHeaders().get("X-CSRF-Token");
        if (next != null) {
            session.updateCsrfToken(next);
        }
        if (response.getStatus() / 100 != 2) {
            throw new IOException("Protect HTTP " + response.getStatus());
        }
        if ("/proxy/protect/api/bootstrap".equals(path)) {
            return JsonParser.parseString(response.getContentAsString()).getAsJsonObject().getAsJsonArray("cameras");
        }
        return body == null ? JsonParser.parseString(response.getContentAsString()).getAsJsonArray() : new JsonArray();
    }
}
