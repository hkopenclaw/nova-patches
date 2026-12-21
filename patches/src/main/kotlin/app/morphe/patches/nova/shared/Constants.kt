package app.morphe.patches.nova.shared

import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility

internal object Constants {
    val COMPATIBILITY_NOVA = Compatibility(
        name = "Nova Launcher",
        packageName = "com.teslacoilsw.launcher",
        apkFileType = ApkFileType.APK,
        appIconColor = 0xFF6D00,
        signatures = setOf(
            // Nova Launcher 8.1.6（用戶上載 APK）簽名證書 SHA-256，
            // 同 8.1.1 官方版同一簽名（androguard 核實）。
            "47f8423082f390616c1809262aa6df3a11449a7bd05800cedc3da6774bd4ee9b"
        ),
        targets = listOf(
            AppTarget(
                version = "81006 (8.1.6)",
                versionCode = 81006,
                minSdk = 26
            )
        )
    )
}
