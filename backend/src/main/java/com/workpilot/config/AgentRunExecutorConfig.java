package com.workpilot.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * Agent 异步运行线程池配置：承载后台 Agent 调用，避免占用提交任务的 HTTP 请求线程。
 *
 * <p>用户提交 Agent run 时，HTTP 请求线程只负责创建 run 记录并把任务放进这个线程池；
 * 真正耗时的 ai-service 调用会在这里的后台线程执行。</p>
 */
@Configuration
public class AgentRunExecutorConfig {
    /** 创建 Agent run 后台执行器，供 AgentRunService 提交异步任务。 */
    @Bean
    public TaskExecutor agentRunTaskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();

        // 线程名前缀用于日志和排查问题，例如 agent-run-1、agent-run-2。
        executor.setThreadNamePrefix("agent-run-");

        // 常驻核心线程数：最多可同时稳定执行 4 个 Agent run。
        executor.setCorePoolSize(4);

        // 高峰期最大线程数：队列堆积后最多扩展到 8 个并发执行线程。
        executor.setMaxPoolSize(8);

        // 等待队列容量：当 4 个核心线程都在忙时，最多先排队 100 个 run。
        // 队列满后才会继续扩容到 maxPoolSize；如果线程和队列都满，提交任务会被拒绝。
        executor.setQueueCapacity(100);

        // 初始化线程池内部结构；如果不调用，Spring 也会在容器生命周期内初始化，但这里显式完成配置收尾。
        executor.initialize();
        return executor;
    }

    /** 创建 Agent run SSE 推送执行器，供 SseEmitter 后台轮询 run 状态并写出事件。 */
    @Bean
    public TaskExecutor agentRunSseTaskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();

        // 线程名前缀用于区分 SSE 长连接推送线程和真正执行 Agent 的后台线程。
        executor.setThreadNamePrefix("agent-run-sse-");

        // SSE 连接会保持一段时间，因此使用独立核心线程，避免占用 agent-run 执行线程。
        executor.setCorePoolSize(4);

        // 高峰期最多允许 16 个 SSE 推送线程；更多连接先进入等待队列。
        executor.setMaxPoolSize(16);

        // 等待队列容量：避免前端瞬时重连时直接拒绝，但仍然给系统一个上限。
        executor.setQueueCapacity(200);

        // 初始化线程池内部结构，确保 Spring 注入后可以直接执行任务。
        executor.initialize();
        return executor;
    }

    /** 创建图片 embedding 索引执行器，避免图片向量化阻塞附件上传和 Agent run 创建。 */
    @Bean
    public TaskExecutor imageEmbeddingTaskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();

        // 线程名前缀用于在日志中区分多模态图片索引后台任务。
        executor.setThreadNamePrefix("image-embedding-");

        // 图片 embedding 通常较重，默认只保留 1 个常驻后台线程，避免和 Agent 主任务抢资源。
        executor.setCorePoolSize(1);

        // 高峰期最多扩展到 2 个索引线程；GPU 推理场景下不宜盲目开太大。
        executor.setMaxPoolSize(2);

        // 等待队列容量：允许视频关键帧、PDF 页面图等批量派生图片先排队异步索引。
        executor.setQueueCapacity(100);

        // 初始化线程池内部结构，确保 Spring 注入后可以直接执行任务。
        executor.initialize();
        return executor;
    }
}
