# Java 线程与线程任务：Thread、Runnable、Callable、Future、线程池

本文记录 Java 中创建线程、提交线程任务、获取异步结果以及配合线程池使用的常见方式。

重点不是背 API，而是理解几个角色分别解决什么问题：

```text
Thread    = 真正的线程对象，负责执行
Runnable  = 没有返回值的任务
Callable  = 有返回值、可抛异常的任务
Future    = 异步任务结果的占位对象
线程池     = 复用线程、控制并发、管理任务队列的执行器
```

## 1. 为什么需要线程

普通代码默认是同步执行的：

```text
请求进来 -> 调用方法 -> 等方法执行完 -> 返回结果
```

如果某个任务耗时较长，例如调用 LLM、调用外部接口、处理文件、生成报表，当前请求线程会一直等待。

线程或线程池可以把耗时任务交给另一个执行单元：

```text
请求线程 -> 创建任务 -> 提交到后台执行 -> 先返回任务 ID
后台线程 -> 慢慢执行任务 -> 更新任务状态
```

WorkPilot 当前的 Agent 异步运行就是这个思路：

```text
POST /api/agent/runs
-> 创建 agent_runs 记录
-> 把真正的 Agent 调用提交到后台线程池
-> 立即返回 runId
```

## 2. Thread：直接创建线程

`Thread` 是 Java 对操作系统线程的封装。最直接的方式是创建一个 `Thread`，然后调用 `start()`。

```java
Thread thread = new Thread(() -> {
    System.out.println("后台执行任务");
});

thread.start();
```

注意：

```java
thread.start(); // 创建新线程，并在新线程中执行 run()
thread.run();   // 不会创建新线程，只是在当前线程中普通调用方法
```

### 使用场景

适合：

- 学习线程基础。
- 临时、非常少量的后台任务。
- 简单 demo。

不适合：

- Web 服务中的高并发请求。
- 大量频繁创建任务。
- 需要限制并发数、排队、监控、优雅关闭的场景。

原因是每次 `new Thread()` 都会创建真实线程，成本较高，而且缺少统一管理。

## 3. Runnable：没有返回值的任务

`Runnable` 表示一个“可以被执行的任务”，它只有一个 `run()` 方法，没有返回值。

```java
Runnable task = () -> {
    System.out.println("执行一个没有返回值的任务");
};

new Thread(task).start();
```

也可以写成类：

```java
public class SendMessageTask implements Runnable {
    @Override
    public void run() {
        System.out.println("发送消息");
    }
}

new Thread(new SendMessageTask()).start();
```

### 使用场景

适合：

- 只关心任务执行，不需要拿到返回值。
- 任务失败可以在内部处理。
- 配合线程池执行后台动作。

例如：

```java
Runnable task = () -> {
    auditService.record("后台任务开始");
    agentClient.chat(request);
};
```

### 局限

`Runnable.run()` 不能直接返回结果：

```java
@FunctionalInterface
public interface Runnable {
    void run();
}
```

如果需要返回值，就应该考虑 `Callable`。

## 4. Callable：有返回值的任务

`Callable` 和 `Runnable` 类似，也表示任务，但它可以返回结果，并且可以抛出异常。

```java
Callable<String> task = () -> {
    return "任务结果";
};
```

它的接口结构大致是：

```java
@FunctionalInterface
public interface Callable<V> {
    V call() throws Exception;
}
```

### 使用场景

适合：

- 需要从后台任务拿到结果。
- 任务可能抛出异常，并希望由调用方通过 `Future` 获取异常。
- 配合线程池的 `submit()` 使用。

例如：

```java
Callable<Integer> calculateTask = () -> {
    return 1 + 2;
};
```

`Callable` 不能直接传给 `new Thread()`：

```java
new Thread(callable).start(); // 不支持
```

因为 `Thread` 接收的是 `Runnable`。

如果一定要让 `Callable` 直接配合 `Thread`，可以通过 `FutureTask` 包一层。

## 5. Future：异步结果

