CREATE TABLE IF NOT EXISTS members (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    external_ref TEXT NOT NULL UNIQUE,
    member_type TEXT NOT NULL CHECK (member_type IN ('ECOMMERCE', 'MEDIA')),
    name TEXT NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('PENDING', 'APPROVED', 'DISABLED')),
    contact TEXT,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS platform_users (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    username TEXT NOT NULL UNIQUE,
    password_hash TEXT NOT NULL,
    display_name TEXT NOT NULL,
    role TEXT NOT NULL CHECK (role IN ('ADMIN', 'ADVERTISER', 'PUBLISHER')),
    member_id INTEGER,
    FOREIGN KEY (member_id) REFERENCES members(id)
);

CREATE TABLE IF NOT EXISTS consumer_accounts (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    user_uid TEXT NOT NULL UNIQUE,
    phone TEXT NOT NULL UNIQUE,
    password_hash TEXT NOT NULL,
    display_name TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'DISABLED')),
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS ad_slots (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    media_ref TEXT NOT NULL,
    slot_code TEXT NOT NULL UNIQUE,
    slot_name TEXT NOT NULL,
    format TEXT NOT NULL,
    enabled INTEGER NOT NULL DEFAULT 1,
    base_cpm_cents INTEGER NOT NULL DEFAULT 0,
    FOREIGN KEY (media_ref) REFERENCES members(external_ref)
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_one_slot_per_media ON ad_slots(media_ref);

CREATE TABLE IF NOT EXISTS browse_events (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    event_id TEXT NOT NULL UNIQUE,
    user_uid TEXT NOT NULL,
    product_ref TEXT NOT NULL,
    product_name TEXT NOT NULL,
    category TEXT NOT NULL,
    tags TEXT NOT NULL,
    occurred_at TEXT NOT NULL,
    received_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS interest_scores (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    user_uid TEXT NOT NULL,
    tag TEXT NOT NULL,
    score REAL NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE (user_uid, tag)
);

CREATE TABLE IF NOT EXISTS ads (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    source_system TEXT NOT NULL DEFAULT 'ECOMMERCE',
    source_ad_id TEXT NOT NULL UNIQUE,
    merchant_ref TEXT NOT NULL,
    merchant_name TEXT NOT NULL,
    product_ref TEXT NOT NULL,
    product_name TEXT NOT NULL,
    category TEXT NOT NULL,
    tags TEXT NOT NULL,
    title TEXT NOT NULL,
    description TEXT NOT NULL,
    creative_type TEXT NOT NULL,
    creative_value TEXT NOT NULL,
    landing_url TEXT NOT NULL,
    requested_budget_cents INTEGER NOT NULL,
    review_status TEXT NOT NULL CHECK (review_status IN ('PENDING', 'APPROVED', 'REJECTED', 'PAUSED')),
    review_note TEXT,
    submitted_at TEXT NOT NULL,
    reviewed_at TEXT
);

CREATE TABLE IF NOT EXISTS campaigns (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    ad_id INTEGER NOT NULL UNIQUE,
    advertiser_member_ref TEXT NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('DRAFT', 'RUNNING', 'PAUSED', 'ENDED')),
    billing_type TEXT NOT NULL CHECK (billing_type IN ('CPM', 'CPC')),
    bid_cents INTEGER NOT NULL,
    total_budget_cents INTEGER NOT NULL,
    daily_budget_cents INTEGER NOT NULL,
    start_at TEXT,
    end_at TEXT,
    media_codes TEXT NOT NULL,
    target_tags TEXT,
    category TEXT,
    spent_cents INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    FOREIGN KEY (ad_id) REFERENCES ads(id),
    FOREIGN KEY (advertiser_member_ref) REFERENCES members(external_ref)
);

CREATE TABLE IF NOT EXISTS ad_serves (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    serve_token TEXT NOT NULL UNIQUE,
    campaign_id INTEGER NOT NULL,
    ad_id INTEGER NOT NULL,
    media_ref TEXT NOT NULL,
    slot_code TEXT NOT NULL,
    user_uid TEXT NOT NULL,
    served_at TEXT NOT NULL,
    FOREIGN KEY (campaign_id) REFERENCES campaigns(id),
    FOREIGN KEY (ad_id) REFERENCES ads(id)
);

CREATE TABLE IF NOT EXISTS ad_events (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    event_id TEXT NOT NULL UNIQUE,
    serve_token TEXT NOT NULL,
    campaign_id INTEGER NOT NULL,
    ad_id INTEGER NOT NULL,
    media_ref TEXT NOT NULL,
    slot_code TEXT NOT NULL,
    user_uid TEXT NOT NULL,
    event_type TEXT NOT NULL CHECK (event_type IN ('IMPRESSION', 'CLICK')),
    cost_cents INTEGER NOT NULL,
    occurred_at TEXT NOT NULL,
    received_at TEXT NOT NULL,
    FOREIGN KEY (serve_token) REFERENCES ad_serves(serve_token),
    FOREIGN KEY (campaign_id) REFERENCES campaigns(id)
);

CREATE INDEX IF NOT EXISTS idx_interests_user ON interest_scores(user_uid);
CREATE INDEX IF NOT EXISTS idx_browse_user ON browse_events(user_uid);
CREATE INDEX IF NOT EXISTS idx_serves_user ON ad_serves(user_uid);
CREATE INDEX IF NOT EXISTS idx_events_user ON ad_events(user_uid);
CREATE INDEX IF NOT EXISTS idx_campaign_status ON campaigns(status);
CREATE INDEX IF NOT EXISTS idx_event_campaign ON ad_events(campaign_id, event_type);
