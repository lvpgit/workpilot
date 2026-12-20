"""从业务库读取当前可检索的完整语料，独立于任何一次 Top-K 查询。"""

import pymysql

from app.config import config
from app.schemas import KnowledgeContextItem

# 回滚后生效版本不一定是最新版本，按主文档的 active_version_id 读取。
ACTIVE_CHUNKS_SQL = """
    SELECT d.id AS document_id, d.title AS document_title,
           v.id AS document_version_id, v.version_no, v.file_name,
           c.id AS chunk_id, c.chunk_index, c.section_title, c.heading_path, c.content
    FROM knowledge_documents d
    JOIN knowledge_document_versions v ON v.id = d.active_version_id AND v.document_id = d.id
    JOIN knowledge_chunks c ON c.document_version_id = v.id AND c.document_id = d.id
    WHERE d.status = 'ACTIVE' AND d.deleted_at IS NULL
      AND v.status = 'INDEXED' AND c.embedding_status = 'INDEXED'
    ORDER BY d.id, c.chunk_index, c.id
"""


def load_corpus() -> list[KnowledgeContextItem]:
    """按 AI 服务的 DB 配置读取生效版本，返回带原文和来源信息的全部已索引片段。"""
    with pymysql.connect(
        host=config.db_host,
        port=config.db_port,
        user=config.db_user,
        password=config.db_password,
        database=config.db_name,
        charset="utf8mb4",
        cursorclass=pymysql.cursors.DictCursor,
        connect_timeout=5,
    ) as connection:
        with connection.cursor() as cursor:
            cursor.execute(ACTIVE_CHUNKS_SQL)
            return [KnowledgeContextItem.model_validate(row) for row in cursor]
