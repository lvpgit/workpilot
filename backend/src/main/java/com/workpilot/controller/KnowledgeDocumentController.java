package com.workpilot.controller;

import com.workpilot.common.ApiResponse;
import com.workpilot.common.RequireRole;
import com.workpilot.pojo.dto.CreateKnowledgeDocumentRequest;
import com.workpilot.pojo.entity.KnowledgeDocument;
import com.workpilot.pojo.entity.KnowledgeDocumentVersion;
import com.workpilot.pojo.vo.KnowledgeDocumentDetailResponse;
import com.workpilot.pojo.vo.KnowledgeVersionChunksResponse;
import com.workpilot.pojo.vo.KnowledgeVersionDiffResponse;
import com.workpilot.service.impl.KnowledgeDocumentService;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/knowledge/documents")
public class KnowledgeDocumentController {
    private final KnowledgeDocumentService service;

    public KnowledgeDocumentController(KnowledgeDocumentService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<List<KnowledgeDocument>> list() {
        return ApiResponse.ok(service.findAll());
    }


    /** 查询已软删除的知识文档，供管理员执行物理清理。 */
    @GetMapping("/deleted")
    @RequireRole({"ADMIN"})
    public ApiResponse<List<KnowledgeDocument>> listDeletedDocuments() {
        return ApiResponse.ok(service.findDeletedDocuments());
    }
    /** 查询知识文档详情和版本历史。 */
    @GetMapping("/{id}/detail")
    @RequireRole({"ADMIN", "OPERATOR", "VIEWER"})
    public ApiResponse<KnowledgeDocumentDetailResponse> getDetail(@PathVariable Long id) {
        return ApiResponse.ok(service.getDetail(id));
    }
    @PostMapping
    @RequireRole({"ADMIN"})
    public ApiResponse<Map<String, Long>> create(@Valid @RequestBody CreateKnowledgeDocumentRequest request) {
        return ApiResponse.ok(Map.of("id", service.create(request)));
    }

    // 只接受 multipart/form-data 请求。由 consumers 属性指定。
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequireRole({"ADMIN"})
    public ApiResponse<Map<String, Long>> upload(
            @RequestParam String title,
            @RequestParam String category,
            @RequestParam MultipartFile file
    ) {
        return ApiResponse.ok(Map.of("id", service.upload(title, category, file)));
    }

    /** 停用知识文档，使其不再参与知识库检索。 */
    @PostMapping("/{id}/deactivate")
    @RequireRole({"ADMIN"})
    public ApiResponse<Map<String, Boolean>> deactivateDocument(@PathVariable Long id) {
        service.deactivateDocument(id);
        return ApiResponse.ok(Map.of("deactivated", true));
    }

    /** 重新启用知识文档，使当前激活版本恢复参与检索。 */
    @PostMapping("/{id}/activate")
    @RequireRole({"ADMIN"})
    public ApiResponse<Map<String, Boolean>> activateDocument(@PathVariable Long id) {
        service.activateDocument(id);
        return ApiResponse.ok(Map.of("activated", true));
    }

    /** 软删除知识文档，并隔离其全部历史版本和向量数据。 */
    @DeleteMapping("/{id}")
    @RequireRole({"ADMIN"})
    public ApiResponse<Map<String, Boolean>> deleteDocument(@PathVariable Long id) {
        service.deleteDocument(id);
        return ApiResponse.ok(Map.of("deleted", true));
    }


    /** 物理清理已软删除的知识文档。 */
    @PostMapping("/{id}/purge")
    @RequireRole({"ADMIN"})
    public ApiResponse<Map<String, Boolean>> purgeDocument(@PathVariable Long id) {
        service.purgeDocument(id);
        return ApiResponse.ok(Map.of("purged", true));
    }
    /** 查询指定知识文档的版本历史。 */
    @GetMapping("/{id}/versions")
    @RequireRole({"ADMIN", "OPERATOR", "VIEWER"})
    public ApiResponse<List<KnowledgeDocumentVersion>> listVersions(@PathVariable Long id) {
        return ApiResponse.ok(service.listVersions(id));
    }

    /** 查询指定知识文档版本的切片列表。 */
    @GetMapping("/{id}/versions/{versionId}/chunks")
    @RequireRole({"ADMIN", "OPERATOR", "VIEWER"})
    public ApiResponse<KnowledgeVersionChunksResponse> listVersionChunks(
            @PathVariable Long id,
            @PathVariable Long versionId
    ) {
        return ApiResponse.ok(service.listVersionChunks(id, versionId));
    }

    /** 对比同一知识文档下两个版本的切片差异。 */
    @GetMapping("/{id}/versions/diff")
    @RequireRole({"ADMIN", "OPERATOR", "VIEWER"})
    public ApiResponse<KnowledgeVersionDiffResponse> compareVersions(
            @PathVariable Long id,
            @RequestParam Long baseVersionId,
            @RequestParam Long targetVersionId
    ) {
        return ApiResponse.ok(service.compareVersions(id, baseVersionId, targetVersionId));
    }

    @PostMapping(value = "/{id}/versions", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequireRole({"ADMIN"})
    public ApiResponse<Map<String, Long>> uploadVersion(
            @PathVariable Long id,
            @RequestParam MultipartFile file
    ) {
        return ApiResponse.ok(Map.of("versionId", service.uploadVersion(id, file)));
    }



    /** 物理清理已软删除的知识文档版本。 */
    @PostMapping("/{id}/versions/{versionId}/purge")
    @RequireRole({"ADMIN"})
    public ApiResponse<Map<String, Boolean>> purgeVersion(
            @PathVariable Long id,
            @PathVariable Long versionId
    ) {
        service.purgeVersion(id, versionId);
        return ApiResponse.ok(Map.of("purged", true));
    }
    /** 重试索引指定知识文档版本。 */
    @PostMapping("/{id}/versions/{versionId}/retry-index")
    @RequireRole({"ADMIN"})
    public ApiResponse<Map<String, Boolean>> retryVersionIndex(
            @PathVariable Long id,
            @PathVariable Long versionId
    ) {
        service.retryVersionIndex(id, versionId);
        return ApiResponse.ok(Map.of("retried", true));
    }

    /** 将指定历史版本重新激活为当前版本。 */
    @PostMapping("/{id}/versions/{versionId}/activate")
    @RequireRole({"ADMIN"})
    public ApiResponse<Map<String, Boolean>> activateVersion(
            @PathVariable Long id,
            @PathVariable Long versionId
    ) {
        service.activateVersion(id, versionId);
        return ApiResponse.ok(Map.of("activated", true));
    }

    /** 软删除指定知识文档版本。 */
    @DeleteMapping("/{id}/versions/{versionId}")
    @RequireRole({"ADMIN"})
    public ApiResponse<Map<String, Boolean>> deleteVersion(
            @PathVariable Long id,
            @PathVariable Long versionId
    ) {
        service.deleteVersion(id, versionId);
        return ApiResponse.ok(Map.of("deleted", true));
    }
}
