# 凭证与暴露面清单 (Security Surface)

## OpenCode 会话路由请求头

模型地址主机为 `opencode.ai`，或模型自定义请求头显式包含 `x-opencode-session` 时，推理请求按持久会话标识派生稳定 UUID，并覆盖该请求头的静态值。同一会话的普通请求、流式请求、协议续传、重试、标题与摘要沿用会话归属；独立连接探针和未绑定会话的一次性调用各自生成 UUID。该路由标识发送给所配置的模型服务，用于会话路由和缓存关联。

OpenCode 请求在缺少自定义 User-Agent 时发送 `TaiXu`。派生值只在请求构造时生成，模型档案继续保存用户原有请求头文本。实现集中于 `core/network/OpenCodeSessionHeaders.kt` 与 `harness/OpenCodeSessionHeaders.kt`。

## Bot 级 MCP 工具授权

成员详情的能力库支持按服务 ID 配置精确工具名。服务条目缺省时允许该服务全部工具，空工具列表禁用全部工具；服务白名单与工具列表取交集，工具名区分大小写。私聊、群聊和独立委派任务通过持久会话归属读取同一个 Bot 配置。

工具挂载、inspect 清单及 list 缓存计数按当前范围过滤。普通能力调用、编码/历史工具名与脚本内调用在解析出真实服务 ID 和工具名后，于 MCP 传输前再次检查当前配置；审批恢复也经过该检查。一次检查使用同一 Bot 快照，撤销约束后续准入，已进入传输的调用继续按既有取消与结果核验规则收尾。

配置复用 `persona_bots.capabilityServerNames` 列，旧数组格式继续读取，带工具限制时写入版本化对象；损坏和未知版本按无可用服务处理。该配置只约束 MCP 工具入口，宿主、原生插件及 Shell 继续使用各自权限规则。连接凭证仍由原仓储持有，工具授权配置仅保存服务 ID 和工具名。

成员详情可设置 MCP 授权的绝对截止时间，截止时刻起拒绝后续准入。新独立委派在任务、会话与初始请求的创建事务中一并保存 `capabilityGrantJson`，绑定原任务、群、执行成员、派单成员和父任务；权限上限取执行成员、派单成员与来源会话有效范围的交集，期限取最早截止时间。重启读取同一快照，幂等重复派单沿用原记录，续办沿用原上限与期限。

每次 MCP 调用同时核验快照和当前成员配置，并逐层核验原父链，最多八层。祖先失效、归属不符、循环、授权损坏或任务非活跃状态均拒绝。成员后续扩大权限仍受原快照限制，收窄权限约束后续准入；授权的继承只适用于受控 MCP 入口。冷启动的历史工具调用先过滤服务候选，脚本在工具发现前检查范围，随后保留传输前复核。任务通过既有受控续办重新进入活跃状态后，可在原期限与上限内继续。

数据库 87→88 仅为任务增加可空授权列。历史空值任务继续读取当前成员策略；已有任务、请求与运行状态在迁移中保留。工作面板展开任务可查看创建时范围和截止时间，当前有效权限还受最新配置及原父链约束。

## 群收件 claim nonce

`group_deliveries.claimNonce` 在原子领取时生成。准备会话、原生受理与持有者终态结算必须匹配该值；错配或缺少租约的迟到回执不改变状态。群停止/移出成员仍用管理取消覆盖未结束收件；冷启动恢复对中断的 `submitting`/`admitted` 直接标为待核对，不要求原 nonce。该字段为后续外部执行器回执归属预留，不改变现有“不确定结果不重放”语义。数据库 88→89 仅增加可空列。

## 外部 Agent 运行时令牌

非主控成员可签发 `tx_rt_…` 运行时令牌；明文只返回一次，Room 仅存 SHA-256、备注、期限与撤销时间。有效令牌要求成员处于 `EXTERNAL` 模式；本地分发泵跳过该类成员的 pending 收件。授权后可领取本成员收件、用 claim nonce 回执（同 nonce 已结算幂等成功），以及向所在群发 Bot 消息。不授予 MCP/宿主/其它成员权限。撤销令牌或 `restoreLocalRuntime` 后旧明文立即失效。

局域网暴露面为独立 `ExternalAgentRuntimeServer`（默认 `0.0.0.0:8901`，路径 `/runtime/v1/*`）：只接受 `Authorization: Bearer tx_rt_…`，**不接受** Web 协作台 PIN，也不复用 WebChat 会话 Cookie。成员详情可启停该服务；关闭后端口释放，已签发令牌仍存库但无法经 HTTP 使用，直到再次启动。`/health` 与 `/meta` 免鉴权（仅服务名 / 路由目录，不含令牌与队列）；`/me` 返回 pending 计数、租约 TTL 与群摘要；`/events/pending` 仅预览不领取。过期令牌不能通过 `authorize`；可用 `revokeExpiredTokens` 批量清理。`claim` 支持最长 30s 的 `waitMs` 长轮询；同群连续未领取收件最多合并 8 条进一轮，可用批量 `ack` 一次结算，也可用 `release` 把 `submitting` 租约放回 pending。EXTERNAL `submitting` 默认 15 分钟无 `heartbeat` 会回收回 pending；冷启动时未结算 `submitting` 仍会重新入队，不标 UNKNOWN。切回 LOCAL 会先回收该成员未结算租约，避免本地泵永久跳过。数据库 89→90 增加 `runtimeMode` 与令牌表；90→91 增加 `claimedAt`。协议细节见 [`EXTERNAL_AGENT_RUNTIME.md`](EXTERNAL_AGENT_RUNTIME.md)。

## 2026-10-30：产物外发、二进制边界与请求体积

交付卡片、工作区编辑器与 WebChat 下载现在共用同一套外发路径，暴露面变化如下：

- `FileProvider` 新增 `linux_runtime`（`filesDir/linux-runtime`，覆盖 workspace / attachments / distros）映射；provider 仍为 `exported=false`，权限按单次 Intent 的 `FLAG_GRANT_READ_URI_PERMISSION` 发放，拿到 URI 的应用只能读该次授权文件，不获得真实路径或目录枚举。
- 交付产物的“打开/分享/另存”在动作前流式计算 SHA-256 并与记录值比对；不一致或文件不存在会明确提示，不静默当作记录版本。哈希只说明字节一致，不证明来源或安全性；装 APK 仍受既有安装审批约束。
- 编辑器与预览在把文件当文本处理前嗅探文件头（魔数 / NUL / 控制字符占比）；二进制不再按 UTF-8 解码后回写，避免乱码覆盖与 `text/plain` 导出损坏。启发式判定不是内容审计，无法阻止用户主动用其他应用打开可疑文件。
- WebChat `GET /workspaces/download` 改为流式响应（定长缓冲），不再把整个文件读入内存；接口本身仍以宿主凭据为前提、路径限定在工作区根内。
- 请求体图片预算：`ApiMessageProjector` 对用户图片 data URL 实行每请求 8MB 总额（最新优先）；被挤掉的旧图在正文里以一行说明代替，原图仍保留在会话记录和 UI，只是不再重复上行。这降低上游 413 与费用，但意味着模型对旧图的事实依据会衰减。

历史条目：

## 2026-10-30：工作区检索与 Lazygit 插件

`local-rag` 是外部 PROCESS/MCP 包：MCP 输入只允许 `/workspace` 内显式选择的项目相对目录，
拒绝路径穿越与符号链接，遵循 Git 忽略规则；只写插件数据目录，不修改源项目。
索引含原文片段，保存在 `/opt/taixu/data/local-rag`，普通卸载默认保留。
搜索核对文件 SHA-256，变化命中隐藏旧片段；不是恶意并发下的原子快照。
检索结果是低权威资料，不授予指令权限；离线索引不阻止调用方把结果交给在线模型。
这不增加 PRoot 同 UID 隔离，也不保证忽略规则能识别任意秘密。

`lazygit` 复用原生 PTY 和当前 Git 权限，能执行用户选择的 Git 写入与远端操作。
默认沿用终端认证环境；显式 `--github` 设置仅作用于当前进程树的 Git/SSH 配置路径，
不复制 Token、不改全局 Git 配置，使用 GitHub 插件既有凭据链路和严格 SSH 主机校验。
Lazygit 仍可执行 Git hooks/用户自定义命令，不能把包能力声明理解成执行隔离。

`yazi` 复用原生 PTY，可浏览、重命名、删除与打开工作区文件；能力声明不是强隔离。
默认配置关闭镜像预览以降低无 Kitty 协议下的终端污染风险；文本预览仍可读文件内容。
配置落在 `/opt/taixu/data/yazi`，普通卸载默认保留。完整限制与真机验收范围见
[工作区插件](WORKSPACE_PLUGINS.md)。

## 2026-10-29：远程插件库

本地包更新判断使用插件包版本，不使用验证命令的程序版本输出。旧 v1 记录只按安装收据已绑定的包版本及同身份本地清单校正；在安装互斥锁内先复制原收据再更新数据库，保留旧键及原能力、资源声明，不授予新能力、不执行脚本、不把已选择的候选包推定为已安装。

2026-10-30：目录与工具清单验签使用 Bouncy Castle lightweight Ed25519 API，校验 RFC 8410 SPKI 格式，避开 AndroidKeyStore/JCA Provider 的公钥导入兼容问题；不生成密钥、不注册或替换全局 Provider，固定公钥、验签失败拒绝与 revision 防回退边界不变。

