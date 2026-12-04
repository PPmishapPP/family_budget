package ru.mishapp.budget.ui.payments

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import java.time.LocalDate
import org.junit.Rule
import org.junit.Test
import ru.mishapp.budget.domain.PaymentRule
import ru.mishapp.budget.domain.RuleType

/**
 * Регрессия: поле даты только для чтения раньше перехватывало нажатие,
 * из-за чего календарь не открывался и дату платежа нельзя было изменить.
 */
class RuleEditorDateFieldTest {

    @get:Rule
    val compose = createComposeRule()

    private val rule = PaymentRule(
        id = 1,
        name = "Аренда",
        sum = -10_000,
        type = RuleType.MONTHLY,
        pass = 0,
        nextDay = LocalDate.of(2026, 12, 10),
        endDate = null,
    )

    @Test
    fun tapOnNextPaymentDateOpensDatePicker() {
        compose.setContent {
            MaterialTheme {
                RuleEditorSheet(
                    rule = rule,
                    submitting = false,
                    serverError = null,
                    onDismiss = {},
                    onSave = {},
                )
            }
        }

        compose
            .onNode(hasContentDescription("Следующий платёж", substring = true))
            .performClick()

        compose.onNodeWithText("ОК").assertExists()
    }

    @Test
    fun pickedDateIsShownInField() {
        compose.setContent {
            MaterialTheme {
                RuleEditorSheet(
                    rule = rule,
                    submitting = false,
                    serverError = null,
                    onDismiss = {},
                    onSave = {},
                )
            }
        }

        compose
            .onNode(hasContentDescription("Следующий платёж", substring = true))
            .performClick()

        compose.onNode(hasText("15", substring = true) and hasClickAction()).performClick()
        compose.onNodeWithText("ОК").performClick()

        compose
            .onNode(hasContentDescription("Следующий платёж: 15.12.2026"))
            .assertExists()
    }
}
