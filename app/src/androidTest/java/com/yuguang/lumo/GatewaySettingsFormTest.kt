package com.yuguang.lumo

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yuguang.lumo.domain.model.GatewayConfig
import com.yuguang.lumo.ui.settings.GatewaySettingsForm
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GatewaySettingsFormTest {
    @get:Rule val compose = createComposeRule()

    @Test fun invalidInputNeverSilentlyLooksSavedAndValidIpCanBeSaved() {
        val saved = mutableStateOf(GatewayConfig())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val token = "lumo_" + "a".repeat(43)
        val origin = "https://192.0.2.1:9443"
        compose.setContent {
            MaterialTheme {
                GatewaySettingsForm(
                    saved = saved.value, saving = false, checking = false,
                    checkMessage = null, notice = null, secretsEncrypted = true,
                    onSave = { saved.value = it }, onCheck = {}, onClear = {}, onDismiss = {},
                )
            }
        }
        compose.onNodeWithTag("gateway_enable").performScrollTo().performClick()
        compose.onNodeWithTag("gateway_save").assertIsNotEnabled()
        compose.onNodeWithTag("gateway_origin").performScrollTo().performTextReplacement(origin + "/healthz")
        compose.onNodeWithTag("gateway_token").performScrollTo().performTextReplacement(token)
        compose.onNodeWithTag("gateway_save").assertIsNotEnabled()
        compose.onNodeWithTag("gateway_origin").performScrollTo().performTextReplacement(origin)
        compose.onNodeWithTag("gateway_save").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(GatewayConfig(true, origin, token), saved.value) }
        compose.onNodeWithTag("gateway_saved_status").assertTextEquals(
            context.getString(R.string.gateway_saved_mode, context.getString(R.string.gateway_mode_enabled))
        )
        compose.onNodeWithTag("gateway_enable").performScrollTo().performClick()
        compose.onNodeWithTag("gateway_save").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(GatewayConfig(false, origin, token), saved.value) }
        compose.onNodeWithTag("gateway_saved_status").assertTextEquals(
            context.getString(R.string.gateway_saved_mode, context.getString(R.string.gateway_mode_direct))
        )
    }
}
