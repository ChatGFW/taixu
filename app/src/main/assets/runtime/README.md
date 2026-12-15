Phase 1 runtime payloads

Linux ARM64 rootfs 默认在线下载，不放入 APK。Android 10+ 不允许目标应用从
可写私有目录执行 ELF，因此 APK 只携带很小的 ARM64 PRoot 主程序、外置 loader
及其动态依赖；Linux 系统由首次引导使用 `proot-distro 5.11.0` OCI 流程安装。

安装器从 Docker/OCI Registry 选择 `linux/arm64` manifest，将通过 digest 校验的
layer 缓存到应用私有目录，按 OCI whiteout 规则合并后再原子启用 RootFS。
这里是 Kotlin 原生安装流程对齐上游 v5.11.0，并不打包 Python proot-distro CLI。
支持 Docker Hub 名称与 `name[:tag]@sha256:<64位小写摘要>`；固定摘要优先于 tag，
manifest 和压缩 layer 均校验原始字节，完整缓存可离线重装，固定镜像不会回退到 LXC。
下载禁止 HTTPS 降级重定向，连续两分钟没有数据会超时；元数据加速探测保留短超时。
太墟不实现上游 `proot_distro.api` 与 build/push/sync/copy/login 命令，也不生成上游 sysdata 的伪造 `/proc` 文件。
PRoot 的主程序与 loader 必须来自同一官方 Termux 包；构建前运行
`tools/prepare-proot-runtime.ps1` 可校验包 SHA-256 并同时准备两者。

当前打包 Termux PRoot **5.1.107.105**（主程序和 ARM64 loader 来自同一个官方 deb；较 `.101` 修复了 Android 中间目录 `stat` 返回 `EACCES` 时如 `/dev/dri` 的路径规范化问题）。
PRoot 引擎与 proot-distro 是两个独立版本；Kotlin OCI 安装器与运行环境已对齐至 `proot-distro 5.11.0`：
- `5.10.1`：HTTP 429/503 遵守 `Retry-After`（上限 60s）与 `RateLimit-Remaining: 0` 配额耗尽快速失败、Docker Hub / 中继镜像源限流提示；
- `5.10.2` / `5.11.0`：`WWW-Authenticate` Bearer/Basic 挑战与按 Registry 限定作用域的凭据预检、跨源重定向剥离 `Authorization`；
- `5.10.3`：`MOZ_FAKE_NO_SANDBOX=1` 与 `MOZ_SHM_NO_SEALS=1` 运行环境与登录壳配置；
- `5.11.0`：损坏缓存不按文件名 unlink 而通过原子替换覆盖、manifest `mediaType` 与整串 digest 校验、`reset` 仅接受合法镜像引用并在复用缓存层前复核 SHA-256。
此次引擎升级不代表已经验证修复 npm 缓存 `rename ENOENT`，仍需在真机复测。
