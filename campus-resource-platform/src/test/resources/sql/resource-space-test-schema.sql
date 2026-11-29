DROP TABLE IF EXISTS team_space_member;
DROP TABLE IF EXISTS team_space;
DROP TABLE IF EXISTS download_record;

CREATE TABLE team_space (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  name VARCHAR(100) NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE team_space_member (
  team_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  role VARCHAR(6) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  accepted BOOLEAN NOT NULL DEFAULT FALSE,
  owner_team_id BIGINT GENERATED ALWAYS AS (CASE WHEN role = 'OWNER' THEN team_id ELSE NULL END) STORED,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (team_id, user_id),
  UNIQUE KEY uk_team_space_owner (owner_team_id),
  KEY idx_space_membership_user (user_id, accepted, team_id),
  CONSTRAINT fk_space_membership_team FOREIGN KEY (team_id) REFERENCES team_space(id),
  CONSTRAINT chk_space_member_role CHECK (role IN ('OWNER', 'ADMIN', 'MEMBER')),
  CONSTRAINT chk_space_invitation_role CHECK (accepted = TRUE OR role = 'MEMBER')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

ALTER TABLE resource
  ADD CONSTRAINT fk_resource_team_space FOREIGN KEY (team_id) REFERENCES team_space(id),
  ADD CONSTRAINT chk_resource_scope CHECK (
      (visibility IN ('PUBLIC', 'PRIVATE') AND team_id IS NULL)
      OR (visibility = 'TEAM' AND team_id IS NOT NULL)
  );

CREATE TABLE download_record (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL,
  resource_id BIGINT NOT NULL,
  file_id BIGINT NOT NULL,
  user_ip VARCHAR(45),
  user_agent VARCHAR(255),
  download_status TINYINT NOT NULL DEFAULT 1,
  fail_reason VARCHAR(255),
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);
