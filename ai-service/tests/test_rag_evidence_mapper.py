"""用本地样例和内存数据库验证证据映射，不依赖运行中的 MySQL 和模型。"""

import sqlite3
from contextlib import closing
from unittest import TestCase

from app.schemas import KnowledgeContextItem
from evaluation import DATASETS_DIR
from evaluation.rag.core.corpus import ACTIVE_CHUNKS_SQL
from evaluation.rag.core.dataset import load_dataset
from evaluation.rag.core.evidence_mapper import build_fact_groups, build_qrels, find_chunk_ids

DEV_FILE = DATASETS_DIR / "dev.json"


class CorpusTest(TestCase):
    """检查语料的可见范围是否和生效版本一致。"""

    def test_only_active_indexed_chunks(self):
        """模拟文档回滚，排除较新版本、未索引片段、停用和软删除的文档。"""
        with closing(sqlite3.connect(":memory:")) as db:
            db.executescript("""
                CREATE TABLE knowledge_documents (id, title, active_version_id, status, deleted_at);
                CREATE TABLE knowledge_document_versions (id, document_id, version_no, file_name, status);
                CREATE TABLE knowledge_chunks (id, document_id, document_version_id, chunk_index,
                    section_title, heading_path, content, embedding_status);
                INSERT INTO knowledge_documents VALUES (1, '指南', 10, 'ACTIVE', NULL);
                INSERT INTO knowledge_document_versions VALUES
                    (10, 1, 1, '指南.md', 'INDEXED'), (11, 1, 2, '指南.md', 'INDEXED');
                INSERT INTO knowledge_chunks VALUES
                    (1, 1, 10, 0, NULL, NULL, '正文', 'INDEXED'),
                    (2, 1, 10, 1, NULL, NULL, '待索引', 'PENDING'),
                    (3, 1, 11, 0, NULL, NULL, '非生效版本', 'INDEXED');
            """)
            db.row_factory = sqlite3.Row
            self.assertEqual([row["chunk_id"] for row in db.execute(ACTIVE_CHUNKS_SQL)], [1])
            db.execute("UPDATE knowledge_documents SET status = 'INACTIVE'")
            self.assertEqual(db.execute(ACTIVE_CHUNKS_SQL).fetchall(), [])
            db.execute("UPDATE knowledge_documents SET status = 'ACTIVE', deleted_at = '2026-01-01'")
            self.assertEqual(db.execute(ACTIVE_CHUNKS_SQL).fetchall(), [])


class EvidenceMapperTest(TestCase):
    """验证从引文定位片段，再由片段构建题目正例的两步转换。"""

    def test_quote_needs_document_section_and_full_text(self):
        """保留重叠切片中的完整引文，排除错误来源和只有部分文字的片段。"""
        evidence = load_dataset(DEV_FILE).evidence["password-limit"]
        chunk = KnowledgeContextItem(
            chunk_id=1,
            file_name=evidence.document,
            section_title=evidence.section,
            content="连续输入错误密码五次后，\n账号会锁定 三十分钟。",
        )
        corpus = [
            chunk,
            chunk.model_copy(update={"chunk_id": 2, "content": "前文" + evidence.quote}),
            chunk.model_copy(update={"chunk_id": 3, "file_name": "其他.md"}),
            chunk.model_copy(update={"chunk_id": 4, "section_title": "其他章节"}),
            chunk.model_copy(update={"chunk_id": 5, "content": "账号会锁定三十分钟。"}),
        ]
        self.assertEqual(find_chunk_ids(evidence, corpus), [1, 2])

    def test_positive_chunks_are_deduplicated(self):
        """同一片段多次被引用仍只标一次，拒答和闲聊题不产生检索正例。"""
        mappings = {"password-limit": [1], "auto-unlock": [1, 2], "risk-review": [3]}
        dataset = load_dataset(DEV_FILE)
        groups, _ = build_fact_groups(dataset, mappings)
        self.assertEqual(groups, {
            "password-duration": [{"1", "2"}],
            "password-vs-risk": [{"1"}, {"3"}],
            "risk-follow-up": [{"3"}],
        })
        qrels, pending = build_qrels(dataset, mappings)
        self.assertEqual(pending, {})
        self.assertEqual(qrels, {
            "password-duration": {"1": 1, "2": 1},
            "password-vs-risk": {"1": 1, "3": 1},
            "risk-follow-up": {"3": 1},
        })

    def test_missing_alternative_requires_review(self):
        """即使可替代证据已找到，也不将不完整的正例集合用于正式评分。"""
        mappings = {"password-limit": [1], "auto-unlock": [], "risk-review": [3]}
        qrels, pending = build_qrels(load_dataset(DEV_FILE), mappings)
        self.assertEqual(pending, {"password-duration": ["auto-unlock"]})
        self.assertNotIn("password-duration", qrels)
        self.assertIn("password-vs-risk", qrels)
