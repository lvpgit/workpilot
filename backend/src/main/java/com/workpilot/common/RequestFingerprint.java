package com.workpilot.common;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 对解析后的请求参数生成稳定摘要，防止换参重用操作号。 */
public final class RequestFingerprint {
    private static final ObjectWriter JSON = new ObjectMapper().writer()
            .with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    /** 按固定顺序编码各业务字段 fields，返回 SHA-256 十六进制摘要。 */
    public static String of(Object... fields) {
        try {
            // 保留字段类型和边界，编辑参数中的 JSON 对象不受键顺序影响。
            byte[] bytes = JSON.writeValueAsBytes(fields);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (JsonProcessingException | NoSuchAlgorithmException ex) {
            throw new IllegalStateException("无法生成请求摘要", ex);
        }
    }
}
