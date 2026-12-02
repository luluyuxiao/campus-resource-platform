CREATE TABLE IF NOT EXISTS limited_claim_activity (
  id BIGINT NOT NULL AUTO_INCREMENT,
  title VARCHAR(120) NOT NULL,
  description VARCHAR(1000) NOT NULL,
  total INT NOT NULL,
  reserved INT NOT NULL DEFAULT 0,
  claimed INT NOT NULL DEFAULT 0,
  starts_at BIGINT NOT NULL COMMENT 'UTC epoch milliseconds',
  ends_at BIGINT NOT NULL COMMENT 'UTC epoch milliseconds',
  epoch CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  gate_drained BOOLEAN NOT NULL DEFAULT FALSE,
  created_by BIGINT NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_claim_activity_sweep (gate_drained, id, starts_at),
  CONSTRAINT chk_claim_activity_capacity CHECK (total BETWEEN 1 AND 1000 AND claimed >= 0
      AND claimed <= reserved AND reserved <= total),
  CONSTRAINT chk_claim_activity_period CHECK (starts_at < ends_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS limited_claim_order (
  request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  activity_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  requested_at BIGINT NOT NULL COMMENT 'Redis server UTC epoch milliseconds at admission',
  status VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
  attempts INT NOT NULL DEFAULT 0,
  next_attempt_at DATETIME(3) NULL DEFAULT CURRENT_TIMESTAMP(3),
  last_failure VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
  claimed_at DATETIME(3) NULL,
  PRIMARY KEY (request_id),
  UNIQUE KEY uk_limited_claim_user (activity_id, user_id),
  KEY idx_limited_claim_dispatch (status, next_attempt_at, request_id),
  KEY idx_limited_claim_activity_job (activity_id, status, next_attempt_at),
  CONSTRAINT fk_limited_claim_activity FOREIGN KEY (activity_id) REFERENCES limited_claim_activity(id),
  CONSTRAINT chk_limited_claim_state CHECK (
      (status = 'PENDING' AND next_attempt_at IS NOT NULL AND claimed_at IS NULL)
      OR (status = 'CLAIMED' AND next_attempt_at IS NULL AND claimed_at IS NOT NULL)
  )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