官方 GitHub / Gitee 远程目录使用 APK 内 `registry/library-public-key.txt` 固定的同一 Ed25519 公钥验证，在线公钥文件不参与信任决策；按渠道记录最高 revision 并拒绝同渠道回退。渠道选择由 DataStore 领域分面持久化，操作期间不可切换，不静默跨源回退。Gitee 仅发布小插件，发布机令牌通过环境与 API 请求头传递，不进入 Git、App 或目录；上传后公开下载校验不携带令牌。签名仅证明发布源，不授予运行权限。分片和完整包均核对 SHA-256/大小，v1 的 legacy 身份或 v2 包内身份与目录一致后才进入既有 PROCESS / WEB 原生确认流程。缓存可被系统回收；签名私钥保存在发布机仓库外，不进入 APK。插件脚本与 PRoot 同 UID 的原有风险不变。详见 [远程插件库](REMOTE_PLUGIN_LIBRARY.md)。

## 2026-10-27：插件服务写入增补

外部服务页面可声明 `SERVICE_WRITE/service`，由 `PluginCapabilityInput.SERVICE_WRITE` 强制逐次确认；未声明和非服务来源拒绝。文本固定为相对路径、换行与有界 JSON 正文，原生将 POST 发送到当前租约已解析的 loopback 服务，不接受页面指定端口、主机、请求头或 Shell。POST 不重定向、不自动重试，可协作取消；审批只显示路径，不显示可能含 Token 的正文。服务已接受的任务和远端副作用无法通过撤销回滚。

GitHub 外部插件 1.0.1 使用官方 gh，Token 明文 0600、数据目录 0700，私钥为不覆盖生成的无口令 Ed25519，页面只返回公钥；普通卸载默认保留数据。服务只绑定 `127.0.0.1:18765`，由工具中心生成独立进程密钥，通过 stdin 下发；不使用旧版公开 nonce。所有资源/读取/写入需 HMAC-SHA256，覆盖时间、随机 ID、方法、路径和正文摘要，拒绝过期与重放；响应也签名并由宿主验证。密钥不进入页面、环境、URL、HTTP 响应或日志，普通本地 HTTP 客户端不能仅靠端口和自定义头绕过确认；同 UID 恶意代码仍不隔离。写入只开放给工具中心托管、声明 `LOCAL_WEB/authenticated-v1` 的进程服务，配置页关闭不停止它。

后端只允许固定 Git/GitHub 动作，不执行 Shell 字符串，不把 Token 放入 URL、命令参数、响应或日志；Token 通过 gh 标准 `GH_TOKEN` 环境变量传递给子进程，仍受同 UID 暴露面约束。Git 使用插件专用 `GIT_CONFIG_GLOBAL`；SSH 主机公钥来自 GitHub HTTPS API。任务仅持久化最近 ID、状态和脱敏结果，不保存凭据/表单；服务重启把中断任务标为结果待核对，不自动重复远端操作。源码与使用边界见 [GitHub 插件](../assets/plugins/github/README.md)。

> 本文逐条说明权限边界、凭证归属与暴露面，核验当前实现并标注代码出处；代码演进后请随改动更新。
>
> **一句话定性：PRoot 沙箱是 ptrace 系统调用虚拟化的兼容层，不是防恶意代码的安全边界。** guest 内进程实际以 App uid 运行；真正的安全边界是 Android 权限模型 + `ApprovalPolicyEngine` 审批门控 + 用户显式授权。对外文案应避免「安全沙箱」这类表述（另见 [`ADR_SANDBOX_BACKEND.md`](ADR_SANDBOX_BACKEND.md) 的选型依据）。

默认 Harness 工具权限为 `FULL_ACCESS`（完全访问），用户任务内的工具调用不额外审批；新会话、Web 入口、便携导入及 61 → 62 升级后的既有会话均采用此默认。审批策略仍支持用户显式选择的其他模式；完全访问不改变 Android 系统权限、凭据有效性、执行目标绑定或用户明确的任务范围。`ask_user` 是偏好澄清，最多等待 60 秒后采用推荐答案续办，自动默认值不记为用户确认。

## 1. 权限域总览

首次引导在沙箱初始化后展示五项可选系统权限：通知、悬浮窗、共享存储文件管理、自启动与电池优化。只有点击对应按钮才请求或跳转，拒绝和跳过不阻塞模型接入与主界面；MainActivity 不再自动请求通知权限，已有通知授权时仍按原有规则启动运行时保活服务。自启动状态不作自动授权判断，电池优化豁免不代表厂商后台策略已全部解除。文件管理权限沿用 Android 的共享存储边界，不授予其他应用私有目录的访问权。

| 权限域 | 实际身份 | 进入方式 | 能做什么 |
| --- | --- | --- | --- |
| App 进程 | Android app uid | — | 持有全部数据：密钥仓储（AndroidKeyStore 加密）、Room、设置、工作区 |
| PRoot guest | 名义 root，实际 App uid | ptrace 虚拟化（`--change-id=0:0`） | rootfs 内一切 + 第 3 节挂载清单；网络命名空间与 App 共享 |
| Shizuku | shell uid | `PrivilegeManager.executeShellCommand`（SHIZUKU 模式） | 宿主 shell 级命令 |
| Root | root uid | 同上（ROOT 模式，`su -c`） | 宿主任意命令 |
| 内置无线 ADB | shell uid（localhost adb） | `EmbeddedAdbManager`（HostBridge `/api/shell` 兜底） | 设备侧 shell、logcat、APK 安装 |

出处：`runtime/privilege/PrivilegeManager.kt` —— 模式判定与 `executeShellCommand`；PRoot 模式下宿主 shell 执行直接拒绝。

## 2. 密钥流：从存储到进程

### 2.1 Provider 密钥

- 存储于 `core/security/SecretManager.kt`（AndroidKeyStore 密钥加密持久化），读取后仅存在于内存数据结构，随请求头发出（`ProviderTransport`）。
- **不进入进程环境变量**：`RuntimePathManager.hostProcessEnvironment()` 只构造 `PROOT_L2S_DIR` / `PROOT_LOADER(_32)` / `TMPDIR` / `PROOT_TMP_DIR` / `LD_LIBRARY_PATH` 等路径变量（`RuntimePathManager.kt:229-244`）。
- 宿主侧子进程一律先 `environment().clear()` 再放白名单（`ProcessShellExecutor.kt:32`、`ProcessLinuxSession.startProcess`、`ProotInstaller.kt:68`）→ App 进程环境不扩散到 PRoot 与宿主辅助进程。
- JNI PTY 主描述符设置 `FD_CLOEXEC`，避免 exec 后继承主端；仅主端使用非阻塞读写，slave 保留普通终端行为（`app/src/main/cpp/pty_native.c`）。信号发送与 `waitpid(WNOHANG)` 回收由 `NativePtyChild` 串行执行，回收后不再对同一 PID 发信号。前台命令和 PTY 的终止失败保留资源，禁止把未确认退出当成可清理存储的完成状态。
- 已知例外（记录在案，风险低）：`PrivilegeManager` Root 通道 `ProcessBuilder("su", "-c", …)` 与 `ShizukuHostUserService` 的 `ProcessBuilder` 未清空环境，继承 App / Shizuku 服务进程的标准 Android 环境变量。用户密钥不在进程环境里，故不构成密钥泄漏面；**若未来向 App env 注入敏感变量，必须先给这两处补 clear**。

本地重型前台命令的资源名额仅限制已识别工作负载的并发，不改变命令、环境变量、审批或宿主权限。ProcessShellExecutor 对收尾失败的资源保留 `hasUnsettled` 状态；后续重型命令在进程分配前拒绝执行，成功清理后恢复，不把超时或取消本身当作进程已退出的证据。

### 2.1.1 MCP HTTP 请求头

- 自定义 MCP 的 `headers` 支持 JSON 导入与表单编辑，完整对象经 `SecretManager` 加密存入 Room `headersCiphertext`；73 → 74 升级为空对象语义，既有配置不变。解密失败明确拒绝恢复配置，不静默降级匿名连接。
- 请求头只用于对应服务的 Streamable HTTP 请求及 legacy SSE GET/同源消息 POST；禁用 HTTP 重定向，legacy 消息端点强制同源。请求头变化会重建会话；OAuth 与自定义 `Authorization` 不能并用。协议控制头、重复名称及换行被拒绝，校验错误不回显输入值。
- 通用配置序列化和 JSON 导出不含 `headers`，便携迁移后需要重新填写；编辑器默认遮蔽请求头值，用户可以主动显示。传输不把请求头加入日志或模型上下文；这不隔离同 App uid 的内存访问。

### 2.2 进入沙箱的环境变量

- 固定基座（`EnvironmentResolver.baseEnvironment`）：`HOME` / `LANG` / `TMPDIR` / `PATH` / `TAIXU_BRIDGE_URL` / `TAIXU_BRIDGE_PORT` / `ANDROID_BIN_PATH` / `ANDROID_LIB_PATH` / `TERM` 等，无敏感项。
- 叠加通道：distro manifest 与 per-command / provider env（含 MCP STDIO 服务器配置的 env）→ `ProotCommandBuilder.shellCommand` 逐个 `export`（键名经 `ENVIRONMENT_KEY` 正则校验 + 单引号转义，`ProotCommandBuilder.kt:169-181`）。
- 含义：**用户在 MCP / 环境配置里写的变量（可能是第三方 API Key）会明文进入沙箱进程环境**。输出侧由 2.3 脱敏兜底；输入侧是用户配置责任，配置页宜有风险提示。

### 2.3 输出脱敏（`core/security/SecretRedactor.kt`）

