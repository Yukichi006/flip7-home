package io.github.yukichi006.fliphome

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.os.Process
import android.os.UserHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * 新しく入れたアプリが、アプリ一覧に出るか。
 * Android からの「アプリが入った」の知らせは、ホーム画面が裏で眠っている間に取りこぼすことがある。
 * 知らせが届かなくても、ホーム画面に戻ったとき（[AppRepository.refreshIfChanged]）に読み直して一覧に出るか。
 */
@RunWith(RobolectricTestRunner::class)
class AppRepositoryTest {
    private val user: UserHandle = Process.myUserHandle()
    private val launcherApps = T.app.getSystemService(LauncherApps::class.java)!!

    /** ランチャーに出るアプリ 1 つを作る（Android の中で作る形なので、作り方を探して作る）。 */
    private fun activity(pkg: String, label: String, sourceDir: String = "/data/app/$pkg/base.apk"): LauncherActivityInfo {
        val info = ActivityInfo().apply {
            packageName = pkg
            name = "$pkg.Main"
            nonLocalizedLabel = label
            applicationInfo = ApplicationInfo().apply {
                packageName = pkg
                this.sourceDir = sourceDir
                nonLocalizedLabel = label
            }
        }
        val ctors = LauncherActivityInfo::class.java.declaredConstructors
        // 古い作り：(Context, ActivityInfo, UserHandle)
        ctors.firstOrNull { it.parameterTypes.contentEquals(arrayOf(Context::class.java, ActivityInfo::class.java, UserHandle::class.java)) }?.let {
            it.isAccessible = true
            return it.newInstance(T.app, info, user) as LauncherActivityInfo
        }
        // 新しい作り：(Context, LauncherActivityInfoInternal)。中身の作りも版で違うので、分かる引数だけ渡す
        val internalClass = Class.forName("android.content.pm.LauncherActivityInfoInternal")
        val internal = internalClass.declaredConstructors.sortedByDescending { it.parameterCount }.firstNotNullOf { c ->
            val args = c.parameterTypes.map { t ->
                when (t) {
                    ActivityInfo::class.java -> info
                    UserHandle::class.java -> user
                    else -> null
                }
            }
            if (ActivityInfo::class.java !in c.parameterTypes) return@firstNotNullOf null
            c.isAccessible = true
            runCatching { c.newInstance(*args.toTypedArray()) }.getOrNull()
        }
        val ctor = ctors.first { it.parameterTypes.contentEquals(arrayOf(Context::class.java, internalClass)) }
        ctor.isAccessible = true
        return ctor.newInstance(T.app, internal) as LauncherActivityInfo
    }

    private fun install(a: LauncherActivityInfo) = shadowOf(launcherApps).addActivity(user, a)

    @Test
    fun 知らせを取りこぼしても_ホーム画面に戻ったら新しいアプリが一覧に出る() {
        T.freshStore()
        install(activity("com.example.first", "最初のアプリ"))
        val repo = AppRepository(T.app)
        repo.start()
        assertEquals(listOf("com.example.first"), repo.apps.map { it.component.packageName })

        var notified = 0
        repo.addListener { notified++ }

        // 新しいアプリが入った。でも、知らせは届かなかった（裏で眠っていた）
        install(activity("com.example.newapp", "新しいアプリ"))
        T.idle()
        assertFalse("知らせが届かなければ、まだ一覧は古いまま", repo.apps.any { it.component.packageName == "com.example.newapp" })

        // ホーム画面に戻った
        assertTrue("顔ぶれが変わったので読み直す", repo.refreshIfChanged())
        assertTrue("新しいアプリが一覧に出る", repo.apps.any { it.component.packageName == "com.example.newapp" })
        assertTrue("新しいアプリは、保存に使う目印で探せる（ホーム画面に置ける）", repo.find(repo.apps.first { it.component.packageName == "com.example.newapp" }.key) != null)
        assertEquals("ホーム画面とアプリ一覧に、描き直しを知らせる", 1, notified)

        // 何も変わっていなければ、読み直さない（ホーム画面に戻るたびに重くならないように）
        assertFalse(repo.refreshIfChanged())
        assertEquals(1, notified)
        repo.stop()
    }
}
