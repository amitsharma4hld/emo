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
import com.amit.emopal.domain.identity.MemberSample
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
            val sampleId = UUID.randomUUID().toString()
            dao.insertEmbedding(
                CabinMemberEmbeddingEntity(
                    id = sampleId,
                    memberId = memberId,
                    vector = outcome.embedding.vector.toByteArray(),
                    createdAt = clock.now()
                )
            )
            // Every sample keeps a copy of its face crop (a few KB) in the member's own folder,
            // named after the sample, so Add photos can show, delete and retake each one later.
            // Only the first sample also becomes the member's thumbnail.
            runCatching { keepSamplePhoto(memberId, sampleId, outcome.croppedImagePath) }
            if (dao.thumbnailPath(memberId) == null) {
                val promoted = promoteToThumbnail(memberId, outcome.croppedImagePath)
                dao.setThumbnail(memberId, promoted, clock.now())
            }
            syncTrigger.poke() // faceRegistered may have turned true
        }
        return outcome
    }

    override suspend fun samples(memberId: String): List<MemberSample> = withContext(dispatchers.io) {
        dao.embeddingIds(memberId).map { id ->
            val photo = samplePhoto(memberId, id)
            if (photo.exists()) MemberSample(id, photo.absolutePath, photo.lastModified()) else MemberSample(id, null)
        }
    }

    override suspend fun deleteSample(memberId: String, sampleId: String) = withContext(dispatchers.io) {
        val photo = samplePhoto(memberId, sampleId)
        val wasThumbnail = isThumbnail(memberId, photo)
        dao.deleteEmbedding(memberId, sampleId)
        photo.delete()
        val now = clock.now()
        if (dao.embeddingCount(memberId) == 0) {
            dao.thumbnailPath(memberId)?.let { File(it).delete() }
            dao.clearThumbnail(memberId, now)
        } else if (wasThumbnail) {
            // The face on the member list was this photo: show the oldest remaining picture instead.
            dao.embeddingIds(memberId).map { samplePhoto(memberId, it) }.firstOrNull { it.exists() }?.let { next ->
                dao.setThumbnail(memberId, promoteToThumbnail(memberId, next.absolutePath), now)
            }
        }
        syncTrigger.poke() // faceRegistered may have turned false
    }

    override suspend fun replaceSample(memberId: String, sampleId: String, imageUri: String): FaceEmbedder.Outcome {
        val outcome = faceEmbedder.embed(imageUri)
        if (outcome is FaceEmbedder.Outcome.Success) withContext(dispatchers.io) {
            val photo = samplePhoto(memberId, sampleId)
            val wasThumbnail = isThumbnail(memberId, photo)
            if (dao.updateEmbeddingVector(memberId, sampleId, outcome.embedding.vector.toByteArray()) == 0) return@withContext
            runCatching { keepSamplePhoto(memberId, sampleId, outcome.croppedImagePath) }
            if (wasThumbnail || dao.thumbnailPath(memberId) == null) {
                dao.setThumbnail(memberId, promoteToThumbnail(memberId, outcome.croppedImagePath), clock.now())
            }
            syncTrigger.poke()
        }
        return outcome
    }

    override suspend fun deleteMember(id: String) = withContext(dispatchers.io) {
        dao.thumbnailPath(id)?.let { File(it).delete() }
        samplesDir(id).deleteRecursively()
        dao.deleteMemberCascading(id)
        syncTrigger.poke()
    }

    private fun samplePhoto(memberId: String, sampleId: String) = File(samplesDir(memberId), "$sampleId.jpg")

    /** The member's thumbnail is a copy, not a link, so compare the bytes. */
    private suspend fun isThumbnail(memberId: String, photo: File): Boolean {
        val thumb = dao.thumbnailPath(memberId)?.let(::File) ?: return false
        return thumb.exists() && photo.exists() && thumb.length() == photo.length() &&
            thumb.readBytes().contentEquals(photo.readBytes())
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

    /** `cabin_members/<memberId>/`: one crop per sample, under the folder the account wipe and
     *  [deleteMember] already clear. */
    private fun samplesDir(memberId: String) = File(thumbnailsDir, memberId)

    private fun keepSamplePhoto(memberId: String, sampleId: String, cropPath: String) {
        samplesDir(memberId).mkdirs()
        File(cropPath).copyTo(samplePhoto(memberId, sampleId), overwrite = true)
    }

    private fun CabinMemberWithSampleCount.toDomain() =
        CabinMember(id, name, relationship, sampleCount, thumbnailPath, createdAt, updatedAt)

    private companion object {
        const val PREFS_NAME = "cabin_member_state"
        const val KEY_RECOGNITION_ENABLED = "recognition_enabled"
        const val DEFAULT_RECOGNITION_ENABLED = false
    }
}
