package com.ringing.exam.web;

import com.ringing.exam.core.Scheduler;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 事件中心：缓存有界队列供轮询，同时向订阅者实时分发（SSE）。
 * 分发走单线程池，绝不阻塞 Scheduler 的节拍线程；单个订阅者异常被吞掉，不影响其他订阅者。
 * 注意：界面路径下 play 事件不代表已播成功，结果以随后的 success/failed 事件为准。
 */
@Component
public class EventHub implements Scheduler.Listener {
    private static final int MAX = 300;

    /** 实时订阅者（SSE 等）。回调里拿到的 map 是只读快照。 */
    @FunctionalInterface
    public interface Subscriber {
        void onEvent(Map<String, Object> event);
    }

    private final Deque<Map<String, Object>> events = new ArrayDeque<>();
    private final ReentrantLock lock = new ReentrantLock();
    private final CopyOnWriteArrayList<Subscriber> subscribers = new CopyOnWriteArrayList<>();
    private final ExecutorService dispatcher = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "event-dispatch");
        t.setDaemon(true);
        return t;
    });
    private long seq = 0;

    /** 订阅实时事件；返回句柄，close() 取消订阅。 */
    public AutoCloseable subscribe(Subscriber s) {
        subscribers.add(s);
        return () -> subscribers.remove(s);
    }

    @PreDestroy
    public void shutdown() {
        dispatcher.shutdownNow();
    }

    @Override
    public void on(String kind, Map<String, Object> payload) {
        Map<String, Object> e = new java.util.LinkedHashMap<>(payload);
        lock.lock();
        try {
            e.put("seq", ++seq);
            e.put("kind", kind);
            e.put("at", System.currentTimeMillis());
            events.addLast(e);
            while (events.size() > MAX) events.removeFirst();
        } finally {
            lock.unlock();
        }
        for (Subscriber s : subscribers) {
            dispatcher.execute(() -> {
                try { s.onEvent(e); } catch (Exception ignored) { }
            });
        }
    }

    /** 取最近 limit 条；since 只返回序号更大的（轮询/SSE 补发用）。 */
    public List<Map<String, Object>> recent(int limit, long since) {
        limit = Math.max(1, Math.min(limit, MAX));
        lock.lock();
        try {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> e : events) {
                if ((Long) e.get("seq") > since) out.add(e);
            }
            if (out.size() > limit) out = new ArrayList<>(out.subList(out.size() - limit, out.size()));
            return out;
        } finally {
            lock.unlock();
        }
    }

    public long cursor() {
        lock.lock();
        try { return seq; } finally { lock.unlock(); }
    }

    public void clear() {
        lock.lock();
        try { events.clear(); } finally { lock.unlock(); }
    }
}
