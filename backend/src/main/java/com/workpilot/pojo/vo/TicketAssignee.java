package com.workpilot.pojo.vo;

/** 当前工单允许选择的处理人，只展示必要的账号及部门信息。 */
public record TicketAssignee(Long id, String username, String displayName, String departmentName) {}
