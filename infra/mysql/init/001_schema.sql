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
    id           BIGINT PRIMARY KEY AUTO_INCREMENT,
    title        VARCHAR(255) NOT NULL,
    category     VARCHAR(64)  NOT NULL,
    content_type VARCHAR(32)  NOT NULL,
    status       VARCHAR(32)  NOT NULL,
    object_key   VARCHAR(512),
    file_name    VARCHAR(255),
    file_size    BIGINT,
    content_text LONGTEXT,
    created_at   TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE knowledge_documents
    ADD COLUMN IF NOT EXISTS object_key VARCHAR (512) AFTER status,
    ADD COLUMN IF NOT EXISTS file_name VARCHAR (255) AFTER object_key,
    ADD COLUMN IF NOT EXISTS file_size BIGINT AFTER file_name,
    ADD COLUMN IF NOT EXISTS content_text LONGTEXT AFTER file_size;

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
    user_message    TEXT        NOT NULL,
    final_answer    TEXT,
    status          VARCHAR(32) NOT NULL,
    created_at      TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP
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
    id          bigint primary key auto_increment,
    document_id bigint    not null,
    chunk_index int       not null,
    content     text      not null,
    char_count  int       not null,
    embedding_status varchar(32) not null default 'PENDING',
    vector_id varchar(128),
    indexed_at timestamp null,
    created_at  timestamp not null default current_timestamp,
    INDEX idx_knowledge_chunks_document_id (document_id)
);



INSERT INTO users (username, password, display_name, role_code)
VALUES ('admin', 'admin123', 'System Admin', 'ADMIN'),
       ('operator', 'operator123', 'Operator', 'OPERATOR'),
       ('viewer', 'viewer123', 'Viewer', 'VIEWER')
ON DUPLICATE KEY UPDATE password     = VALUES(password),
                        display_name = VALUES(display_name),
                        role_code    = VALUES(role_code);
