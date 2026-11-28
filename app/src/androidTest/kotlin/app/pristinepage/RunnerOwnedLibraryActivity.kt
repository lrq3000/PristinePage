package app.pristinepage

import android.content.Intent
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.rules.ExternalResource
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** The cold witness owns one new task in the instrumented application. Never start AndroidX Test's companion Activity. */
internal class RunnerOwnedLibraryActivity<A : ComponentActivity>(
    private val type: Class<A>, private val finishWithInstrumentation: Boolean = false, private val waitForExactResume: Boolean = false,
) : ExternalResource() {
    private var host: A? = null
    val activity: A get() = checkNotNull(host)

    override fun before() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val start = Intent(instrumentation.targetContext, type)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        val launched = if (waitForExactResume) launchToResume(start) else checkNotNull(type.cast(instrumentation.startActivitySync(start)))
        host = launched
        check(launched.packageName == instrumentation.targetContext.packageName && launched.componentName == start.component)
    }

    /** Match the resumed instance from this exact launch instead of waiting for AndroidX's process-wide launch/idle handshake. */
    private fun launchToResume(start: Intent): A {
        check(Looper.myLooper() != Looper.getMainLooper())
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val tokenKey = "app.pristinepage.test.EXACT_ACTIVITY_LAUNCH"
        val token = UUID.randomUUID().toString()
        start.putExtra(tokenKey, token)
        val instance = AtomicReference<A>()
        val resumed = CountDownLatch(1)
        val callbacks = ActivityLifecycleMonitorRegistry.getInstance()
        val observer = ActivityLifecycleCallback { activity, stage ->
            if (stage == Stage.RESUMED && type.isInstance(activity) && activity.componentName == start.component &&
                activity.intent.getStringExtra(tokenKey) == token && instance.compareAndSet(null, type.cast(activity))) {
                resumed.countDown()
            }
        }
        try {
            instrumentation.runOnMainSync {
                callbacks.addLifecycleCallback(observer)
                instrumentation.targetContext.startActivity(start)
            }
            check(resumed.await(30, TimeUnit.SECONDS)) { "The exact runner-owned Activity did not resume" }
            return checkNotNull(instance.get())
        } finally {
            instrumentation.runOnMainSync { callbacks.removeLifecycleCallback(observer) }
        }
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
            check(destroyed.await(8, TimeUnit.SECONDS)) { "The exact runner-owned Activity did not report destruction" }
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
