package app.lawnchair.compat

import android.os.IBinder
import android.os.RemoteException
import android.view.IWindowManager
import android.view.InputChannel
import java.lang.reflect.InvocationTargetException

object InputConsumerCompat {
    @JvmStatic
    @Throws(RemoteException::class)
    fun createInputConsumer(
        windowManager: IWindowManager,
        token: IBinder,
        name: String,
        displayId: Int,
    ): InputChannel {
        if (LawnchairQuickstepCompat.ATLEAST_CINNAMON_BUN) {
            try {
                val method = IWindowManager::class.java.getMethod(
                    "createInputConsumer",
                    IBinder::class.java,
                    String::class.java,
                    Int::class.java,
                )
                return method.invoke(windowManager, token, name, displayId) as InputChannel
            } catch (e: InvocationTargetException) {
                val cause = e.cause
                if (cause is RemoteException) throw cause
                throw RuntimeException("Failed to create input consumer", cause ?: e)
            } catch (e: ReflectiveOperationException) {
                throw RuntimeException("Failed to create input consumer", e)
            }
        }
        val inputChannel = InputChannel()
        windowManager.createInputConsumer(token, name, displayId, inputChannel)
        return inputChannel
    }
}
