package com.mobileagent.app.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mobileagent.core.model.SkillDefinition

/**
 * Prompts the user to fill or confirm runtime template parameters for a parameterized
 * zero-token macro skill before launching replay.
 */
@Composable
fun MacroParameterInputDialog(
    skill: SkillDefinition,
    onDismiss: () -> Unit,
    onConfirm: (Map<String, String>) -> Unit,
) {
    val parameters = skill.macroPlan?.parameters.orEmpty()
    val values = remember(skill.id) {
        mutableStateMapOf<String, String>().apply {
            parameters.forEach { param ->
                this[param.key] = param.defaultValue
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Bolt, contentDescription = null) },
        title = { Text("填写快捷宏参数 · ${skill.name}") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "零 Token 快路径重放（共 ${skill.macroPlan?.steps?.size ?: 0} 步），确认以下动态参数后立即执行：",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                parameters.forEach { param ->
                    OutlinedTextField(
                        value = values[param.key].orEmpty(),
                        onValueChange = { values[param.key] = it },
                        label = { Text("${param.label} ({{${param.key}}})") },
                        placeholder = if (param.defaultValue.isNotBlank()) {
                            { Text("默认：${param.defaultValue}") }
                        } else {
                            null
                        },
                        supportingText = if (param.description.isNotBlank()) {
                            { Text(param.description) }
                        } else {
                            null
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(values.toMap()) },
            ) {
                Text("立即执行")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}
