package app.morphe.patches.nova.privatespace

import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.resourceXml
import app.morphe.patches.nova.shared.Constants.COMPATIBILITY_NOVA

val privateSpacePatch = patch(
    name = "Private Space support",
    description = "Declares ACCESS_HIDDEN_PROFILES so Nova can see " +
        "Private Space apps in the drawer.",
) {
    compatibleWith(COMPATIBILITY_NOVA)

    execute {
        resourceXml("AndroidManifest.xml").use { manifest ->
            if (
                manifest.elements("uses-permission").none {
                    it.attribute("android:name") ==
                        "android.permission.ACCESS_HIDDEN_PROFILES"
                }
            ) {
                manifest.root.appendChild("uses-permission") {
                    setAttribute(
                        "android:name",
                        "android.permission.ACCESS_HIDDEN_PROFILES"
                    )
                }
            }
        }
    }
}
