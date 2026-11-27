-- 考场播音控制台 · 改进版 schema v2
PRAGMA foreign_keys = ON;

-- ① 科目集合
CREATE TABLE IF NOT EXISTS subject_collections (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    name TEXT NOT NULL UNIQUE,
    duration_min INTEGER NOT NULL DEFAULT 120,
    remark TEXT DEFAULT '',
    is_current INTEGER NOT NULL DEFAULT 1,
    created_at TEXT NOT NULL DEFAULT (datetime('now','localtime')),
    updated_at TEXT NOT NULL DEFAULT (datetime('now','localtime'))
);

-- ② 音乐素材（TTS 或导入，最终统一 WAV）
CREATE TABLE IF NOT EXISTS media_assets (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    name TEXT NOT NULL,
    source_type TEXT NOT NULL,
    tts_text TEXT,
    tts_voice TEXT,
    tts_rate TEXT,
    file_path TEXT NOT NULL,
    duration_sec REAL NOT NULL DEFAULT 0,
    tag TEXT NOT NULL DEFAULT '提示音',
    reviewed INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL DEFAULT (datetime('now','localtime'))
);

-- ③ 时间轴节点
CREATE TABLE IF NOT EXISTS timeline_nodes (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    collection_id INTEGER NOT NULL REFERENCES subject_collections(id) ON DELETE CASCADE,
    offset_sec INTEGER NOT NULL,
    title TEXT NOT NULL,
    media_id INTEGER REFERENCES media_assets(id),
    volume INTEGER NOT NULL DEFAULT 80,
    fade_sec REAL NOT NULL DEFAULT 0,
    machine_id TEXT,
    enabled INTEGER NOT NULL DEFAULT 1,
    sort_order INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL DEFAULT (datetime('now','localtime'))
);
CREATE INDEX IF NOT EXISTS idx_nodes_collection ON timeline_nodes(collection_id, offset_sec);

-- ④ 播音方案
CREATE TABLE IF NOT EXISTS schemes (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    name TEXT NOT NULL UNIQUE,
    status TEXT NOT NULL DEFAULT 'draft',
    remark TEXT DEFAULT '',
    created_at TEXT NOT NULL DEFAULT (datetime('now','localtime'))
);

CREATE TABLE IF NOT EXISTS scheme_collections (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    scheme_id INTEGER NOT NULL REFERENCES schemes(id) ON DELETE CASCADE,
    collection_id INTEGER NOT NULL REFERENCES subject_collections(id),
    UNIQUE(scheme_id, collection_id)
);

-- ⑤ 日程
CREATE TABLE IF NOT EXISTS schedules (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    collection_id INTEGER NOT NULL REFERENCES subject_collections(id),
    scheme_id INTEGER REFERENCES schemes(id),
    title TEXT NOT NULL,
    exam_date TEXT NOT NULL,
    start_time TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'pending',
    created_at TEXT NOT NULL DEFAULT (datetime('now','localtime'))
);
CREATE INDEX IF NOT EXISTS idx_schedules_date ON schedules(exam_date, start_time);

-- ⑥ 待触发行 / 触发状态（幂等核心，v2）
--   - node_id 精确指向节点，唯一键 (schedule_id, node_id)，同秒多节点不再丢失
--   - claimed_at / claimed_by 实现原子占位，双实例不会各播一遍
--   - file_path / volume / fade_sec / node_title 是建日程时的快照
CREATE TABLE IF NOT EXISTS schedule_node_state (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    schedule_id INTEGER NOT NULL REFERENCES schedules(id) ON DELETE CASCADE,
    node_id INTEGER NOT NULL REFERENCES timeline_nodes(id),
    offset_sec INTEGER NOT NULL,
    planned_at TEXT NOT NULL,
    fired_at TEXT,
    result TEXT,
    message TEXT,
    claimed_at TEXT,
    claimed_by TEXT,
    media_id INTEGER,
    file_path TEXT,
    volume INTEGER NOT NULL DEFAULT 80,
    fade_sec REAL NOT NULL DEFAULT 0,
    node_title TEXT,
    machine_id TEXT,
    UNIQUE(schedule_id, node_id)
);
CREATE INDEX IF NOT EXISTS idx_state_claim ON schedule_node_state(fired_at, claimed_at, planned_at);
CREATE INDEX IF NOT EXISTS idx_state_schedule ON schedule_node_state(schedule_id, planned_at);

-- ⑦ 运行日志（result 按触发结果口径，供 F 屏筛选）
CREATE TABLE IF NOT EXISTS operation_logs (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    happened_at TEXT NOT NULL DEFAULT (datetime('now','localtime')),
    level TEXT NOT NULL DEFAULT 'info',
    category TEXT NOT NULL,
    schedule_id INTEGER,
    result TEXT,
    summary TEXT NOT NULL,
    detail TEXT
);
CREATE INDEX IF NOT EXISTS idx_logs_time ON operation_logs(happened_at);

-- ⑧ 考场终端（agent）：注册信息 + 心跳在线状态
CREATE TABLE IF NOT EXISTS agents (
    machine_id TEXT PRIMARY KEY,
    name TEXT NOT NULL DEFAULT '',
    room TEXT DEFAULT '',
    last_seen TEXT,
    status TEXT NOT NULL DEFAULT 'offline',
    version TEXT DEFAULT ''
);

-- ⑨ agent 指令队列：主机占位后下发，agent 领取并回执
--   - state_id 唯一，防止重复下发/重复播
--   - delivered_at / done_at 记录生命周期，超时由调度兜底
CREATE TABLE IF NOT EXISTS agent_commands (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    state_id INTEGER NOT NULL UNIQUE REFERENCES schedule_node_state(id) ON DELETE CASCADE,
    machine_id TEXT NOT NULL,
    command TEXT NOT NULL,
    created_at TEXT NOT NULL DEFAULT (datetime('now','localtime')),
    delivered_at TEXT,
    done_at TEXT,
    result TEXT
);
CREATE INDEX IF NOT EXISTS idx_cmd_machine ON agent_commands(machine_id, delivered_at, done_at);

-- ⑩ 设置项（补播阈值、暂停标志、演练模式等）
CREATE TABLE IF NOT EXISTS settings (
    key TEXT PRIMARY KEY,
    value TEXT
);