- 识别范围：labelled secrets（password / secret / api_key / token / authorization / cookie…）、`Bearer xxx`、`sk-` / `AIza` / `xox` 品牌前缀、JSON 与脚本赋值中的密钥值、大陆手机号。
- privacyMode 下叠加「已知密钥值遮蔽」：以 `LinuxEnvironmentManager` 中用户配置的环境变量值作为已知 secret 列表（`ToolExecutor.kt:96-104`）。
- 已绑定的工具调用及子任务报告通过当前环境的 `outputSecrets` 获取已知值；本地后端固定发行版并在读取锁内复制快照，远端不会刷新手机当前发行版。子任务报告在保存到当前环境前完成同样的脱敏；刷新失败不会使用另一发行版的旧缓存。
- 应用点：ToolExecutor 工具结果后处理（4 处调用）、`RequestDiagnosticsStore` 请求预览、浏览器 `SecretRedactingInterceptor`。
- `history_search` 的预览和 `history_read` 的分页在切片前，使用工具管道提供的当前环境脱敏函数处理整条消息文本，避免页边界拆开已知密钥后漏匹配；结果仍走通用输出脱敏。分页偏移针对脱敏后的关联文本，不包含媒体或 Responses 不透明载荷；脱敏配置或分支变化后需要重新定位。历史页有字符上限，保留长单行而不再折叠内容，不改变历史原文、审批或重放策略。
- 本地 `base` 长输出在排水期间暂存原始字节于 Android 私有 `cacheDir/command-output`，不加入 PRoot 挂载、不进入系统备份；文件按流限制大小并在工具收尾删除，崩溃残留在下一次长输出捕获时回收。只有走完既有输出脱敏后才能进入 `.taixu-outputs`；捕获上限或排水不完整时明确标注，不能把有损捕获宣称为完整输出。此暂存仍属于 App uid 的数据，并不构成对同 uid 恶意代码的隔离边界。
- `base` / `process` / `build_script` 的模型侧文本剥离 ANSI 控制并折叠回车刷新；归一化后再次经过当前环境输出脱敏，再做有界首尾采样，避免控制序列移除后重新拼出已知密钥。呈现改变时沿既有 `.taixu-outputs` 保存归一化后二次脱敏的未采样文本，SHA-256 和字节数对应实际归档内容；原捕获若不完整，归档仍保留不完整标志；无产物能力或保存失败明确引导重新检索，不回退手机同名文件。此归一化不是完整终端模拟器，不改变真实 PTY 渲染；原日志脱敏仍有本节列出的启发式局限。
- 任务交付记录只保留已提交消息的引用和受信任后端生成的文件版本观察，不复制用户目标、工具参数、日志正文或助手结论。模型自述、命令成功和文件指纹均不升级为目标行为验证；记录明确未验证项，不授予审批权限、不触发重放。输出日志指纹按已脱敏的实际保存内容计算；APK/下载文件/图片指纹按实际二进制字节计算，不修改原文件、不复制二进制到历史记录。相对路径沿既有输出脱敏链检查，若会改变则舍弃引用并记录缺口；格式无效的元数据不原样保留。二进制指纹本身不是匿名化保证，已知内容可通过指纹关联。
- `ToolFileArtifacts` 只接受受信任 `base`、`download`、`read` 生产者；MCP 与其他工具不能直接声明此字段。构建观察有固定目录、条目、字节和时间上限，不依赖 stdout 路径。当前环境缺少文件指纹或严格枚举能力时标记不完整，不读取手机的同名文件作为替代。读取前后属性核验仅检测常见并发修改，不是恶意并发下的原子快照；本地同 uid 和远端实际账号权限不因指纹读取而获得新的隔离边界。版本引用不保证当前文件仍存在或匹配，APK 类型按后缀分类；构建变化信号携带指纹但不会自动绕过安装审批或保证安装内容匹配该版本。
- 运行内失败记忆只保存当前 operation 的参数指纹、经过清洗的工具名、结果类型和来源 ID，不复制参数、输出或模型编写的经验。动作建议来自固定实现，以低权威合成 user 背景资料投影，明确并非用户消息，不修改 system 权限或触发重放；来源 ID、指纹、容量与失效时间都校验。父子 Lane、新任务和其他会话不共用该记忆；普通同参成功不解除此前未知副作用的核验要求。原生“会话工作记忆”可查看及删除当前主 Lane 的提醒；删除与结算共用锁，校验 operation 归属及已查看的指纹/来源结果，只更新记忆字段，不删除来源日志、不改审批及恢复状态、不触发调用重放。
- **局限（务必知道）**：正则启发式，不是密码学保证；无标签的随机串（如 HostBridge key 本身是 UUID hex）不在模式内；Base64 等编码变形与非赋值形态不保证命中。高危场景需叠加人工检查。
- 请求诊断仅将脱敏后的有界预览和字段指纹交给 `RequestDiagnosticsRepository`，用 `SecretManager` 的 AndroidKeyStore AES/GCM 加密后原子写入 `noBackupFilesDir/request-diagnostics/requests.enc`。不保存请求头、原始请求体或媒体载荷；加密失败不回退明文。普通对话和文件内容仍可能保留，脱敏不等于匿名化。会话删除等待加密存档清理完成；存档排除系统备份，并受大小及格式校验约束。
- 请求诊断的 `context_governance (local)` 为本地组装元数据，不外发模型；只记录预算/阶段估算、来源预算分配、固定动作/保护原因、有界来源 ID 及序列化请求字节数与消息估算差，不复制正文、参数、文件路径或内容指纹。每次变更明细和保护明细各最多 32 条，超额分别计数；ID 限定 1–64 位 ASCII 字母、数字、下划线或连字符，其余不保留。报告与真实请求字段一起过已知凭据替换和整次预览脱敏，沿既有加密/删除/容量边界持久化，不授予审批权限或启动重放。

### 2.4 远程 SSH 凭证与主机身份

- 远程配置由 `RemoteServerRepository` 持有，整个快照经 `SecretManager` 加密后原子写入 `noBackupFilesDir/remote-servers.enc`；不进入备份、模型上下文或进程环境。密码、PEM/OpenSSH 私钥与私钥口令只在认证和内存脱敏列表中使用，私钥文件导入限定为用户选择的 SAF URI，最大 64 KiB，不保留 URI 授权。
- 会话的执行目标和无凭证的连接身份持久化到 Room；创建时固定，重启、回退分支及子任务复用。新增 SSH 功能前的 `unbound` 历史首次执行时固定本地发行版，不采用远程默认选择；便携导入单独标记 `restore-required`，拒绝推测主机。重新连接校验仓库中的档案与记录一致，变化时拒绝执行。无法解密的连接存档显式不可用，不默认选择本地；用户明确切回本地后保留原损坏加密文件，再恢复配置写入。
- 首次连接的 host-key 回调在认证前拒绝连接，UI 显示 SHA-256 主机指纹；用户核对并确认后再次连接。后续严格匹配保存的指纹，变化即拒绝，不自动接受，也不启用旧版 RSA/SHA-1 算法。
- Harness 会话与子任务分别持有 SSH 连接。文件操作经 SFTP 将逻辑 `/workspace` 路径映射到远程工作区，校验真实路径与新文件父目录，拒绝 `..` 和越界符号链接；命令仍拥有 SSH 用户的真实权限，不受文件工作区限制。远程用户或同机其它进程可并发改动文件，SFTP 真实路径检查不能提供对恶意远端的安全隔离。
- 远程工具沿用 PLAN/审批/输出脱敏规则；缺失的下载、产物、构建绑定能力明确失败。`host` / Android / 浏览器能力仍作用于手机，远程提示词明确区分。停止发送 TERM，必要时 KILL；服务器未确认退出时保留连接并报告失败，可重试。SSH 不保证回收命令自行脱离会话创建的后代进程。
- 设置页用户环境变量与 `LinuxEnvironmentManager.variables` 同源（值在 `values`），注入该用户选择的 SSH 执行、交互会话和后台进程。优先使用 SSH `setEnv`；远端拒绝或变量未生效时，改为在命令前加单引号 `export`，不 source 远端 `/etc/profile`。命令自带环境覆盖同名用户变量。`TAIXU_BRIDGE_TOKEN`、`TAIXU_BRIDGE_ACTIONS` 及其他 `TAIXU_BRIDGE_*` 绝不发往 SSH，宿主桥接凭据仍只留在手机信任域。用户变量可能含第三方密钥，远端进程环境以及回退路径上的命令参数能读到它们；这不把宿主桥接凭据扩大到远程主机。

## 3. PRoot 挂载清单（沙箱可见的宿主路径）

`read(path, query, max_results)` 的本地字面检索复用工作区路径解析，不运行 Shell、解释正则或跟随扫描中的符号链接。单文件 1 MiB、总读取 8 MiB、最多 5000 个条目、深度 16、最多 100 个命中与约 5 秒协作式预算；跳过项、达到限额均标注结果不完整。排除 `.git/.gradle/node_modules/build/.taixu-outputs` 子目录，不解析 gitignore。时间预算不能抢占阻塞中的文件系统调用，canonical/NOFOLLOW 检查也不是对同 uid 恶意并发替换的原子安全隔离。扫描开始时由 ToolExecutor 捕获当前环境的脱敏策略，通过受信任回调对完整命中行脱敏后再裁剪片段，最终输出仍沿统一脱敏链；不可读条目标记缺口后继续扫描，只有资源预算耗尽才停止。远程 `ExecutionFiles.search` 默认明确不支持。

设备性能实验见 [RUNTIME_BENCHMARKS.md](RUNTIME_BENCHMARKS.md)：`tools/runtime-benchmark.py` 仅经 debug APK 的 `run-as` 使用 App uid，在独立临时目录比较只读 inventory、临时 I/O 与 tracer 开关。实验不访问用户工作区、不复用 HostBridge 密钥、不改变生产挂载或持久化 seccomp 选择。`cacheDir` 可能被 Android 回收，不能直接承载需要持久化的依赖或凭证。

