package com.amit.emopal.data.repository

import android.content.Context
import com.amit.emopal.core.Clock
import com.amit.emopal.core.DispatcherProvider
import com.amit.emopal.data.local.CabinMemberDao
import com.amit.emopal.data.local.CabinMemberEmbeddingEntity
import com.amit.emopal.data.local.CabinMemberEntity
import com.amit.emopal.data.local.CabinMemberWithSampleCount
import com.amit.emopal.data.local.toByteArray
import com.amit.emopal.data.local.toFloatArray
import com.amit.emopal.data.sync.SyncTrigger
import com.amit.emopal.domain.identity.CabinMember
import com.amit.emopal.domain.identity.FaceEmbedding
import com.amit.emopal.domain.ports.CabinMemberRepository
import com.amit.emopal.domain.ports.FaceEmbedder
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

@Singleton
class CabinMemberRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: CabinMemberDao,
    private val faceEmbedder: FaceEmbedder,
    private val dispatchers: DispatcherProvider,
    private val clock: Clock,
    private val syncTrigger: SyncTrigger
) : CabinMemberRepository {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    // Mirrored into a StateFlow for the same reason PersonaController mirrors its setting — the
    // Settings toggle and the live matcher aren't the same screen, so a plain getter wouldn't let
    // the matcher react to a flip without polling.
    private val _recognitionEnabled =
        MutableStateFlow(prefs.getBoolean(KEY_RECOGNITION_ENABLED, DEFAULT_RECOGNITION_ENABLED))

    private val thumbnailsDir: File by lazy { File(context.filesDir, "cabin_members").apply { mkdirs() } }

    override fun observeAll(): Flow<List<CabinMember>> = dao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override suspend fun addMember(name: String, relationship: String?): CabinMember =
        withContext(dispatchers.io) {
            val now = clock.now()
            val entity = CabinMemberEntity(
                id = UUID.randomUUID().toString(),
                name = name,
                relationship = relationship,
                thumbnailPath = null,
                createdAt = now,
                updatedAt = now
            )
            dao.insertMember(entity)
            syncTrigger.poke()
            CabinMember(entity.id, entity.name, entity.relationship, 0, null, now, now)
        }

    override suspend fun rename(id: String, name: String, relationship: String?) = withContext(dispatchers.io) {
        dao.renameMember(id, name, relationship, clock.now())
        syncTrigger.poke()
    }

    override suspend fun addSample(memberId: String, imageUri: String): FaceEmbedder.Outcome {
        val outcome = faceEmbedder.embed(imageUri)
        if (outcome is FaceEmbedder.Outcome.Success) withContext(dispatchers.io) {
            dao.insertEmbedding(
                CabinMemberEmbeddingEntity(
                    id = UUID.randomUUID().toString(),
                    memberId = memberId,
                    vector = outcome.embedding.vector.toByteArray(),
                    createdAt = clock.now()
                )
            )
            // Only the first sample becomes the member's permanent thumbnail — later ones
            // contribute an embedding only, see CabinMemberRepository's KDoc. Every sample's crop
            // stays at outcome.croppedImagePath regardless (not deleted here): the enrollment
            // screen renders each one in its running "accepted so far" tally for the rest of that
            // session, and it's an ordinary cache-dir temp file either way, reclaimable by the OS.
            if (dao.thumbnailPath(memberId) == null) {
                val promoted = promoteToThumbnail(memberId, outcome.croppedImagePath)
                dao.setThumbnail(memberId, promoted, clock.now())
            }
            syncTrigger.poke() // faceRegistered may have turned true
        }
        return outcome
    }

    override suspend fun deleteMember(id: String) = withContext(dispatchers.io) {
        dao.thumbnailPath(id)?.let { File(it).delete() }
        dao.deleteMemberCascading(id)
        syncTrigger.poke()
    }

    override suspend fun embeddingsSnapshot(): List<Pair<String, FaceEmbedding>> = withContext(dispatchers.io) {
        dao.allEmbeddings().map { it.memberId to FaceEmbedding(it.vector.toFloatArray()) }
    }

    override fun observeRecognitionEnabled(): Flow<Boolean> = _recognitionEnabled.asStateFlow()

    override suspend fun setRecognitionEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_RECOGNITION_ENABLED, enabled).apply()
        _recognitionEnabled.value = enabled
    }

    /** Copies the embedder's cache-dir crop into this member's permanent, app-private slot — a
     *  member has exactly one thumbnail file, not one per sample, so "add another sample" doesn't
     *  quietly grow the app's storage forever. The source crop is left alone (not deleted): it's
     *  still the exact path the enrollment screen is showing in its "accepted so far" tally for
     *  the rest of that session — see [addSample]'s own comment. */
    private fun promoteToThumbnail(memberId: String, cropPath: String): String {
        val dest = File(thumbnailsDir, "$memberId.jpg")
        File(cropPath).copyTo(dest, overwrite = true)
        return dest.absolutePath
    }

    private fun CabinMemberWithSampleCount.toDomain() =
        CabinMember(id, name, relationship, sampleCount, thumbnailPath, createdAt, updatedAt)

    private companion object {
        const val PREFS_NAME = "cabin_member_state"
        const val KEY_RECOGNITION_ENABLED = "recognition_enabled"
        const val DEFAULT_RECOGNITION_ENABLED = false
    }
}
