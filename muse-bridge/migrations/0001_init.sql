-- VoxMusic 与 Meta Muse 云端同步与 MCP 数据表

CREATE TABLE IF NOT EXISTS music_profile (
  id TEXT PRIMARY KEY,
  payload_json TEXT NOT NULL DEFAULT '{}',
  updated_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS recommendations (
  id TEXT PRIMARY KEY,
  title TEXT NOT NULL,
  mood TEXT NOT NULL DEFAULT '',
  note TEXT NOT NULL DEFAULT '',
  songs_json TEXT NOT NULL DEFAULT '[]',
  source TEXT NOT NULL DEFAULT 'muse',
  played_at INTEGER,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_recommendations_updated ON recommendations(updated_at DESC);

CREATE TABLE IF NOT EXISTS schedules (
  id TEXT PRIMARY KEY,
  label TEXT NOT NULL DEFAULT '',
  time TEXT NOT NULL DEFAULT '08:00',
  date TEXT NOT NULL DEFAULT '',
  repeat TEXT NOT NULL DEFAULT 'once',
  days_json TEXT NOT NULL DEFAULT '[1,2,3,4,5]',
  enabled INTEGER NOT NULL DEFAULT 1,
  source_type TEXT NOT NULL DEFAULT 'songs',
  songs_json TEXT NOT NULL DEFAULT '[]',
  recommendation_id TEXT NOT NULL DEFAULT '',
  playlist_name TEXT NOT NULL DEFAULT '',
  preferred_service TEXT NOT NULL DEFAULT '',
  sleep_minutes INTEGER,
  volume_percent INTEGER,
  shuffle INTEGER NOT NULL DEFAULT 0,
  once_at INTEGER,
  last_triggered_at INTEGER,
  updated_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_schedules_enabled ON schedules(enabled, time);

CREATE TABLE IF NOT EXISTS playback_commands (
  id TEXT PRIMARY KEY,
  action TEXT NOT NULL,
  label TEXT NOT NULL DEFAULT '',
  source_type TEXT NOT NULL DEFAULT 'songs',
  songs_json TEXT NOT NULL DEFAULT '[]',
  recommendation_id TEXT NOT NULL DEFAULT '',
  playlist_name TEXT NOT NULL DEFAULT '',
  preferred_service TEXT NOT NULL DEFAULT '',
  sleep_minutes INTEGER,
  volume_percent INTEGER,
  shuffle INTEGER NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  consumed_at INTEGER,
  status TEXT NOT NULL DEFAULT 'pending'
);
CREATE INDEX IF NOT EXISTS idx_playback_commands_status ON playback_commands(status, created_at DESC);

CREATE TABLE IF NOT EXISTS bridge_meta (
  key TEXT PRIMARY KEY,
  val TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS changes (
  seq INTEGER PRIMARY KEY AUTOINCREMENT,
  entity TEXT NOT NULL,
  item_id TEXT NOT NULL,
  op TEXT NOT NULL,
  payload TEXT,
  source TEXT NOT NULL,
  at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_changes_seq_source ON changes(seq, source);