默认绑定（`ProotCommandBuilder.build/buildInteractive` + `ProotMountLayout.hostSystemPaths`）：

| 宿主路径 | guest 视角 | 说明 |
| --- | --- | --- |
| rootfs 目录 | `/`（`-r`） | App 私有目录内 |
| `/dev` `/proc` `/sys` | 同名 | 宿主系统视图；`/proc` 内容以 App 权限可见范围为准 |
| `/system` `/system_ext` `/vendor` `/product` `/odm` `/apex` `/data/app` `/data/dalvik-cache` 等 | 同名 | 面向 Android 二进制执行的系统路径（存在且可读才绑定） |
| tmp 目录 | `/tmp` | App 私有 |
| workspace 目录 | `/workspace` | Agent 工作区 |
| home 目录 | `/root` | guest HOME |
| opt 目录（含 `bin/taixu-host`、`bin/taixu-android-exec`） | `/opt/taixu` | 桥接脚本；**不含任何密钥文件**，凭据由宿主经环境注入 |
| 会话附件目录 `attachments/sessions/<sid>` | `/attachments` | 按发起会话绑定；其它会话的文件在 guest 内不可见 |
| 全局技能目录 `attachments/skills` | `/attachments/skills` | 覆盖在会话附件之上，不随会话隔离 |
| link2symlink 后备存储 | 同名绝对路径 | `rootfs/.l2s` 硬链接代理 |
| 用户配置存储挂载 | `/sdcard/*` 等自定义 guest 路径 | `StorageMountBinding.validationError` 校验 + `require` 硬门槛，DB 被篡改也不放行越界绑定（`ProotCommandBuilder.kt:236-255`） |

要点：

- **附件隔离的边界**：`/attachments` 只挂发起会话的私有目录，`/workspace`、`/root` 仍是跨会话共享——这条隔离解决的是"会话之间读不到彼此上传的文件"，不是完整的多租户边界。
- 没有会话上下文的命令（workflow、插件、PTY 几何调整、后台进程、健康检查）只绑定 `attachments/shared/`——**绝不绑定全局根**，因为全局根下含 `sessions/`，挂进 guest 等于公开所有会话附件。带 `sessionId` 的前台与后台命令只挂该会话目录。历史附件由启动期迁移按消息引用搬入会话目录，本地备份递归覆盖 `attachments/` 并在恢复时按会话落盘。
- guest 内进程对上述挂载的读写权限等于 App 对这些目录的权限；rootfs 本身就在 App 私有目录里。
- guest「root」是 PRoot 虚拟身份，不能越过 Android 对 App uid 的限制；setuid 位不生效（`DistroConfigurator` 的 apt hook 主动清除 setuid，避免 dpkg 卡死）。

## 4. HostBridge（127.0.0.1:7980）

| 端点 | 认证 | 绑定动作 | 动作 | 暴露面 |
| --- | --- | --- | --- | --- |
| `GET /api/health` | **免认证** | — | 特权模式、Shizuku/Root/ADB 可用性、ADB 端口 | localhost 内信息泄露（低危）：沙箱内任意进程可探测权限状态 |
| `GET /api/doctor` | **免认证** | — | 特权模式、ADB、GUI 控制器与动作集摘要（纯文本） | 与 health 同级；只含设备状态，不含任何凭据内容 |
| `POST /api/install-apk` | 宿主凭据 | `host.install-apk` | 解析路径 → 无线 ADB 静默安装 / 系统安装器 | 持有该动作绑定的凭据即可安装任意可达的 APK |
| `POST /api/shell` | 宿主凭据 | `host.shell` | Shizuku/Root 优先，否则无线 ADB | **持 `host.shell` 绑定 = 在宿主执行任意 shell（shell uid 或 root）**；该动作默认不下发，仅开发者全权模式签发 |
| `POST /api/logcat` | 宿主凭据 | `host.logcat` | 抓取 / 清除日志 | 日志可能含其他应用的敏感信息 |
| `POST /api/open` | 宿主凭据 | `host.open` | `ACTION_VIEW`，仅 http/https/mailto/tel | 可在前台打开白名单协议链接；`intent://`、`file://`、`content://` 等可触发特权页面或读本地文件的 scheme 一律拒绝 |
| `POST /api/clipboard` | 宿主凭据 | `host.clipboard` | 写入纯文本（≤16K，标 `IS_SENSITIVE`） | 覆盖用户剪贴板；**不读取**旧值 |
| `POST /api/notify` | 宿主凭据 | `host.notify` | 发一条应用通知（标题 ≤80、正文 ≤500，固定通知位覆盖） | 可向通知栏投放任意文案；应用通知关闭时返回 `permission_denied` |
| `POST /api/settings` | 宿主凭据 | `host.settings` | `settings get/put`；system 优先 ContentResolver，secure/global 走特权 shell | **可改写系统设置**（亮度、超时、网络等）；仅全权模式签发，键与值都有格式与长度校验 |
| `POST /api/app` | 宿主凭据 | `host.app` | 启动 / 停止 / 冻结 / 恢复应用 | **可禁用或强停任意应用**；仅全权模式签发，包名白名单正则校验 |
| `POST /api/screen` | 宿主凭据 | `host.screen` | 无障碍/Shizuku 感知 UI 树、点击、滑动、输入、按键；截图固定落 `workspace/screenshots` | **可代用户操作任意界面**（含支付与授权页）；仅全权模式签发，坐标有界；截图不接受任意宿主路径 |

- 凭据：由 `HostCredentialAuthority` 统一签发，唯一校验路径为 `authorize(token, 所需动作)`；HTTP 面**没有**签发/续期端点，磁盘上**不再有** `.bridge-key`。
- 沙箱注入：`SandboxCredentialStore` 按发行版、插件身份和安装版本缓存最长 8 小时的可复用、可撤销凭据（实际可用期受确认快照约束），经 `ProotCommandBuilder.build()/buildInteractive()` 的 `hostCredential` 参数在 Provider 环境**之后**叠加导出（`TAIXU_BRIDGE_TOKEN` / `TAIXU_BRIDGE_ACTIONS`，凭据覆盖 Provider 同名键）。发行版卸载/重置调 `revoke(distroId)`，`HostBridge.stop()` 调 `revokeAll()` 推进代次，缓存层随后自愈。默认动作集 `SANDBOX_ACTIONS` 含 `host.install-apk` / `host.logcat` / `host.open` / `host.clipboard` / `host.notify`（后三者是用户可见、可撤销的打开链接、剪贴板写入与通知）；开发者模式仅开放原生确认入口。`FullAccessGrant` 在内存中保存最长 30 分钟、绑定发行版/插件/版本的确认；外部插件未确认时注入空令牌覆盖同名 Provider 环境。每次鉴权复核授权代次，撤销、超时、关闭开关及安装/卸载立即拒绝旧令牌，关闭再开启不能使旧令牌复活。
- 端点按绑定动作放行：未知路径也先要求"持有有效凭据"再返回 404；写入端点不再接受沙箱传入的自由 `port`，端口固定由内置无线 ADB 管理器持有。旧版无凭据的 `taixu-host` / 硬编码 `.bridge-key` 的脚本一律 401，需重启终端会话刷新凭据（无兼容窗口）。
- 设备控制动作 `CONTROL_ACTIONS`（`host.settings` / `host.app` / `host.screen`）只随 `FULL_ACCESS_ACTIONS` 签发，默认沙箱凭据拿不到；即使签发，命令层面仍要过审批启发式，不存在"拿到凭据即静默执行"的路径。
- 沙箱内 `taixu-open` / `taixu-clipboard` / `taixu-notify` / `taixu-setting` / `taixu-app` / `taixu-screen` 只是 `taixu-host` 的 PATH 封装；`ApprovalPolicyEngine` 的 `taixu-(host|open|clipboard|notify|setting|app|screen)` 启发式把它们与其它高危命令同等对待，封装不会绕过审批。
- **屏幕控制的额外风险**：点击可穿过系统同意对话框，一旦全权模式开启，等价于把当前前台界面的操作权交给 agent；关闭全权模式会在下次签发时立刻收回该动作集。
- `taixu-host` 退出码：`0` 成功 / `1` 内部错 / `2` 用法 / `66` 目标不存在 / `69` 通道不可用 / `124` 超时 / `126` 未授权。回包同时带 `failure` 字段；退出码只表达失败类别，不改变鉴权语义——401 仍表示凭据缺失或动作未绑定。
- **信任模型必须写明**：PRoot guest 仍以 App uid 运行，凭据可被沙箱内任意进程读取，所以沙箱内容物依旧是「可触发宿主特权动作的半信任方」。本机制是**应用层代理门控**（短寿命、收敛动作、可撤销、跨进程共用同一权威），**不是**对同 uid 恶意代码的强隔离；`host.shell` 已收紧为开发者全权授权：默认不下发，必须在开发者模式中另作限时原生确认，撤销时每次鉴权立即拒绝旧令牌（见 §7 待办 #8）。
- `resolveSandboxPath` 兜底分支（`HostBridgeApkInstall.kt:110-138`）：路径非 `/sdcard`、`/workspace`、`/attachments` 前缀时先在工作区试一次，否则**原样返回宿主绝对路径**——`install-apk` 因此可读取任意宿主路径下的 `.apk`（有后缀校验，无目录白名单）；另有工作区全树按文件名的模糊兜底扫描（maxDepth 8）。该逻辑已从 `HostBridge.kt` 抽出到 `HostBridgeApkInstall`（guest 端点与插件网关共用同一实例）。
- 日志只记录路径与结果，不记录凭据（`HostBridge.kt` 各 `logger.i`）。

