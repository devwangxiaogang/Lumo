package com.yuguang.lumo

import com.yuguang.lumo.ui.prefs.ThemeMode
import com.yuguang.lumo.ui.settings.AppearanceChoice
import com.yuguang.lumo.ui.theme.IconSwitcher
import com.yuguang.lumo.ui.theme.SceneryCatalog
import com.yuguang.lumo.ui.theme.Skin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppearanceChoiceTest {
    @Test fun explicitBrightnessAndSystemModeAreIndependentOfSkin() {
        Skin.entries.forEach { skin ->
            for (systemDark in listOf(true, false)) {
                assertEquals(systemDark, AppearanceChoice(skin, ThemeMode.SYSTEM).dark(systemDark))
                assertTrue(AppearanceChoice(skin, ThemeMode.DARK).dark(systemDark))
                assertFalse(AppearanceChoice(skin, ThemeMode.LIGHT).dark(systemDark))
            }
        }
    }

    @Test fun fixedArtIsUsedOnlyWhenItBelongsToThisSkin() {
        val ink = SceneryCatalog.allFor(Skin.Lumos).last()
        val sky = SceneryCatalog.allFor(Skin.Arcane).first()
        val choice = AppearanceChoice(Skin.Lumos, ThemeMode.DARK)
        for (translate in listOf(true, false)) {
            assertEquals(ink, choice.scene(ink.id, translate))
            assertEquals(Skin.Lumos, choice.scene(sky.id, translate)?.skin)
            assertEquals(Skin.Arcane, choice.copy(skin = Skin.Arcane).scene(ink.id, translate)?.skin)
            assertNull(choice.copy(skin = Skin.Apple).scene(sky.id, translate))
        }
    }

    @Test fun launcherCanNeverDisableTheOriginalBeforeTheNewIconWorks() {
        val log = mutableListOf<String>()
        val active = mutableSetOf("old")
        val result = IconSwitcher.switchLauncher("new", "old", { it in active }) { alias, enabled ->
            log += "$alias $enabled"
            if (enabled) active.add(alias) else active.remove(alias)
            assertTrue(active.isNotEmpty())
            true
        }
        assertTrue(result)
        assertEquals(listOf("new true", "old false"), log)
        assertEquals(setOf("new"), active)
        assertTrue(IconSwitcher.switchLauncher("new", "old", { it in active }) { _, _ ->
            error("Both aliases already match")
        })
    }

    @Test fun failedOrUnconfirmedActivationLeavesWorkingLauncherUntouched() {
        for (reportedSuccess in listOf(true, false)) {
            val writes = mutableListOf<String>()
            val ok = IconSwitcher.switchLauncher("new", "old", { it == "old" }) { key, _ ->
                writes += key
                reportedSuccess
            }
            assertFalse(ok)
            assertEquals(listOf("new"), writes)
        }
        assertFalse(IconSwitcher.switchLauncher("new", "old", {
            if (it == "new") true else null
        }) { _, _ -> error("Unknown state must not trigger disable") })
    }
}
