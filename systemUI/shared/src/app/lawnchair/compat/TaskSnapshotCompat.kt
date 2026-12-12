package app.lawnchair.compat

import android.app.ActivityTaskManager
import android.graphics.Bitmap
import android.os.RemoteException
import android.util.Log
import android.window.TaskSnapshot
import java.lang.reflect.InvocationTargetException

object TaskSnapshotCompat {
    private const val TAG = "LC-TaskSnapshotCompat"

    private val managerClass by lazy { Class.forName("android.window.TaskSnapshotManager") }
    private val getInstanceMethod by lazy { managerClass.getMethod("getInstance") }
    private val convertRetrieveFlagMethod by lazy {
        managerClass.getMethod("convertRetrieveFlag", Boolean::class.java)
    }
    private val getTaskSnapshotMethod by lazy {
        managerClass.getMethod("getTaskSnapshot", Int::class.java, Int::class.java)
    }
    private val takeTaskSnapshotMethod by lazy {
        managerClass.getMethod("takeTaskSnapshot", Int::class.java, Boolean::class.java)
    }
    private val wrapToBitmapMethod by lazy { TaskSnapshot::class.java.getMethod("wrapToBitmap") }
    private val closeBufferMethod by lazy { TaskSnapshot::class.java.getMethod("closeBuffer") }
    private val getDensityDpiMethod by lazy { TaskSnapshot::class.java.getMethod("getDensityDpi") }

    @JvmStatic
    @Throws(RemoteException::class)
    fun getTaskSnapshot(taskId: Int, isLowResolution: Boolean): TaskSnapshot? {
        if (LawnchairQuickstepCompat.ATLEAST_CINNAMON_BUN) {
            return invokeSnapshotManager { manager ->
                val retrieveFlag = convertRetrieveFlagMethod.invoke(null, isLowResolution) as Int
                getTaskSnapshotMethod.invoke(manager, taskId, retrieveFlag) as? TaskSnapshot
            }
        }
        return ActivityTaskManager.getService().getTaskSnapshot(taskId, isLowResolution)
    }

    @JvmStatic
    @Throws(RemoteException::class)
    fun takeTaskSnapshot(taskId: Int, updateCache: Boolean): TaskSnapshot? {
        if (LawnchairQuickstepCompat.ATLEAST_CINNAMON_BUN) {
            return invokeSnapshotManager { manager ->
                takeTaskSnapshotMethod.invoke(manager, taskId, updateCache) as? TaskSnapshot
            }
        }
        return ActivityTaskManager.getService().takeTaskSnapshot(taskId, updateCache)
    }

    @JvmStatic
    fun wrapToBitmap(snapshot: TaskSnapshot): Bitmap? {
        val bitmap = try {
            wrapToBitmapMethod.invoke(snapshot) as? Bitmap
        } catch (e: InvocationTargetException) {
            Log.w(TAG, "Failed to wrap snapshot to bitmap", e.cause ?: e)
            null
        } catch (e: ReflectiveOperationException) {
            Log.w(TAG, "TaskSnapshot.wrapToBitmap not available", e)
            null
        } finally {
            try {
                closeBufferMethod.invoke(snapshot)
            } catch (e: InvocationTargetException) {
                Log.w(TAG, "Failed to close snapshot buffer", e.cause ?: e)
            } catch (e: ReflectiveOperationException) {
                Log.w(TAG, "TaskSnapshot.closeBuffer not available", e)
            }
        }
        if (bitmap != null) {
            try {
                val densityDpi = getDensityDpiMethod.invoke(snapshot) as Int
                if (densityDpi > 0 && bitmap.density != densityDpi) {
                    bitmap.density = densityDpi
                }
            } catch (e: InvocationTargetException) {
                Log.w(TAG, "Failed to read snapshot density", e.cause ?: e)
            } catch (e: ReflectiveOperationException) {
                Log.w(TAG, "TaskSnapshot.getDensityDpi not available", e)
            }
        }
        return bitmap
    }

    @Throws(RemoteException::class)
    private inline fun invokeSnapshotManager(block: (Any) -> TaskSnapshot?): TaskSnapshot? {
        return try {
            val manager = getInstanceMethod.invoke(null) ?: return null
            block(manager)
        } catch (e: InvocationTargetException) {
            val cause = e.cause
            if (cause is RemoteException) throw cause
            Log.w(TAG, "Failed to invoke TaskSnapshotManager", cause ?: e)
            null
        } catch (e: ReflectiveOperationException) {
            Log.w(TAG, "TaskSnapshotManager not available", e)
            null
        }
    }
}
