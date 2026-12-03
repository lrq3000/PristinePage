package app.pristinepage

import android.content.Intent
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.ExternalResource
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The cold witness owns one new task in the instrumented application. Never start AndroidX Test's companion Activity. */
internal class RunnerOwnedLibraryActivity<A : ComponentActivity>(
    private val type: Class<A>, private val finishWithInstrumentation: Boolean = false,
) : ExternalResource() {
    private var host: A? = null
    val activity: A get() = checkNotNull(host)

    override fun before() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val start = Intent(instrumentation.targetContext, type)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        val launched = checkNotNull(type.cast(instrumentation.startActivitySync(start)))
        host = launched
        check(launched.packageName == instrumentation.targetContext.packageName && launched.componentName == start.component)
    }

    fun finishAndAwaitDestruction() {
        val owned = host ?: return
        check(Looper.myLooper() != Looper.getMainLooper())
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val destroyed = CountDownLatch(1)
        val exactInstance = LifecycleEventObserver { owner, event ->
            if (owner === owned && event == Lifecycle.Event.ON_DESTROY) destroyed.countDown()
        }
        try {
            instrumentation.runOnMainSync {
                if (owned.isDestroyed) {
                    destroyed.countDown()
                } else {
                    owned.lifecycle.addObserver(exactInstance)
                    if (!owned.isFinishing) {
                        // Only this new task, never a package-wide stop. The host independently proves process absence.
                        check(owned.isTaskRoot)
                        owned.finishAndRemoveTask()
                    }
                }
            }
            // On API 28 the task transition can take about 10 seconds before the exact Activity is destroyed.
            check(destroyed.await(15, TimeUnit.SECONDS)) { "The exact runner-owned Activity did not report destruction" }
            // Lifecycle dispatch can precede the return from onDestroy. Observe the platform flag on the next main-loop turn.
            instrumentation.runOnMainSync {
                check(owned.isDestroyed && owned.lifecycle.currentState == Lifecycle.State.DESTROYED) {
                    "The exact runner-owned Activity did not finish destruction"
                }
            }
        } finally {
            instrumentation.runOnMainSync {
                owned.lifecycle.removeObserver(exactInstance)
            }
        }
    }

    override fun after() {
        // The retained witness lets normal instrumentation termination end this test task. Its host must observe the exact PID and both packages gone before accepting or continuing.
        try { if (!finishWithInstrumentation) finishAndAwaitDestruction() } finally { host = null }
    }
}
