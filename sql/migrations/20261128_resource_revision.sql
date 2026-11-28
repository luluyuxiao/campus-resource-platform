-- 在启动支持资料版本的应用之前执行。已有资料从版本 0 开始。
ALTER TABLE `resource`
  ADD COLUMN `revision` BIGINT NOT NULL DEFAULT 0 COMMENT '资料内容或生命周期状态版本' AFTER `status`;