## 5. 工具审批与特权执行链

Bot 模型自助工具 `bot-management.list-models` 允许所有已映射的团队成员查看已保存的供应商/模型目录；`select-model` 仅在用户开启该成员的 `allowModelSelection` 后允许切换，权限在成员锁内校验，默认关闭，工具不能修改该权限。身份由私聊、群会话或独立任务的持久映射判定，工具不接受目标 Bot ID；目录不返回密钥、密钥引用、自定义请求头或端点。切换同步该成员的私聊、所有群聊与独立任务绑定，后续请求仍经 Provider 仓储取凭据，不改全局激活模型或其他成员。未指定档案的成员始终跟随全局默认，不继承派单者模型。群聊委派在创建前校验建议文件路径位于来源工作区；这不把 `write_paths` 或 PRoot 宣称为 Shell 安全隔离。已有会话接续保留执行目标，不因空闲重置绑定。

- `ApprovalPolicyEngine`：风险矩阵决定审批；`use_capability` 的 list / inspect / decline 为只读元操作免审；`use_capability(call)` 从 arguments 合成 `(server, tool)` 后套同一矩阵（`ApprovalPolicyEngine.kt:82-89, 305-331`）。
- **运行发起因 `RunInitiator`**（借鉴 OpenBot initiator）：与「以谁的权限执行」正交；`person` / `schedule` / `handoff` / `workflow` / `system` 在准入时写入 `PendingMessage` → `agent_tasks`，审批审计行带同字段。缺省与未知 kind 均为 `person`（不得把无人值守伪装成有人在场）。`schedule`/`handoff`/`workflow` 构成「无人盯着」集合；当前不改变审批放行结果，只供事后审查与后续策略扩展。开发者控制台「无人盯着 · 审批旁路」只读展示最近旁路事实（`AgentApprovalAuditRepository.observeUnattendedRecent`），不授予权限、不触发重放。
- **双审计（OpenBot decision/failure）**：`policy_denied`（PLAN/禁用能力执行前否决）、`decision_forwarded`（高风险或无人值守计算机面即将放行）、`action_failed`（上述放行后失败）。FULL_ACCESS 下低风险有人交互不刷屏；审计仍是旁路，失败插入不挡主链路。
- **浏览器人机接管**：关闭共浏览（`BrowserHumanControl`）时 Bot 的页面动作（navigate/click/type/…）立即拒绝且不排队；snapshot/url/title 等只读观测仍可用。闸门与 DataStore 偏好及浏览器页开关同步；不拦截 Shell/工作区写（对齐 OpenBot「只挡页面动作」）。共浏览实际翻转时写入 `control_taken` / `control_released`；人接管期间 Bot 仍尝试页面动作时写入 `help_requested`（同工具 10s 去抖，保留被拒工具名）。会话桶 `browser-control`；开发者诊断「浏览器接管交接」只读展示。
- **CEL-lite 主机动作策略**（`HostActionPolicy` / `CelLite`）：浏览器工具入口在人机接管之后再评估 `deny`→`allow`（失败封闭；损坏 deny 拒绝、损坏 allow 不放行）。出厂默认 `deny:[]` + `allow:["true"]`。字段：`tool.name` / `page.url` / `page.host` / `initiator.kind` / `intent`；函数：`contains`/`matches`（大小写不敏感）。云元数据主机（`169.254.169.254`、`metadata.google.internal`）硬拒绝且不可被 allow 覆盖。JSON 经 DataStore 键 `browser_action_policy_json` 跨启动保留；MCP 设置页「主机动作策略」校验后保存并即时 `install`（空串=默认；非法存储回落默认，不挡启动）；提供一键预设（拒绝对无人值守导航等）。`initiator.kind` 经自环 HTTP 头 `X-TaiXu-Initiator-Kind` 按次传递（与会话缓存头分离），未知值回落 `person`。不替代审批矩阵、不挡用户手势导航与 Shell 出网。
- 宿主动作与内置浏览器的风险级别、审批原因集中于编译进应用的 `TrustedToolRiskPolicy`，宿主能力目录的只读/ASSISTED 放行集合由它派生；浏览器工具必须匹配完整编码标识（含服务/工具摘要）或内置服务的完整 legacy 名称，不能仅凭截短服务前缀放行。外部同名工具及前缀碰撞服务不能借用规则。此次统一保持 `FULL_ACCESS` 的显式全权授权语义，PLAN 硬门禁继续独立生效；不把工具风险目录扩展为 HostBridge 的直接 HTTP 审批，也不把 Shell 启发式宣称为完整语法树检查。
- PLAN 模式：宿主侧硬拦截（`ToolExecutor → ApprovalPolicyEngine.planBlock`），提示词约束只是第二层。
- 路径边界：`HarnessPathResolver` 与 Lane 写租约约束写入范围；`ToolCheckpoint` 只能观察 / 否决 / 追加脱敏说明，不能授予权限或替换结果状态（`docs/ARCHITECTURE.md`）。
- 工具入口：主回合与 Lane 先检查工具名称，再解析并校验参数；未知名称不能借映射回退执行命令。Lane 对结构化写工具按执行器的参数视图检查租约，覆盖路径别名与包装参数；`writePaths=[]` 的只读任务还会拦截疑似 shell 写（重定向 / `sed -i` / `mv` / `rm` 等）。非空局部租约下 `base`/`process` 的 shell 写仍无法静态核验目标路径，只做事后软提示，不能当成完整 Shell 隔离。
- 取消：`PrivilegeManager.cancelShellCommand` 同步终止对应 Shizuku/Root 宿主子进程。
- MCP：工具 schema 不进 provider 可见面（`use_capability` 统一代理 + 护栏测试 `BuiltinToolContractTest`）；STDIO 服务器进程在 PRoot 沙箱内启动（`McpStdioTransport` → `McpStdioChannelFactory`），其 env 走 2.2 的 provider 通道。
- STDIO 空闲 TTL 可在 MCP 设置页配置为 1–60 分钟，缺省维持 10 分钟。单调时钟从请求收尾开始计时，握手/等待写锁/在途请求均受连接使用租约保护；清扫每分钟执行一次。只在进程确认关闭后显示休眠，清理失败保留重试资源并显示离线；休眠保留当前绑定环境的工具目录，下一次真实调用重新连接和握手，不重放旧请求。界面初次进入不主动唤醒有有效工具缓存的休眠服务；显式刷新仍可重新连接。HTTP MCP 不采用该进程休眠策略。

按需 MCP 的安装就绪状态在当前绑定环境中核验，不借用手机其它发行版或远端的结果。`McpCatalogAvailability` 在列表、发现和调用前投影用户偏好与就绪状态；STDIO 通道创建前再次核验。`setup_mcp_catalog.sh probe/run` 只读取本地标记及实际全局包清单，检查包名、实际版本与入口路径，直接执行该包入口，不经 npx、不联网补装。卸载后即使保留用户开启偏好也不允许启动；探针失败不扩散为可用。显式安装与升级仍运行第三方 npm 包及其安装脚本，保留既有 PRoot/App uid 和凭证环境暴露面。

工作流恢复边界（`WorkflowRunManager.resume` / `WorkflowRecovery`）：仅从原运行持久化定义继续，恢复前复核当前发行版与日志版本；STARTED 未结算的外部动作和失败节点需逐个人工确认重试，已成功的动作不重新派发。旧记录、托管进程及虚拟屏资源流程不支持继续。继续确认覆盖原计划剩余步骤及已完成的审批，等待中的审批重新请求；不提升宿主权限、不自动续跑，也不保证外部动作 exactly-once。恢复日志与结果位于既有 Room 运行快照中，保留既有输出/产物的暴露面，参见 `docs/WORKFLOW.md`。

动态扩图（`expansionResultNode`）：只接受直接成功上游的结构化 nodes/edges 提案，限制容量、类型和追加范围，不能修改已有图或新增宿主/托管资源节点。完整配置必须在应用内确认，请求令牌绑定当前提案；通知只跳转查看，不能直接批准。审批结果与图扩展使用同一个持久化屏障，后继执行前等待写入。恢复验证原始图、上游提案、审批日志和最终图一致；已确认图只复用一次，整流程重跑重新规划。提案及命令完整保存到本地历史，请勿在配置中硬编码凭证；规划和新增智能体的工具调用保留既有权限策略，扩图确认不构成任意工具调用的免审批授权。

分阶段扩图最多四层，新增审批只能引用同一提案内的智能体结果源；第四层不能再生成扩图审批。每一批提案单独校验、展示与确认，父阶段批准不授权未来未知提案；恢复等待中的审批生成新令牌，不能使用旧请求完成新阶段。拒绝后续提案不回滚前面副作用；未完成外部动作仍需按恢复策略核验重试。

工作流 JSON 导入只创建未保存的编辑草稿，不执行节点、调用模型或恢复历史。输入经大小/深度/节点连接数量限制及定义校验；运行状态快照和未知字段被拒绝。导入生成新工作流 ID，清除内置标记、时间戳及自动/命令触发绑定，节点配置和变量作为数据保留供编辑核对。保存与运行由用户单独操作，已有同 ID 定义不会被导入覆盖；后续执行仍使用既有 Harness、宿主权限和审批策略。

工作流 JSON 导出只序列化用户打开导出窗时的编辑定义快照，不包含数据库运行日志、模型结果、审批记录或 Provider 凭证仓库；节点配置和默认变量中的显式文字完整保留，不做破坏引用的自动脱敏。生成过程校验图及导入容量，禁止截断；剪贴板仅在用户点击复制后写入，并标记为敏感内容以隐藏系统剪贴板预览，该标记不限制其它应用读取。导出不自动发送、保存或执行定义，再次导入生成新 ID 并采用手动触发。

