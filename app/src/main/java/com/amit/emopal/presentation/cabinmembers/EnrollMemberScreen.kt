package com.amit.emopal.presentation.cabinmembers

import androidx.compose.runtime.saveable.rememberSaveable
import java.util.UUID
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Face
import com.amit.emopal.domain.identity.MemberSample
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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

@Composable
fun EnrollMemberRoute(
    existingMember: CabinMember?,
    // A fresh ViewModel per visit. There's no nav back stack, so a plain hiltViewModel() is scoped to
    // the Activity and handed back the instance from the previous enrollment, which initFor() then
    // ignored: adding photos for Ankur showed Amit's name and photos (and saved to Amit's id).
    viewModel: EnrollMemberViewModel = hiltViewModel(key = rememberSaveable { UUID.randomUUID().toString() }),
    onOpenPlans: () -> Unit,
    onDone: () -> Unit
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(existingMember) { viewModel.initFor(existingMember) }
    EnrollMemberScreen(
        state = state,
        isNewMember = existingMember == null,
        onNameChange = viewModel::updateName,
        onRelationshipChange = viewModel::updateRelationship,
        onNext = viewModel::proceedToCapture,
        onPhotoCaptured = viewModel::submitPhoto,
        onReplacePhoto = viewModel::replacePhoto,
        onDeletePhoto = viewModel::deletePhoto,
        onRejectionShown = viewModel::dismissRejection,
        onOpenPlans = onOpenPlans,
        onDone = onDone
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EnrollMemberScreen(
    state: EnrollUiState,
    isNewMember: Boolean,
    onNameChange: (String) -> Unit,
    onRelationshipChange: (String) -> Unit,
    onNext: () -> Unit,
    onPhotoCaptured: (String) -> Unit,
    onReplacePhoto: (sampleId: String, uri: String) -> Unit = { _, _ -> },
    onDeletePhoto: (sampleId: String) -> Unit = {},
    onRejectionShown: () -> Unit,
    onOpenPlans: () -> Unit,
    onDone: () -> Unit
) {
    var showCamera by remember { mutableStateOf(false) }
    // The photo being replaced: set when the person taps a photo, so the next shot replaces it.
    var replacing by remember { mutableStateOf<MemberSample?>(null) }
    var askReplace by remember { mutableStateOf<MemberSample?>(null) }
    var askDelete by remember { mutableStateOf<MemberSample?>(null) }
    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(MAX_GALLERY_PICK)
    ) { uris -> uris.forEach { onPhotoCaptured(it.toString()) } }
    val replaceFromGallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val old = replacing
        replacing = null
        if (uri != null && old != null) onReplacePhoto(old.id, uri.toString())
    }

    if (showCamera) {
        EnrollCameraCapture(
            onCaptured = { uri ->
                val old = replacing
                replacing = null
                if (old != null) onReplacePhoto(old.id, uri) else onPhotoCaptured(uri)
                showCamera = false
            },
            onCancel = { replacing = null; showCamera = false }
        )
        return
    }

    askReplace?.let { sample ->
        AlertDialog(
            onDismissRequest = { askReplace = null },
            icon = { SampleThumbnail(sample, Modifier.size(72.dp)) },
            title = { Text("Retake this photo?") },
            text = { Text("The new photo takes its place. If EMO can't find one clear face in it, the old photo stays.") },
            confirmButton = {
                TextButton(onClick = { replacing = sample; askReplace = null; showCamera = true }) { Text("Take photo") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        replacing = sample
                        askReplace = null
                        replaceFromGallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }) { Text("Gallery") }
                    TextButton(onClick = { askReplace = null }) { Text("Cancel") }
                }
            }
        )
    }

    askDelete?.let { sample ->
        AlertDialog(
            onDismissRequest = { askDelete = null },
            icon = { SampleThumbnail(sample, Modifier.size(72.dp)) },
            title = { Text("Delete this photo?") },
            text = { Text("EMO stops using it to recognise ${state.name}. This can't be undone.") },
            confirmButton = {
                TextButton(onClick = { onDeletePhoto(sample.id); askDelete = null }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { askDelete = null }) { Text("Cancel") } }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (isNewMember) "Add member" else "Add photos") },
                navigationIcon = { TextButton(onClick = onDone) { Text("← Back") } }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).padding(20.dp)) {
            when (state.step) {
                EnrollStep.NAME_ENTRY ->
                    if (state.planCap != null) PlanFullStep(state.planCap, onOpenPlans)
                    else NameEntryStep(state, onNameChange, onRelationshipChange, onNext)
                EnrollStep.CAPTURE -> CaptureStep(
                    state = state,
                    onTakePhoto = { showCamera = true },
                    onPickFromGallery = { galleryLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    onRejectionShown = onRejectionShown,
                    onPhotoTapped = { askReplace = it },
                    onPhotoDelete = { askDelete = it },
                    onDone = onDone
                )
            }
        }
    }
}

