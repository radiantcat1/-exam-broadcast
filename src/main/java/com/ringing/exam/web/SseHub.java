package com.ringing.exam.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * SSE 推送中枢：把 EventHub 的实时事件推给所有连接的浏览器。
 * 新连接先按 since 补发内存队列里的历史事件，再无缝接上实时流（缓冲保证不丢不乱序）。
 * 连接带 id(seq)，浏览器重连时自动回传 Last-Event-ID，可断点续传。
 */
@Component
public class SseHub implements EventHub.Subscriber {
    private final EventHub hub;
    private final ObjectMapper json;
    private final CopyOnWriteArrayList<Connection> connections = new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "sse-heartbeat");
        t.setDaemon(true);
        return t;
    });
    private final AutoCloseable subscription;

    public SseHub(EventHub hub, ObjectMapper json) {
        this.hub = hub;
        this.json = json;
        this.subscription = hub.subscribe(this);
        heartbeat.scheduleAtFixedRate(this::ping, 15, 15, TimeUnit.SECONDS);
    }

    @Override
    public void onEvent(Map<String, Object> event) {
        for (Connection c : connections) c.send(event);
    }

    /** 新连接：先补发 since 之后的缓存事件，再接实时流。 */
    public SseEmitter connect(long since) {
        Connection c = new Connection();
        connections.add(c);
        try {
            for (Map<String, Object> e : hub.recent(300, since)) c.send(e);
        } finally {
            c.ready();
        }
        return c.emitter;
    }

    public int connectionCount() {
        return connections.size();
    }

    private void ping() {
        for (Connection c : connections) {
            try { c.emitter.send(SseEmitter.event().comment("ping")); }
            catch (Exception e) { connections.remove(c); }
        }
    }

    @PreDestroy
    public void dispose() {
        try { subscription.close(); } catch (Exception ignored) { }
        heartbeat.shutdownNow();
        for (Connection c : connections) c.emitter.complete();
        connections.clear();
    }

    /** ready 之前的事件先进缓冲，补发完成后一次性 flush，避免历史事件与实时事件交错。 */
    private final class Connection {
        final SseEmitter emitter = new SseEmitter(0L);   // 0 = 永不超时，由心跳与浏览器重连管理
        private final List<Map<String, Object>> buffer = new ArrayList<>();
        private boolean ready = false;

        Connection() {
            emitter.onCompletion(() -> connections.remove(this));
            emitter.onTimeout(() -> connections.remove(this));
        }

        synchronized void ready() {
            ready = true;
            for (Map<String, Object> e : buffer) sendNow(e);
            buffer.clear();
        }

        synchronized void send(Map<String, Object> e) {
            if (ready) sendNow(e); else buffer.add(e);
        }

        private void sendNow(Map<String, Object> e) {
            try {
                emitter.send(SseEmitter.event()
                        .id(String.valueOf(e.get("seq")))
                        .data(json.writeValueAsString(e)));
            } catch (Exception ex) {
                connections.remove(Connection.this);
            }
        }
    }
}
