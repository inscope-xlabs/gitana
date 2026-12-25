package com.inscopexlabs.gitana.bbranch.messaging

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.task.contract.messaging.MessageBlock
import com.inscopexlabs.gitana.task.contract.messaging.MessageCode
import com.inscopexlabs.gitana.task.contract.messaging.MessageReply
import com.inscopexlabs.gitana.task.contract.messaging.MessageStatus

/** The agent's messages for one task, with answer controls. */
@Composable
fun AgentMessagesSection(
    intake: AgentMessageIntake,
    readClipboard: () -> String?,
    copy: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val revision by intake.port.changes.collectAsState()
    val messages = remember(revision, intake.taskId) { intake.port.messages(intake.taskId) }
    var nothingToPaste by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("bbranch_messages"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.bbranch_messages_title),
            style = MaterialTheme.typography.titleSmall,
        )
        OutlinedButton(
            onClick = { nothingToPaste = !intake.offer(readClipboard()) },
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("bbranch_messages_paste"),
        ) {
            Text(stringResource(R.string.bbranch_messages_paste))
        }
        if (nothingToPaste) {
            Text(
                text = stringResource(R.string.bbranch_messages_none_in_clipboard),
                color = MaterialTheme.colorScheme.error,
            )
        }
        intake.error?.let { error ->
            Text(text = error.message, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { copy(MessageBlock.error(intake.taskId, error)) }) {
                Text(stringResource(R.string.bbranch_messages_copy_error))
            }
        }
        messages.forEach { message ->
            MessageCard(
                message = message,
                onAnswer = { intake.port.answer(intake.taskId, message.ref, it) },
                onDismiss = { intake.port.dismiss(intake.taskId, message.ref) },
            )
        }
        val answerable = messages.filter { it.code != MessageCode.NOTE }
        if (answerable.any { it.status != MessageStatus.PENDING }) {
            Button(
                onClick = {
                    copy(
                        MessageBlock.replies(
                            intake.taskId,
                            answerable.map { MessageReply(it.ref, it.status, it.answer) },
                        ),
                    )
                },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_messages_copy_replies"),
            ) {
                Text(stringResource(R.string.bbranch_messages_copy_replies))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MessageCard(
    message: AgentMessageView,
    onAnswer: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by rememberSaveable(message.ref) { mutableStateOf("") }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = message.code.toWire() + " " + message.ref + " · " + message.status.toWire(),
                style = MaterialTheme.typography.labelSmall,
            )
            Text(text = message.text, style = MaterialTheme.typography.bodyMedium)
            message.answer?.let {
                Text(text = stringResource(R.string.bbranch_messages_answer, it))
            }
            if (message.status != MessageStatus.PENDING) return@Column
            if (message.code == MessageCode.DECIDE) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    message.choices.forEach { choice ->
                        Button(onClick = { onAnswer(choice) }) { Text(choice) }
                    }
                }
            } else {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = { Text(stringResource(R.string.bbranch_messages_reply)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(onClick = { onAnswer(draft) }, enabled = draft.isNotBlank()) {
                    Text(stringResource(R.string.bbranch_messages_send))
                }
            }
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.bbranch_messages_dismiss))
            }
        }
    }
}
