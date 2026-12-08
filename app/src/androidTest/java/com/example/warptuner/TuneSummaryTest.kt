package com.example.warptuner

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TuneSummaryTest {
    @get:Rule val compose = createComposeRule()

    private val best = TuneResult("c01", Params(8, 55, 140), true, 134.0, 0.0, 17.0, emptyMap(), 40.0, "")
    private val note = "Endpoint: выбран сервер.\nПервый замер: успешно.\nВторой замер: успешно."

    @Test fun endpointNoteIsBelowTheAnimatedCard() {
        show(4.0)
        val cardEnd = compose.onNodeWithText("Значения усреднены", substring = true)
            .fetchSemanticsNode().boundsInRoot.bottom
        val noteStart = compose.onNodeWithText(note).fetchSemanticsNode().boundsInRoot.top
        assertTrue("Endpoint note must follow the card", noteStart >= cardEnd)
        compose.onNodeWithText("Лучший даёт 425% от этой скорости.").assertExists()
    }

    @Test fun nearZeroReferenceMeasurementsDoNotProducePercentages() {
        show(raw = 0.0014, base = best.copy(mbps = 0.01))
        compose.onNodeWithText("Замер слишком мал для сравнения", substring = true).assertExists()
        compose.onNodeWithText("Замер текущего конфига слишком мал", substring = true).assertExists()
        compose.onNodeWithText("Лучший даёт", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Найденный быстрее текущего на", substring = true).assertDoesNotExist()
    }

    private fun show(raw: Double, base: TuneResult? = null) {
        compose.setContent {
            MaterialTheme {
                Column(Modifier.width(310.dp)) {
                    AppearAnimated { SummaryCard(best, base, raw, note) }
                }
            }
        }
    }
}
