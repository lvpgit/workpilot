package com.workpilot.module.ticket;

import com.workpilot.pojo.vo.AuditActor;
import com.workpilot.mapper.AgentRunMapper;
import com.workpilot.mapper.AuditLogMapper;
import com.workpilot.mapper.TicketMapper;
import com.workpilot.pojo.entity.AgentRun;
import com.workpilot.mapper.UserMapper;
import com.workpilot.pojo.dto.CreateTicketRequest;
import com.workpilot.pojo.dto.UpdateTicketStatusRequest;
import com.workpilot.pojo.vo.AuthSession;
import com.workpilot.pojo.vo.TicketDepartment;
import com.workpilot.pojo.vo.TicketView;
import com.workpilot.service.impl.AuditLogService;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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

    /** 验证业务回滚撤销成功记录，独立事务仍保留被拒绝的写操作。无入参和返回值。 */
    @Test
    void failedWriteAuditSurvivesBusinessRollback() {
        // 这里需要让 Spring 代理解释 REQUIRES_NEW，不能复用其他用例手工管理的 SqlSession。
        var dataSource = sql.getConfiguration().getEnvironment().getDataSource();
        var config = new Configuration(new Environment("audit", new SpringManagedTransactionFactory(), dataSource));
        config.setMapUnderscoreToCamelCase(true);
        config.addMapper(AuditLogMapper.class);
        var session = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(config));
        var manager = new DataSourceTransactionManager(dataSource);
        var advice = new TransactionInterceptor();
        advice.setTransactionManager(manager);
        advice.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        var factory = new ProxyFactory(new AuditLogService(session.getMapper(AuditLogMapper.class)));
        factory.addAdvice(advice);
        var service = (AuditLogService) factory.getProxy();

        // 负数标识只用于本次回滚实验，最后清理独立事务已经提交的测试记录。
        var actor = new AuditActor(operator.userId(), operator.username(), -System.currentTimeMillis());
        try {
            new TransactionTemplate(manager).executeWithoutResult(status -> {
                service.recordTicket(actor, "工单状态更新", 1L, null, "SUCCESS", "待回滚");
                service.recordTicketFailure(actor, "工单状态更新", 2L,
                        new ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN));
                status.setRollbackOnly();
            });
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
        config.addMapper(AuditLogMapper.class);
        sql = new SqlSessionFactoryBuilder().build(config).openSession(false);
        mapper = sql.getMapper(TicketMapper.class);
        users = sql.getMapper(UserMapper.class);
        audit = new AuditLogService(sql.getMapper(AuditLogMapper.class));
        tickets = new TicketService(mapper, audit, users);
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
        assertThat(runs.resumeWaiting(run, "fresh", expires)).isOne();
        assertThat(runs.resumeWaiting(run, "replay", expires)).isZero();
        runs.markWaitingForHuman(run.getId(), operator.username(), "[]");
        assertThat(runs.resumeWaiting(run, "stale", expires)).isZero();
    }

    /** 验证修改目标后拒绝越权，按运行查询只看到对应的申请、决定和实际结果。无入参和返回值。 */
    @Test
    void editedTargetHasSeparateDecisionAndDeniedOutcome() {
        var actor = new AuditActor(operator.userId(), operator.username(), 512L);
        Long local = tickets.list(operator.userId(), null, "[RBAC-D]", null, null).getFirst().id();
        Long remote = tickets.list(admin.userId(), null, "[RBAC-C]", null, null).getFirst().id();
        audit.recordTicket(actor, "申请工单状态更新", local, null, "WAITING", "等待人工确认");
        audit.recordTicket(actor, "审批工单状态更新", remote, "edit", "APPROVED", "已确认");
        var change = new UpdateTicketStatusRequest("IN_PROGRESS");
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
        assertThatThrownBy(() -> tickets.updateStatus(actor, local, new UpdateTicketStatusRequest("IN_PROGRESS")))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(audit.findRecent(1, 513L).getFirst().result()).isEqualTo("DENIED");
        assertThat(tickets.detail(admin.userId(), local).status()).isEqualTo("OPEN");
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
        assertThatThrownBy(() -> tickets.updateStatus(AuditActor.web(operator), hidden, new UpdateTicketStatusRequest("IN_PROGRESS")))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
    }

    /** 跨部门本人提交的工单只能看；同部门未指派工单可以处理，且不能覆盖已经变化的状态。 */
    @Test
    void statusChangesRequireTheSpecificWriteScope() {
        Long personal = tickets.list(operator.userId(), null, "[RBAC-B]", null, null).getFirst().id();
        assertThat(tickets.detail(operator.userId(), personal).canChangeStatus()).isFalse();
        assertThatThrownBy(() -> tickets.updateStatus(AuditActor.web(operator), personal, new UpdateTicketStatusRequest("IN_PROGRESS")))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("403");
        assertThat(mapper.updateVisibleStatus(operator.userId(), personal, "OPEN", "CLOSED")).isZero();

        Long local = tickets.list(operator.userId(), null, "[RBAC-D]", null, null).getFirst().id();
        assertThat(tickets.updateStatus(AuditActor.web(operator), local, new UpdateTicketStatusRequest("IN_PROGRESS")).status())
                .isEqualTo("IN_PROGRESS");
        assertThat(mapper.updateVisibleStatus(operator.userId(), local, "OPEN", "CLOSED")).isZero();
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
        assertThatThrownBy(() -> tickets.updateStatus(AuditActor.web(operator), remote, new UpdateTicketStatusRequest("IN_PROGRESS")))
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
