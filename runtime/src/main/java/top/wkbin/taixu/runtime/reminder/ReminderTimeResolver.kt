package top.wkbin.taixu.runtime.reminder

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * 离线提醒时间与时区夏令时解析器（净室移植自 dsh-Go `CompanionReminderTime`）：
 * 采用目标日期所在 [ZoneId] 的真实 `ZoneRules.getValidOffsets(local)` 计算触发毫秒戳，
 * 显式区分唯一时刻（UNIQUE）、夏令时跳空（GAP）与秋令时重叠（OVERLAP）。
 */
object ReminderTimeResolver {
    const val MIN_DELAY_MINUTES = 1L
    const val MAX_DELAY_MINUTES = 43_200L // 最长 30 天

    enum class ResolutionKind {
        UNIQUE,
        GAP,
        OVERLAP,
    }

    data class ResolvedMoment(
        val epochMs: Long,
        val offsetSeconds: Int,
    )

    data class TimeResolution(
        val kind: ResolutionKind,
        val localDate: String,
        val localTime: String,
        val zoneId: String,
        val moments: List<ResolvedMoment>,
    ) {
        fun singleEpochMs(): Long? = moments.singleOrNull()?.epochMs
    }

    fun observeNow(nowMs: Long = System.currentTimeMillis(), zoneId: ZoneId = ZoneId.systemDefault()): Triple<Long, String, Int> {
        val offset = zoneId.rules.getOffset(Instant.ofEpochMilli(nowMs)).totalSeconds
        return Triple(nowMs, zoneId.id, offset)
    }

    fun resolveLocal(
        localDate: String,
        localTime: String,
        zoneId: String = ZoneId.systemDefault().id,
        selectedOffsetSeconds: Int? = null,
    ): TimeResolution {
        val parsedDate = LocalDate.parse(localDate.trim())
        val parsedTime = LocalTime.parse(localTime.trim())
        val local = LocalDateTime.of(parsedDate, parsedTime)
        val zone = ZoneId.of(zoneId.trim().ifEmpty { ZoneId.systemDefault().id })
        val offsets = zone.rules.getValidOffsets(local)
        if (selectedOffsetSeconds != null) {
            require(offsets.any { it.totalSeconds == selectedOffsetSeconds }) {
                "所选时区偏移（${selectedOffsetSeconds}s）在该本地时刻无效"
            }
        }
        val filtered = if (selectedOffsetSeconds == null) {
            offsets
        } else {
            offsets.filter { it.totalSeconds == selectedOffsetSeconds }
        }
        val moments = filtered.map { off ->
            ResolvedMoment(
                epochMs = local.toInstant(off).toEpochMilli(),
                offsetSeconds = off.totalSeconds,
            )
        }
        val kind = when (moments.size) {
            0 -> ResolutionKind.GAP
            1 -> ResolutionKind.UNIQUE
            else -> ResolutionKind.OVERLAP
        }
        return TimeResolution(
            kind = kind,
            localDate = local.toLocalDate().toString(),
            localTime = local.toLocalTime().toString(),
            zoneId = zone.id,
            moments = moments,
        )
    }

    fun resolveDelayMinutes(
        delayMinutes: Long,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: String = ZoneId.systemDefault().id,
    ): TimeResolution {
        require(delayMinutes in MIN_DELAY_MINUTES..MAX_DELAY_MINUTES) {
            "延时分钟数必须在 $MIN_DELAY_MINUTES..$MAX_DELAY_MINUTES 之间"
        }
        val zone = ZoneId.of(zoneId.trim().ifEmpty { ZoneId.systemDefault().id })
        val targetInstant = Instant.ofEpochMilli(nowMs + delayMinutes * 60_000L)
        val zoned = targetInstant.atZone(zone)
        return TimeResolution(
            kind = ResolutionKind.UNIQUE,
            localDate = zoned.toLocalDate().toString(),
            localTime = zoned.toLocalTime().withNano(0).toString(),
            zoneId = zone.id,
            moments = listOf(ResolvedMoment(epochMs = targetInstant.toEpochMilli(), offsetSeconds = zoned.offset.totalSeconds)),
        )
    }
}
