CREATE TABLE IF NOT EXISTS users
(
    id           BIGINT PRIMARY KEY AUTO_INCREMENT,
    username     VARCHAR(64)  NOT NULL UNIQUE,
    password     VARCHAR(128) NOT NULL,
    display_name VARCHAR(128) NOT NULL,
    role_code    VARCHAR(32)  NOT NULL,
    created_at   TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE users
    ADD COLUMN IF NOT EXISTS password VARCHAR (128) NOT NULL DEFAULT 'admin123' AFTER username;

CREATE TABLE IF NOT EXISTS knowledge_documents
(
    id                BIGINT PRIMARY KEY AUTO_INCREMENT,
    title             VARCHAR(255) NOT NULL,
    category          VARCHAR(64)  NOT NULL,
    active_version_id BIGINT,
    content_type      VARCHAR(32)  NOT NULL,
    status            VARCHAR(32)  NOT NULL,
    object_key        VARCHAR(512),
    file_name         VARCHAR(255),
    file_size         BIGINT,
    content_text      LONGTEXT,
    created_at        TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at        TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted_at        TIMESTAMP    NULL
);

ALTER TABLE knowledge_documents
    ADD COLUMN IF NOT EXISTS active_version_id BIGINT AFTER category,
    ADD COLUMN IF NOT EXISTS object_key VARCHAR (512) AFTER status,
    ADD COLUMN IF NOT EXISTS file_name VARCHAR (255) AFTER object_key,
    ADD COLUMN IF NOT EXISTS file_size BIGINT AFTER file_name,
    ADD COLUMN IF NOT EXISTS content_text LONGTEXT AFTER file_size,
    ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP AFTER created_at,
    ADD COLUMN IF NOT EXISTS deleted_at TIMESTAMP NULL AFTER updated_at;

CREATE TABLE IF NOT EXISTS knowledge_document_versions
(
    id           BIGINT PRIMARY KEY AUTO_INCREMENT,
    document_id  BIGINT      NOT NULL,
    version_no   INT         NOT NULL,
    content_type VARCHAR(32) NOT NULL,
    status       VARCHAR(32) NOT NULL,
    object_key   VARCHAR(512),
    file_name    VARCHAR(255),
    file_size    BIGINT,
    content_text LONGTEXT,
    parsed_blocks_json LONGTEXT,
    index_error  TEXT,
    created_at   TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    indexed_at   TIMESTAMP   NULL,
    UNIQUE KEY uk_knowledge_document_versions_doc_version (document_id, version_no),
    INDEX idx_knowledge_document_versions_document_id (document_id),
    INDEX idx_knowledge_document_versions_status (status)
);

ALTER TABLE knowledge_document_versions
    ADD COLUMN IF NOT EXISTS parsed_blocks_json LONGTEXT AFTER content_text;

CREATE TABLE IF NOT EXISTS tickets
(
    id          BIGINT PRIMARY KEY AUTO_INCREMENT,
    title       VARCHAR(255) NOT NULL,
    description TEXT         NOT NULL,
    priority    VARCHAR(32)  NOT NULL,
    status      VARCHAR(32)  NOT NULL,
    assignee    VARCHAR(64),
    created_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS agent_runs
(
    id              BIGINT PRIMARY KEY AUTO_INCREMENT,
    conversation_id VARCHAR(64) NOT NULL,
    owner_username  VARCHAR(64),
    user_message    TEXT        NOT NULL,
    final_answer    TEXT,
    steps_json      TEXT,
    citations_json  TEXT,
    attachments_json TEXT,
    ticket_suggested TINYINT(1) NOT NULL DEFAULT 0,
    error_message   TEXT,
    sse_token       VARCHAR(128),
    sse_token_expires_at TIMESTAMP NULL,
    status          VARCHAR(32) NOT NULL,
    started_at      TIMESTAMP   NULL,
    finished_at     TIMESTAMP   NULL,
    updated_at      TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    created_at      TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_agent_runs_conversation_id (conversation_id),
    INDEX idx_agent_runs_owner_username (owner_username),
    INDEX idx_agent_runs_status (status)
);

ALTER TABLE agent_runs
    ADD COLUMN IF NOT EXISTS owner_username VARCHAR(64) AFTER conversation_id;

ALTER TABLE agent_runs
    ADD COLUMN IF NOT EXISTS attachments_json TEXT AFTER citations_json;

CREATE TABLE IF NOT EXISTS agent_run_attachments
(
    id                   BIGINT PRIMARY KEY AUTO_INCREMENT,
    run_id               BIGINT       NOT NULL,
    conversation_id      VARCHAR(64)  NOT NULL,
    owner_username       VARCHAR(64)  NOT NULL,
    parent_attachment_id BIGINT       NULL,
    source_type          VARCHAR(32)  NOT NULL DEFAULT 'ORIGINAL',
    source               VARCHAR(64),
    file_name            VARCHAR(512) NOT NULL,
    content_type         VARCHAR(128) NOT NULL,
    modality             VARCHAR(32)  NOT NULL,
    object_key           VARCHAR(1024) NOT NULL,
    file_size            BIGINT       NOT NULL DEFAULT 0,
    status               VARCHAR(32)  NOT NULL DEFAULT 'READY',
    error_message        TEXT,
    source_index         INT,
    timestamp_seconds    DOUBLE,
    page_number          INT,
    metadata_json        TEXT,
    created_at           TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_agent_run_attachments_run_id (run_id),
    INDEX idx_agent_run_attachments_conversation_id (conversation_id),
    INDEX idx_agent_run_attachments_owner (owner_username),
    INDEX idx_agent_run_attachments_parent (parent_attachment_id),
    INDEX idx_agent_run_attachments_object_key (object_key(255))
);

CREATE TABLE IF NOT EXISTS agent_attachment_segments
(
    id                      BIGINT PRIMARY KEY AUTO_INCREMENT,
    attachment_id           BIGINT      NOT NULL,
    run_id                  BIGINT      NOT NULL,
    conversation_id         VARCHAR(64) NOT NULL,
    owner_username          VARCHAR(64) NOT NULL,
    segment_type            VARCHAR(64) NOT NULL,
    title                   VARCHAR(512),
    content                 MEDIUMTEXT  NOT NULL,
    char_count              INT         NOT NULL DEFAULT 0,
    sort_order              INT         NOT NULL DEFAULT 0,
    page_number             INT,
    timestamp_start_seconds DOUBLE,
    timestamp_end_seconds   DOUBLE,
    confidence              DOUBLE,
    metadata_json           TEXT,
    created_at              TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_agent_attachment_segments_attachment_id (attachment_id),
    INDEX idx_agent_attachment_segments_run_id (run_id),
    INDEX idx_agent_attachment_segments_conversation_id (conversation_id),
    INDEX idx_agent_attachment_segments_owner (owner_username),
    FULLTEXT INDEX ft_agent_attachment_segments_content (content)
);

CREATE TABLE IF NOT EXISTS agent_attachment_knowledge_imports
(
    id                            BIGINT PRIMARY KEY AUTO_INCREMENT,
    run_id                        BIGINT      NOT NULL,
    conversation_id               VARCHAR(64) NOT NULL,
    owner_username                VARCHAR(64) NOT NULL,
    attachment_id                 BIGINT      NOT NULL,
    segment_id                    BIGINT      NOT NULL,
    knowledge_document_id         BIGINT      NOT NULL,
    knowledge_document_version_id BIGINT,
    import_mode                   VARCHAR(32) NOT NULL,
    import_scope                  VARCHAR(32) NOT NULL,
    created_by                    VARCHAR(64) NOT NULL,
    created_at                    TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_agent_attachment_imports_run_id (run_id),
    INDEX idx_agent_attachment_imports_attachment_id (attachment_id),
    INDEX idx_agent_attachment_imports_segment_id (segment_id),
    INDEX idx_agent_attachment_imports_document_id (knowledge_document_id),
    INDEX idx_agent_attachment_imports_owner (owner_username)
);

CREATE TABLE IF NOT EXISTS agent_conversations
(
    id              BIGINT PRIMARY KEY AUTO_INCREMENT,
    conversation_id VARCHAR(64)  NOT NULL,
    owner_username  VARCHAR(64)  NOT NULL,
    title           VARCHAR(255),
    status          VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE',
    created_at      TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    last_active_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted_at      TIMESTAMP    NULL,
    running         TINYINT(1)   NOT NULL DEFAULT 0,
    run_lock_token  VARCHAR(64)  NULL,
    run_lock_expires_at TIMESTAMP NULL,
    running_started_at TIMESTAMP NULL,
    UNIQUE KEY uk_agent_conversations_conversation_id (conversation_id),
    INDEX idx_agent_conversations_owner_status (owner_username, status),
    INDEX idx_agent_conversations_last_active_at (last_active_at)
);

CREATE TABLE IF NOT EXISTS audit_logs
(
    id            BIGINT PRIMARY KEY AUTO_INCREMENT,
    actor         VARCHAR(64) NOT NULL,
    action        VARCHAR(64) NOT NULL,
    resource_type VARCHAR(64) NOT NULL,
    resource_id   VARCHAR(64),
    description   TEXT,
    created_at    TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP
);

create table if not exists knowledge_chunks
(
    id                  bigint primary key auto_increment,
    document_id         bigint      not null,
    document_version_id bigint,
    chunk_index         int         not null,
    chunk_type          varchar(32) not null default 'TEXT',
    section_title       varchar(255),
    heading_path        varchar(512),
    source_block_type   varchar(32),
    source_metadata_json text,
    content             text        not null,
    char_count          int         not null,
    start_offset        int,
    end_offset          int,
    prev_chunk_index    int,
    next_chunk_index    int,
    embedding_status    varchar(32) not null default 'PENDING',
    vector_id           varchar(128),
    indexed_at          timestamp   null,
    created_at          timestamp   not null default current_timestamp,
    INDEX idx_knowledge_chunks_document_id (document_id),
    INDEX idx_knowledge_chunks_document_version_id (document_version_id)
);

ALTER TABLE knowledge_chunks
    ADD COLUMN IF NOT EXISTS document_version_id BIGINT AFTER document_id,
    ADD COLUMN IF NOT EXISTS chunk_type VARCHAR(32) NOT NULL DEFAULT 'TEXT' AFTER chunk_index,
    ADD COLUMN IF NOT EXISTS section_title VARCHAR(255) AFTER chunk_type,
    ADD COLUMN IF NOT EXISTS heading_path VARCHAR(512) AFTER section_title,
    ADD COLUMN IF NOT EXISTS source_block_type VARCHAR(32) AFTER heading_path,
    ADD COLUMN IF NOT EXISTS source_metadata_json TEXT AFTER source_block_type,
    ADD COLUMN IF NOT EXISTS start_offset INT AFTER char_count,
    ADD COLUMN IF NOT EXISTS end_offset INT AFTER start_offset,
    ADD COLUMN IF NOT EXISTS prev_chunk_index INT AFTER end_offset,
    ADD COLUMN IF NOT EXISTS next_chunk_index INT AFTER prev_chunk_index;


INSERT INTO users (username, password, display_name, role_code)
VALUES ('admin', 'admin123', 'System Admin', 'ADMIN'),
       ('operator', 'operator123', 'Operator', 'OPERATOR'),
       ('viewer', 'viewer123', 'Viewer', 'VIEWER')
ON DUPLICATE KEY UPDATE password     = VALUES(password),
                        display_name = VALUES(display_name),
                        role_code    = VALUES(role_code);
