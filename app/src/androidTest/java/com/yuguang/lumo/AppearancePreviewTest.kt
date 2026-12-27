package com.yuguang.lumo

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yuguang.lumo.ui.prefs.ThemeMode
import com.yuguang.lumo.ui.settings.AppearanceChoice
import com.yuguang.lumo.ui.settings.AppearancePreview
import com.yuguang.lumo.ui.theme.AiTheme
import com.yuguang.lumo.ui.theme.Skin
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The preview uses only built-in examples. Never switch real aliases or write device preferences here. */
@RunWith(AndroidJUnit4::class)
class AppearancePreviewTest {
    @get:Rule val compose = createComposeRule()

    @Test fun switchingSamplesDoesNotChangeTheThemeAndUndoReturnsToSystem() {
        val initial = AppearanceChoice(Skin.Apple, ThemeMode.SYSTEM)
        var choice by mutableStateOf(initial)
        var previous by mutableStateOf<AppearanceChoice?>(null)
        compose.setContent {
            AiTheme(skin = choice.skin, darkTheme = choice.dark(false)) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    AppearancePreview(
                        choice = choice,
                        previous = previous,
                        pickedSceneId = null,
                        iconWarning = false,
                        onMode = {
                            previous = choice
                            choice = choice.copy(mode = it)
                        },
                        onUndo = {
                            choice = requireNotNull(previous)
                            previous = null
                        },
                        retryIcon = { error("No launcher action during a preview") },
                    )
                }
            }
        }
        compose.onNodeWithTag("appearance_chat_sample").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("appearance_tab_translate").performScrollTo().performClick()
        compose.onNodeWithTag("appearance_translation_sample").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(initial, choice) }
        compose.onNodeWithTag("appearance_mode_DARK").performScrollTo().performClick()
        compose.onNodeWithTag("appearance_mode_DARK").assertIsSelected()
        compose.onNodeWithTag("appearance_translation_sample").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("appearance_undo").performScrollTo().performClick()
        compose.onNodeWithTag("appearance_mode_SYSTEM").assertIsSelected()
        compose.runOnIdle { assertEquals(initial, choice) }
    }
}
