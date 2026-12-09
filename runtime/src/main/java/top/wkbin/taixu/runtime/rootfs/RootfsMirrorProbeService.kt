package top.wkbin.taixu.runtime.rootfs

import okhttp3.OkHttpClient

data class MirrorLatencyItem(
    val id: String,
    val label: String,
    val channel: String,
    val latencyMs: Long?,
) {
    val reachable: Boolean get() = latencyMs != null
}

/**
 * 面向新手引导与设置页的多镜像源实时延迟探测服务。
 */
class RootfsMirrorProbeService(
    http: OkHttpClient,
    private val probeTimeoutMs: Long = 3_500L,
) {
    private val probeHttp = http.forRootfsDownloads()
    private val racer = RootfsMirrorRacer(probeHttp, probeTimeoutMs = probeTimeoutMs)

    suspend fun probeMirrors(distributionId: String = "ubuntu"): List<MirrorLatencyItem> {
        val lxcPath = when (distributionId.lowercase()) {
            "debian" -> "debian/bookworm"
            "kali" -> "kali/current"
            "arch" -> "archlinux/current"
            else -> "ubuntu/noble"
        }
        val candidates = listOf(
            MirrorCandidate("daocloud", "https://docker.m.daocloud.io/v2/", "DaoCloud 镜像" to "OCI"),
            MirrorCandidate("dockerhub", "https://registry-1.docker.io/v2/", "Docker Hub 官方" to "OCI"),
            MirrorCandidate("tuna", "https://mirrors.tuna.tsinghua.edu.cn/lxc-images/images/$lxcPath/arm64/default/", "清华 TUNA" to "LXC"),
            MirrorCandidate("ustc", "https://mirrors.ustc.edu.cn/lxc-images/images/$lxcPath/arm64/default/", "中科大 USTC" to "LXC"),
            MirrorCandidate("bfsu", "https://mirrors.bfsu.edu.cn/lxc-images/images/$lxcPath/arm64/default/", "北外 BFSU" to "LXC"),
            MirrorCandidate("lxc-official", "https://images.linuxcontainers.org/images/$lxcPath/arm64/default/", "LXC 官方源" to "LXC"),
        )
        return racer.rank(candidates).map { ranked ->
            val (label, channel) = ranked.candidate.payload
            MirrorLatencyItem(
                id = ranked.candidate.id,
                label = label,
                channel = channel,
                latencyMs = ranked.latencyMs,
            )
        }
    }
}
