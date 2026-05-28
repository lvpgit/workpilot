package com.workpilot.module.knowledge;

import com.workpilot.pojo.vo.KnowledgeSearchResult;
import com.workpilot.service.EmbeddingService;
import com.workpilot.service.VectorStoreService;
import com.workpilot.service.impl.KnowledgeSearchService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest
class KnowledgeSearchServiceTest {
    private final String query = "知识库上传与解析说明？";

    @Autowired
    private KnowledgeSearchService service;


    @Test
    public void testSearch() {
        List<KnowledgeSearchResult> results = service.search(query);
        assertThat(results).isNotNull();
    }
}