`Future` 表示“一个未来可能完成的结果”。

提交任务后，调用方不会立刻拿到真实结果，而是先拿到一个 `Future`：

```java
ExecutorService executor = Executors.newFixedThreadPool(4);

Future<String> future = executor.submit(() -> {
    Thread.sleep(1000);
    return "执行完成";
});

String result = future.get();
```

常用方法：

```java
future.get();              // 阻塞等待结果
future.get(3, SECONDS);    // 最多等待 3 秒
future.isDone();           // 是否完成
future.isCancelled();      // 是否取消
future.cancel(true);       // 尝试取消任务
```

### Future.get() 的特点

`get()` 会阻塞当前线程。

```text
后台任务还没完成 -> get() 卡住等待
后台任务已完成   -> get() 立即返回
后台任务抛异常   -> get() 抛 ExecutionException
```

所以在 Web 请求线程里要谨慎调用 `future.get()`。

如果刚提交后台任务就立刻 `get()`，本质上又变回同步等待：

```java
Future<String> future = executor.submit(task);
String result = future.get(); // 请求线程仍然要等任务完成
```

Agent 异步化的目标是：

```text
提交任务后立即返回 runId，而不是立刻 get() 等结果
```

## 6. FutureTask：让 Callable 可以被 Thread 执行

`FutureTask` 同时实现了 `Runnable` 和 `Future`。

因此它既可以被 `Thread` 执行，也可以在执行后拿到结果。

```java
Callable<String> callable = () -> {
    return "Callable 执行结果";
};

FutureTask<String> futureTask = new FutureTask<>(callable);

Thread thread = new Thread(futureTask);
thread.start();

String result = futureTask.get();
```

关系可以理解为：

```text
Callable  ->  FutureTask  ->  Thread
有返回值任务   包装成可运行任务   真正执行
```

### 使用场景

适合：

- 想用 `Thread` 执行一个有返回值的任务。
- 学习 `Callable` 和 `Future` 的关系。

真实项目中更常见的是把 `Callable` 提交给线程池，而不是手动创建 `FutureTask`。

## 7. 线程池：复用线程并控制并发

线程池负责管理一组可复用线程。

任务提交进来后：

```text
如果有空闲线程 -> 直接执行
如果线程都忙   -> 进入队列等待
如果队列满了   -> 根据拒绝策略处理
```

最基础用法：

```java
ExecutorService executor = Executors.newFixedThreadPool(4);

executor.execute(() -> {
    System.out.println("执行 Runnable");
});

Future<String> future = executor.submit(() -> {
    return "执行 Callable";
});
```

`execute()` 和 `submit()` 的区别：

| 方法 | 接收任务 | 返回值 | 适合用途 |
|---|---|---|---|
| `execute()` | `Runnable` | 无 | 只提交任务，不关心结果 |
| `submit(Runnable)` | `Runnable` | `Future<?>` | 可判断是否完成 |
| `submit(Callable<T>)` | `Callable<T>` | `Future<T>` | 需要异步结果 |

## 8. Executors 常见创建方式

Java 提供了 `Executors` 工具类快速创建线程池。

### 8.1 固定大小线程池

```java
ExecutorService executor = Executors.newFixedThreadPool(4);
```

特点：

- 固定最多 4 个线程并发执行。
- 多余任务排队等待。

适合：

- 控制后端任务并发数。
- CPU 或外部服务承载能力有限的任务。

### 8.2 单线程线程池

```java
ExecutorService executor = Executors.newSingleThreadExecutor();
```

特点：

- 只有一个后台线程。
- 任务按提交顺序执行。

适合：

- 需要严格顺序执行的任务。
- 简单异步日志、串行队列。

### 8.3 缓存线程池

```java
ExecutorService executor = Executors.newCachedThreadPool();
```

特点：

- 线程数可以按需增长。
- 空闲线程会被回收。

适合：

- 很多短任务。
- 并发量不可控时要谨慎使用。

风险：