@Composable
private fun PlanFullStep(cap: Int, onOpenPlans: () -> Unit) {
    Text("Your plan recognises up to $cap people. See plans to add more.", style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(20.dp))
    Button(onClick = onOpenPlans, modifier = Modifier.fillMaxWidth()) { Text("See plans") }
}

@Composable
private fun NameEntryStep(
    state: EnrollUiState,
    onNameChange: (String) -> Unit,
    onRelationshipChange: (String) -> Unit,
    onNext: () -> Unit
) {
    Text("Who is this?", style = MaterialTheme.typography.titleLarge)
    Spacer(Modifier.height(16.dp))
    OutlinedTextField(
        value = state.name,
        onValueChange = onNameChange,
        label = { Text("Name") },
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = state.relationship,
        onValueChange = onRelationshipChange,
        label = { Text("Relationship (optional)") },
        placeholder = { Text("Dad, Priya…") },
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(20.dp))
    Button(
        onClick = onNext,
        enabled = state.name.isNotBlank() && !state.isProcessing,
        modifier = Modifier.fillMaxWidth()
    ) { Text("Next") }
}

@Composable
private fun ColumnScope.CaptureStep(
    state: EnrollUiState,
    onTakePhoto: () -> Unit,
    onPickFromGallery: () -> Unit,
    onRejectionShown: () -> Unit,
    onPhotoTapped: (MemberSample) -> Unit,
    onPhotoDelete: (MemberSample) -> Unit,
    onDone: () -> Unit
) {
    Text(state.name, style = MaterialTheme.typography.titleLarge)
    Spacer(Modifier.height(4.dp))
    Text(
        "A few clear, solo photos — different angles or lighting help EMO recognise them more reliably.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(Modifier.height(16.dp))

    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        Button(onClick = onTakePhoto, enabled = !state.isProcessing, modifier = Modifier.weight(1f)) {
            Text("Take photo")
        }
        OutlinedButton(onClick = onPickFromGallery, enabled = !state.isProcessing, modifier = Modifier.weight(1f)) {
            Text("Choose from gallery")
        }
    }

    if (state.isProcessing) {
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
            Text("Checking that photo…", style = MaterialTheme.typography.bodySmall)
        }
    }

    state.rejectionMessage?.let { message ->
        Spacer(Modifier.height(12.dp))
        Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        LaunchedEffect(message) {
            kotlinx.coroutines.delay(3_000)
            onRejectionShown()
        }
    }

    Spacer(Modifier.height(20.dp))
    Text(
        if (state.canFinish) {
            "${state.totalSamples} photos" + (if (state.newThisVisit > 0) " (${state.newThisVisit} new)" else "")
        } else {
            "${state.totalSamples} of ${EnrollUiState.MIN_SAMPLES}+ good photos"
        },
        style = MaterialTheme.typography.labelLarge
    )
    if (state.samples.isNotEmpty()) {
        Spacer(Modifier.height(4.dp))
        Text(
            "Tap a photo to retake it, or × to delete it." +
                if (state.withoutPicture > 0) " \"No picture\" photos were saved before EMO kept pictures; EMO still uses them." else "",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    Spacer(Modifier.height(8.dp))
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 84.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.weight(1f).fillMaxWidth()
    ) {
        items(state.samples, key = { it.id }) { sample ->
            val editable = !state.isProcessing
            PhotoTile(
                sample = sample,
                onTap = if (editable) ({ onPhotoTapped(sample) }) else null,
                onDelete = if (editable) ({ onPhotoDelete(sample) }) else null
            )
        }
    }

    Spacer(Modifier.height(12.dp))
    Button(onClick = onDone, enabled = state.canFinish, modifier = Modifier.fillMaxWidth()) {
        Text(if (state.canFinish) "Done" else "Add ${state.remaining} more")
    }
}

/** One photo in the grid: tap to replace it, the small × in its corner to delete it. Photos that
 *  can't be edited (the old shared thumbnail) show neither. */
@Composable
private fun PhotoTile(sample: MemberSample, onTap: (() -> Unit)?, onDelete: (() -> Unit)?) {
    Box(Modifier.aspectRatio(1f)) {
        SampleThumbnail(
            sample,
            Modifier
                .fillMaxSize()
                .padding(top = 6.dp, end = 6.dp)
                .then(if (onTap != null) Modifier.clickable(onClickLabel = "Replace photo", onClick = onTap) else Modifier)
        )
        if (onDelete != null) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .clickable(onClick = onDelete)
                    .semantics { contentDescription = "Delete photo" },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun SampleThumbnail(sample: MemberSample, modifier: Modifier = Modifier.size(64.dp)) {
    val bitmap = remember(sample.photoPath, sample.photoVersion) {
        sample.photoPath?.let { BitmapFactory.decodeFile(it)?.asImageBitmap() }
    }
    Box(
        modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap == null) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Filled.Face, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("No picture", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        bitmap?.let {
            Image(
                bitmap = it,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

private const val MAX_GALLERY_PICK = 5
