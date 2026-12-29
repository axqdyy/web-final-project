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

CREATE TABLE IF NOT EXISTS site_users (
    user_uid TEXT PRIMARY KEY,
    display_name TEXT NOT NULL,
    joined_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS bookmarks (
    user_uid TEXT NOT NULL,
    article_key TEXT NOT NULL,
    created_at TEXT NOT NULL,
    PRIMARY KEY (user_uid, article_key)
);
CREATE TABLE IF NOT EXISTS article_comments (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    article_key TEXT NOT NULL,
    user_uid TEXT NOT NULL,
    display_name TEXT NOT NULL,
    content TEXT NOT NULL,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS newsletter_subscribers (
    email TEXT PRIMARY KEY,
    created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_news_comments_article ON article_comments(article_key,id);
