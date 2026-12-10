package top.wkbin.taixu.runtime.rootfs

import top.wkbin.taixu.core.common.logging.AppLogger
import top.wkbin.taixu.runtime.DistributionSpec
import top.wkbin.taixu.runtime.DownloadProgress
import top.wkbin.taixu.runtime.RegistryRoute
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient

class OciRegistryClient private constructor(
    http: OkHttpClient,
    private val logger: AppLogger,
    private val retryPolicy: OciHttpRetryPolicy,
) {
    constructor(http: OkHttpClient, logger: AppLogger) : this(http, logger, OciHttpRetryPolicy())

    internal constructor(
        http: OkHttpClient,
        logger: AppLogger,
        retryPolicy: OciHttpRetryPolicy,
        @Suppress("UNUSED_PARAMETER") forTest: Unit,
    ) : this(http, logger, retryPolicy)

    private val http = http.forRootfsDownloads()
    private val json = Json { ignoreUnknownKeys = true }
    private val auth = OciRegistryAuth(retryPolicy, json)
    private val layerStore = OciLayerStore(this.http, retryPolicy)
    private val manifests = OciManifestStore(retryPolicy)
    private val mirrorRacer = RootfsMirrorRacer(this.http)

    data class ImageInfo(val version: String, val digest: String)

    suspend fun resolve(
        distribution: DistributionSpec,
        route: RegistryRoute,
        credentials: OciRegistryCredentials? = null,
    ): ImageInfo = withContext(Dispatchers.IO) {
        OciImageReference.parse(distribution.imageReference)
        val rawEndpoints = endpointsFor(route)
        val endpoints = if (route == RegistryRoute.AUTO && rawEndpoints.size > 1) {
            mirrorRacer.rank(
                rawEndpoints.map { ep -> MirrorCandidate(ep.name, "${ep.registryBase}/v2/", ep) },
            ).map { it.candidate.payload }
        } else {
            rawEndpoints
        }
        var lastFailure: Throwable? = null
        for (endpoint in endpoints) {
            try {
                return@withContext resolveFrom(endpoint, distribution, credentials)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                lastFailure = failure
                logger.w("OCI manifest check on ${endpoint.name} failed", failure)
            }
        }
        throw lastFailure ?: IllegalStateException("没有可用的 OCI Registry 检查线路")
    }

    suspend fun pull(
        distribution: DistributionSpec,
        route: RegistryRoute,
        cacheDir: File,
        onProgress: suspend (DownloadProgress) -> Unit,
        resetDestination: suspend () -> Unit,
        applyLayer: suspend (File, String) -> Unit,
        credentials: OciRegistryCredentials? = null,
    ): ImageInfo = withContext(Dispatchers.IO) {
        OciImageReference.parse(distribution.imageReference)
        val rawEndpoints = endpointsFor(route)
        val endpoints = if (route == RegistryRoute.AUTO && rawEndpoints.size > 1) {
            mirrorRacer.rank(
                rawEndpoints.map { ep -> MirrorCandidate(ep.name, "${ep.registryBase}/v2/", ep) },
            ).map { it.candidate.payload }
        } else {
            rawEndpoints
        }
        var lastFailure: Throwable? = null
        for ((index, endpoint) in endpoints.withIndex()) {
            try {
                if (index > 0) resetDestination()
                val metadataClient = if (route == RegistryRoute.AUTO && index == 0) {
                    http.newBuilder()
                        .connectTimeout(6, TimeUnit.SECONDS)
                        .readTimeout(12, TimeUnit.SECONDS)
                        .callTimeout(15, TimeUnit.SECONDS)
                        .build()
                } else {
                    http
                }
                return@withContext pullFrom(
                    endpoint,
                    distribution,
                    cacheDir,
                    onProgress,
                    applyLayer,
                    metadataClient,
                    credentials,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                lastFailure = failure
                logger.w("OCI registry route ${endpoint.name} failed", failure)
            }
        }
        throw lastFailure ?: IllegalStateException("没有可用的 OCI Registry 下载线路")
    }

    private fun endpointsFor(route: RegistryRoute): List<Endpoint> = when (route) {
        RegistryRoute.OFFICIAL -> listOf(Endpoint.dockerHub())
        RegistryRoute.CHINA_ACCELERATED -> listOf(Endpoint.daoCloud())
        // 改造：DaoCloud 已停匿名服务（auth/token 不再发牌），AUTO 改 Docker Hub 优先，DaoCloud 降为无代理兵底。
        RegistryRoute.AUTO -> listOf(Endpoint.dockerHub(), Endpoint.daoCloud())
    }

    private suspend fun pullFrom(
        endpoint: Endpoint,
        distribution: DistributionSpec,
        cacheDir: File,
        onProgress: suspend (DownloadProgress) -> Unit,
        applyLayer: suspend (File, String) -> Unit,
        metadataClient: OkHttpClient,
        credentials: OciRegistryCredentials?,
    ): ImageInfo {
        cacheDir.mkdirs()
        val parsed = OciImageReference.parse(distribution.imageReference)
        val repo = endpoint.rewriteRepo(parsed.repo)
        val hasCreds = credentials?.matchesRegistry(endpoint.host) == true
        val authorization by lazy {
            endpoint.authorization(repo, metadataClient, distribution.imageReference, credentials, auth)
        }
        var response = manifests.get(
            url = "${endpoint.registryBase}/v2/$repo/manifests/${parsed.manifestRef}",
            authorization = { authorization },
            accept = ACCEPT_MANIFESTS,
            client = metadataClient,
            expectedDigest = parsed.digest,
            cacheDir = cacheDir,
            imageRef = distribution.imageReference,
            endpointHost = endpoint.host,
            hasCredentials = hasCreds,
        )
        var manifest = response.body
        var digest = response.digest
        if (manifest["manifests"] != null) {
            val target = manifest.getValue("manifests").jsonArray.firstOrNull { entry ->
                val platform = entry.jsonObject["platform"]?.jsonObject ?: return@firstOrNull false
                platform["os"]?.jsonPrimitive?.content == "linux" &&
                    platform["architecture"]?.jsonPrimitive?.content == "arm64"
            }?.jsonObject ?: error("镜像 ${distribution.imageReference} 不提供 linux/arm64")
            digest = target.getValue("digest").jsonPrimitive.content
            response = manifests.get(
                url = "${endpoint.registryBase}/v2/$repo/manifests/$digest",
                authorization = { authorization },
                accept = ACCEPT_MANIFESTS,
                client = metadataClient,
                expectedDigest = digest,
                cacheDir = cacheDir,
                imageRef = distribution.imageReference,
                endpointHost = endpoint.host,
                hasCredentials = hasCreds,
            )
            manifest = response.body
        }
        val layers = manifest["layers"]?.jsonArray ?: error("OCI manifest 没有文件系统层")
        val total = layers.sumOf { it.jsonObject["size"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L }

        // 阶段一：受控并发下载全部层（移动网络单连接常被限速，3 路并发可显著提速；
        //         已校验缓存的层直接命中；进度按各层已下载字节汇总）
        data class LayerDownload(val file: File, val mediaType: String)
        val semaphore = Semaphore(MAX_PARALLEL_LAYER_DOWNLOADS)
        val downloaded = LongArray(layers.size)
        val speedMeter = DownloadSpeedMeter()
        val blobs = coroutineScope {
            layers.mapIndexed { index, element ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        val layer = element.jsonObject
                        val layerDigest = layer.getValue("digest").jsonPrimitive.content
                        val mediaType = layer["mediaType"]?.jsonPrimitive?.content.orEmpty()
                        val blob = layerStore.download(
                            url = "${endpoint.registryBase}/v2/$repo/blobs/$layerDigest",
                            digest = layerDigest,
                            token = { authorization },
                            cacheDir = cacheDir,
                            imageRef = distribution.imageReference,
                            endpointHost = endpoint.host,
                            hasCredentials = hasCreds,
                        ) { current ->
                            downloaded[index] = current
                            val sum = downloaded.sum()
                            val knownTotal = total.takeIf { it > 0 }
                            val (bps, eta) = speedMeter.record(sum, knownTotal)
                            onProgress(
                                DownloadProgress(
                                    downloadedBytes = sum,
                                    totalBytes = knownTotal,
                                    bytesPerSecond = bps,
                                    etaSeconds = eta,
                                    activeSource = endpoint.name,
                                ),
                            )
                        }
                        LayerDownload(blob, mediaType)
                    }
                }
            }.awaitAll()
        }

        // 阶段二：按层顺序解包（whiteout/硬链接语义依赖层顺序，不能并发）
        blobs.forEachIndexed { index, blob ->
            applyLayer(blob.file, blob.mediaType)
            onProgress(
                DownloadProgress(
                    downloadedBytes = total,
                    totalBytes = total.takeIf { it > 0 },
                    activeSource = endpoint.name,
                ),
            )
            logger.i("Applied OCI layer ${index + 1}/${layers.size}: ${blob.file.name.takeLast(16)}")
        }
        return ImageInfo("oci-$PROOT_DISTRO_VERSION-${distribution.id}-${parsed.manifestRef}", digest)
    }

    private fun resolveFrom(
        endpoint: Endpoint,
        distribution: DistributionSpec,
        credentials: OciRegistryCredentials?,
    ): ImageInfo {
        val parsed = OciImageReference.parse(distribution.imageReference)
        val repo = endpoint.rewriteRepo(parsed.repo)
        val hasCreds = credentials?.matchesRegistry(endpoint.host) == true
        val authorization by lazy {
            endpoint.authorization(repo, http, distribution.imageReference, credentials, auth)
        }
        var response = manifests.get(
            url = "${endpoint.registryBase}/v2/$repo/manifests/${parsed.manifestRef}",
            authorization = { authorization },
            accept = ACCEPT_MANIFESTS,
            client = http,
            expectedDigest = parsed.digest,
            imageRef = distribution.imageReference,
            endpointHost = endpoint.host,
            hasCredentials = hasCreds,
        )
        var digest = response.digest
        if (response.body["manifests"] != null) {
            val target = response.body.getValue("manifests").jsonArray.firstOrNull { entry ->
                val platform = entry.jsonObject["platform"]?.jsonObject ?: return@firstOrNull false
                platform["os"]?.jsonPrimitive?.content == "linux" &&
                    platform["architecture"]?.jsonPrimitive?.content == "arm64"
            }?.jsonObject ?: error("镜像 ${distribution.imageReference} 不提供 linux/arm64")
            digest = target.getValue("digest").jsonPrimitive.content
            response = manifests.get(
                url = "${endpoint.registryBase}/v2/$repo/manifests/$digest",
                authorization = { authorization },
                accept = ACCEPT_MANIFESTS,
                client = http,
                expectedDigest = digest,
                imageRef = distribution.imageReference,
                endpointHost = endpoint.host,
                hasCredentials = hasCreds,
            )
        }
        check(response.body["layers"]?.jsonArray != null) { "OCI manifest 没有文件系统层" }
        return ImageInfo("oci-$PROOT_DISTRO_VERSION-${distribution.id}-${parsed.manifestRef}", digest)
    }

    private data class Endpoint(
        val name: String,
        val host: String,
        val registryBase: String,
        val tokenUrl: String,
        val tokenService: String,
        val rewriteRepo: (String) -> String,
    ) {
        fun authorization(
            repo: String,
            http: OkHttpClient,
            imageRef: String,
            credentials: OciRegistryCredentials?,
            auth: OciRegistryAuth,
        ): String = auth.resolveAuthorization(
            registryBase = registryBase,
            registryHost = host,
            repo = repo,
            client = http,
            imageRef = imageRef,
            credentials = credentials,
            knownTokenUrl = tokenUrl,
            knownService = tokenService,
        )

        companion object {
            fun dockerHub() = Endpoint(
                name = "Docker Hub",
                host = OciRegistryCredentials.DEFAULT_REGISTRY,
                registryBase = "https://registry-1.docker.io",
                tokenUrl = "https://auth.docker.io/token",
                tokenService = "registry.docker.io",
                rewriteRepo = { it },
            )

            fun daoCloud() = Endpoint(
                name = "DaoCloud public mirror",
                host = "docker.m.daocloud.io",
                registryBase = "https://docker.m.daocloud.io",
                tokenUrl = "https://m.daocloud.io/auth/token",
                tokenService = "docker.m.daocloud.io",
                rewriteRepo = { it },
            )
        }
    }

    private companion object {
        const val ACCEPT_MANIFESTS =
            "application/vnd.oci.image.index.v1+json, application/vnd.docker.distribution.manifest.list.v2+json, application/vnd.oci.image.manifest.v1+json, application/vnd.docker.distribution.manifest.v2+json"
        /** OCI layer 并行下载并发数（移动网络单连接限速时多路并发可显著提速）。 */
        const val MAX_PARALLEL_LAYER_DOWNLOADS = 3
    }
}
