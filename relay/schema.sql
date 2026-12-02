CREATE TABLE IF NOT EXISTS mailbox (
  recipient TEXT NOT NULL,
  sender TEXT NOT NULL,
  id TEXT NOT NULL,
  frame TEXT NOT NULL,
  expiry INTEGER NOT NULL,
  PRIMARY KEY (recipient, sender, id)
);
CREATE INDEX IF NOT EXISTS mailbox_expiry ON mailbox(expiry);
CREATE INDEX IF NOT EXISTS mailbox_sender ON mailbox(sender);
CREATE TABLE IF NOT EXISTS used_nonce (
  device TEXT NOT NULL,
  nonce TEXT NOT NULL,
  expiry INTEGER NOT NULL,
  PRIMARY KEY (device, nonce)
);
CREATE INDEX IF NOT EXISTS nonce_expiry ON used_nonce(expiry);

CREATE TABLE IF NOT EXISTS phone_directory (
  device TEXT PRIMARY KEY,
  number_key TEXT NOT NULL UNIQUE,
  signing_key TEXT NOT NULL,
  encryption_key TEXT NOT NULL,
  display_name TEXT NOT NULL,
  discoverable INTEGER NOT NULL CHECK (discoverable IN (0, 1))
);
CREATE TABLE IF NOT EXISTS phone_challenges (
  id TEXT PRIMARY KEY,
  device TEXT NOT NULL UNIQUE,
  number_key TEXT NOT NULL,
  telegram_request TEXT NOT NULL,
  encryption_key TEXT NOT NULL,
  display_name TEXT NOT NULL,
  expires INTEGER NOT NULL,
  attempts INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS phone_challenges_expiry ON phone_challenges(expires);
CREATE TABLE IF NOT EXISTS phone_limits (
  bucket TEXT PRIMARY KEY,
  count INTEGER NOT NULL,
  expires INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS phone_limits_expiry ON phone_limits(expires);
CREATE TABLE IF NOT EXISTS phone_links (
  sender TEXT NOT NULL,
  recipient TEXT NOT NULL,
  sender_number TEXT NOT NULL,
  recipient_number TEXT NOT NULL,
  PRIMARY KEY (sender, recipient)
);
CREATE INDEX IF NOT EXISTS phone_links_recipient ON phone_links(recipient);
