CREATE TABLE IF NOT EXISTS resource_search_job (
  resource_id BIGINT NOT NULL,
  revision BIGINT NOT NULL,
  indexed_revision BIGINT DEFAULT NULL,
  next_attempt_at DATETIME(3) DEFAULT CURRENT_TIMESTAMP(3),
  attempts INT NOT NULL DEFAULT 0,
  PRIMARY KEY (resource_id),
  KEY idx_search_job_due (next_attempt_at, resource_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS resource_search_generation (
  id TINYINT NOT NULL PRIMARY KEY,
  index_uuid VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT IGNORE INTO resource_search_generation (id) VALUES (1);
