package dev.phoneagent.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Checks the installed application's merged manifest, not just the source XML. */
@RunWith(AndroidJUnit4::class)
class CameraPermissionInstrumentedTest {
    @Test
    fun cameraPermissionIsDeclaredInInstalledPackage() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        assertTrue(
            "Camera permission must be declared before Android can show the runtime dialog",
            info.requestedPermissions.orEmpty().contains(Manifest.permission.CAMERA),
        )
    }
}
