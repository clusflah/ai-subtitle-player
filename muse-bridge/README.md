# VoxMusic × Meta Muse 云端桥接服务（`muse-bridge`）

VoxMusic 是本地运行的 Android 音乐播放器，不依赖官方中转服务器。如果你希望在 **Meta Muse** 对话中让 Muse 根据你的听歌品味**推荐歌曲**、**安排定时播放音乐**，并在到点或点播时**自动在后台拉起 VoxMusic 播放器**，可以把本目录一键部署到你自己的 **Cloudflare Workers + D1**（免费额度充裕，自带公网 HTTPS）。

- **隐私与安全**：`/mcp` 与 `/api/*` 均采用 `Authorization: Bearer <密钥>` 常量时间哈希比对校验；只同步歌单/听歌品味元数据，不上传 Apple Music / Spotify / YouTube Music 的登录 Cookie 或账号密钥。

## 支持在 Meta Muse 中使用的工具

| 类别 | MCP 工具 |
|---|---|
| 听歌品味与曲库 | `get_music_profile`（红心喜欢、常听歌手、最近播放、歌单、当前播放与定时总览）、`list_library`、`search_music_catalog`（公开曲库核验封面/专辑/链接） |
| Muse 推荐歌曲 | `recommend_songs`（推送推荐卡片到 VoxMusic，可选附带 `play_now` 立即拉起播放或 `schedule_time` 定时播歌）、`list_recommendations`、`delete_recommendation` |
| 定时播放音乐 | `list_music_schedules`、`save_music_schedule`（单次/每天/工作日/休息日/自定义星期；支持指定歌曲、推荐歌单、本地歌单或续播，支持睡眠定时与音量）、`delete_music_schedule` |
| 后台拉起与播控 | `trigger_playback`（`play_songs`、`play_recommendation`、`play_playlist`、`resume`、`pause`、`next`、`previous`、`stop`） |

## 3 分钟部署步骤

### 1. 安装依赖并登录 Cloudflare

```bash
cd muse-bridge
npm install
npx wrangler login
```

### 2. 创建 D1 数据库并填入 ID

```bash
npx wrangler d1 create voxmusic-muse
```

把终端输出的 `database_id` 填进 `muse-bridge/wrangler.jsonc` 里的 `d1_databases[0].database_id`，然后初始化云端表结构（即使跳过这一步，Worker 首次收到已鉴权请求也会自动幂等建表）：

```bash
npm run db:migrate:remote
```

### 3. 设置访问密钥并部署

打开手机上的 **VoxMusic → 设置 → Muse 接入**，点 **“随机生成密钥”** 并复制密钥，在终端运行：

```bash
npx wrangler secret put BRIDGE_TOKEN
# 按提示粘贴刚才复制的密钥并回车

npm run deploy
```

部署完成后，终端会输出你的 Worker 地址（形如 `https://voxmusic-muse-bridge.<你的子域>.workers.dev`）。

### 4. 在 VoxMusic 与 Meta Muse 中绑定

1. **手机 VoxMusic 侧**：在 **设置 → Muse 接入** 填入刚才的 Worker 服务地址和密钥，点 **“保存并测试连接”** → **“立即双向同步”**，把当前听歌品味、喜欢歌单与最近播放同步到 D1。开启“自动双向同步”后：
   - App 前台或播放中会轻量轮询同步，Muse 推送的推荐与立即播放指令会快速生效；
   - 后台每 15 分钟自动同步拉取 Muse 新建的定时播歌任务并排入系统精确闹钟（`AlarmManager.setAlarmClock`），到点即使锁屏或 App 未打开也能自动在后台拉起播放器放歌。
2. **Meta Muse 绑定**：在 VoxMusic 的 **设置 → Muse 接入** 点 **“复制 Muse 连接指令”**，粘贴发送给 Meta Muse。当 Muse 弹出安全凭据输入框（Secure Credentials）时粘贴同一把密钥，即可把 VoxMusic 保存为可复用的远程 MCP 技能。
3. **每日定时荐歌 / 定时放歌**：继续点 **“复制 Muse 定时荐歌任务指令”** 发给 Meta Muse，或直接在对话里说“根据我最近的歌单推荐 5 首适合晚上放松的歌，今晚 22:30 准时放，30 分钟后自动停”。
