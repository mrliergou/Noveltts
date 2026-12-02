package app.noveltts.ui.rules

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AssistChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

private val symbols = listOf(
    "|" to "或，分隔称呼", "()" to "分组", "[]" to "字符集合",
    "?" to "零次或一次", "+" to "一次或多次", "*" to "零次或多次",
    "." to "任意字符", "^" to "开头", "$" to "结尾", "\\" to "转义", "{}" to "重复次数",
)

internal fun TextFieldValue.insertRoleSymbol(symbol: String): TextFieldValue {
    val start = selection.min
    val end = selection.max
    val paired = symbol == "()" || symbol == "[]" || symbol == "{}"
    val insertion = if (paired) symbol.first() + text.substring(start, end) + symbol.last() else symbol
    val cursor = if (paired) TextRange(start + 1, end + 1) else TextRange(start + insertion.length)
    return TextFieldValue(text.replaceRange(start, end, insertion), cursor)
}

@Composable
internal fun RolePatternField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    regex: Boolean = true,
    hint: String = "例如 家老|学堂家老",
    error: String? = null,
) {
    val focus = remember { FocusRequester() }
    Column {
        OutlinedTextField(
            value = value, onValueChange = onValueChange,
            label = { Text(if (regex) "匹配表达式（正则）" else "匹配文本") },
            supportingText = { Text(error ?: hint) }, isError = error != null, singleLine = true,
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
        )
        if (regex) Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for ((symbol, meaning) in symbols) {
                AssistChip(
                    onClick = {
                        focus.requestFocus()
                        onValueChange(value.insertRoleSymbol(symbol))
                    },
                    label = { Text(symbol) },
                    modifier = Modifier.semantics { contentDescription = "插入 $symbol，$meaning" },
                )
            }
        }
    }
}
