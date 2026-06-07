package com.workpilot.service.impl;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;  //线程安全的 Map，适用于多线程环境
import java.util.concurrent.CopyOnWriteArrayList;  //线程安全的 List，适用于读多写少的场景

/**
 * Agent run SSE 事件中心：连接后台执行线程和前端订阅连接。
 */
@Component
@Slf4j
public class AgentRunEventHub {
    private static final int DEFAULT_MAX_BUFFERED_EVENTS = 1000;

    private final Map<Long, RunEventStream> streams = new ConcurrentHashMap<>();
    private final int maxBufferedEvents;

    /**
     * 创建 Agent run 事件中心，并限制单个 run 可缓存的最大 SSE 事件数。
     */
    @Autowired
    public AgentRunEventHub(@Value("${workpilot.agent-run-event.max-buffered-events:1000}") int maxBufferedEvents) {
        this.maxBufferedEvents = Math.max(1, maxBufferedEvents);
    }

    /**
     * 创建使用默认缓存上限的事件中心，供直接构造场景使用。
     */
    public AgentRunEventHub() {
        this(DEFAULT_MAX_BUFFERED_EVENTS);
    }

    /**
     * 打开指定 run 的 SSE 连接，并回放该 run 已经产生但尚未发送给当前连接的事件。
     */
    public SseEmitter open(Long runId, long timeoutMillis) {
        //computeIfAbsent：如果不存在则创建一个新值，并返回该值。若存在则返回该值。
        RunEventStream stream = streams.computeIfAbsent(runId, ignored -> new RunEventStream(maxBufferedEvents));
        SseEmitter emitter = new SseEmitter(timeoutMillis);
        stream.addEmitter(emitter);
        emitter.onCompletion(() -> stream.removeEmitter(emitter));
        emitter.onTimeout(() -> {
            stream.removeEmitter(emitter);
            emitter.complete();
        });
        emitter.onError(error -> stream.removeEmitter(emitter));
        stream.replayTo(emitter);
        return emitter;
    }

    /**
     * 发布一个普通 SSE 事件；若前端稍后才连接，会先缓存在当前 run 的内存事件流中。
     */
    public void publish(Long runId, String eventName, Object payload) {
        streams.computeIfAbsent(runId, ignored -> new RunEventStream(maxBufferedEvents))
                .publish(eventName, payload);
    }

    /**
     * 发布终态 SSE 事件并关闭当前 run 的所有前端订阅连接。
     */
    public void complete(Long runId, String eventName, Object payload) {
        RunEventStream stream = streams.computeIfAbsent(runId, ignored -> new RunEventStream(maxBufferedEvents));
        stream.publish(eventName, payload);
        stream.complete();
        streams.remove(runId);
    }

    /**
     * 清理指定 run 的内存事件流，通常用于 resume 前丢弃旧的人工确认中断事件。
     */
    public void reset(Long runId) {
        RunEventStream stream = streams.remove(runId);
        if (stream != null) {
            stream.complete();
        }
    }

    /**
     * 内存事件流：保存当前 会话 的所有待回放的事件。即待向前端发送的事件。在请求ai-service时产生的事件，会保存在RunEventStream中。
     * 每个RunEventStream都是一个单独的会话所存放的事件流。
     */
    private static class RunEventStream {
        private final List<BufferedEvent> bufferedEvents = new ArrayList<>();
        private final List<SseEmitter> emitters = new CopyOnWriteArrayList<>(); //CopyOnWriteArrayList：线程安全的 List，适合读多写少的场景
        private final int maxBufferedEvents;
        private long nextEventId = 1L;

        /**
         * 创建单个 run 的内存事件流，并设置该 run 的事件回放缓存上限。
         */
        RunEventStream(int maxBufferedEvents) {
            this.maxBufferedEvents = maxBufferedEvents;
        }

        /**
         * 注册一个前端 SSE 连接。
         */
        void addEmitter(SseEmitter emitter) {
            emitters.add(emitter);
        }

        /**
         * 移除一个已经结束、超时或异常的前端 SSE 连接。
         */
        void removeEmitter(SseEmitter emitter) {
            emitters.remove(emitter);
        }

        /**
         * 将已经缓存的事件回放给新建立的 SSE 连接。
         */
        void replayTo(SseEmitter emitter) {
            List<BufferedEvent> snapshot;
            synchronized (this) {
                snapshot = List.copyOf(bufferedEvents);
            }
            for (BufferedEvent event : snapshot) {
                send(emitter, event);
            }
        }

        /**
         * 缓存并广播一条事件。
         */
        void publish(String eventName, Object payload) {
            BufferedEvent event;
            synchronized (this) {
                event = new BufferedEvent(nextEventId++, eventName, payload);
                bufferedEvents.add(event);
                while (bufferedEvents.size() > maxBufferedEvents) {
                    bufferedEvents.remove(0);
                }
            }
            for (SseEmitter emitter : emitters) {
                send(emitter, event);
            }
        }

        /**
         * 完成当前 run 的所有 SSE 连接。
         */
        void complete() {
            for (SseEmitter emitter : emitters) {
                emitter.complete();
            }
            emitters.clear();
        }

        /**
         * 向单个 SSE 连接发送事件；发送失败时关闭并移除该连接。
         */
        private void send(SseEmitter emitter, BufferedEvent event) {
            try {
                emitter.send(SseEmitter.event()
                        .id(String.valueOf(event.id()))
                        .name(event.name())
                        .data(event.payload()));
            } catch (IOException | RuntimeException error) {
                log.warn("Agent run SSE 事件发送失败，eventName={}，异常类型={}", event.name(), error.getClass().getSimpleName());
                emitter.completeWithError(error);
                removeEmitter(emitter);
            }
        }
    }

    private record BufferedEvent(long id, String name, Object payload) {
        /**
         * 保存一条待回放的 SSE 事件。
         */
        private BufferedEvent {
        }
    }
}
