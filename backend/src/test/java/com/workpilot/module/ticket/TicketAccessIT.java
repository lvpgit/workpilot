package com.workpilot.module.ticket;

import com.workpilot.pojo.vo.AuditActor;
import com.workpilot.mapper.AgentRunMapper;
import com.workpilot.mapper.AuditLogMapper;
import com.workpilot.mapper.TicketEventMapper;
import com.workpilot.mapper.NotificationMapper;
import com.workpilot.mapper.TicketMapper;
import com.workpilot.pojo.entity.AgentRun;
import com.workpilot.mapper.TicketWriteMapper;
import com.workpilot.pojo.dto.AssignTicketRequest;
import com.workpilot.service.impl.TicketWriteService;
import com.workpilot.mapper.UserMapper;
import com.workpilot.pojo.dto.CreateTicketRequest;
import com.workpilot.pojo.dto.UpdateTicketStatusRequest;
import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.pojo.vo.TicketDepartment;
import com.workpilot.pojo.vo.TicketView;
import com.workpilot.service.impl.AuditLogService;
import com.workpilot.service.impl.NotificationDispatcher;
import com.workpilot.service.impl.TicketService;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.LocalCacheScope;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

/** 显式运行的 MySQL 集成测试。使用 ticket_access_fixture.sql 样例，业务写入逐例回滚。 */
class TicketAccessIT {
    private SqlSession sql;
    private TicketMapper mapper;
    private UserMapper users;
    private TicketService tickets;
    private AuditLogService audit;
    private AuthSession operator;
    private AuthSession viewer;
    private AuthSession admin;

    /** 验证工单、处理历史、成功审计一起回滚，独立事务仍保留拒绝记录。无入参和返回值。 */
    @Test
    void failedWriteAuditSurvivesBusinessRollback() {
        // 这里需要让 Spring 代理解释 REQUIRES_NEW，不能复用其他用例手工管理的 SqlSession。
        var dataSource = sql.getConfiguration().getEnvironment().getDataSource();
        var config = new Configuration(new Environment("audit", new SpringManagedTransactionFactory(), dataSource));
        config.setMapUnderscoreToCamelCase(true);
        config.addMapper(TicketMapper.class);
        config.addMapper(TicketEventMapper.class);
        config.addMapper(UserMapper.class);
        config.addMapper(NotificationMapper.class);
        config.addMapper(AuditLogMapper.class);
        var session = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(config));
        var manager = new DataSourceTransactionManager(dataSource);
        var advice = new TransactionInterceptor();
        advice.setTransactionManager(manager);
        advice.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        var factory = new ProxyFactory(new AuditLogService(session.getMapper(AuditLogMapper.class)));
        factory.addAdvice(advice);
        var service = (AuditLogService) factory.getProxy();
        var operations = new TicketService(session.getMapper(TicketMapper.class), service,
                session.getMapper(UserMapper.class), session.getMapper(TicketEventMapper.class));
        Long id = operations.list(operator.userId(), null, "[RBAC-D]", null, null).getFirst().id();

