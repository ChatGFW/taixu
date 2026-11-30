package top.wkbin.taixu.runtime.privilege;

import android.os.ParcelFileDescriptor;

/** Shizuku UserService 暴露给应用进程的最小宿主命令接口。 */
interface IShizukuHostService {
    String execute(String operationId, String command) = 1;
    boolean cancel(String operationId) = 2;
    String installApk(in ParcelFileDescriptor apkFd, long sizeBytes, int userId) = 3;
    void destroy() = 16777114;
}
