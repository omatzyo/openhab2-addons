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
package org.openhab.binding.unifi.internal.protect.api.pub.client;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jetty.client.BytesRequestContent;
import org.eclipse.jetty.client.ContentResponse;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.InputStreamRequestContent;
import org.eclipse.jetty.client.MultiPartRequestContent;
import org.eclipse.jetty.client.Request;
import org.eclipse.jetty.client.WWWAuthenticationProtocolHandler;
import org.eclipse.jetty.http.HttpCookieStore;
import org.eclipse.jetty.http.HttpFields;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.http.HttpMethod;
import org.eclipse.jetty.http.MultiPart;
import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.client.ClientUpgradeRequest;
import org.eclipse.jetty.websocket.client.WebSocketClient;
import org.openhab.binding.unifi.internal.protect.UnifiProtectBindingConstants;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.ApiValueEnum;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.AssetFileType;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.Camera;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.ChannelQuality;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.Chime;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.ExternalArmProfile;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.FileSchema;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.GenericError;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.Light;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.Liveview;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.Nvr;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.ProtectVersionInfo;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.RtspsStreams;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.Sensor;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.TalkbackSession;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.Viewer;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.ws.DeviceAdd;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.ws.DeviceRemove;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.ws.DeviceUpdate;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.ws.EventAdd;
import org.openhab.binding.unifi.internal.protect.api.pub.dto.ws.EventUpdate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;

/**
 * Client for the UniFi Protect Integration API.
 *
 * @author Dan Cunningham - Initial contribution
 * @author Joseph Matz - External alarm profile support
 */
@NonNullByDefault
public class UniFiProtectPublicClient implements Closeable {
    private final Logger logger = LoggerFactory.getLogger(UniFiProtectPublicClient.class);
    private final HttpClient apiHttpClient;
    private final WebSocketClient wsClient;
    private final Gson gson;
    private final URI baseUri;
    private final Map<String, String> defaultHeaders;
    private final ScheduledExecutorService executorService;
    private final AtomicReference<@Nullable ProfilePoll> profilePoll = new AtomicReference<>();
    // Simple request throttle: max 7 requests per 1 second
    private static final int MAX_REQUESTS_PER_SECOND = 7;
    private static final long THROTTLE_WINDOW_NS = TimeUnit.SECONDS.toNanos(1);
    private final Object throttleLock = new Object();
    private final Deque<Long> requestTimestampsNs = new ArrayDeque<>();

    public UniFiProtectPublicClient(HttpClient httpClient, String host, int port, Gson gson, String token,
            ScheduledExecutorService executorService) {
        this.apiHttpClient = new HttpClient();
        this.apiHttpClient.setSslContextFactory(httpClient.getSslContextFactory());
        // Reuse the shared client's executor/scheduler instead of a new default pool per bridge.
        this.apiHttpClient.setExecutor(httpClient.getExecutor());
        this.apiHttpClient.setScheduler(httpClient.getScheduler());
        this.apiHttpClient.setHttpCookieStore(new HttpCookieStore.Empty());
        this.baseUri = URI.create("https://" + host + ":" + port + "/proxy/protect/integration/");
        this.gson = gson;
        this.defaultHeaders = Map.of("X-API-KEY", token, "Accept", "application/json");
        // apiHttpClient is started and stopped explicitly here; since it is already running when wsClient
        // starts, wsClient treats it as unmanaged and does not stop it.
        this.wsClient = new WebSocketClient(this.apiHttpClient);
        this.executorService = executorService;
        try {
            this.apiHttpClient.start();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to start Jetty clients", e);
        }
        // UniFi sends 401s without WWW-Authenticate (see UniFiControllerBridgeHandler). Must run after start().
        this.apiHttpClient.getProtocolHandlers().remove(WWWAuthenticationProtocolHandler.NAME);
        try {
            this.wsClient.start();
        } catch (Exception e) {
            try {
                this.apiHttpClient.stop();
            } catch (Exception stopException) {
                e.addSuppressed(stopException);
            }
            throw new IllegalStateException("Failed to start Jetty clients", e);
        }
    }

    @Override
    public void close() throws IOException {
        synchronized (alarmLock) {
            alarmClosed = true;
            alarmSession = null;
        }
        profilePoll.set(null);
        logger.debug("Closing UniFiProtectApiClient");
        IOException failure = null;
        try {
            wsClient.stop();
        } catch (Exception e) {
            failure = new IOException("Failed to stop WebSocket client", e);
        }
        try {
            apiHttpClient.stop();
        } catch (Exception e) {
            if (failure == null) {
                failure = new IOException("Failed to stop API HTTP client", e);
            } else {
                failure.addSuppressed(e);
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    public ProtectVersionInfo getMetaInfo() throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.GET, "/v1/meta/info"), null);
        ensure2xx(resp);
        return parseJson(resp, ProtectVersionInfo.class);
    }