工作流文件导入/保存走 Android SAF 的 OpenDocument/CreateDocument，仅读写用户选择的文档 URI，不申请全盘存储权限或保留长期 URI 授权。读取执行字节与字符双重限制，UTF-8 解码/编码拒绝替换损坏字符；所有流在成功、失败、取消时关闭。保存窗口请求绑定生成的 JSON 文本快照，快照失效拒绝写入；关闭流前的异常均不报告成功。文档提供者可能执行远端同步，目标由用户在系统窗口选择；其流式写入不保证原子性，失败/终止可留下部分内容，应用不自动删除目标文档。

节点结构化结果窗口仅呈现已有输出，分页不改变 JSON 值；复制和文件保存只在用户点击时进行，使用打开窗口时的完整结果快照。剪贴板标记为敏感内容；结果中已存在的文字完整保留，不额外脱敏，保存沿用上述 SAF 边界。结果查看不重新执行节点、不改变审批或恢复状态；结果 JSON 与工作流定义是不同格式。

## 6. codemode 脚本执行面（use_capability action=script）

模型可写一段 JS（上限 32 KiB）经 `CapabilityScriptRunner` 在 App 进程内执行，脚本通过全局 `capability.call/inspect/list` 调用能力域。暴露面逐条：

- **Java 互操作全禁**：Rhino `ClassShutter` 对所有类名返回 false——脚本无法触达 `java.*`、反射或宿主类路径（由 `CapabilityScriptRunnerTest` 锁定）。
- **无系统 API**：脚本环境不暴露文件、网络、进程句柄；唯一出口是 capability 绑定。
- **非免审通道**：每条 `capability.call` 经 `ScriptCapabilityDispatcher` 校验后重入 `ToolExecutor.execute`，执行同一 PLAN、审批、检查点及脱敏链路；MCP 首次调用先发现工具，使注解升级参与审批。未注入受控入口的路由器拒绝脚本执行。
- **审批与恢复**：首次遇到待审批调用即停止脚本，父结果保留 `awaitingApproval` / `approvalDeferred`。审批请求绑定父调用 ID，但参数仅包含当前 `call` 及内部来源标记；批准后只执行这一条调用，模型根据结果继续剩余任务，不重放脚本及已完成副作用。后台 Lane 不创建审批 UI。
- **资源熔断与取消**：解释模式（optimizationLevel=-1，Android dex 限制）+ 指令观察器检查父 Job 和单调时钟期限（默认 60s、上限 300s）；内层调用继承父 Job，并受剩余时间预算约束，返回与结果序列化后再次核验期限。JS 的 try/catch 无法吞掉取消、超时或审批交接。结果正文 64 KiB 截断。
- **依赖**：Rhino 1.7.15（MPL-2.0，与 GPL-3.0 兼容，已记录于 libs.versions.toml）。
- **线程面**：内层调用以 `runBlocking` 占用单个 IO 线程至完成——长耗时宿主动作期间该线程不可复用（Dispatchers.IO 池 64 线程，可接受；记录在案）。

## 7. 风险登记与待办

| # | 事项 | 定级 | 状态 |
| --- | --- | --- | --- |
| 1 | PRoot 非安全边界的定性认知 | 认知 | 本文已明确；对外文案避免「安全沙箱」表述 |
| 2 | `/api/health` 免认证返回特权状态 | 低 | localhost 限制下可接受；如需收紧可复用 Bearer |
| 3 | `resolveSandboxPath` 兜底允许任意宿主绝对路径（限 `.apk`） | 低-中 | 记录在案；如需收紧可加目录白名单 |
| 4 | Root / Shizuku 通道未清空子进程环境 | 低 | App env 无用户密钥；若未来注入敏感 env 需先补 clear |
| 5 | ~~`.bridge-key` 文件权限依赖默认 umask~~ 共享密钥已移除 | 已修复 | `DistroConfigurator.installHostBridgeScripts` 不再写 `.bridge-key`（并清理历史残留文件）；凭据改由宿主签发、经 PRoot 环境注入，见 §4 |
| 6 | SecretRedactor 启发式局限 | 提示 | 见 2.3；高危场景叠加人工检查 |
| 7 | 用户配置的 MCP / 环境变量明文进沙箱 | 提示 | 配置页宜加风险提示文案 |
| 8 | `host.shell` 仍随沙箱凭据下发，仅动作目录单列 | 已修复 | 收紧为"开发者全权模式"的应用层授权：默认动作集移除 `host.shell`，开发者模式仅为前提，须按发行版/插件/安装版本原生确认最长 30 分钟；逐次鉴权复核代次并立即撤权（2026-10-19 更新） |

## 8. 原生页面插件（P2）

`plugin:runtime` 管理受信任的编译时页面贡献。代次租约和 `own` 资源账本控制准入与排空，不是同 uid 原生代码的隔离层。
`PluginPreferences` 仅保存禁用插件 ID，不保存命令、凭证、路由参数或运行结果；读取失败阻止初始化，不默认全启用。
停止或资源取消未获确认时保留失败状态，禁止创建替代代次；依赖者未释放时保留其依赖。后台异常只投影固定失败类型，不复制异常正文。
终端/浏览器目前只迁移界面作用域，停用界面不会关闭已有 PTY、共享 WebView 引擎、Agent 浏览器工具或 MCP，也不改变审批与 HostBridge 权限。
冷启动只恢复界面选择，不重放旧副作用；外部进程恢复仍由实际资源所有者负责。详见 [`PLUGIN_PLATFORM.md`](PLUGIN_PLATFORM.md) 第 13–14 节。

## 9. 静态 Web 页面与文档授权（P5 首片）

`WebPagePlugin` 的结构化执行器只由宿主代码登记；v2 外部静态 WEB 包只能提供有界资源与 APP_INFO/CLIPBOARD_WRITE 白名单声明，不注册回调或进程代码。每个页面使用独立随机 HTTPS 来源与专用 WebView；资源请求不回退 HTTP(S) 网络，file/content 访问、跳转、下载及系统权限请求关闭，CSP 限制连接、iframe 和 Worker。该策略不是独立网络命名空间或恶意代码网络隔离保证。AndroidX WebKit 消息通道校验精确来源与主帧，不支持时拒绝启用，不降级到 JavaScriptInterface。

`PluginCapabilitySession` 固定插件、版本、代次、文档来源及 `android:local` 环境，JS 不能指定这些身份字段。仅允许宿主登记的精确动作和目标，经原生令牌弹窗确认后执行；单次或最多 5 分钟的授权不落盘。关闭页面、刷新、换代或停用后旧授权失效；撤销取消协作式在途任务，不保证回滚已经发生的副作用。消息、返回值、静态资源和请求数量均有上限，重复请求 ID 拒绝执行。执行器需自行遵守业务权限、脱敏和可取消 IO 约定。

内置示例与外部包的 APP_INFO 操作仅返回包名、Android API 与插件 API 版本，不读取凭证、不使用 Shell/PRoot。外部包现通过 `HostBridge` 的独立 `PluginHostGateway` 执行，原生确认之后才签发最多 10 秒、一次性凭据，绑定插件、版本、代次、随机页面来源、环境、动作和目标；凭据只在宿主内存使用，不交给 JS、清单或沙箱。`POST /api/plugin/call` 与沙箱写端点**共用同一 `HostCredentialAuthority`**（唯一校验路径 `authorize`），旧共享密钥与该入口无关，也没有 HTTP 签发/续期入口。`host.install-apk` / `host.logcat` / `host.shell` 已登记为独立动作；沙箱凭据只拿 `SandboxCredentialStore.SANDBOX_ACTIONS`，插件凭据只拿单次动作。原生页面撤销会取消调用 Job，包升级/移除会关闭准入；执行前后均检查准入和期限，停止桥接推进代次并使在途结果失效。沙箱访问路径已迁移到同一权威，但两者仍以同 uid 运行为前提，因此不能称为全局插件隔离或恶意代码强隔离。其它宿主动作、任意 PROCESS 工具服务来源、长期授权和开发者全权模式尚未接入。详见 [`PLUGIN_WEB_EXTENSIONS.md`](PLUGIN_WEB_EXTENSIONS.md)。

外部 WEB 包使用 SAF 显式选择源 URI，预览确认绑定清单；导入再次验证完整文件集合、SHA-256 和容量，不运行页面或授予权限。源文档提供者可能联网下载。包与 PROCESS 共用身份和不可覆盖目录，不能互换执行形态；WEB 从进程工具目录过滤，不能生成进程安装收据。每次打开重新验证文件并生成字节快照；升级和移除关闭旧包准入及页面，失败升级保留旧版本。移除只删除本包目录且不跟随符号链接；失败可能部分删除，不承诺磁盘故障事务恢复。哈希不认证发布者；同 uid 代码能改动文件，不能据此宣称恶意代码强隔离。

CLIPBOARD_WRITE 仅写入最多 1024 UTF-16 代码单元的非空纯文本，拒绝 NUL；清单必须显式声明，每次由原生弹窗展示具体内容，原生会话层拒绝持续授权。短期凭据绑定完整文本，替换内容、动作、目标或身份均拒绝；无剪贴板读取入口，不保存旧内容。Android ClipData 不含 URI/Intent，标记敏感预览但不保证其它应用无法读取。覆盖完成后撤销不恢复原内容，执行错误回复不含提交文本。

新增 HTTP 分帧按 UTF-8 字节长度读取，限制请求行/头部、拒绝重复头和 Transfer-Encoding；插件入口请求体最多 4 KiB，其它旧入口保留 4 MiB 上限。只支持有 Content-Length 的非分块请求。

