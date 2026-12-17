package com.amit.emopal.presentation.cabinmembers

import androidx.activity.compose.BackHandler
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
        topBar = {
            TopAppBar(
                title = { Text("Cabin members") },
                navigationIcon = { TextButton(onClick = onBack) { Text("← Back") } }
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = onAddMember) { Icon(Icons.Default.Add, contentDescription = "Add member") }
        }
    ) { padding ->
        if (members.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text(
                    "Nobody enrolled yet. Add a member and EMO can tell who's in the cabin.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(32.dp)
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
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
}

@Composable
private fun MemberRow(member: CabinMember, needsFace: Boolean, onRename: () -> Unit, onAddSamples: () -> Unit, onDelete: () -> Unit) {
    // Name and details get the full width; the actions sit underneath. With all three buttons
    // on the same row the name column was squeezed to a letter or two per line.
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MemberThumbnail(member.thumbnailPath)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(member.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
            Text(
                listOfNotNull(member.relationship, "${member.sampleCount} photo${if (member.sampleCount == 1) "" else "s"}")
                    .joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
            if (needsFace) {
                TextButton(onClick = onAddSamples) {
                    Text("Face not on this phone — Register face", color = MaterialTheme.colorScheme.error)
                }
            }
            Row {
                TextButton(onClick = onAddSamples) { Text("Add photo") }
                TextButton(onClick = onRename) { Text("Rename") }
                TextButton(onClick = onDelete) { Text("Forget") }
            }
        }
    }
}

@Composable
private fun MemberThumbnail(path: String?, modifier: Modifier = Modifier) {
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
            Icon(Icons.Default.Person, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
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
