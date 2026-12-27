package com.yuguang.lumo

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yuguang.lumo.domain.LibraryFilter
import com.yuguang.lumo.ui.list.ManagerHeader
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ManagerSearchTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun changingUsableHeightPreservesFocusInputAndSearchAction() {
        val compact = mutableStateOf(false)
        val query = mutableStateOf("")
        compose.setContent {
            Column {
                ManagerHeader(
                    compact = compact.value, query = query.value, filter = LibraryFilter.ALL,
                    busy = false, onClose = {}, onFilter = {}, onQuery = { query.value = it },
                )
            }
        }
        val field = compose.onNode(hasSetTextAction())
        field.performClick().assertIsFocused()
        // An IME can shrink the dialog before the first keystroke or during Pinyin composition.
        compose.runOnIdle { compact.value = true }
        field.assertIsFocused().performTextInput("周五")
        compose.runOnIdle { compact.value = false }
        field.assertIsFocused().performTextInput("演示")
        compose.runOnIdle { assertEquals("周五演示", query.value) }
        field.performImeAction()
        field.assertIsNotFocused()
        compose.runOnIdle { assertEquals("周五演示", query.value) }
        field.performTextClearance()
        compose.runOnIdle { assertEquals("", query.value) }
    }
}
