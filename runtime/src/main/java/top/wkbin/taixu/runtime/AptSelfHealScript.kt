package top.wkbin.taixu.runtime

/**
 * PRoot 沙箱内 apt/dpkg 自愈封装脚本（同步写入 `/opt/taixu/bin/taixu-apt`）。
 *
 * 借鉴 Eta `eta-apt`：在安装/升级前后自动执行 `dpkg --audit` 与 `apt-get check` 检查，
 * 必要时运行 `dpkg --configure -a` 与 `apt-get --fix-broken --no-remove install -y`，
 * 并禁用 HTTP/HTTPS 管线化，降低 PRoot 下损坏状态或弱网导致的安装失败。
 */
internal object AptSelfHealScript {
    val SCRIPT: String = """
        |#!/bin/sh
        |set -eu
        |
        |APT_OPTS="-o Acquire::Retries=3 -o Acquire::http::Timeout=60 -o Acquire::https::Timeout=60 -o Acquire::http::Pipeline-Depth=0 -o Acquire::https::Pipeline-Depth=0 -o Acquire::ForceIPv4=true -o Acquire::Languages=en"
        |
        |self_heal() {
        |    rm -f /bin/*.dpkg-tmp /usr/bin/*.dpkg-tmp /usr/sbin/*.dpkg-tmp /sbin/*.dpkg-tmp 2>/dev/null || true
        |    if [ -n "${'$'}(dpkg --audit 2>/dev/null || true)" ] || ! dpkg --audit >/dev/null 2>&1; then
        |        DEBIAN_FRONTEND=noninteractive dpkg --configure -a --force-confdef --force-confold || true
        |    fi
        |    if ! apt-get check >/dev/null 2>&1; then
        |        DEBIAN_FRONTEND=noninteractive apt-get ${'$'}APT_OPTS --fix-broken --no-remove install -y
        |    fi
        |}
        |
        |CMD="${'$'}{1:-help}"
        |case "${'$'}CMD" in
        |    repair)
        |        self_heal
        |        echo "[taixu-apt] dpkg & apt self-heal completed."
        |        ;;
        |    install|upgrade|dist-upgrade|full-upgrade|reinstall)
        |        self_heal
        |        exec env DEBIAN_FRONTEND=noninteractive apt-get ${'$'}APT_OPTS "${'$'}@"
        |        ;;
        |    help|--help|-h)
        |        echo "Usage: taixu-apt {repair|install|update|upgrade|...}"
        |        ;;
        |    *)
        |        exec env DEBIAN_FRONTEND=noninteractive apt-get ${'$'}APT_OPTS "${'$'}@"
        |        ;;
        |esac
    """.trimMargin() + "\n"
}
