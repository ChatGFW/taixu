package top.wkbin.taixu.runtime.cleanup

/** 周期自动维护任务调度门面，供设置页启停 WorkManager 周期任务而不直接依赖 WorkManager。 */
fun interface StorageMaintenanceScheduler {
    fun syncSchedule(enabled: Boolean, onlyCharging: Boolean)
}
