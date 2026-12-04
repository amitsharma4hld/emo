package com.amit.emopal.data.identity

import android.util.Log
import com.amit.emopal.core.Clock
import com.amit.emopal.core.DispatcherProvider
import com.amit.emopal.data.perception.FaceCrop
import com.amit.emopal.data.perception.MediaPipeCabinPerception
import com.amit.emopal.domain.identity.CabinIdentitySnapshot
import com.amit.emopal.domain.identity.CabinMember
import com.amit.emopal.domain.identity.FaceEmbedding
import com.amit.emopal.domain.identity.OccupantIdentity
import com.amit.emopal.domain.perception.OccupantZone
import com.amit.emopal.domain.ports.CabinIdentityPerception
import com.amit.emopal.domain.ports.CabinMemberRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Matches [FaceCrop]s from [MediaPipeCabinPerception]'s identity side-channel against enrolled
 * [CabinMember] embeddings. See [CabinIdentityPerception]'s KDoc for why this is a separate
 * interface from [com.amit.emopal.domain.ports.CabinPerception] rather than a change to it.
 *
 * On demand only: nothing is cropped or embedded until [identifyNow] is called (someone asked
 * EMO who's there). An earlier version re-embedded every face every 4s and kept a 30s presence
 * memory to ride out detection gaps — on-device that cost battery, and after a seat swap it kept
 * reporting the previous person. Looking only when asked is always current and needs no memory.
 */
@Singleton
class MediaPipeCabinIdentityPerception @Inject constructor(
    // The concrete class, not the CabinPerception port — same precedent
    // com.amit.emopal.data.capture.CameraXCaptureController already sets, see its own KDoc.
    private val cabinPerception: MediaPipeCabinPerception,
    private val memberRepository: CabinMemberRepository,
    private val engine: FaceEmbeddingEngine,
    private val dispatchers: DispatcherProvider,
    private val clock: Clock
) : CabinIdentityPerception {

    private val _snapshots = MutableStateFlow(CabinIdentitySnapshot.empty(0L))
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.default)
    private val identifyLock = Mutex()
    private var job: Job? = null

    @Volatile private var members: Map<String, CabinMember> = emptyMap()
    @Volatile private var embeddingCache: List<Pair<String, FaceEmbedding>> = emptyList()

    override fun observe(): Flow<CabinIdentitySnapshot> = _snapshots.asStateFlow()

    override suspend fun start() {
        if (job?.isActive == true) return
        embeddingCache = memberRepository.embeddingsSnapshot()
        // Re-read embeddings whenever members change (sampleCount is part of each row), so
        // someone enrolled mid-session is matchable without toggling recognition off and on.
        job = memberRepository.observeAll().onEach {
            members = it.associateBy(CabinMember::id)
            embeddingCache = memberRepository.embeddingsSnapshot()
        }.launchIn(scope)
    }

    override suspend fun stop() {
        job?.cancel()
        job = null
        cabinPerception.setIdentitySamplingEnabled(false)
        _snapshots.value = CabinIdentitySnapshot.empty(clock.now())
    }

    /**
     * Looks at the next [FRAMES_PER_LOOK] frames that contain a face (waiting up to
     * [LOOK_TIMEOUT_MS], since detection can miss a face for a moment) and names everyone found in
     * most of them — one blurry frame can't name someone. Votes are counted per *member*, not per
     * face: a face's index in MediaPipe's result isn't stable across frames once there are several
     * people, so tallying by index would mix two people's votes.
     */
    override suspend fun identifyNow(): CabinIdentitySnapshot = identifyLock.withLock {
        if (job?.isActive != true) return@withLock CabinIdentitySnapshot.empty(clock.now())
        // A cold camera needs time to open and settle its exposure before a face is usable.
        val lookTimeout = if (cabinPerception.isRunning()) LOOK_TIMEOUT_MS else COLD_LOOK_TIMEOUT_MS
        cabinPerception.withCameraForLook { look(lookTimeout) }
    }

    private suspend fun look(lookTimeout: Long): CabinIdentitySnapshot =
        withContext(dispatchers.default) {
            val startedAt = clock.now()
            val hits = mutableMapOf<String, Int>()
            val lastSeat = mutableMapOf<String, FaceCrop>()
            var frames = 0
            cabinPerception.setIdentitySamplingEnabled(true)
            try {
                withTimeoutOrNull(lookTimeout) {
                    cabinPerception.identityCrops()
                        .filter { crops -> crops.isNotEmpty() && crops.first().timestamp >= startedAt }
                        .take(FRAMES_PER_LOOK)
                        .collect { crops ->
                            frames++
                            for ((memberId, crop) in assign(crops)) {
                                hits[memberId] = (hits[memberId] ?: 0) + 1
                                lastSeat[memberId] = crop
                            }
                        }
                }
            } finally {
                cabinPerception.setIdentitySamplingEnabled(false)
            }

            val now = clock.now()
            val identified = hits.filter { (_, count) -> count > frames / 2 }.mapNotNull { (memberId, _) ->
                val member = members[memberId] ?: return@mapNotNull null
                val crop = lastSeat.getValue(memberId)
                OccupantIdentity(memberId, member.name, crop.zone, crop.trackingId, confidence = 1f, timestamp = now)
            }
            Log.d(TAG, "identifyNow: $frames frames in ${now - startedAt}ms -> " +
                identified.joinToString { it.name }.ifEmpty { "nobody" })
            CabinIdentitySnapshot(now, identified).also { _snapshots.value = it }
        }

    /** Matches the faces of one frame to members, closest pair first, each member at most once —
     *  two people in view can't both come out as the same person. A face whose best remaining
     *  member is over [MATCH_DISTANCE_THRESHOLD] stays unnamed. */
    private fun assign(crops: List<FaceCrop>): Map<String, FaceCrop> {
        val pairs = crops.flatMap { crop ->
            memberDistances(engine.embed(crop.bitmap)).map { (memberId, distance) -> Triple(crop, memberId, distance) }
        }.filter { it.third <= MATCH_DISTANCE_THRESHOLD }.sortedBy { it.third }
        val assigned = mutableMapOf<String, FaceCrop>()
        for ((crop, memberId, _) in pairs) {
            if (memberId in assigned || crop in assigned.values) continue
            assigned[memberId] = crop
        }
        Log.d(TAG, "frame: ${crops.size} faces -> " +
            assigned.entries.joinToString { (id, crop) -> "${members[id]?.name}@face${crop.trackingId}" }.ifEmpty { "none" })
        return assigned
    }

    /** Each member's closest stored sample to [embedding] — see this file's notice on
     *  `face_embedder.tflite`'s conventional distance metric. Cheap at family scale: a handful of
     *  members times a handful of samples each is a few dozen dot products, not worth indexing.
     *  [MATCH_DISTANCE_THRESHOLD] was recalibrated on-device (2026-10-19) with two enrolled
     *  members, once live frames were rotated upright: genuine matches landed at 0.42–0.61 (0.89
     *  at worst, mid seat-change), the other member at 0.97–1.21. The earlier 1.0 cutoff dated
     *  from sideways frames and let Ganesh match as Amit. */
    private fun memberDistances(embedding: FloatArray): Map<String, Float> {
        val perMember = embeddingCache
            .groupBy({ it.first }, { euclideanDistance(embedding, it.second.vector) })
            .mapValues { (_, distances) -> distances.min() }
        Log.d(TAG, "match: " + perMember.entries.sortedBy { it.value }
            .joinToString { (id, d) -> "${members[id]?.name}=${"%.2f".format(d)}" })
        return perMember
    }

    private fun euclideanDistance(a: FloatArray, b: FloatArray): Float {
        var sum = 0f
        for (i in a.indices) {
            val diff = a[i] - b[i]
            sum += diff * diff
        }
        return sqrt(sum)
    }

    private companion object {
        const val TAG = "CabinIdentity"
        const val FRAMES_PER_LOOK = 3
        const val LOOK_TIMEOUT_MS = 3_000L
        const val COLD_LOOK_TIMEOUT_MS = 6_000L
        const val MATCH_DISTANCE_THRESHOLD = 0.8f
    }
}
