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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
    onRejectionShown: () -> Unit,
    onOpenPlans: () -> Unit,
    onDone: () -> Unit
) {
    var showCamera by remember { mutableStateOf(false) }
    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(MAX_GALLERY_PICK)
    ) { uris -> uris.forEach { onPhotoCaptured(it.toString()) } }

    if (showCamera) {
        EnrollCameraCapture(
            onCaptured = { uri -> onPhotoCaptured(uri); showCamera = false },
            onCancel = { showCamera = false }
        )
        return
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
        if (state.savedSamples > 0) {
            "${state.totalSamples} photos (${state.savedSamples} saved earlier" +
                (if (state.acceptedSamples.isNotEmpty()) ", ${state.acceptedSamples.size} new)" else ")")
        } else {
            "${state.totalSamples} of ${EnrollUiState.MIN_SAMPLES}+ good photos"
        },
        style = MaterialTheme.typography.labelLarge
    )
    if (state.previewsMissing > 0) {
        Spacer(Modifier.height(4.dp))
        Text(
            "${state.previewsMissing} older ${if (state.previewsMissing == 1) "photo was" else "photos were"} " +
                "saved without a picture. EMO still uses ${if (state.previewsMissing == 1) "it" else "them"} to recognise ${state.name}.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    Spacer(Modifier.height(8.dp))
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(state.shownPhotos) { path -> SampleThumbnail(path) }
    }

    Spacer(Modifier.weight(1f))
    Button(onClick = onDone, enabled = state.canFinish, modifier = Modifier.fillMaxWidth()) {
        Text(if (state.canFinish) "Done" else "Add ${state.remaining} more")
    }
}

@Composable
private fun SampleThumbnail(path: String) {
    val bitmap = remember(path) { BitmapFactory.decodeFile(path)?.asImageBitmap() }
    Box(Modifier.size(64.dp).clip(RoundedCornerShape(8.dp))) {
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