- 高峰期可能创建过多线程，压垮服务。

### 8.4 定时线程池

```java
ScheduledExecutorService executor = Executors.newScheduledThreadPool(2);

executor.schedule(() -> {
    System.out.println("延迟执行");
}, 3, TimeUnit.SECONDS);
```

适合：

- 延迟任务。
- 周期任务。
- 心跳、定时清理、轮询。

## 9. 真实项目中更推荐 ThreadPoolExecutor

`Executors` 用起来简单，但很多默认参数不可见。

生产项目里更推荐显式创建 `ThreadPoolExecutor`，或者在 Spring Boot 中使用 `ThreadPoolTaskExecutor`。

Java 原生写法：

```java
ThreadPoolExecutor executor = new ThreadPoolExecutor(
    4,
    8,
    60,
    TimeUnit.SECONDS,
    new ArrayBlockingQueue<>(100),
    new ThreadFactory() {
        private final AtomicInteger index = new AtomicInteger(1);

        @Override
        public Thread newThread(Runnable runnable) {
            return new Thread(runnable, "agent-run-" + index.getAndIncrement());
        }
    },
    new ThreadPoolExecutor.AbortPolicy()
);
```

核心参数：

| 参数 | 含义 |
|---|---|
| `corePoolSize` | 核心线程数，平时保留的线程数量 |
| `maximumPoolSize` | 最大线程数，队列压力大时最多扩到多少 |
| `keepAliveTime` | 超过核心线程数的空闲线程多久后回收 |
| `workQueue` | 任务等待队列 |
| `threadFactory` | 创建线程时设置名称、是否守护线程等 |
| `handler` | 队列满且线程也满时的拒绝策略 |

### 9.1 任务执行顺序

线程池接到任务后的典型顺序：

```text
1. 当前线程数 < corePoolSize
   -> 创建核心线程执行任务

2. 当前线程数 >= corePoolSize，队列没满
   -> 任务进入队列等待

3. 队列满了，当前线程数 < maximumPoolSize
   -> 创建更多线程执行任务

4. 队列满了，线程数也达到 maximumPoolSize
   -> 执行拒绝策略
```

这个顺序很重要。不是一有任务就扩到最大线程数，而是通常先用核心线程，再排队，队列满了才扩容。

## 10. Spring Boot 中的线程池

WorkPilot 当前后端使用的是 Spring 的 `ThreadPoolTaskExecutor`。

它是 Spring 对 Java 线程池的封装，更方便被注入到 Service 中：

```java
@Bean
public TaskExecutor agentRunTaskExecutor() {
    ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
    executor.setThreadNamePrefix("agent-run-");
    executor.setCorePoolSize(4);
    executor.setMaxPoolSize(8);
    executor.setQueueCapacity(100);
    executor.initialize();
    return executor;
}
```

Service 中使用：

```java
private final TaskExecutor agentRunTaskExecutor;

public AgentRunSubmitResponse submitRun(AgentChatRequest request, String username) {
    Long runId = createPendingRun(request, username);

    agentRunTaskExecutor.execute(() -> {
        executeRun(runId);
    });

    return new AgentRunSubmitResponse(runId, request.getConversationId(), "PENDING", sseToken);
}
```

这里提交的是一个 `Runnable`，因为后台任务不需要直接把结果返回给提交方。

真正的结果会写入数据库：

```text
agent_runs.status
agent_runs.answer
agent_runs.steps_json
agent_runs.error_message
```

前端再通过：

```text
GET /api/agent/runs/{runId}
GET /api/agent/runs/{runId}/events
```

查询或订阅结果。

## 11. Runnable、Callable 和线程池怎么配合

### 11.1 不需要返回值：Runnable + execute

```java
executor.execute(() -> {
    sendNotification();
});
```

适合：

- 发送通知。
- 写审计日志。
- 后台调用 Agent，并把结果落库。

### 11.2 需要返回值：Callable + submit

```java
Future<String> future = executor.submit(() -> {
    return agentClient.chat(request).getAnswer();
});

String answer = future.get();
```

