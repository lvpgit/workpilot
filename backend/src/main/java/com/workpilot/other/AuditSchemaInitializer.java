package com.workpilot.other;

import com.workpilot.mapper.AuditLogMapper;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class AuditSchemaInitializer implements ApplicationRunner {
    private final AuditLogMapper auditLogMapper;

    public AuditSchemaInitializer(AuditLogMapper auditLogMapper) {
        this.auditLogMapper = auditLogMapper;
    }

    @Override
    public void run(ApplicationArguments args) {
        auditLogMapper.ensureTable();
    }
}