    public Viewer getViewer(String id) throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.GET, "/v1/viewers/" + id), null);
        ensure2xx(resp);
        return parseJson(resp, Viewer.class);
    }

    public Viewer patchViewer(String id, JsonObject patch) throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.PATCH, "/v1/viewers/" + id), patch);
        ensure2xx(resp);
        return parseJson(resp, Viewer.class);
    }

    public List<Viewer> listViewers() throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.GET, "/v1/viewers"), null);
        ensure2xx(resp);
        return parseJson(resp, new TypeToken<List<Viewer>>() {
        }.getType());
    }

    public Liveview getLiveview(String id) throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.GET, "/v1/liveviews/" + id), null);
        ensure2xx(resp);
        return parseJson(resp, Liveview.class);
    }

    public Liveview patchLiveview(String id, Liveview patch) throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.PATCH, "/v1/liveviews/" + id), patch);
        ensure2xx(resp);
        return parseJson(resp, Liveview.class);
    }

    public List<Liveview> listLiveviews() throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.GET, "/v1/liveviews"), null);
        ensure2xx(resp);
        return parseJson(resp, new TypeToken<List<Liveview>>() {
        }.getType());
    }

    public Liveview createLiveview(Liveview body) throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.POST, "/v1/liveviews"), body);
        ensure2xx(resp);
        return parseJson(resp, Liveview.class);
    }

    public void ptzPatrolStart(String cameraId, String slot) throws IOException {
        ContentResponse resp = sendJson(
                newRequest(HttpMethod.POST, "/v1/cameras/" + cameraId + "/ptz/patrol/start/" + slot), null);
        ensure2xx(resp);
    }

    public void ptzPatrolStop(String cameraId) throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.POST, "/v1/cameras/" + cameraId + "/ptz/patrol/stop"),
                null);
        ensure2xx(resp);
    }

    public void ptzGotoPreset(String cameraId, String slot) throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.POST, "/v1/cameras/" + cameraId + "/ptz/goto/" + slot),
                null);
        ensure2xx(resp);
    }

    public void triggerAlarmWebhook(String id) throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.POST, "/v1/alarm-manager/webhook/" + id), null);
        ensure2xx(resp);
    }

    public Light getLight(String id) throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.GET, "/v1/lights/" + id), null);
        ensure2xx(resp);
        return parseJson(resp, Light.class);
    }

    public Light patchLight(String id, JsonObject patch) throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.PATCH, "/v1/lights/" + id), patch);
        ensure2xx(resp);
        return parseJson(resp, Light.class);
    }

    public List<Light> listLights() throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.GET, "/v1/lights"), null);
        ensure2xx(resp);
        return parseJson(resp, new TypeToken<List<Light>>() {
        }.getType());
    }

    public Camera getCamera(String id) throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.GET, "/v1/cameras/" + id), null);
        ensure2xx(resp);
        return parseJson(resp, Camera.class);
    }

    public Camera patchCamera(String id, JsonObject patch) throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.PATCH, "/v1/cameras/" + id), patch);
        logger.debug("Patch camera obj {} response: {}", patch, resp.getStatus());
        ensure2xx(resp);
        return parseJson(resp, Camera.class);
    }

    public List<Camera> listCameras() throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.GET, "/v1/cameras"), null);
        ensure2xx(resp);
        return parseJson(resp, new TypeToken<List<Camera>>() {
        }.getType());
    }

    public RtspsStreams createRtspsStream(String id, List<ChannelQuality> qualities) throws IOException {
        JsonObject body = new JsonObject();
        body.add("qualities", gson.toJsonTree(qualities));
        ContentResponse resp = sendJson(newRequest(HttpMethod.POST, "/v1/cameras/" + id + "/rtsps-stream"), body);
        ensure2xx(resp);
        return parseJson(resp, RtspsStreams.class);
    }

    public void deleteRtspsStream(String id, List<ChannelQuality> qualities) throws IOException {
        String query = "?qualities=" + urlEncodeList(qualities);
        ContentResponse resp = sendJson(newRequest(HttpMethod.DELETE, "/v1/cameras/" + id + "/rtsps-stream" + query),
                null);
        ensure2xx(resp);
    }

    public RtspsStreams getRtspsStream(String id) throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.GET, "/v1/cameras/" + id + "/rtsps-stream"), null);
        ensure2xx(resp);
        return parseJson(resp, RtspsStreams.class);
    }

    public byte[] getSnapshot(String id, Boolean highQuality) throws IOException {
        String query = "?highQuality=" + highQuality.toString();
        Request req = newRequest(HttpMethod.GET, "/v1/cameras/" + id + "/snapshot" + query);
        req.timeout(5, TimeUnit.SECONDS); // if this take longer, its going to fail
        req.headers(h -> h.add(HttpHeader.ACCEPT, "image/jpeg"));
        ContentResponse resp = sendJson(req, null);
        ensure2xx(resp);
        return resp.getContent();
    }

    public Camera disableMicPermanently(String id) throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.POST, "/v1/cameras/" + id + "/disable-mic-permanently"),
                null);
        ensure2xx(resp);
        return parseJson(resp, Camera.class);
    }

    public TalkbackSession createTalkbackSession(String id) throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.POST, "/v1/cameras/" + id + "/talkback-session"), null);
        ensure2xx(resp);
        return parseJson(resp, TalkbackSession.class);
    }

    public JsonObject getSiren(String id) throws IOException {
        if (!id.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException("Invalid siren identifier");
        }
        ContentResponse response = sendJson(newRequest(HttpMethod.GET, "/v1/sirens/" + id).timeout(4, TimeUnit.SECONDS),
                null);
        ensure2xx(response);
        return parseJson(response, JsonObject.class);
    }

    /**
     * Sends one bounded signal or volume command. Check the originating Thing again after rate limiting.
     */
    public boolean controlSiren(String id, String operation, int level, BooleanSupplier current) throws IOException {
        if (!id.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException("Invalid siren identifier");
        }
        String path = "/v1/sirens/" + id;
        Request request;
        @Nullable
        Object body;
        switch (operation) {
            case "PLAY":
                request = newRequest(HttpMethod.POST, path + "/play");
                body = Map.of("duration", 5);
                break;
            case "STOP":
                request = newRequest(HttpMethod.POST, path + "/stop");
                body = null;
                break;
            case "VOLUME":
                if (level < 1 || level > 100) {
                    throw new IllegalArgumentException("Invalid siren volume");
                }
                request = newRequest(HttpMethod.PATCH, path);
                body = Map.of("volume", level);
                break;
            default:
                throw new IllegalArgumentException("Invalid siren operation");
        }
        throttleRequest();
        if (Thread.currentThread().isInterrupted() || !current.getAsBoolean()) {
            return false;
        }
        request.followRedirects(false);
        request.timeout(4, TimeUnit.SECONDS);
        ContentResponse response = sendPreparedJson(request, body);
        int expected = "VOLUME".equals(operation) ? 200 : 204;
        if (response.getStatus() != expected) {
            throw new IOException("Unexpected siren response " + response.getStatus());
        }
        return true;
    }

    public Sensor getSensor(String id) throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.GET, "/v1/sensors/" + id), null);
        ensure2xx(resp);
        return parseJson(resp, Sensor.class);
    }

    public Sensor patchSensor(String id, JsonObject patch) throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.PATCH, "/v1/sensors/" + id), patch);
        ensure2xx(resp);
        return parseJson(resp, Sensor.class);
    }

    public List<Sensor> listSensors() throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.GET, "/v1/sensors"), null);
        ensure2xx(resp);
        return parseJson(resp, new TypeToken<List<Sensor>>() {
        }.getType());
    }

    public com.google.gson.JsonArray listFobs() throws IOException {
        ContentResponse response = sendJson(newRequest(HttpMethod.GET, "/v1/fobs"), null);
        ensure2xx(response);
        return parseJson(response, com.google.gson.JsonArray.class);
    }

    public List<ExternalArmProfile> listExternalArmProfiles() throws IOException {
        ExternalArmProfile[] profiles = requestExternalArmProfiles(HttpMethod.GET, "", ExternalArmProfile[].class);
        if (Arrays.stream(profiles).anyMatch(Objects::isNull)
                || Arrays.stream(profiles).map(ExternalArmProfile::id).distinct().count() != profiles.length) {
            throw new IOException("Invalid Protect arm profile list");
        }
        return List.of(profiles);
    }

    private record ProfilePoll(long started, CompletableFuture<List<ExternalArmProfile>> result) {
    }

    /**
     * Shares one read across profile Things on this NVR. Only scheduled polls may use this snapshot.
     * Commands, explicit refreshes and command confirmation always contact Protect directly.
     */
    public ExternalArmProfile pollExternalArmProfile(String id) throws IOException {
        ProfilePoll poll;
        while (true) {
            ProfilePoll current = profilePoll.get();
            long now = System.nanoTime();
            if (current != null && now - current.started() < TimeUnit.MILLISECONDS.toNanos(1500)) {
                poll = current;
                break;
            }
            ProfilePoll next = new ProfilePoll(now, new CompletableFuture<>());
            if (profilePoll.compareAndSet(current, next)) {
                poll = next;
                try {
                    poll.result().complete(listExternalArmProfiles());
                } catch (IOException | RuntimeException e) {
                    profilePoll.compareAndSet(poll, null);
                    poll.result().completeExceptionally(e);
                    throw e;
                }
                break;
            }
        }
        try {
            List<ExternalArmProfile> profiles = poll.result().get(5, TimeUnit.SECONDS);
            if (!poll.equals(profilePoll.get())) {
                throw new IOException("Superseded Protect arm profile poll");
            }
            return profiles.stream().filter(profile -> id.equals(profile.id())).findFirst()
                    .orElseThrow(() -> new IOException("Missing Protect arm profile"));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted Protect arm profile poll", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IOException("Failed Protect arm profile poll", e);
        }
    }

    public ExternalArmProfile getExternalArmProfile(String id) throws IOException {
        return externalArmProfile(HttpMethod.GET, id, "");
    }

    /**
     * Returns the state reported by Protect, which may still be ARMING during an exit delay.
     */
    public ExternalArmProfile armExternalArmProfile(String id) throws IOException {
        return externalArmProfile(HttpMethod.POST, id, "/actions/arm");
    }

    public ExternalArmProfile disarmExternalArmProfile(String id) throws IOException {
        return externalArmProfile(HttpMethod.POST, id, "/actions/disarm");
    }

    private ExternalArmProfile externalArmProfile(HttpMethod method, String id, String action) throws IOException {
        if (!id.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException("Invalid Protect arm profile ID");
        }
        ExternalArmProfile profile;
        try {
            profile = requestExternalArmProfiles(method, "/" + id + action, ExternalArmProfile.class);
        } finally {
            profilePoll.set(null);
        }
        if (!id.equals(profile.id())) {
            throw new IOException("Unexpected Protect arm profile ID");
        }
        return profile;
    }

    private <T> T requestExternalArmProfiles(HttpMethod method, String suffix, Class<T> type) throws IOException {
        Request request = newRequest(method, "/v1/external/arm-profiles" + suffix).followRedirects(false);
        ContentResponse response = sendJson(request, null);
        // Alarm responses and error bodies may include sensitive site details. Keep them out of trace logs.
        if (response.getStatus() != 200) {
            throw new IOException("Protect arm profile request failed: HTTP " + response.getStatus());
        }
        try {
            return Objects.requireNonNull(gson.fromJson(response.getContentAsString(), type));
        } catch (RuntimeException e) {
            throw new IOException("Invalid Protect arm profile response");
        }
    }

    public Nvr getNvr() throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.GET, "/v1/nvrs"), null);
        ensure2xx(resp);
        return parseJson(resp, Nvr.class);
    }

    public FileSchema uploadFile(AssetFileType type, String filename, String contentType, InputStream data)
            throws IOException {
        String path = "/v1/files/" + toPathEnum(type);
        MultiPartRequestContent multi = new MultiPartRequestContent();
        HttpFields.Mutable partHeaders = HttpFields.build();
        partHeaders.put(HttpHeader.CONTENT_TYPE, contentType);
        multi.addPart(
                new MultiPart.ContentSourcePart("file", filename, partHeaders, new InputStreamRequestContent(data)));
        multi.close();
        Request req = newRequest(HttpMethod.POST, path);
        req.body(multi);
        req.headers(h -> h.add(HttpHeader.ACCEPT, "application/json"));
        try {
            throttleRequest();
            ContentResponse resp = req.send();
            ensure2xx(resp);
            return parseJson(resp, FileSchema.class);
        } catch (InterruptedException | TimeoutException | ExecutionException e) {
            throw new IOException("Failed to upload file", e);
        }
    }

    public List<FileSchema> listFiles(AssetFileType type) throws IOException {
        String path = "/v1/files/" + toPathEnum(type);
        ContentResponse resp = sendJson(newRequest(HttpMethod.GET, path), null);
        ensure2xx(resp);
        return parseJson(resp, new TypeToken<List<FileSchema>>() {
        }.getType());
    }

    public Chime getChime(String id) throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.GET, "/v1/chimes/" + id), null);
        ensure2xx(resp);
        return parseJson(resp, Chime.class);
    }

    public Chime patchChime(String id, JsonObject patch) throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.PATCH, "/v1/chimes/" + id), patch);
        ensure2xx(resp);
        return parseJson(resp, Chime.class);
    }

    public List<Chime> listChimes() throws IOException {
        ContentResponse resp = sendJson(newRequest(HttpMethod.GET, "/v1/chimes"), null);
        ensure2xx(resp);
        return parseJson(resp, new TypeToken<List<Chime>>() {
        }.getType());
    }

    private final Object alarmLock = new Object();
    private @Nullable Session alarmSession;
    private boolean alarmStarting;
    private boolean alarmClosed;
    private long alarmNextAttempt;
    private long alarmGeneration;
    private long alarmSequence;
    private long alarmActivity;
    private String reportDevice = "";
    private long reportTime;
    private String breachedProfile = "";
    private long breachedAt;

    /** Monotone change hint and the most recent evidence, never a substitute for a complete device read. */
    public record AlarmUpdates(boolean connected, long generation, long sequence, long lastActivity, String reporter,
            long reportedAt, String profile, long breachedAt) {
        @Override
        public String toString() {
            return "AlarmUpdates[connected=" + connected + ", sequence=" + sequence + "]";
        }
    }

    /**
     * Open one filtered subscription on first demand. Socket callbacks never invoke a rule.
     * Reconnect on a subsequent read after a short backoff, disposing with the owning client.
     */
    public AlarmUpdates alarmUpdates() {
        synchronized (alarmLock) {
            Session session = alarmSession;
            boolean live = !alarmClosed && session != null && session.isOpen();
            if (!live && !alarmStarting && !alarmClosed && System.currentTimeMillis() >= alarmNextAttempt) {
                alarmStarting = true;
                long generation = ++alarmGeneration;
                alarmActivity = reportTime = 0;
                reportDevice = "";
                try {
                    executorService.execute(() -> connectAlarmUpdates(generation));
                } catch (java.util.concurrent.RejectedExecutionException e) {
                    alarmStarting = false;
                }
            }
            return new AlarmUpdates(live, alarmGeneration, alarmSequence, alarmActivity, reportDevice, reportTime,
                    breachedProfile, breachedAt);
        }
    }

    private void connectAlarmUpdates(long generation) {
        String path = "/v1/subscribe/updates?modelKeys=linkStation,sensor,bridge,siren,externalArmProfile";
        connectWebSocket(path, text -> observeAlarmUpdate(generation, text), () -> {
        }, (code, reason) -> alarmDisconnected(generation), error -> alarmDisconnected(generation))
                .whenComplete((session, failure) -> {
                    synchronized (alarmLock) {
                        if (generation == alarmGeneration && !alarmClosed) {
                            alarmStarting = false;
                            if (failure == null && session != null && session.isOpen()) {
                                alarmSession = session;
                                return;
                            }
                            alarmNextAttempt = System.currentTimeMillis() + 5000;
                        }
                    }
                    if (session != null && session.isOpen()) {
                        session.close(1000, "Disposed", Callback.NOOP);
                    }
                });
    }

    private void alarmDisconnected(long generation) {
        synchronized (alarmLock) {
            if (generation != alarmGeneration) {
                return;
            }
            alarmGeneration++;
            alarmStarting = false;
            alarmSession = null;
            alarmNextAttempt = System.currentTimeMillis() + 5000;
        }
    }

    void observeAlarmUpdate(long generation, String text) {
        try {
            JsonObject event = gson.fromJson(text, JsonObject.class);
            if (event == null || !event.has("item") || !event.get("item").isJsonObject()) {
                return;
            }
            JsonObject row = event.getAsJsonObject("item");
            String model = row.has("modelKey") ? row.get("modelKey").getAsString() : "";
            String id = row.has("id") ? row.get("id").getAsString() : "";
            String state = row.has("state") && !row.get("state").isJsonNull() ? row.get("state").getAsString() : "";
            boolean update = event.has("type") && "update".equals(event.get("type").getAsString());
            boolean sensor = "sensor".equals(model);
            boolean profile = "externalArmProfile".equals(model) || row.has("alarm_ids");
            boolean change = profile || !update || row.has("state") || row.has("sirenStatus") || row.has("isOpened")
                    || row.has("isMotionDetected") || row.has("isMountedIncorrectly") || row.has("tamperingDetectedAt")
                    || row.has("smokeStatus") || row.has("glassBreakTriggeredAt");
            boolean telemetry = sensor && (row.has("stats") || row.has("isOpened") || row.has("isMotionDetected"));
            if (row.has("wirelessConnectionState") && row.get("wirelessConnectionState").isJsonObject()) {
                JsonObject radio = row.getAsJsonObject("wirelessConnectionState");
                telemetry |= radio.has("signalState") && radio.get("signalState").isJsonObject() && radio.has("bridge");
            }
            synchronized (alarmLock) {
                if (generation != alarmGeneration || alarmClosed) {
                    return;
                }
                alarmActivity = System.currentTimeMillis();
                if (change) {
                    alarmSequence++;
                }
                if (update && !id.isBlank() && telemetry && (sensor || "siren".equals(model))
                        && (state.isBlank() || "CONNECTED".equals(state))) {
                    reportDevice = id;
                    reportTime = alarmActivity;
                }
                if (update && !id.isBlank() && profile && "breached".equalsIgnoreCase(state)) {
                    breachedProfile = id;
                    breachedAt = alarmActivity;
                }
            }
        } catch (com.google.gson.JsonParseException | IllegalStateException | UnsupportedOperationException e) {
            logger.debug("Invalid alarm update ignored");
        }
    }

    public CompletableFuture<Session> subscribeDevices(Consumer<DeviceAdd> onAdd, Consumer<DeviceUpdate> onUpdate,
            Consumer<DeviceRemove> onRemove, Runnable onOpen, BiConsumer<Integer, String> onClosed,
            Consumer<Throwable> onError) {
        return connectWebSocket("/v1/subscribe/devices", text -> {
            logger.trace("WebSocket devices message: {}", text);
            // The union uses discriminator property "type": add|update|remove
            @Nullable
            JsonObject obj = gson.fromJson(text, JsonObject.class);
            if (obj == null) {
                logger.trace("WebSocket devices malformed message: {}", text);
                return;
            }
            if (!obj.has("type") || !obj.get("type").isJsonPrimitive() || !obj.has("item")
                    || !obj.get("item").isJsonObject()) {
                return;
            }
            String type = obj.get("type").getAsString();
            switch (type) {
                case "add": {
                    DeviceAdd payload = gson.fromJson(obj, DeviceAdd.class);
                    if (payload != null) {
                        onAdd.accept(payload);
                    }
                }
                    break;
                case "update": {
                    DeviceUpdate payload = gson.fromJson(obj, DeviceUpdate.class);
                    if (payload != null) {
                        onUpdate.accept(payload);
                    }
                }
                    break;
                case "remove": {
                    DeviceRemove payload = gson.fromJson(obj, DeviceRemove.class);
                    if (payload != null) {
                        onRemove.accept(payload);
                    }
                }
                    break;
                default:
                    // ignore unknown
            }
        }, onOpen, onClosed, onError);
    }

    public CompletableFuture<Session> subscribeEvents(Consumer<EventAdd> onAdd, Consumer<EventUpdate> onUpdate,
            Runnable onOpen, BiConsumer<Integer, String> onClosed, Consumer<Throwable> onError) {
        return connectWebSocket("/v1/subscribe/events", text -> {
            logger.trace("WebSocket events message: {}", text);
            @Nullable
            JsonObject obj = gson.fromJson(text, JsonObject.class);
            if (obj == null) {
                logger.trace("WebSocket events malformed message: {}", text);
                return;
            }
            if (!obj.has("type") || !obj.get("type").isJsonPrimitive() || !obj.has("item")
                    || !obj.get("item").isJsonObject()) {
                return;
            }
            String type = obj.get("type").getAsString();
            if ("add".equals(type)) {
                EventAdd payload = gson.fromJson(obj, EventAdd.class);
                if (payload != null) {
                    onAdd.accept(payload);
                }
            } else if ("update".equals(type)) {
                EventUpdate payload = gson.fromJson(obj, EventUpdate.class);
                if (payload != null) {
                    onUpdate.accept(payload);
                }
            }
        }, onOpen, onClosed, onError);
    }

    private void ensure2xx(ContentResponse resp) throws IOException {
        int sc = resp.getStatus();
        if (sc < 200 || sc >= 300) {
            String body = resp.getContentAsString();
            String message;
            try {
                @Nullable
                GenericError ge = gson.fromJson(body, GenericError.class);
                message = ge != null ? ("HTTP " + sc + ": " + ge.name + ": " + ge.error) : ("HTTP " + sc + ": " + body);
            } catch (Exception e) {
                message = "HTTP " + sc + ": " + body;
            }
            throw new IOException(message);
        }
    }

    private Request newRequest(HttpMethod method, String path) {
        URI uri = resolvePath(path);
        logger.trace("New request {} {} {}", method, path, uri);
        Request request = apiHttpClient.newRequest(uri).method(method).timeout(30, TimeUnit.SECONDS);
        for (Map.Entry<String, String> h : defaultHeaders.entrySet()) {
            request.headers(mh -> mh.add(h.getKey(), h.getValue()));
        }
        return request;
    }

    private <T> T parseJson(ContentResponse resp, Class<T> clazz) throws IOException {
        try {
            String json = resp.getContentAsString();
            logger.trace("Parsing JSON {}", json);
            @Nullable
            T parsed = gson.fromJson(json, clazz);
            if (parsed == null) {
                throw new IOException("Failed to parse JSON to " + clazz.getSimpleName() + ": null");
            }
            return parsed;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Failed to parse JSON to " + clazz.getSimpleName(), e);
        }
    }

    private <T> T parseJson(ContentResponse resp, Type type) throws IOException {
        try {
            String json = resp.getContentAsString();
            logger.trace("Parsing JSON {}", json);
            @Nullable
            T parsed = gson.fromJson(json, type);
            if (parsed == null) {
                throw new IOException("Failed to parse JSON: null");
            }
            return parsed;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Failed to parse JSON", e);
        }
    }

    private ContentResponse sendJson(Request req, @Nullable Object body) throws IOException {
        throttleRequest();
        return sendPreparedJson(req, body);
    }

    private ContentResponse sendPreparedJson(Request req, @Nullable Object body) throws IOException {
        if (body != null) {
            String json = gson.toJson(body);
            req.headers(h -> h.add(HttpHeader.CONTENT_TYPE, "application/json"));
            req.body(new BytesRequestContent(json.getBytes(StandardCharsets.UTF_8)));
        }
        try {
            return req.send();
        } catch (Exception e) {
            throw new IOException("HTTP request failed", e);
        }
    }

    /**
     * WebSocket listener. A member class and public, as Jetty 12 looks up the callbacks via
     * {@code MethodHandles.publicLookup()}, which cannot access local classes.
     */
    public class WsAdapter implements Session.Listener.AutoDemanding {
        private final CompletableFuture<Session> future;
        private final URI wsUri;
        private final Consumer<String> onText;
        private final Runnable onOpen;
        private final BiConsumer<Integer, String> onClosed;
        private final Consumer<Throwable> onError;
        private @Nullable Session wsSession;
        private @Nullable ScheduledFuture<?> heartbeatTask;
        private volatile long lastActivityMs;

        WsAdapter(CompletableFuture<Session> future, URI wsUri, Consumer<String> onText, Runnable onOpen,
                BiConsumer<Integer, String> onClosed, Consumer<Throwable> onError) {
            this.future = future;
            this.wsUri = wsUri;
            this.onText = onText;
            this.onOpen = onOpen;
            this.onClosed = onClosed;
            this.onError = onError;
        }

        @Override
        public void onWebSocketOpen(@Nullable Session session) {
            if (session == null) {
                future.completeExceptionally(new IOException("WebSocket connection failed"));
                return;
            }
            session.setIdleTimeout(java.time.Duration.ofMillis(UnifiProtectBindingConstants.WEBSOCKET_IDLE_TIMEOUT_MS));
            this.wsSession = session;
            lastActivityMs = System.currentTimeMillis();
            // A write-only ping does not fail on a half-open socket, so liveness is
            // judged on frames *received*.
            heartbeatTask = executorService.scheduleWithFixedDelay(() -> {
                Session s = this.wsSession;
                if (s == null || !s.isOpen()) {
                    return;
                }
                long silentMs = System.currentTimeMillis() - lastActivityMs;
                if (silentMs > UnifiProtectBindingConstants.WEBSOCKET_IDLE_TIMEOUT_MS) {
                    logger.debug("No WebSocket frames received in {} ms; closing to reconnect", silentMs);
                    s.close(1001, "No data received", Callback.NOOP);
                    return;
                }
                s.sendPing(ByteBuffer.allocate(0), Callback.from(() -> {
                }, cause -> {
                    logger.debug("WebSocket heartbeat ping failed", cause);
                    s.close(1000, "WebSocket heartbeat ping failed", Callback.NOOP);
                }));
            }, 30, 30, TimeUnit.SECONDS);
            logger.debug("WebSocket connected: {}", wsUri);
            future.complete(session);
            onOpen.run();
        }

        @Override
        public void onWebSocketText(@Nullable String message) {
            lastActivityMs = System.currentTimeMillis();
            if (message != null) {
                try {
                    onText.accept(message);
                } catch (com.google.gson.JsonParseException | IllegalStateException | UnsupportedOperationException
                        | NumberFormatException e) {
                    logger.warn("Protect ignored malformed WebSocket frame ({})", e.getClass().getSimpleName());
                }
            }
        }

        @Override
        public void onWebSocketError(@Nullable Throwable cause) {
            Throwable t = cause != null ? cause : new IOException("WebSocket connection failed");
            if (!future.isDone()) {
                future.completeExceptionally(t);
            }
            onError.accept(t);
        }

        @Override
        public void onWebSocketClose(int statusCode, @Nullable String reason) {
            ScheduledFuture<?> hb = heartbeatTask;
            if (hb != null) {
                hb.cancel(true);
                heartbeatTask = null;
            }
            if (future.isDone() && !future.isCompletedExceptionally()) {
                onClosed.accept(statusCode, reason != null ? reason : "");
            }
        }

        @Override
        public void onWebSocketPong(@Nullable ByteBuffer payload) {
            lastActivityMs = System.currentTimeMillis();
        }

        @Override
        public void onWebSocketPing(@Nullable ByteBuffer payload) {
            lastActivityMs = System.currentTimeMillis();
            // Overriding this method disables Jetty's automatic pong reply, so answer explicitly.
            Session s = this.wsSession;
            if (s != null) {
                s.sendPong(payload != null ? payload : ByteBuffer.allocate(0), Callback.NOOP);
            }
        }
    }

    private CompletableFuture<Session> connectWebSocket(String path, Consumer<String> onText, Runnable onOpen,
            BiConsumer<Integer, String> onClosed, Consumer<Throwable> onError) {
        CompletableFuture<Session> future = new CompletableFuture<>();
        try {
            URI httpUri = resolvePath(path);
            URI wsUri = toWebSocketUri(httpUri);
            logger.debug("Connecting WebSocket to {}", wsUri);

            // Throttle WS upgrade requests as they also count towards API limits
            throttleRequest();

            ClientUpgradeRequest upgrade = new ClientUpgradeRequest();
            for (Map.Entry<String, String> h : defaultHeaders.entrySet()) {
                upgrade.setHeader(h.getKey(), h.getValue());
            }

            future.complete(
                    wsClient.connect(new WsAdapter(future, wsUri, onText, onOpen, onClosed, onError), wsUri, upgrade)
                            .orTimeout(12, TimeUnit.SECONDS).get());
        } catch (Exception e) {
            future.completeExceptionally(e);
        }
        return future;
    }

    /**
     * Very simple rolling-window throttle allowing up to MAX_REQUESTS_PER_SECOND
     * executions within the last THROTTLE_WINDOW_NS. Blocks the caller until
     * a slot becomes available. Avoids 429 Too Many Requests errors
     */
    private void throttleRequest() {
        long waitNs = 0L;
        for (;;) {
            long now = System.nanoTime();
            synchronized (throttleLock) {
                // Discard timestamps outside the window
                while (!requestTimestampsNs.isEmpty() && now - requestTimestampsNs.peekFirst() >= THROTTLE_WINDOW_NS) {
                    requestTimestampsNs.removeFirst();
                }
                if (requestTimestampsNs.size() < MAX_REQUESTS_PER_SECOND) {
                    requestTimestampsNs.addLast(now);
                    return;
                }
                Long oldest = requestTimestampsNs.peekFirst();
                waitNs = (oldest + THROTTLE_WINDOW_NS) - now;
            }
            if (waitNs > 0L) {
                try {
                    logger.trace("Throttling request for {} ns, waiting requests {}", waitNs,
                            requestTimestampsNs.size());
                    TimeUnit.NANOSECONDS.sleep(waitNs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private URI resolvePath(String path) {
        String normalized = path.startsWith("/") ? path.substring(1) : path;
        return baseUri.resolve(normalized);
    }

    private URI toWebSocketUri(URI httpUri) throws Exception {
        String scheme = httpUri.getScheme();
        if ("https".equalsIgnoreCase(scheme)) {
            scheme = "wss";
        } else if ("http".equalsIgnoreCase(scheme)) {
            scheme = "ws";
        }
        return new URI(scheme, httpUri.getUserInfo(), httpUri.getHost(), httpUri.getPort(), httpUri.getPath(),
                httpUri.getQuery(), httpUri.getFragment());
    }

    private String toPathEnum(AssetFileType t) {
        switch (t) {
            case ANIMATIONS:
                return "animations";
            default:
                return t.name().toLowerCase(Locale.ROOT);
        }
    }

    private String urlEncodeList(List<ChannelQuality> qualities) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < qualities.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(toQuality(qualities.get(i)));
        }
        return sb.toString();
    }

    private String toQuality(ChannelQuality q) {
        switch (q) {
            case HIGH:
                return "high";
            case MEDIUM:
                return "medium";
            case LOW:
                return "low";
            case PACKAGE:
                return "package";
            default:
                return q.name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * Build a JSON patch object from key/value pairs.
     * Keys may include dot notation for nested objects, e.g.
     * "osdSettings.isNameEnabled".
     * Supported values: null, Boolean, Number, String, JsonObject, ApiValueEnum,
     * other (toString()).
     */
    public static JsonObject buildPatch(@Nullable Object... keysAndValues) throws IllegalArgumentException {
        if (keysAndValues.length % 2 != 0) {
            throw new IllegalArgumentException("buildPatch requires an even number of arguments (key/value pairs)");
        }
        JsonObject root = new JsonObject();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            String key = String.valueOf(keysAndValues[i]);
            Object value = keysAndValues[i + 1];
            putPath(root, key, value);
        }
        return root;
    }

    private static void putPath(JsonObject root, String path, @Nullable Object value) {
        String[] parts = path.split("\\.");
        JsonObject current = root;
        for (int i = 0; i < parts.length - 1; i++) {
            String part = parts[i];
            if (!current.has(part) || !current.get(part).isJsonObject()) {
                JsonObject child = new JsonObject();
                current.add(part, child);
                current = child;
            } else {
                current = current.getAsJsonObject(part);
            }
        }
        setValue(current, parts[parts.length - 1], value);
    }

    private static void setValue(JsonObject obj, String key, @Nullable Object value) {
        if (value == null) {
            obj.add(key, JsonNull.INSTANCE);
        } else if (value instanceof Boolean v) {
            obj.addProperty(key, v);
        } else if (value instanceof Number v) {
            obj.addProperty(key, v);
        } else if (value instanceof String v) {
            obj.addProperty(key, v);
        } else if (value instanceof JsonObject v) {
            obj.add(key, v);
        } else if (value instanceof ApiValueEnum v) {
            obj.addProperty(key, v.getApiValue());
        } else {
            obj.addProperty(key, String.valueOf(value));
        }
    }
}