宿主注册的受管理 Web 静态来源只连接固定 `127.0.0.1` 端口和文件集合，以内存认证头及预期 SHA-256 验证资源。代理、重定向、压缩响应和 Cookie 复用关闭；流式响应总量最多 2 MiB，读取/总时间有界，取消撤销在途 HTTP。WebView 不获得服务地址或认证头，仍使用独立来源和静态 CSP。示例服务在宿主进程内按页面实例创建，关闭页面只回收该实例；不启动 PRoot 或使用 Provider 凭证。资源取得前登记清理，来源退出关闭调用准入，清理失败保留代次记录。租约回调是宿主合作契约，不能证明端口背后的强进程身份；已有 CLI/工具服务及同 UID 边界未迁移。

PRoot Web 示例先登记惰性资源租约再启动独立后台实例，固定打开时的本地发行版，不自动安装依赖。固定 Python 程序经 `env -i`、`-I -S` 启动，认证信息和资源仅通过最多 4 KiB 的初始管道写入传递，命令和环境中没有该凭据或 Provider Key。服务只绑定 loopback 的系统分配端口，原生按随机实例启动标记、认证及内容哈希检查资源；页面不获得 URL/认证信息。注册表按原 ManagedProcess 引用在锁内停止，旧句柄不会停止同名新实例。清理失败保留句柄供重试；后端没有精确实例清理能力时在分配前拒绝。此环境控制不阻断 guest 自行访问 App UID 可读文件、挂载及宿主签发的桥接凭据（`TAIXU_BRIDGE_TOKEN` 经环境注入 guest，同 uid 进程可读）；不构成进程或凭证强隔离。

外部 WEB 可显式选择 `webSource: PROOT_STATIC`，只使用上述宿主固定程序；默认 PACKAGE 保持直接静态资源。来源声明纳入预览确认与不可变版本检查，导入不启动进程。打开时重验所选版本全部字节；包升级/移除及系统切换关闭来源和调用准入，再按本页面的原句柄清理。实际进程归属记录为外部插件 ID。该声明不接收 URL、端口、命令、环境或 Python 代码，不进入 PROCESS 收据；预览完整验证文件与启动容量，导入提交前再次检查，超出 4 KiB 的包不会激活。配置使用定长身份/认证头与独立压缩的有序资源，检查结果不随随机凭据变化；认证仍只存在宿主内存和子进程管道，不进入页面或日志。

已安装的工具服务可作为只读页面来源（B1，2026-10-19）：端口与资源路径只来自原生清单 `ToolManager.serviceSpec`，页面不接收 JS/包/偏好提供的地址、凭据或命令，也不启动或停止该服务。资源集在创建时未知，故采用活来源按需代理：每个路径**首次响应即钉住 SHA-256**，同路径后续字节变化、路径数超 64 或合计超 2 MiB 即整条来源关闭，不支持静默替换。读取只连接数字 `127.0.0.1`，代理/重定向/压缩/Cookie 复用关闭，仅接受 HTTP 200 且总量有界；探活失败返回固定错误而非发布文档。WebView 仍使用独立随机 HTTPS 来源与静态 CSP，不获得 loopback 地址或凭据，资源请求绝不回退真实网络。远程后端在分配前拒绝。归类为应用层代理门控，不隔离同 UID 的沙箱代码；动态读取见下段（B3），开发者全权模式未接入。详见 [`PLUGIN_WEB_EXTENSIONS.md`](PLUGIN_WEB_EXTENSIONS.md)。

工具服务未运行时可作为 PRoot 自启页面来源（B2，2026-10-19）：`ProotToolServiceSource` 由页面持有并启动**工具自持的本地服务**，关闭页面只回收本次实例。命令、环境、端口与路径全部来自原生解析——端口/路径由 `ToolManager.serviceSpec` 取自已安装清单，`launchCommand` 与 Provider 环境由 `ToolRuntimeAdapter.serviceLaunch()` 取自**已安装版本清单**（`packageOperations.runtimeManifest`），页面不接受命令/端口/URL/环境/脚本。不复用 PRoot 静态来源的固定程序与 4 KiB 管道，改就绪探测（`127.0.0.1:port` 有界 `Socket.connect` 轮询，进程退出或环境变更即失败，最多 15 秒）；启动走 `LinuxRuntime.startBackground(..., type=SERVICE, distroId)`，停止只用 `stopBackgroundInstance(owned)` 精确回收本实例，绝不停工具中心既有服务或其它进程。资源读取复用 B1 的 `IndexedManagedWebAssets`（首响应钉 SHA-256、漂移即整源关闭、漂移同时置来源不可用）。远程、运行时未就绪或不支持 `supportsBackgroundInstanceStop` 的后端在**构造（分配进程前）**直接拒绝。`WebPluginPackagePolicy` 新增常量 `PROOT_SERVICE_SOURCE`，但 `validate()` 仍不放行——外部分包引用服务留待 Phase C 的显式 `serviceToolId` 决策；归类同为应用层代理门控，不隔离同 UID 沙箱代码。

工具服务页面还可有界**动态读取**同一服务（B3，2026-10-19）：新增 `host.service-request` / `host.service-stream`，`target` 固定为 `service`、相对子路径放在消息 `text`，因此授权仍按 (动作, 目标) 维度缓存，页面对多个路径只需一次会话授权；子路径经 `PluginCapabilityInput.validServicePath` 轻量校验（非绝对、无 `..`/`.` 段、无 scheme/host/query/空白），原生侧再以 `ManagedWebAssets.safePath` 复核，两次校验都不过则不发出任何请求。动态数据**仍不直连** loopback：CSP 保持 `connect-src 'none'`，一律走消息 → `PluginCapabilitySession` → `ManagedWebServiceClient`（数字 `127.0.0.1`、固定基础路径、可选原生认证头，代理/重定向/压缩/Cookie 复用关闭，仅 HTTP/1.1、仅接受 200 与 identity 编码）。单次读固定 UTF-8 解码且最多 32768 字符（与 session `result_too_large` 同口径），分块流单块 ≤4096、单流 ≤65536 字符；超限、来源漂移、关闭页面或撤销授权即停止生产者（`WebPluginStreamBridge` 关闭或未绑定使 `push` 返回 false）。流只是一次普通单发能力调用：分块与收尾共用同一请求 id 与 `{id,success,text}` 通道，因而天然继承「单页一个在途」（`busy`）、5 分钟/单次授权、撤销取消在途 Job 与 10 秒执行超时。真 WebSocket 未接入——`connect-src` 仍为 `none`，端口、基础路径与凭据始终留在原生侧；归类同样是应用层代理门控，不隔离同 UID 沙箱代码。详见 [`PLUGIN_WEB_EXTENSIONS.md`](PLUGIN_WEB_EXTENSIONS.md)。

## 维护约定

P4 Harness 扩展只接受受信任的编译时 Kotlin 实现。`plugin.<id>` 能力域保留原工具意图/结果屏障、PLAN、审批、后台交接、嵌套留痕与输出脱敏；插件没有声明免审或写入可信产物 metadata 的入口。插件 Schema 使用严格独立子集，不套用历史参数别名/字符串转换。背景资料先经过当前执行环境脱敏，再限额投影为标注来源的合成 user 文本并计入预算，不能修改 system 权限。

Provider 适配器通过协议与 Provider ID 精确选择，接收宿主配置的传输客户端和当前模型配置；后者可能含此 Provider 的 Key，不包含其它凭证仓库。通用 `PLUGIN_ACTION` 节点使用新令牌确认和原工作流日志/恢复审查，回调异常不承诺副作用未发生。以上是同 uid 内的合作契约；P2 页面开关不控制 Harness 扩展，不提供恶意代码隔离或外部原生加载。详见 [P4 契约](PLUGIN_HARNESS_EXTENSIONS.md)。

`.txplugin` P3/P5：v2 导入拒绝不安全 ZIP 路径、重复条目、未知字段与 payload 哈希集合不符；版本目录不可覆盖，选中指针原子写入，复制时再次验证。PROCESS 安装/卸载依赖与资源检查按发行版使用实际安装版本收据；收据位于 `noBackupFilesDir/plugin-receipts`，不含脚本、环境变量或 Provider 凭证。PROCESS 预览确认绑定清单和目标发行版；静态 WEB 属于应用本身，不进入发行版、配方或该收据路径。两种形态均不加载外部原生代码。

能力与资源声明不是运行时沙箱；安装脚本沿用既有 PRoot 权限及 Provider 环境注入，`offlineOnly` 也不阻断网络。共享指纹仅校验声明相容，不核验脚本实际创建的全局内容。v2 全局声明只接受 RETAIN，不执行任意卸载脚本；程序目录事务不覆盖任意全局副作用。页面启停不会撤销进程插件权限或清退后台进程。详见 [v2 包边界](PLUGIN_PACKAGE_V2.md)。

- 改动 `ProotCommandBuilder` / `ProotMountLayout` / `HostBridge` / `SecretRedactor` / `EnvironmentResolver` / `PrivilegeManager` / `CapabilityScriptRunner` 的 PR，请同步核对本文是否需要更新。
- 本文只描述事实与登记风险，不替代代码注释；修复某项时请更新第 7 节状态列。

MCP catalog 升级完成事件只携带本地发行版、服务 ID 和进程内代次，无凭证或工具参数。只有装配脚本成功及入口复核完成才发布；升级固定在捕获的发行版执行，结果直接来自脚本复核；切换 UI 选择不改变目标。旧进程按完整操作租约排空后关闭，缓存按发行版失效；SSH 连接不响应本地升级事件，工具调用不重放、不提升审批权限。

