package com.amit.emopal.data.device

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.util.Log
import androidx.core.content.ContextCompat
import com.amit.emopal.domain.model.ContactMatch
import com.amit.emopal.domain.ports.ContactDirectory
import com.amit.emopal.core.DispatcherProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Phone numbers via [Phone.CONTENT_FILTER_URI], which matches the start of any word in a contact's
 * name — "Rahul" finds "Rahul Sharma" and "Dr Rahul", the way a person expects "call Rahul" to
 * behave. One row comes back per *number*, so they're folded to one [ContactMatch] per contact here.
 */
@Singleton
class AndroidContactDirectory @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dispatchers: DispatcherProvider
) : ContactDirectory {

    override fun hasAccess(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED

    override suspend fun find(name: String): List<ContactMatch> = withContext(dispatchers.io) {
        if (!hasAccess() || name.isBlank()) return@withContext emptyList()
        val uri = Uri.withAppendedPath(Phone.CONTENT_FILTER_URI, Uri.encode(name.trim()))
        val projection = arrayOf(
            Phone.CONTACT_ID, Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER,
            Phone.TYPE, Phone.LABEL, Phone.IS_SUPER_PRIMARY
        )
        val rows = mutableListOf<Row>()
        runCatching {
            context.contentResolver.query(uri, projection, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val number = c.getString(2) ?: continue
                    rows += Row(
                        contactId = c.getLong(0),
                        name = c.getString(1) ?: number,
                        number = number,
                        type = c.getInt(3),
                        label = Phone.getTypeLabel(context.resources, c.getInt(3), c.getString(4)).toString(),
                        superPrimary = c.getInt(5) != 0
                    )
                }
            }
        }.onFailure { Log.w(TAG, "contact query failed", it) }

        rows.groupBy { it.contactId }.values
            .map { numbers ->
                val best = numbers.firstOrNull { it.superPrimary }
                    ?: numbers.firstOrNull { it.type == Phone.TYPE_MOBILE }
                    ?: numbers.first()
                ContactMatch(best.name, best.number, best.label)
            }
            // Duplicate contacts (same person synced from two accounts) shouldn't read as ambiguity.
            .distinctBy { it.name.lowercase() }
            .take(MAX_MATCHES)
            .also { Log.d(TAG, "find(\"$name\") -> ${it.size} match(es)") }
    }

    private data class Row(
        val contactId: Long,
        val name: String,
        val number: String,
        val type: Int,
        val label: String?,
        val superPrimary: Boolean
    )

    private companion object {
        const val TAG = "ContactDirectory"
        const val MAX_MATCHES = 5
    }
}
