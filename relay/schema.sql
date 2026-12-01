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
