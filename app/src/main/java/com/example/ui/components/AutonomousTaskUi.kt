package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.*
import com.example.viewmodel.AutonomousTask
import com.example.viewmodel.AutonomousTaskStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskConfirmationSheet(
    task: AutonomousTask,
    onApprove: () -> Unit,
    onCancel: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onCancel,
        containerColor = AlphaCharcoal,
        contentColor = AlphaSoftWhite,
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = AlphaGray.copy(alpha = 0.5f))
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 10.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.VerifiedUser,
                    contentDescription = "Action Confirmation",
                    tint = AlphaGold,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Confirm Autonomous Action",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = AlphaSoftWhite
                    )
                    Text(
                        text = task.type.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = AlphaChampagneGold
                    )
                }
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = AlphaDeepBlack,
                border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.35f))
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = task.title,
                        fontWeight = FontWeight.SemiBold,
                        color = AlphaSoftWhite,
                        fontSize = 15.sp
                    )
                    Text(
                        text = task.description,
                        color = AlphaGray,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                    if (task.targetSummary.isNotBlank()) {
                        HorizontalDivider(color = AlphaHairline, modifier = Modifier.padding(vertical = 4.dp))
                        Text(
                            text = "Target: ${task.targetSummary}",
                            color = AlphaChampagneGold,
                            fontSize = 12.sp
                        )
                    }
                    Text(
                        text = task.permissionOrRiskNote,
                        color = AlphaGray,
                        fontSize = 11.sp
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("task_confirm_cancel_button"),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, AlphaHairline),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = AlphaSoftWhite)
                ) {
                    Text("Cancel", fontWeight = FontWeight.Medium)
                }
                Button(
                    onClick = onApprove,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("task_confirm_approve_button"),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AlphaGold,
                        contentColor = AlphaDeepBlack
                    )
                ) {
                    Text("Approve & Run", fontWeight = FontWeight.Bold)
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskCenterBottomSheet(
    taskQueue: List<AutonomousTask>,
    taskHistory: List<AutonomousTask>,
    onCancelTask: (String) -> Unit,
    onClearHistory: () -> Unit,
    onDismiss: () -> Unit
) {
    val timeFormat = SimpleDateFormat("hh:mm:ss a", Locale.getDefault())

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = AlphaCharcoal,
        contentColor = AlphaSoftWhite,
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = AlphaGray.copy(alpha = 0.5f))
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .padding(horizontal = 18.dp, vertical = 8.dp)
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.PlaylistPlay,
                        contentDescription = null,
                        tint = AlphaGold,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Autonomous Task Center",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = AlphaSoftWhite
                    )
                }
                if (taskHistory.isNotEmpty()) {
                    TextButton(
                        onClick = onClearHistory,
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Text("Clear History", color = AlphaChampagneGold, fontSize = 12.sp)
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            if (taskQueue.isEmpty() && taskHistory.isEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = AlphaDeepBlack,
                    border = BorderStroke(1.dp, AlphaHairline)
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Default.TaskAlt,
                            contentDescription = null,
                            tint = AlphaGold,
                            modifier = Modifier.size(34.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "No Active or Past Autonomous Tasks",
                            color = AlphaSoftWhite,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Consequential actions (live web search, sandbox code runs, cloud sync, or full data wipes) appear here with status, approval, and cancellation controls.",
                            color = AlphaGray,
                            fontSize = 12.sp
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (taskQueue.isNotEmpty()) {
                        item {
                            Text(
                                text = "ACTIVE QUEUE (${taskQueue.size})",
                                style = MaterialTheme.typography.labelSmall,
                                color = AlphaGold,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        items(taskQueue, key = { it.id }) { task ->
                            AutonomousTaskRow(
                                task = task,
                                timeStr = timeFormat.format(Date(task.updatedAtMs)),
                                canCancel = true,
                                onCancel = { onCancelTask(task.id) }
                            )
                        }
                    }

                    if (taskHistory.isNotEmpty()) {
                        item {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "TASK HISTORY (${taskHistory.size})",
                                style = MaterialTheme.typography.labelSmall,
                                color = AlphaChampagneGold,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        items(taskHistory, key = { it.id }) { task ->
                            AutonomousTaskRow(
                                task = task,
                                timeStr = timeFormat.format(Date(task.updatedAtMs)),
                                canCancel = false,
                                onCancel = {}
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
        }
    }
}

@Composable
private fun AutonomousTaskRow(
    task: AutonomousTask,
    timeStr: String,
    canCancel: Boolean,
    onCancel: () -> Unit
) {
    val statusColor = when (task.status) {
        AutonomousTaskStatus.SUCCEEDED -> AlphaSuccess
        AutonomousTaskStatus.FAILED -> AlphaError
        AutonomousTaskStatus.CANCELLED -> AlphaGray
        AutonomousTaskStatus.RUNNING -> AlphaGold
        AutonomousTaskStatus.QUEUED, AutonomousTaskStatus.AWAITING_CONFIRMATION -> AlphaChampagneGold
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("task_row_${task.id}"),
        shape = RoundedCornerShape(12.dp),
        color = AlphaDeepBlack,
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.4f))
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = task.title,
                    color = AlphaSoftWhite,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = statusColor.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = task.status.label,
                        color = statusColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "${task.type.label} • $timeStr",
                color = AlphaGray,
                fontSize = 11.sp
            )
            if (!task.resultSummary.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = task.resultSummary,
                    color = AlphaSoftWhite.copy(alpha = 0.85f),
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
            }
            if (canCancel) {
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("cancel_task_button"),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, AlphaError.copy(alpha = 0.6f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = AlphaError)
                ) {
                    Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Cancel Task", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
