CREATE TABLE endpoints (
  id CHAR(36) CHARACTER SET ascii PRIMARY KEY,
  name VARCHAR(80) NOT NULL,
  url VARCHAR(1024) CHARACTER SET ascii NOT NULL,
  enabled BOOLEAN NOT NULL DEFAULT TRUE,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  INDEX endpoint_recent (created_at DESC, id)
);

CREATE TABLE events (
  id CHAR(36) CHARACTER SET ascii PRIMARY KEY,
  request_key VARBINARY(128) NOT NULL UNIQUE,
  endpoint_id CHAR(36) CHARACTER SET ascii NOT NULL,
  event_type VARCHAR(100) CHARACTER SET ascii NOT NULL,
  payload MEDIUMTEXT NOT NULL,
  status ENUM('PENDING','IN_FLIGHT','RETRY','DELIVERED','DEAD') NOT NULL DEFAULT 'PENDING',
  attempts INT NOT NULL DEFAULT 0,
  retry_count INT NOT NULL DEFAULT 0,
  next_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6),
  lease CHAR(36) CHARACTER SET ascii,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  FOREIGN KEY (endpoint_id) REFERENCES endpoints(id),
  INDEX due (next_at, id),
  INDEX recent (created_at DESC, id),
  INDEX by_status (status, created_at DESC, id)
);

CREATE TABLE outbox (
  seq BIGINT AUTO_INCREMENT PRIMARY KEY,
  topic VARCHAR(64) NOT NULL,
  event_id CHAR(36) CHARACTER SET ascii NOT NULL,
  message TEXT NOT NULL,
  available_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  claim CHAR(36) CHARACTER SET ascii,
  INDEX pending (available_at, seq)
);
