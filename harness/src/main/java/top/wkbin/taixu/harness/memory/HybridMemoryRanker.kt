package top.wkbin.taixu.harness.memory

import kotlinx.coroutines.flow.first
import top.wkbin.taixu.core.database.AgentMemoryEntity
import top.wkbin.taixu.core.datastore.LightweightAiConfig
import top.wkbin.taixu.core.datastore.LightweightAiPreferences
import top.wkbin.taixu.harness.prompt.MemoryRecallSelector

/**
 * 轻量混合语义记忆排序器：
 * - 复用 [MemoryRecallSelector] 词法 BM25 与泛化轮次抑制；
 * - 融合向量余弦排名（优先用户可选远程 OpenAI `/v1/embeddings`，不可用或未配置时
 *   毫秒级回退零模型 [LocalSemanticVectorizer]）；
 * - 采用 Reciprocal Rank Fusion（RRF，K=60）融合双路排名，同时对纯语义分支设置最低余弦门槛以过滤噪声。
 */
class HybridMemoryRanker(
    private val vectorIndex: MemoryVectorIndex,
    private val remoteProvider: OpenAiCompatibleEmbeddingProvider,
    private val preferences: LightweightAiPreferences? = null,
    private val configOverride: (suspend () -> LightweightAiConfig)? = null,
) {
    suspend fun selectHybrid(
        query: String,
        candidates: List<AgentMemoryEntity>,
        now: Long = System.currentTimeMillis(),
    ): List<AgentMemoryEntity>? {
        if (candidates.isEmpty()) return emptyList()
        val config = configOverride?.invoke()
            ?: preferences?.config?.first()
            ?: LightweightAiConfig()
        if (!config.hybridMemoryEnabled) return null
        if (MemoryRecallSelector.isGenericQuery(query)) return emptyList()

        val bm25Scores = MemoryRecallSelector.rankBm25Scores(query, candidates)
        val vectorMatch = resolveVectors(query, candidates, config)

        val bm25Ranks = HashMap<Int, Int>()
        candidates.indices
            .filter { bm25Scores[it] > 0.0 }
            .sortedByDescending { bm25Scores[it] }
            .forEachIndexed { rankIdx, candidateIdx -> bm25Ranks[candidateIdx] = rankIdx + 1 }

        val minCosine = if (vectorMatch.remoteUsed) REMOTE_MIN_COSINE else LOCAL_MIN_COSINE
        val vectorRanks = HashMap<Int, Int>()
        candidates.indices
            .mapNotNull { idx ->
                val vec = vectorMatch.candidateVectors[candidates[idx].id] ?: return@mapNotNull null
                val sim = LocalSemanticVectorizer.cosine(vectorMatch.queryVector, vec)
                if (sim >= minCosine) idx to sim else null
            }
            .sortedByDescending { it.second }
            .forEachIndexed { rankIdx, (candidateIdx, _) -> vectorRanks[candidateIdx] = rankIdx + 1 }

        data class RankedCandidate(val entity: AgentMemoryEntity, val score: Double)

        return candidates.indices.mapNotNull { idx ->
            val rLex = bm25Ranks[idx]
            val rVec = vectorRanks[idx]
            if (rLex == null && rVec == null) return@mapNotNull null
            val rrf = (if (rLex != null) BM25_WEIGHT / (RRF_K + rLex) else 0.0) +
                (if (rVec != null) VECTOR_WEIGHT / (RRF_K + rVec) else 0.0)
            val entity = candidates[idx]
            val multiplier = MemoryRecallSelector.scopeAndFreshnessMultiplier(entity, now)
            RankedCandidate(entity, rrf * multiplier)
        }
            .sortedByDescending { it.score }
            .take(MemoryRecallSelector.MAX_RECALL_FACTS)
            .map { it.entity }
    }

    private suspend fun resolveVectors(
        query: String,
        candidates: List<AgentMemoryEntity>,
        config: LightweightAiConfig,
    ): ResolvedVectors {
        val items = candidates.map { entity ->
            MemoryVectorItem(
                id = entity.id,
                text = "${entity.key}\n${entity.value}",
                updatedAt = entity.updatedAt,
            )
        }

        if (config.hasRemoteEmbedding && !remoteProvider.isCircuitOpen()) {
            val endpointConfig = EmbeddingEndpointConfig(
                baseUrl = config.embeddingBaseUrl,
                model = config.embeddingModel,
                apiKey = config.embeddingApiKey,
            )
            val providerKey = remoteProvider.providerKeyFor(endpointConfig)
            val queryVectors = remoteProvider.embed(listOf(query), endpointConfig)
            val queryVec = queryVectors?.firstOrNull()
            if (queryVec != null) {
                val candidateVectors = vectorIndex.getOrCompute(items, providerKey) { missingTexts ->
                    remoteProvider.embed(missingTexts, endpointConfig)
                }
                if (candidateVectors != null) {
                    return ResolvedVectors(
                        queryVector = queryVec,
                        candidateVectors = candidateVectors,
                        remoteUsed = true,
                    )
                }
            }
        }

        val localQuery = LocalSemanticVectorizer.embed(query)
        val localCandidates = vectorIndex.getOrCompute(items, LocalFallbackEmbeddingProvider.providerKey) { missing ->
            LocalFallbackEmbeddingProvider.embed(missing)
        }.orEmpty()
        return ResolvedVectors(
            queryVector = localQuery,
            candidateVectors = localCandidates,
            remoteUsed = false,
        )
    }

    private data class ResolvedVectors(
        val queryVector: FloatArray,
        val candidateVectors: Map<String, FloatArray>,
        val remoteUsed: Boolean,
    )

    private companion object {
        const val RRF_K = 60.0
        const val BM25_WEIGHT = 0.62
        const val VECTOR_WEIGHT = 0.38
        const val LOCAL_MIN_COSINE = 0.28
        const val REMOTE_MIN_COSINE = 0.38
    }
}
