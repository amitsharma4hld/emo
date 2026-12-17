package com.amit.emopal.presentation.cabinmembers

import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.outlined.AddAPhoto
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.ui.text.style.TextOverflow
import com.amit.emopal.presentation.components.EmoCard
import com.amit.emopal.presentation.components.EmoPill
import com.amit.emopal.presentation.components.EmoTopBar
import com.amit.emopal.presentation.components.InitialAvatar
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amit.emopal.domain.identity.CabinMember

/** Local, nav-library-free sub-flow — the same pattern [com.amit.emopal.MainActivity] uses at the
 *  top level, scoped down to just this feature so enrollment doesn't need its own top-level flag. */
private sealed interface EnrollTarget {
    data object NewMember : EnrollTarget
    data class AddSamples(val member: CabinMember) : EnrollTarget
}

@Composable
fun CabinMembersRoute(
    viewModel: CabinMembersViewModel = hiltViewModel(),
    onOpenPlans: () -> Unit,
    onBack: () -> Unit
) {
    val members by viewModel.members.collectAsStateWithLifecycle()
    val needsFace by viewModel.needsFace.collectAsStateWithLifecycle()
    var enrollTarget by remember { mutableStateOf<EnrollTarget?>(null) }
    // System back: out of an enrollment to the list, out of the list to Settings. Without it the
    // gesture fell through to the Activity and closed the app.
    BackHandler { if (enrollTarget != null) enrollTarget = null else onBack() }

    when (val target = enrollTarget) {
        null -> CabinMembersScreen(
            members = members,
            needsFace = needsFace,
            onAddMember = { enrollTarget = EnrollTarget.NewMember },
            onAddSamples = { member -> enrollTarget = EnrollTarget.AddSamples(member) },
            onRename = viewModel::rename,
            onDelete = viewModel::delete,
            onBack = onBack
        )
        EnrollTarget.NewMember -> EnrollMemberRoute(existingMember = null, onOpenPlans = onOpenPlans, onDone = { enrollTarget = null })
        is EnrollTarget.AddSamples -> EnrollMemberRoute(existingMember = target.member, onOpenPlans = onOpenPlans, onDone = { enrollTarget = null })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CabinMembersScreen(
    members: List<CabinMember>,
    needsFace: Set<String> = emptySet(),
    onAddMember: () -> Unit,
    onAddSamples: (CabinMember) -> Unit,
    onRename: (CabinMember, String, String?) -> Unit,
    onDelete: (CabinMember) -> Unit,
    onBack: () -> Unit
) {
    var editing by remember { mutableStateOf<CabinMember?>(null) }
    var confirmDelete by remember { mutableStateOf<CabinMember?>(null) }

    editing?.let { member ->
        RenameDialog(
            member = member,
            onDismiss = { editing = null },
            onConfirm = { name, relationship -> onRename(member, name, relationship); editing = null }
        )
    }
    confirmDelete?.let { member ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Forget ${member.name}?") },
            text = { Text("Their photos and face data are deleted from this phone. This can't be undone.") },
            confirmButton = {
                TextButton(onClick = { onDelete(member); confirmDelete = null }) { Text("Forget") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Keep") } }
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { EmoTopBar(title = "Cabin members", onBack = onBack) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onAddMember,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                icon = { Icon(Icons.Default.PersonAdd, contentDescription = null) },
                text = { Text("Add cabin member", style = MaterialTheme.typography.labelLarge) }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "header") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (members.isEmpty()) "Nobody enrolled yet" else "${members.size} enrolled",
                        style = MaterialTheme.typography.titleMedium
                    )
                    EmoCard(color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f), border = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            Text(
                                "Face data stays on this phone — nothing is uploaded to the cloud.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                    if (members.isEmpty()) {
                        Text(
                            "Add a member and EMO can tell who's in the cabin.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            items(members, key = { it.id }) { member ->
                MemberRow(
                    member = member,
                    needsFace = member.id in needsFace,
                    onRename = { editing = member },
                    onAddSamples = { onAddSamples(member) },
                    onDelete = { confirmDelete = member }
                )
            }
        }
    }
}

@Composable
private fun MemberRow(member: CabinMember, needsFace: Boolean, onRename: () -> Unit, onAddSamples: () -> Unit, onDelete: () -> Unit) {
    // Name and details get the full width; the actions sit underneath. With all three buttons
    // on the same row the name column was squeezed to a letter or two per line.
    EmoCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MemberThumbnail(member.thumbnailPath, member.name)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        member.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    member.relationship?.takeIf { it.isNotBlank() }?.let { EmoPill(it.uppercase()) }
                }
                Text(
                    "${member.sampleCount} photo${if (member.sampleCount == 1) "" else "s"}" +
                        if (needsFace) " · Face not on this phone" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (needsFace) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Row {
            TextButton(onClick = onAddSamples) {
                Icon(Icons.Outlined.AddAPhoto, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (needsFace) "Register face" else "Add photo")
            }
            TextButton(onClick = onRename) { Text("Rename") }
            TextButton(onClick = onDelete) { Text("Forget", color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun MemberThumbnail(path: String?, name: String, modifier: Modifier = Modifier) {
    val bitmap = remember(path) { path?.let { BitmapFactory.decodeFile(it)?.asImageBitmap() } }
    Box(
        modifier = modifier.size(48.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            InitialAvatar(name, size = 48.dp)
        }
    }
}

@Composable
private fun RenameDialog(member: CabinMember, onDismiss: () -> Unit, onConfirm: (String, String?) -> Unit) {
    var name by remember { mutableStateOf(member.name) }
    var relationship by remember { mutableStateOf(member.relationship.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit") },
        text = {
            Column {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") })
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = relationship,
                    onValueChange = { relationship = it },
                    label = { Text("Relationship (optional)") }
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = { onConfirm(name.trim(), relationship.trim().ifBlank { null }) }
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
