package com.workpilot.service.parser;

/**
 * 知识库文档解析器接口，用于把不同格式的上传文件转换为可切片、可索引的文本。
 */
public interface DocumentParser {
    /**
     * 判断当前解析器是否支持指定文件。
     *
     * @param fileName 原始文件名
     * @param mimeType 上传请求携带的 MIME 类型
     * @return 是否支持解析该文件
     */
    boolean supports(String fileName, String mimeType);

    /**
     * 解析上传文件内容，输出业务文档类型和可检索文本。
     *
     * @param fileName 原始文件名
     * @param mimeType 上传请求携带的 MIME 类型
     * @param content  文件字节内容
     * @return 解析后的文档内容
     */
    ParsedDocument parse(String fileName, String mimeType, byte[] content);
}