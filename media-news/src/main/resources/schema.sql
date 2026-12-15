CREATE TABLE IF NOT EXISTS media_events (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    event_id TEXT NOT NULL UNIQUE,
    ad_id INTEGER NOT NULL,
    campaign_id INTEGER NOT NULL,
    serve_token TEXT NOT NULL,
    slot_code TEXT NOT NULL,
    event_type TEXT NOT NULL,
    cost_cents INTEGER NOT NULL,
    platform_message TEXT,
    created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_media_events_type ON media_events(event_type,created_at);