        // 负数标识只用于本次回滚实验，最后清理独立事务已经提交的测试记录。
        var actor = new AuditActor(operator.userId(), operator.username(), -System.currentTimeMillis());
        try {
            new TransactionTemplate(manager).executeWithoutResult(status -> {
                operations.assign(actor, id, operator.userId(), 0L);
                assertThat(operations.history(operator.userId(), id)).hasSize(1);
                assertThat(session.getMapper(NotificationMapper.class).dueEvents()).hasSize(1);
                service.recordTicketFailure(actor, "工单状态更新", 2L,
                        new ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN));
                status.setRollbackOnly();
            });
            assertThat(operations.detail(operator.userId(), id).assigneeId()).isNull();
            assertThat(operations.history(operator.userId(), id)).isEmpty();
            assertThat(session.getMapper(NotificationMapper.class).dueEvents()).isEmpty();
            assertThat(service.findRecent(10, actor.runId())).extracting(row -> row.result()).containsExactly("DENIED");
        } finally {
            new JdbcTemplate(dataSource).update("DELETE FROM audit_logs WHERE run_id = ?", actor.runId());
        }
    }

    /** 只连接显式指定的本地测试端口和固定测试库，不加载业务环境的连接配置。 */
    @BeforeEach
    void connect() {
        int port = Integer.parseInt(System.getProperty("ticket.test.port"));
        var dataSource = new UnpooledDataSource("com.mysql.cj.jdbc.Driver",
                "jdbc:mysql://127.0.0.1:" + port + "/workpilot_test?allowPublicKeyRetrieval=true",
                System.getProperty("ticket.test.user"), System.getProperty("ticket.test.password"));
        var config = new Configuration(new Environment("test", new JdbcTransactionFactory(), dataSource));
        config.setMapUnderscoreToCamelCase(true);
        config.setLocalCacheScope(LocalCacheScope.STATEMENT);
        config.addMapper(UserMapper.class);
        config.addMapper(AgentRunMapper.class);
        config.addMapper(TicketMapper.class);
        config.addMapper(TicketEventMapper.class);
        config.addMapper(NotificationMapper.class);
        config.addMapper(TicketWriteMapper.class);
        config.addMapper(AuditLogMapper.class);
        sql = new SqlSessionFactoryBuilder().build(config).openSession(false);
        mapper = sql.getMapper(TicketMapper.class);
        users = sql.getMapper(UserMapper.class);
        audit = new AuditLogService(sql.getMapper(AuditLogMapper.class));
        tickets = new TicketService(mapper, audit, users, sql.getMapper(TicketEventMapper.class));
        operator = session("operator");
        viewer = session("viewer");
        admin = session("admin");
    }

    /** 撤销对样例工单、账号和授权的更改。 */
    @AfterEach
    void rollback() {
        if (sql != null) {
            try (SqlSession session = sql) {
                session.rollback(true);
            }
        }
    }

    /**
     * 从样例库读取身份，避免依赖固定的自增 ID。
     * @param username 测试登录名
     * @return 使用真实账号 ID 的会话
     */
    private AuthSession session(String username) {
        var user = users.findByUsername(username);
        return new AuthSession("test", user.getId(), username, user.getDisplayName(),
                user.getDepartmentId(), users.findRoleCodes(user.getId()));
    }

    /**
     * 只选择 RBAC 样例，避免测试结果依赖其他工单。
     * @param actor 当前身份
     * @return 可见样例，按 ID 倒序
     */
    private List<TicketView> examples(AuthSession actor) {
        return tickets.list(actor.userId(), null, "[RBAC-", "open", "medium");
    }

    /** 验证同号同参只生效一次，换参冲突，不同用户、入口和审批卡片互不占用。无入参及返回值。 */
    @Test
    void duplicateWritesKeepTheirOriginalOutcome() {
        var writes = new TicketWriteService(sql.getMapper(TicketWriteMapper.class), tickets);
        var actor = AuditActor.web(operator);
        var request = new CreateTicketRequest("请求重试", "仅测试", "HIGH", null);
        Long id = writes.create(actor, "create", request);
        assertThat(writes.create(actor, "create", request)).isEqualTo(id);
        assertThatThrownBy(() -> writes.create(actor, "", request)).hasMessageContaining("400");
        assertThatThrownBy(() -> writes.create(actor, "create",
                new CreateTicketRequest("换参数", "仅测试", "HIGH", null))).hasMessageContaining("409");
        assertThat(writes.create(AuditActor.web(admin), "create", request)).isNotEqualTo(id);
        var agent = new AuditActor(operator.userId(), operator.username(), 123L);
        Long other = writes.create(agent, "create", request);
        assertThat(other).isNotEqualTo(id);
        assertThat(writes.create(agent, "create", request)).isEqualTo(other);
        assertThat(writes.create(agent, "another-card", request)).isNotEqualTo(other);

        // 首次成功已使旧版本过期。原请求能重放，换参数或换请求号依然冲突。
        var assignment = new AssignTicketRequest(operator.userId(), 0L);
        assertThat(writes.assign(actor, "assign", id, assignment).version()).isOne();
        assertThat(writes.assign(actor, "assign", id, assignment).version()).isOne();
        assertThat(sql.getMapper(NotificationMapper.class).dueEvents()).hasSize(1);
        var change = new UpdateTicketStatusRequest("IN_PROGRESS", 1L);
        assertThat(writes.changeStatus(agent, "change", id, change).updated()).isTrue();
        assertThat(writes.changeStatus(agent, "change", id, change).updated()).isTrue();
        assertThatThrownBy(() -> writes.changeStatus(agent, "change", other, change)).hasMessageContaining("409");
        var same = new UpdateTicketStatusRequest("IN_PROGRESS", 2L);
        assertThat(writes.changeStatus(actor, "same", id, same).updated()).isFalse();
        assertThat(writes.changeStatus(actor, "same", id, same).updated()).isFalse();
        assertThatThrownBy(() -> writes.changeStatus(actor, "new", id, change)).hasMessageContaining("409");
        assertThat(tickets.history(actor.userId(), id)).extracting(row -> row.eventType())
                .containsExactly("STATUS_CHANGED", "ASSIGNED", "CREATED");
    }

    /** 用两个独立的 Spring 事务同时创建工单，验证回滚不占号、并发只产生一份业务记录。无入参及返回值。 */
    @Test
    void concurrentCreationCommitsOnce() throws Exception {
        var dataSource = sql.getConfiguration().getEnvironment().getDataSource();
        var config = new Configuration(new Environment("retry", new SpringManagedTransactionFactory(), dataSource));
        config.setMapUnderscoreToCamelCase(true);
        config.addMapper(TicketWriteMapper.class);
        config.addMapper(TicketMapper.class);
        config.addMapper(TicketEventMapper.class);
        config.addMapper(UserMapper.class);
        config.addMapper(AuditLogMapper.class);
        var session = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(config));
        var manager = new DataSourceTransactionManager(dataSource);
        var advice = new TransactionInterceptor();
        advice.setTransactionManager(manager);
        advice.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        var operations = new TicketService(session.getMapper(TicketMapper.class),
                new AuditLogService(session.getMapper(AuditLogMapper.class)), session.getMapper(UserMapper.class),
                session.getMapper(TicketEventMapper.class));
        var factory = new ProxyFactory(new TicketWriteService(session.getMapper(TicketWriteMapper.class), operations));
        factory.addAdvice(advice);
        var writes = (TicketWriteService) factory.getProxy();
        var jdbc = new JdbcTemplate(dataSource);
        var actor = new AuditActor(operator.userId(), operator.username(), -System.nanoTime());
        String key = UUID.randomUUID().toString();
        var request = new CreateTicketRequest(key, "并发重试测试", "HIGH", null);
        try {
            // 先模拟事务在返回后整体失败：业务数据和请求占位都应消失。
            new TransactionTemplate(manager).executeWithoutResult(status -> {
                writes.create(actor, key, request);
                status.setRollbackOnly();
            });
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ticket_write_requests WHERE request_key = ?",
                    Integer.class, key)).isZero();

            var start = new CyclicBarrier(2);
            try (var pool = Executors.newFixedThreadPool(2)) {
                java.util.concurrent.Callable<Long> send = () -> {
                    start.await(5, TimeUnit.SECONDS);
                    return writes.create(actor, key, request);
                };
                var first = pool.submit(send);
                var second = pool.submit(send);
                assertThat(first.get(15, TimeUnit.SECONDS)).isEqualTo(second.get(15, TimeUnit.SECONDS));
            }
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tickets WHERE title = ?", Integer.class, key)).isOne();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ticket_events WHERE run_id = ?",
                    Integer.class, actor.runId())).isOne();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_logs WHERE run_id = ?",
                    Integer.class, actor.runId())).isOne();
        } finally {
            // 并发测试必须提交，按本次唯一标识清理独立测试库。
            jdbc.update("DELETE FROM ticket_write_requests WHERE request_key = ?", key);
            jdbc.update("DELETE FROM ticket_events WHERE run_id = ?", actor.runId());
            jdbc.update("DELETE FROM audit_logs WHERE run_id = ?", actor.runId());
            jdbc.update("DELETE FROM tickets WHERE title = ?", key);
        }
    }

    /** 验证提交后重启、写信失败回滚、补发去重及已读隔离。无入参和返回值。 */
    @Test
    void assignmentDeliverySurvivesRestartAndRetry() {
        var dataSource = sql.getConfiguration().getEnvironment().getDataSource();
        var jdbc = new JdbcTemplate(dataSource);
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        var config = new Configuration(new Environment("outbox", new SpringManagedTransactionFactory(), dataSource));
        config.setMapUnderscoreToCamelCase(true);
        config.addMapper(NotificationMapper.class);
        var session = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(config));
        var inbox = session.getMapper(NotificationMapper.class);

        // 先指派再转派，提交后才启动消费者，不依赖工单此时的处理人。
        var actor = new AuditActor(operator.userId(), operator.username(), -System.nanoTime());
        Long id = tickets.create(actor, new CreateTicketRequest("通知测试", "仅测试", "HIGH", null));
        tickets.assign(actor, id, operator.userId(), 0L);
        tickets.assign(actor, id, operator.userId(), 1L);
        tickets.assign(actor, id, admin.userId(), 1L);
        assertThat(inbox.dueEvents()).isEmpty();
        sql.commit();
        try {
            var pending = inbox.dueEvents();
            assertThat(pending).hasSize(2);
            long first = pending.getFirst();
            long second = pending.getLast();
            // 仅让第一封信插入失败，抢占标记须回滚，第二封仍正常投递。
            var failing = mock(NotificationMapper.class, delegatesTo(inbox));
            doThrow(new IllegalStateException("模拟写信失败")).when(failing).deliver(first);
            new NotificationDispatcher(failing, transactions).dispatch();
            assertThat(jdbc.queryForObject("""
                    SELECT attempts FROM notification_outbox
                    WHERE id = ? AND delivered_at IS NULL AND next_attempt_at > CURRENT_TIMESTAMP
                    """, Integer.class, first)).isOne();
            assertThat(inbox.unreadCount(operator.userId())).isZero();
            assertThat(inbox.inbox(admin.userId(), null, 20)).singleElement().satisfies(message -> {
                assertThat(message.eventId()).isEqualTo(second);
                assertThat(message.eventType()).isEqualTo("REASSIGNED");
            });
            assertThat(inbox.markRead(operator.userId(), second)).isZero();
            assertThat(inbox.unreadCount(admin.userId())).isOne();

            // 模拟重试时间已到，在新消费者中补发；重新投递已读通知也不能重置已读时间。
            jdbc.update("UPDATE notification_outbox SET next_attempt_at = CURRENT_TIMESTAMP WHERE id = ?", first);
            var restarted = new NotificationDispatcher(inbox, transactions);
            restarted.dispatch();
            assertThat(inbox.dueEvents()).isEmpty();
            assertThat(inbox.claim(first)).isZero();
            assertThat(inbox.unreadCount(operator.userId())).isOne();
            assertThat(inbox.markRead(operator.userId(), first)).isOne();
            assertThat(inbox.markRead(operator.userId(), first)).isZero();
            inbox.deliver(first);
            assertThat(inbox.inbox(operator.userId(), null, 20)).singleElement().satisfies(message -> {
                assertThat(message.ticketId()).isEqualTo(id);
                assertThat(message.eventType()).isEqualTo("ASSIGNED");
                assertThat(message.readAt()).isNotNull();
            });
            assertThat(inbox.inbox(operator.userId(), first, 20)).isEmpty();
            assertThat(inbox.markRead(admin.userId(), null)).isOne();
            assertThat(inbox.unreadCount(admin.userId())).isZero();
        } finally {
            // 只有这次独立事务提交的临时工单需要显式清理。
            jdbc.update("DELETE FROM notifications WHERE ticket_id = ?", id);
            jdbc.update("DELETE FROM notification_outbox WHERE ticket_id = ?", id);
            jdbc.update("DELETE FROM ticket_events WHERE ticket_id = ?", id);
            jdbc.update("DELETE FROM audit_logs WHERE run_id = ?", actor.runId());
            jdbc.update("DELETE FROM tickets WHERE id = ?", id);
        }
    }

    /** 工具使用运行记录中的用户，只见网页可见的工单，暂停后不再接受该运行。 */
    @Test
    void agentSearchMatchesWebScopeOnlyWhileRunning() {
        AgentRunMapper runs = sql.getMapper(AgentRunMapper.class);
        AgentRun run = AgentRun.builder().ownerUserId(operator.userId()).ownerUsername(operator.username())
                .conversationId("ticket-access-it").userMessage("查询工单").status("PENDING").build();
        runs.insertPending(run);
        assertThat(runs.findRunningActor(run.getId())).isNull();
        runs.markRunning(run.getId(), operator.username());
        AuditActor actor = runs.findRunningActor(run.getId());
        assertThat(actor).isEqualTo(AuditActor.agent(run));
        Long owner = actor.userId();
        assertThat(owner).isEqualTo(operator.userId());
        assertThat(runs.findOwnedById(run.getId(), operator.username()).getOwnerUserId()).isEqualTo(owner);
        assertThat(tickets.search(owner, null, "[RBAC-", "open", "medium", 10))
                .extracting(row -> row.id()).containsExactlyElementsOf(examples(operator).stream().map(TicketView::id).toList());
        Long hidden = tickets.list(admin.userId(), null, "[RBAC-C]", null, null).getFirst().id();
        assertThat(tickets.search(owner, hidden, null, null, null, 10)).isEmpty();
        runs.markWaitingForHuman(run.getId(), operator.username(), "[]");
        assertThat(runs.findRunningActor(run.getId())).isNull();
        // 同一个快照不能重复审批，也不能误消费同一运行下一次暂停的草稿。
        var expires = java.time.LocalDateTime.now().plusMinutes(5);
        assertThat(runs.resumeWaiting(run, "fresh", expires, "decision-1")).isOne();
        assertThat(runs.resumeWaiting(run, "replay", expires, "decision-2")).isZero();
        assertThat(runs.findOwnedById(run.getId(), operator.username()).getResumeHash()).isEqualTo("decision-1");
        runs.markWaitingForHuman(run.getId(), operator.username(), "[]");
        assertThat(runs.findOwnedById(run.getId(), operator.username()).getResumeHash()).isNull();
        assertThat(runs.resumeWaiting(run, "stale", expires, "decision-1")).isZero();
    }

    /** 验证修改目标后拒绝越权，按运行查询只看到对应的申请、决定和实际结果。无入参和返回值。 */
    @Test
    void editedTargetHasSeparateDecisionAndDeniedOutcome() {
        var actor = new AuditActor(operator.userId(), operator.username(), 512L);
        Long local = tickets.list(operator.userId(), null, "[RBAC-D]", null, null).getFirst().id();
        Long remote = tickets.list(admin.userId(), null, "[RBAC-C]", null, null).getFirst().id();
        audit.recordTicket(actor, "申请工单状态更新", local, null, "WAITING", "等待人工确认");
        audit.recordTicket(actor, "审批工单状态更新", remote, "edit", "APPROVED", "已确认");
        var change = new UpdateTicketStatusRequest("IN_PROGRESS", 0L);
        assertThatThrownBy(() -> tickets.updateStatus(actor, remote, change)).hasMessageContaining("404");
        tickets.updateStatus(AuditActor.web(operator), local, change);
        assertThat(tickets.detail(admin.userId(), remote).status()).isEqualTo("OPEN");
        var logs = audit.findRecent(50, actor.runId());
        assertThat(logs).extracting(log -> log.result()).containsExactly("DENIED", "APPROVED", "WAITING");
        assertThat(logs).allMatch(log -> "AGENT".equals(log.source()) && log.actorUserId().equals(operator.userId()));
        assertThat(logs.get(1).decision()).isEqualTo("edit");
        assertThat(logs.getFirst().resourceId()).isEqualTo(remote.toString());
        assertThat(audit.findRecent(1, null).getFirst().source()).isEqualTo("WEB");
    }

    /** 工单在审批等待期间转到其他部门，提交时重新检查范围并留痕。无入参和返回值。 */
    @Test
    void departmentMoveAfterPreflightDeniesApprovedAction() throws SQLException {
        Long local = tickets.list(operator.userId(), null, "[RBAC-D]", null, null).getFirst().id();
        assertThat(tickets.availableTools(operator.userId(), local)).contains("update_ticket_status");
        try (var stmt = sql.getConnection().prepareStatement("UPDATE tickets SET handling_dept_id = ? WHERE id = ?")) {
            stmt.setLong(1, viewer.departmentId());
            stmt.setLong(2, local);
            stmt.executeUpdate();
        }
        var actor = new AuditActor(operator.userId(), operator.username(), 513L);
        assertThatThrownBy(() -> tickets.updateStatus(actor, local, new UpdateTicketStatusRequest("IN_PROGRESS", 0L)))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(audit.findRecent(1, 513L).getFirst().result()).isEqualTo("DENIED");
        assertThat(tickets.detail(admin.userId(), local).status()).isEqualTo("OPEN");
    }

    /** 真实创建、指派、转派和状态变化按顺序留痕，无变化的操作不增加历史。无参数和返回值。 */
    @Test
    void changesProduceOneHistoryEntryPerEffectiveWrite() {
        var actor = AuditActor.web(operator);
        Long id = tickets.create(actor, new CreateTicketRequest("协作测试", "仅测试", "HIGH", null));
        assertThat(tickets.detail(operator.userId(), id).canAssign()).isTrue();
        assertThat(tickets.assignees(operator.userId(), id)).extracting(row -> row.username())
                .containsExactlyInAnyOrder("operator", "admin");
        TicketView assigned = tickets.assign(actor, id, operator.userId(), 0L);
        assertThat(assigned.version()).isOne();
        assertThat(assigned.assignee()).isEqualTo("operator");
        assertThat(assigned.assigneeId()).isEqualTo(operator.userId());
        assertThat(tickets.assignees(operator.userId(), id)).extracting(row -> row.id()).containsExactly(admin.userId());
        assertThat(tickets.assign(actor, id, operator.userId(), assigned.version()).version()).isOne();
        TicketView transferred = tickets.assign(actor, id, admin.userId(), assigned.version());
        assertThat(transferred.status()).isEqualTo("OPEN");
        assertThat(transferred.version()).isEqualTo(2L);

        // Agent 用审批快照里的版本更新，实际写入后网页与 Agent 旧版本同时失效。
        var agent = new AuditActor(operator.userId(), operator.username(), 123L);
        var change = new UpdateTicketStatusRequest("IN_PROGRESS", transferred.version());
        assertThat(tickets.updateStatus(agent, id, change).version()).isEqualTo(3L);
        assertThatThrownBy(() -> tickets.updateStatus(agent, id, change)).hasMessageContaining("409");
        assertThat(tickets.updateStatus(agent, id, new UpdateTicketStatusRequest("IN_PROGRESS", 3L)).version())
                .isEqualTo(3L);
        assertThatThrownBy(() -> tickets.updateStatus(actor, id,
                new UpdateTicketStatusRequest("IN_PROGRESS", transferred.version()))).hasMessageContaining("409");
        var history = tickets.history(operator.userId(), id);
        assertThat(history).extracting(row -> row.eventType())
                .containsExactly("STATUS_CHANGED", "REASSIGNED", "ASSIGNED", "CREATED");
        assertThat(history.getFirst().source()).isEqualTo("AGENT");
        assertThat(history.getFirst().actor()).isEqualTo("operator");
        assertThat(history.get(1).fromValue()).contains("operator", "运维部");
        assertThat(history.get(1).toValue()).contains("admin", "运维部");
        assertThat(history.get(2).source()).isEqualTo("WEB");
    }

    /** 审批期间同部门转派，不撤权也不改状态，旧审批仍不能执行。无参数和返回值。 */
    @Test
    void sameDepartmentTransferInvalidatesPendingApproval() {
        var agent = new AuditActor(operator.userId(), operator.username(), 514L);
        Long id = tickets.list(operator.userId(), null, "[RBAC-D]", null, null).getFirst().id();
        assertThat(tickets.approvalTicket(viewer.userId(), id)).isNull();
        var snapshot = tickets.approvalTicket(operator.userId(), id);
        var moved = tickets.assign(AuditActor.web(admin), id, admin.userId(), snapshot.version());

        // 授权仍有效，失败原因必须是版本过期；不得额外产生状态变更事件。
        assertThat(tickets.detail(operator.userId(), id).canChangeStatus()).isTrue();
        assertThatThrownBy(() -> tickets.updateStatus(agent, id, new UpdateTicketStatusRequest("IN_PROGRESS", null)))
                .hasMessageContaining("400");
        assertThatThrownBy(() -> tickets.updateStatus(agent, id,
                new UpdateTicketStatusRequest("IN_PROGRESS", snapshot.version()))).hasMessageContaining("409");
        assertThat(tickets.detail(operator.userId(), id).status()).isEqualTo("OPEN");
        assertThat(tickets.history(operator.userId(), id)).hasSize(1);
        assertThat(audit.findRecent(1, 514L).getFirst().description()).contains("版本");
        assertThat(tickets.updateStatus(agent, id, new UpdateTicketStatusRequest("IN_PROGRESS", moved.version()))
                .version()).isEqualTo(moved.version() + 1);
    }

    /** 两人用同一个版本操作时，过期指派和状态变更均不得覆盖先提交的结果。无参数和返回值。 */
    @Test
    void staleWebWritesDoNotOverwriteAssignment() {
        var page = tickets.list(operator.userId(), null, "[RBAC-D]", null, null).getFirst();
        var actor = AuditActor.web(operator);
        var assigned = tickets.assign(AuditActor.web(admin), page.id(), admin.userId(), page.version());

        // 指派不改变状态，旧页面仍不能改状态，也不能把重复指派误判为成功。
        assertThatThrownBy(() -> tickets.assign(actor, page.id(), operator.userId(), page.version()))
                .hasMessageContaining("409");
        assertThatThrownBy(() -> tickets.assign(actor, page.id(), admin.userId(), page.version()))
                .hasMessageContaining("409");
        assertThatThrownBy(() -> tickets.updateStatus(actor, page.id(),
                new UpdateTicketStatusRequest("IN_PROGRESS", page.version()))).hasMessageContaining("409");
        assertThat(mapper.updateVisibleStatus(operator.userId(), page.id(), "OPEN", "IN_PROGRESS", page.version())).isZero();

        var current = tickets.detail(operator.userId(), page.id());
        assertThat(current.assigneeId()).isEqualTo(admin.userId());
        assertThat(current.version()).isEqualTo(assigned.version());
        assertThat(current.status()).isEqualTo("OPEN");
        assertThat(tickets.history(operator.userId(), page.id())).hasSize(1);
        assertThat(audit.findRecent(1, null).getFirst().result()).isEqualTo("FAILED");
    }

    /** 即使状态恢复原值，两个写入 SQL 也必须拒绝原版本，刷新后可以正常指派。无参数和返回值。 */
    @Test
    void revertingStatusStillInvalidatesOldVersion() {
        var actor = AuditActor.web(operator);
        var page = tickets.list(operator.userId(), null, "[RBAC-D]", null, null).getFirst();
        var started = tickets.updateStatus(actor, page.id(), new UpdateTicketStatusRequest("IN_PROGRESS", page.version()));
        var reopened = tickets.updateStatus(actor, page.id(), new UpdateTicketStatusRequest("OPEN", started.version()));

        // 直接验证 SQL 条件，覆盖查询后、写入前其他人完成修改的场景。
        assertThat(mapper.updateVisibleStatus(operator.userId(), page.id(), "OPEN", "CLOSED", page.version())).isZero();
        assertThat(mapper.assign(operator.userId(), page, admin.userId())).isZero();
        assertThat(mapper.findCurrentVersion(operator.userId(), page.id())).isEqualTo(page.version() + 2);
        var assigned = tickets.assign(actor, page.id(), admin.userId(), reopened.version());
        assertThat(assigned.version()).isEqualTo(page.version() + 3);
        assertThat(tickets.history(operator.userId(), page.id())).hasSize(3);
    }

    /** 验证改名只影响当前工单和工具查询，历史与审计保留操作时的姓名、账号。无参数和返回值。 */
    @Test
    void renameKeepsAssignmentAndActorSnapshots() throws SQLException {
        Long id = tickets.list(operator.userId(), null, "[RBAC-D]", null, null).getFirst().id();
        // 刻意让两位候选人同名，指派仍以用户 ID 为准。
        try (var stmt = sql.getConnection().createStatement()) {
            stmt.executeUpdate("UPDATE users SET display_name = '张伟' WHERE username IN ('operator', 'admin')");
            tickets.assign(AuditActor.web(operator), id, operator.userId(), 0L);
            stmt.executeUpdate("UPDATE users SET display_name = '张明' WHERE username = 'operator'");
        }

        TicketView current = tickets.detail(operator.userId(), id);
        assertThat(current.assigneeId()).isEqualTo(operator.userId());
        assertThat(current.assignee()).isEqualTo("operator");
        assertThat(current.assigneeDisplayName()).isEqualTo("张明");
        assertThat(tickets.search(operator.userId(), id, null, null, null, 1).getFirst().assignee()).isEqualTo("张明");

        var event = tickets.history(operator.userId(), id).getFirst();
        assertThat(event.actor()).isEqualTo("operator");
        assertThat(event.actorDisplayName()).isEqualTo("张伟");
        assertThat(event.toValue()).contains("张伟", "operator", "运维部");
        var log = audit.findRecent(1, null).getFirst();
        assertThat(log.actorUserId()).isEqualTo(operator.userId());
        assertThat(log.actor()).isEqualTo("operator");
        assertThat(log.actorDisplayName()).isEqualTo("张伟");
    }

    /** 只有全局指派人可以跨部门转派，转出后原部门不能再查看工单或历史。无参数和返回值。 */
    @Test
    void transferRequiresGlobalScopeAndMovesDepartment() throws SQLException {
        Long id = tickets.list(operator.userId(), null, "[RBAC-D]", null, null).getFirst().id();
        var actor = AuditActor.web(operator);
        tickets.assign(actor, id, operator.userId(), 0L);
        var inbox = sql.getMapper(NotificationMapper.class);
        long eventId = inbox.dueEvents().getFirst();
        inbox.deliver(eventId);
        assertThat(inbox.unreadCount(operator.userId())).isOne();
        // 在财务部增加一个有处理能力的账号，其他测试不修改初始样例。
        try (var stmt = sql.getConnection().createStatement()) {
            stmt.executeUpdate("""
                    INSERT INTO user_roles (user_id, role_id)
                    SELECT u.id, r.id FROM users u CROSS JOIN roles r
                    WHERE u.username = 'viewer' AND r.code = 'OPERATOR'
                    """);
        }
        assertThat(tickets.assignees(operator.userId(), id)).noneMatch(row -> row.id().equals(viewer.userId()));
        assertThatThrownBy(() -> tickets.assign(actor, id, viewer.userId(), 1L)).hasMessageContaining("403");
        assertThat(tickets.history(operator.userId(), id)).hasSize(1);
        TicketView moved = tickets.assign(AuditActor.web(admin), id, viewer.userId(), 1L);
        assertThat(moved.handlingDeptId()).isEqualTo(viewer.departmentId());
        assertThat(moved.assigneeId()).isEqualTo(viewer.userId());
        assertThat(tickets.detail(viewer.userId(), id).canChangeStatus()).isTrue();
        assertThat(tickets.history(viewer.userId(), id)).hasSize(2);
        assertThatThrownBy(() -> tickets.history(operator.userId(), id)).hasMessageContaining("404");
        // 旧收件人失去可见权限后，列表、未读数、已读写入同时受限。
        assertThat(inbox.inbox(operator.userId(), null, 20)).isEmpty();
        assertThat(inbox.unreadCount(operator.userId())).isZero();
        assertThat(inbox.markRead(operator.userId(), eventId)).isZero();
        assertThat(inbox.markRead(operator.userId(), null)).isZero();
        assertThatThrownBy(() -> tickets.assignees(operator.userId(), id)).hasMessageContaining("404");
    }

    /** 只读用户不能看候选人，停用、只读和已失效的候选项均不能写入。无参数和返回值。 */
    @Test
    void assignmentRechecksBothSidesAndOriginalOwner() throws SQLException {
        var actor = AuditActor.web(admin);
        Long id = examples(viewer).getFirst().id();
        assertThat(tickets.history(viewer.userId(), id)).isEmpty();
        assertThatThrownBy(() -> tickets.assignees(viewer.userId(), id)).hasMessageContaining("403");
        assertThatThrownBy(() -> tickets.assign(AuditActor.web(viewer), id, admin.userId(), 0L)).hasMessageContaining("403");
        assertThatThrownBy(() -> tickets.assign(actor, id, viewer.userId(), 0L)).hasMessageContaining("403");
        var before = tickets.detail(admin.userId(), id);
        tickets.assign(actor, id, admin.userId(), 0L);
        assertThat(mapper.assign(admin.userId(), before, operator.userId())).isZero();
        assertThat(tickets.assignees(admin.userId(), id)).anyMatch(row -> row.id().equals(operator.userId()));
        try (var stmt = sql.getConnection().createStatement()) {
            stmt.executeUpdate("UPDATE users SET enabled = 0 WHERE username = 'operator'");
        }
        assertThat(tickets.assignees(admin.userId(), id)).isEmpty();
        assertThatThrownBy(() -> tickets.assign(actor, id, operator.userId(), 1L)).hasMessageContaining("403");
        assertThat(tickets.history(admin.userId(), id)).hasSize(1);
        assertThat(tickets.detail(admin.userId(), id).assignee()).isEqualTo("admin");
    }

    /** 无部门工单可由全局管理员接手，已关闭的工单不可再转派。无参数和返回值。 */
    @Test
    void globalHandlerCanTakeUnallocatedTicketButNotClosedTicket() throws SQLException {
        try (var stmt = sql.getConnection().createStatement()) {
            stmt.executeUpdate("UPDATE users SET department_id = NULL");
        }
        var actor = AuditActor.web(admin);
        Long id = tickets.create(actor, new CreateTicketRequest("未分配", "接手", "HIGH", null));
        assertThat(tickets.assignees(admin.userId(), id)).extracting(row -> row.username()).containsExactly("admin");
        assertThat(tickets.assign(actor, id, admin.userId(), 0L).assignee()).isEqualTo("admin");
        assertThat(tickets.updateStatus(actor, id, new UpdateTicketStatusRequest("CLOSED", 1L)).canAssign()).isFalse();
        assertThatThrownBy(() -> tickets.assign(actor, id, operator.userId(), 2L)).hasMessageContaining("403");
        assertThat(tickets.history(admin.userId(), id)).hasSize(3);
    }

    /** 工具绑定看操作权限，审批前按具体工单预检；与网页的逐行修改权限一致。 */
    @Test
    void preflightUsesTheSameDataScopeAsWebActions() {
        assertThat(tickets.availableTools(viewer.userId(), null)).containsExactly("search_tickets");
        assertThat(tickets.availableTools(operator.userId(), null))
                .containsExactlyInAnyOrder("search_tickets", "create_ticket", "update_ticket_status");
        for (TicketView row : examples(admin)) {
            boolean editable = examples(operator).stream()
                    .anyMatch(ticket -> ticket.id().equals(row.id()) && ticket.canChangeStatus());
            assertThat(tickets.availableTools(operator.userId(), row.id()).contains("update_ticket_status"))
                    .as(row.title()).isEqualTo(editable);
        }
        assertThat(tickets.availableTools(admin.userId(), Long.MAX_VALUE)).doesNotContain("update_ticket_status");
    }

    /** 验证多范围不会重复返回同一张工单，直接按 ID 请求也不能扩大范围。 */
    @Test
    void listSearchAndDetailUseTheSameScope() {
        assertThat(examples(admin)).hasSize(4).allMatch(TicketView::canChangeStatus);
        assertThat(examples(viewer)).singleElement().satisfies(row -> {
            assertThat(row.title()).startsWith("[RBAC-A]");
            assertThat(row.canChangeStatus()).isFalse();
        });
        assertThat(examples(operator)).hasSize(3).filteredOn(TicketView::canChangeStatus)
                .extracting(row -> row.title().substring(0, 8))
                .containsExactlyInAnyOrder("[RBAC-A]", "[RBAC-D]");

        Long hidden = tickets.list(admin.userId(), null, "[RBAC-C]", null, null).getFirst().id();
        assertThat(tickets.list(operator.userId(), hidden, null, null, null)).isEmpty();
        assertThatThrownBy(() -> tickets.detail(operator.userId(), hidden))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
        assertThatThrownBy(() -> tickets.updateStatus(AuditActor.web(operator), hidden, new UpdateTicketStatusRequest("IN_PROGRESS", 0L)))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
    }

    /** 跨部门本人提交的工单只能看；同部门未指派工单可以处理，且不能覆盖已经变化的状态。 */
    @Test
    void statusChangesRequireTheSpecificWriteScope() {
        Long personal = tickets.list(operator.userId(), null, "[RBAC-B]", null, null).getFirst().id();
        assertThat(tickets.detail(operator.userId(), personal).canChangeStatus()).isFalse();
        assertThatThrownBy(() -> tickets.updateStatus(AuditActor.web(operator), personal, new UpdateTicketStatusRequest("IN_PROGRESS", 0L)))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("403");
        assertThat(mapper.updateVisibleStatus(operator.userId(), personal, "OPEN", "CLOSED", 0L)).isZero();

        Long local = tickets.list(operator.userId(), null, "[RBAC-D]", null, null).getFirst().id();
        assertThat(tickets.updateStatus(AuditActor.web(operator), local, new UpdateTicketStatusRequest("IN_PROGRESS", 0L)).status())
                .isEqualTo("IN_PROGRESS");
        assertThat(mapper.updateVisibleStatus(operator.userId(), local, "OPEN", "CLOSED", 0L)).isZero();
    }

    /** 验证创建人和默认部门来自当前用户，跨部门只能由持有全部范围授权的用户指定。 */
    @Test
    void creationValidatesDepartmentAndCreator() throws SQLException {
        assertThat(tickets.createDepartments(operator.userId())).extracting(TicketDepartment::id)
                .containsExactly(operator.departmentId());
        var other = new CreateTicketRequest("外部门", "测试", "HIGH", viewer.departmentId());
        assertThatThrownBy(() -> tickets.create(AuditActor.web(operator), other)).hasMessageContaining("403");
        assertThatThrownBy(() -> tickets.create(AuditActor.web(viewer), other)).hasMessageContaining("403");
        Long cross = tickets.create(AuditActor.web(admin), other);
        assertThat(tickets.detail(admin.userId(), cross).handlingDeptId()).isEqualTo(viewer.departmentId());
        Long own = tickets.create(AuditActor.web(operator), new CreateTicketRequest("默认部门", "测试", "HIGH", null));
        assertThat(tickets.detail(operator.userId(), own).handlingDeptId()).isEqualTo(operator.departmentId());
        try (var stmt = sql.getConnection().prepareStatement("SELECT created_by FROM tickets WHERE id = ?")) {
            stmt.setLong(1, own);
            try (var rows = stmt.executeQuery()) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getLong(1)).isEqualTo(operator.userId());
            }
        }
    }

    /** 多角色按操作分别合并范围，额外的全局查看权不能扩大状态修改范围。 */
    @Test
    void globalReadDoesNotExpandDepartmentWrite() throws SQLException {
        try (var stmt = sql.getConnection().createStatement()) {
            stmt.executeUpdate("""
                    INSERT INTO user_roles (user_id, role_id)
                    SELECT u.id, r.id FROM users u CROSS JOIN roles r
                    WHERE u.username = 'operator' AND r.code = 'VIEWER'
                    """);
            stmt.executeUpdate("""
                    INSERT INTO role_permissions (role_id, permission_id, scope)
                    SELECT r.id, p.id, 'ALL' FROM roles r CROSS JOIN permissions p
                    WHERE r.code = 'VIEWER' AND p.code = 'ticket:read'
                    """);
        }
        assertThat(examples(operator)).hasSize(4).filteredOn(TicketView::canChangeStatus).hasSize(2);
        Long remote = tickets.list(operator.userId(), null, "[RBAC-C]", null, null).getFirst().id();
        assertThatThrownBy(() -> tickets.updateStatus(AuditActor.web(operator), remote, new UpdateTicketStatusRequest("IN_PROGRESS", 0L)))
                .hasMessageContaining("403");
    }

    /** 部门未建立时，全局权限仍可创建未分配工单，不能因此给普通用户增加访问权。 */
    @Test
    void onlyGlobalCreatorCanSubmitWithoutDepartment() throws SQLException {
        try (var stmt = sql.getConnection().createStatement()) {
            stmt.executeUpdate("UPDATE users SET department_id = NULL WHERE username IN ('admin','operator')");
        }
        var request = new CreateTicketRequest("无部门", "测试", "HIGH", null);
        Long id = tickets.create(AuditActor.web(admin), request);
        assertThat(tickets.detail(admin.userId(), id).handlingDeptId()).isNull();
        assertThatThrownBy(() -> tickets.create(AuditActor.web(operator), request)).hasMessageContaining("403");
        assertThatThrownBy(() -> tickets.detail(operator.userId(), id)).hasMessageContaining("404");
    }

    /** 即便沿用旧会话，停用部门后也不能再利用 DEPT 授权。 */
    @Test
    void disabledDepartmentKeepsOnlyPersonalAccess() throws SQLException {
        try (var stmt = sql.getConnection().prepareStatement("UPDATE departments SET enabled = 0 WHERE id = ?")) {
            stmt.setLong(1, operator.departmentId());
            stmt.executeUpdate();
        }
        assertThat(users.findPermissionCodes(operator.userId())).containsExactly("ticket:read");
        assertThat(tickets.availableTools(operator.userId(), null)).containsExactly("search_tickets");
        assertThat(examples(operator)).hasSize(2).noneMatch(TicketView::canChangeStatus);
        assertThatThrownBy(() -> tickets.create(AuditActor.web(operator), new CreateTicketRequest("测试", "测试", "LOW", null)))
                .hasMessageContaining("403");
        assertThatThrownBy(() -> tickets.create(AuditActor.web(admin),
                new CreateTicketRequest("停用部门", "测试", "LOW", operator.departmentId())))
                .hasMessageContaining("403");
    }
}
