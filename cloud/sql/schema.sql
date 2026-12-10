CREATE TABLE IF NOT EXISTS devices (
  device_id VARCHAR(64) PRIMARY KEY,
  name VARCHAR(128) NOT NULL DEFAULT '',
  app_version VARCHAR(64) NOT NULL DEFAULT '',
  token_hash CHAR(64) NOT NULL,
  device_secret CHAR(64) NOT NULL,
  bind_code VARCHAR(12) NULL,
  bind_expires BIGINT NOT NULL DEFAULT 0,
  openid VARCHAR(128) NULL,
  bound_at BIGINT NOT NULL DEFAULT 0,
  created_at BIGINT NOT NULL,
  last_seen BIGINT NOT NULL DEFAULT 0,
  entitlement_until BIGINT NOT NULL DEFAULT 0,
  KEY idx_bind_code (bind_code),
  KEY idx_openid (openid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS sessions (
  token_hash CHAR(64) PRIMARY KEY,
  openid VARCHAR(128) NOT NULL,
  expires_at BIGINT NOT NULL,
  created_at BIGINT NOT NULL,
  KEY idx_expires (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS grants (
  grant_id VARCHAR(64) PRIMARY KEY,
  device_id VARCHAR(64) NOT NULL,
  payload_b64 TEXT NOT NULL,
  signature CHAR(64) NOT NULL,
  start_at BIGINT NOT NULL,
  end_at BIGINT NOT NULL,
  created_at BIGINT NOT NULL,
  KEY idx_device_end (device_id, end_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS device_usage (
  device_id VARCHAR(64) PRIMARY KEY,
  boot_at BIGINT NOT NULL DEFAULT 0,
  uptime_ms BIGINT NOT NULL DEFAULT 0,
  today_key VARCHAR(8) NOT NULL DEFAULT '',
  today_screen_ms BIGINT NOT NULL DEFAULT 0,
  today_unlocked_ms BIGINT NOT NULL DEFAULT 0,
  reported_at BIGINT NOT NULL DEFAULT 0
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS pauses (
  pause_id VARCHAR(64) PRIMARY KEY,
  device_id VARCHAR(64) NOT NULL,
  payload_b64 TEXT NOT NULL,
  signature CHAR(64) NOT NULL,
  start_at BIGINT NOT NULL,
  end_at BIGINT NOT NULL,
  created_at BIGINT NOT NULL,
  KEY idx_device_end (device_id, end_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS device_usage_history (
  device_id VARCHAR(64) NOT NULL,
  day_key VARCHAR(8) NOT NULL,
  screen_ms BIGINT NOT NULL DEFAULT 0,
  unlocked_ms BIGINT NOT NULL DEFAULT 0,
  reported_at BIGINT NOT NULL DEFAULT 0,
  PRIMARY KEY (device_id, day_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS feedback (
  feedback_id VARCHAR(64) PRIMARY KEY,
  openid VARCHAR(128) NOT NULL,
  contact VARCHAR(200) NOT NULL DEFAULT '',
  content TEXT NOT NULL,
  created_at BIGINT NOT NULL,
  KEY idx_feedback_openid (openid, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS schedules (
  device_id VARCHAR(64) PRIMARY KEY,
  windows_json TEXT NOT NULL,
  payload_b64 TEXT NOT NULL,
  signature CHAR(64) NOT NULL,
  updated_at BIGINT NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