适合：

- 并行调用多个接口后汇总结果。
- 后台计算后需要调用方拿结果。

注意：

- `future.get()` 会阻塞。
- 如果不想阻塞请求线程，就不要在请求线程立刻调用 `get()`。

### 11.3 需要超时控制：Future.get(timeout)

```java
try {
    String result = future.get(3, TimeUnit.SECONDS);
} catch (TimeoutException e) {
    future.cancel(true);
}
```

适合：

- 外部接口调用不能无限等待。
- 需要给后台任务设置最大等待时间。

## 12. 什么时候选哪种方式

| 场景 | 推荐方式 | 原因 |
|---|---|---|
| 学习线程基础 | `Thread` | 最直观 |
| 简单后台动作，没有返回值 | `Runnable` + 线程池 `execute()` | 简单、可管理 |
| 后台任务需要返回结果 | `Callable` + 线程池 `submit()` | 可以通过 `Future` 获取结果 |
| 想用 Thread 执行有返回值任务 | `Callable` + `FutureTask` + `Thread` | `FutureTask` 负责适配 |
| Web 服务处理大量异步任务 | 线程池 | 控制并发、队列、拒绝策略 |
| 定时或周期任务 | `ScheduledExecutorService` | 原生支持延迟和周期 |
| Spring Boot 项目后台任务 | `ThreadPoolTaskExecutor` | 易注入、易配置、符合 Spring 风格 |

## 13. 常见误区

### 13.1 调用 run() 不会启动新线程

```java
thread.run();   // 当前线程执行
thread.start(); // 新线程执行
```

### 13.2 线程不是越多越好

线程太多会带来：

- 上下文切换开销。
- 内存占用增加。
- 数据库、Redis、LLM 服务被打爆。

所以 Web 项目通常要用线程池限制并发。

### 13.3 异步任务不等于一定更快

异步主要解决的是：

- 不阻塞当前请求。
- 提升资源利用率。
- 让用户先拿到任务 ID 或连接事件流。

如果最终仍然要等待同一个任务完成，总耗时不一定减少。

### 13.4 线程池队列不能无限大

队列太大时，请求会堆积很多，用户虽然没有立刻报错，但任务可能长时间不执行。

更合理的是：

- 设置明确队列容量。
- 设置拒绝策略。
- 前端提示“当前系统繁忙”。
- 记录任务排队状态。

## 14. 和 WorkPilot 当前实现的关系

WorkPilot 当前 Agent 异步运行更适合：

```text
Runnable + ThreadPoolTaskExecutor
```

原因：

- 前端提交 Agent 请求后，需要立即拿到 `runId`。
- 后台任务结果不直接返回给提交线程，而是更新 `agent_runs`。
- 前端通过轮询或 SSE 获取状态和最终回答。
- 线程池可以限制同时运行的 Agent 数量，避免多用户同时访问时把 LLM、Redis、Qdrant、数据库压垮。

当前这类任务不适合每次都 `new Thread()`：

```text
每个请求创建一个线程 -> 并发高时线程数量失控 -> 服务不稳定
```

也不需要在提交处使用 `Callable + Future.get()`：

```text
提交后立刻 get() -> 请求线程继续等待 -> 异步化意义变小
```

所以当前方案是：

```text
Controller
-> AgentRunService.submitRun()
-> 创建 PENDING run
-> TaskExecutor.execute(Runnable)
-> 后台 executeRun()
-> 更新 RUNNING / COMPLETED / FAILED
-> 前端查询或订阅结果
```

## 15. 后续可继续补充

后续如果继续学习 Java 并发，可以追加：

- `CompletableFuture`：组合多个异步任务。
- `@Async`：Spring 声明式异步。
- `synchronized`、`Lock`、`ReentrantLock`。
- `volatile`、`AtomicInteger`、线程安全集合。
- 虚拟线程 `Virtual Thread`。
- 线程池拒绝策略和监控指标。
