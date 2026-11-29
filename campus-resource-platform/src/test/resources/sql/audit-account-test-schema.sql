DROP TABLE IF EXISTS `user`;

CREATE TABLE `user` (
  id BIGINT NOT NULL PRIMARY KEY,
  username VARCHAR(50),
  password_hash VARCHAR(255),
  nickname VARCHAR(60),
  email VARCHAR(120),
  phone VARCHAR(20),
  role TINYINT NOT NULL,
  status TINYINT NOT NULL,
  avatar_url VARCHAR(255),
  last_login_at DATETIME,
  created_at DATETIME,
  updated_at DATETIME
);

INSERT INTO `user` (id, role, status) VALUES (90001, 2, 1), (10001, 1, 1), (10002, 1, 1);
