-- 在已选中的应用数据库执行。只增加分片会话、分片清单和完成尝试三张表。
CREATE TABLE IF NOT EXISTS file_upload_session (
  id CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  owner_id BIGINT NOT NULL,
  file_name VARCHAR(255) NOT NULL,
  file_ext VARCHAR(16) CHARACTER SET ascii NOT NULL,
  file_size BIGINT NOT NULL,
  file_md5 CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  manifest_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  part_size INT NOT NULL,
  part_count SMALLINT NOT NULL,
  state TINYINT NOT NULL DEFAULT 0 COMMENT '0 open, 1 completing, 2 completed, 3 cancelled, 4 expired',
  attempt_id CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
  lease_until DATETIME(6) NULL,
  file_id BIGINT NULL,
  second_upload BOOLEAN NOT NULL DEFAULT FALSE,
  expires_at DATETIME(6) NOT NULL,
  staging_cleaned_at DATETIME(6) NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  PRIMARY KEY (id),
  KEY idx_upload_session_owner (owner_id, state, expires_at),
  KEY idx_upload_session_cleanup (state, staging_cleaned_at, updated_at),
  CONSTRAINT chk_upload_session_state CHECK (state BETWEEN 0 AND 4),
  CONSTRAINT chk_upload_session_parts CHECK (file_size > 0 AND part_size > 0 AND part_count BETWEEN 1 AND 52)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS file_upload_part (
  session_id CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  part_number SMALLINT NOT NULL,
  part_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  ready BOOLEAN NOT NULL DEFAULT FALSE,
  PRIMARY KEY (session_id, part_number),
  CONSTRAINT fk_upload_part_session FOREIGN KEY (session_id) REFERENCES file_upload_session(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS file_upload_attempt (
  id CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  session_id CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  object_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  checked_at DATETIME(6) NULL,
  retained_file BOOLEAN NOT NULL DEFAULT FALSE,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (id),
  UNIQUE KEY uk_upload_attempt_object (object_key),
  KEY idx_upload_attempt_cleanup (retained_file, checked_at, created_at),
  CONSTRAINT fk_upload_attempt_session FOREIGN KEY (session_id) REFERENCES file_upload_session(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