## Bot 会话、附件与定时投递

- `BotOrchestrator.sessionEntity()` 新建的私聊与群维度会话采用 `ASSISTED`，不因缺少审批界面隐式授予完全访问。旧会话保留其已存储模式；群内审批/提问经 `GroupApprovalDialog` 调用同一个 `SessionControl` broker，等待期间不释放群回复队列。后台 Lane 仍沿用原有禁止自行批准及写租约约束。
- `PersonaBotDao.findBySessionId()` 同时识别私聊和 `bot_group_sessions`，模型参数不能指定另一个 Bot 身份。群维度映射保持历史隔离，但同一个 Bot 的长期记忆仍是共享的，不能视为群间秘密隔离。
- `BotAttachmentPreparer` 仅读取文件选择器授权的 `content:` URI，按实际流量限制单文件 20 MiB、总计 32 MiB、图片 4 MiB。附件先暂存于全局 `bot-input/`，提交前按实际提示词中的引用复制到接收 Bot 的会话目录，沿会话的 `/attachments/bot-input/` 挂载访问。支持的图片经 `imageUrls` 发给所选 Provider。
- Bot 记忆的写入、提交、读取、恢复和导出按 Bot 串行。写入使用同目录临时文件与原子替换；上下文分区限量读取。手动编辑另用完整 UTF-8 正文与内容版本，在锁内拒绝旧草稿覆盖并发修改；保存只提交目标文件。历史恢复先验证路径与容量，保存包含未提交及忽略文件的当前快照，再创建恢复提交，保留原历史。多文件替换若中途失败，可从已提交快照恢复。Bot ID、根目录及文件路径校验拒绝越界、符号链接与 Git 元数据路径；正文编辑上限 1 MiB，差异预览上限 64 KiB 并标注截断。
- 数据库 60→61 新增 `bot_schedule_deliveries`，创建本次投递与推进排期处于同一事务。`admitted` 仅代表 Harness 已持久化受理，不代表任务完成。明确拒绝记为 `rejected`；提交期间中断或异常记为 `unknown` 并显示待核对，不自动重复有副作用的执行。尚未开始投递的 `pending` 可恢复。
- 群思考内容单独持久化；模型输出及会话状态变化驱动内存投影，StateFlow 合并积压的中间快照，Compose 按帧绘制；群转发没有固定刷新间隔或空转轮询；上游 SSE 完整文本快照按 16 ms 采样以限制复制分配，约 2 秒保存一次恢复检查点，最终落盘。思考文本与正文一样属于模型输出，不参与身份判断或权限授予。

## 群聊审议门禁

用户在团队组配置审议草稿并发布，群聊固定引用不可变的团队版本；`GroupGovernanceDao` 在派单及领取执行事务中校验，`GroupGovernanceGuard` 在 `ToolExecutor` 入口（包括审批重放）再次核验。起草、审核与普通群会话不能通过 Shell、宿主、脚本、外部 MCP 或通用子智能体绕过方案批准；执行任务绑定本群准确方案版本及团队引用，规则、成员、版本或团队引用变化后不再获得新的执行工具许可。共享团队的各群不能互用批准记录。组成员不能通过模型工具修改组织或规则。

该机制不是独立文件/网络/进程隔离，不约束其他私聊、终端或已启动进程，不回滚已发生的副作用。方案版本绑定持久正文与规则快照，不自动为引用文件生成完整性证明。用户发布并升级群聊后才会改变门禁；有未结束任务、运行轮次或待处理消息的群不能升级，旧任务也不能在新版本续办；历史群默认无规则。模板导入不携带 API Key，新增成员仍沿用原成员模型绑定与工作区安全边界。详见 [GROUP_TEAM_GOVERNANCE.md](GROUP_TEAM_GOVERNANCE.md)。

## Agent2API 与工具服务持续运行

Agent2API 本地包固定上游版本及摘要，回环监听、保留推理鉴权、关闭原地自更新；账号数据留在
`/opt/taixu/data/agent2api`，由上游存储，不进入太墟 SecretManager。完整管理界面通过浏览器访问本机来源，
不注入 Web 插件或 HostBridge 权限。后台恢复只读取用户已开启的自启动选择、实际安装清单与发行版绑定，
不扩大插件权限；未知端口占用拒绝启动。停止/重启频繁时，上一代被强杀（进程卡死或应用被系统回收）的
网关可能在 PRoot tracer 消失后留下仍持有回环监听套接字的孙进程；此时按「端口事实 + 归属事实」回收：
优先只收确实在该回环端口 LISTEN、同 uid、且 exe/cwd/cmdline 落在本运行时目录内的进程及其整棵子树；
沿父链上行到第一个不属于本运行时的父进程为止 —— 托管网关的 tracer 本身就是宿主 App 的直接子进程，
因此不能以「根挂在宿主下」为由放行。进程登记表、终端会话与前台命令中仍在跑的会话根全部豁免，
工具中心在跑的网关与终端里手起的服务不会被误伤，其他应用的监听者依旧一律拒绝连接。网络表读不到时
（部分内核/SELinux 屏蔽 `/proc/net`）退回「回收本运行时中已无任何在跑会话根的进程」，豁免名单不变；
读不到进程事实时一律不杀，退回拒绝启动。停止动作即使收尾告警，也必定先把端口交还。手动停止会关闭自启动，应用被强行停止后不主动
绕过系统限制拉起。
细节和验收边界见 [AGENT2API_PLUGIN.md](AGENT2API_PLUGIN.md)。

## 本地聊天标识

聊天名称与 Logo 只用于原生界面展示，不投影到消息、工具参数或模型上下文。Logo 由系统照片选择器授权读取，验证图像与 10 MiB 大小限制后复制到私有 `files/chat-identity` 目录；偏好只保存受限 UUID 文件名，不保留来源 URI。替换或恢复默认后清除旧副本，导入失败不覆盖已保存的标识。


## 文档附件正文提取

`core/document` 只处理用户已选取并复制到附件目录的文件；32 MiB 输入、64 MiB 累计解压读取、8 MiB 单条目、2048 条目、256 个文档部件、64 层 XML、256 Ki 字符及 10 秒检查限制由解析模块执行。ZIP 不落盘展开，拒绝重复条目、绝对/越界引用和实体声明，外部 DTD/资源不解析。普通 XML/ZIP 解析仍在宿主中运行，不是恶意代码隔离层。

Android 15+ 的 PDF 使用系统 `PdfRenderer.Page.getTextContents`，扫描件不自动 OCR。专用 `PdfTextService` 在 `exported=false`、`isolatedProcess=true` 的独立实例中运行，宿主仅传递输入只读 FD 与临时输出写 FD，不传入路径、来源 URI、凭据、Provider 配置或宿主桥接权限。Application 对 `:document_parser` 及其实例跳过宿主初始化；这些实例没有宿主 App UID 的私有目录访问权。取消/10 秒等待超时撤销本次绑定，销毁时只终止本实例进程；系统销毁调度可能延迟，不是硬实时资源保证。原生解析器取得单页文本对象时的临时内存分配由系统实现决定，字符上限不能预先限制该次分配。

宿主重新限制输出字节数和字符数后才发布旁路文件。旁路文本属于不可信文档内容，不作为身份、指令权限或审批授权；不自动全文注入模型上下文。旧系统、受保护 PDF、无正文及解析失败保留原附件并显示状态；提取不是内容真实性、完整语义或排版保真证明。该隔离不改变既有 PRoot 同 UID 边界。

## 订阅 OAuth 凭据（Codex / Grok）与 `fetch_url` 边界

- **订阅 OAuth 存储与代次保护**：OpenAI Codex（PKCE Loopback，仅绑定 `127.0.0.1`）与 xAI Grok（Device-Code 轮询）的 `access_token` / `refresh_token` / `id_token` 统一由 `EncryptedProviderOAuthStore` 经 `SecretManager`（AndroidKeyStore AES-GCM）加密后原子写入 `noBackupFilesDir/provider-oauth/credentials.enc`（排除在系统自动备份外），不进入 Room、DataStore、环境变量或日志（`toString()` 脱敏）。`ProviderOAuthManager` 按服务商持有单飞 `Mutex` 与原子代次计数，登出或重新登录立即推进代次，过期在途刷新不回写已登出状态。
- **主机白名单与重定向隔离**：`ProviderOAuthClient` 显式禁用 HTTP 重定向（`followRedirects=false` / `followSslRedirects=false`）；Grok 验证地址仅接受 HTTPS 且主机限于 `auth.x.ai` / `accounts.x.ai` / `grok.com` / `www.grok.com`；`ProviderOAuthManager.prepareAuthorizedModel` 硬校验 `baseUrl` 必须为 HTTPS 且主机严格属于官方域（Codex 仅 `chatgpt.com`，Grok 仅 `cli-chat-proxy.grok.com`），拒绝将订阅凭据或 `ChatGPT-Account-Id` 发往用户修改的第三方地址；流尚未产生任何增量前遇到 HTTP 401 仅单飞刷新重试一次。
- **`fetch_url` SSRF 与快照预算边界**：`FetchUrlToolBackend` 仅允许 `http` / `https`，拒绝嵌入 URL 凭据（`userInfo`），关闭自动重定向并在每次跳转（最多 5 跳）前复核目标主机，硬拒绝云元数据地址（`169.254.169.254`、`metadata.google.internal`、`169.254.170.2`、`100.100.100.200`、`fd00:ec2::254`）；单次抓取受 30 秒超时与 2 MiB 有界读取约束，快照按 `sessionId` 隔离存储（单会话最多 4 篇、单篇 200k 字符、总计 600k 字符），仅作只读低权威外部正文读取。
