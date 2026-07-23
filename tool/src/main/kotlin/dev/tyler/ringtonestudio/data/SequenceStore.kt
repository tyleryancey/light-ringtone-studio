package dev.tyler.ringtonestudio.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.tyler.ringtonestudio.engine.Sequence
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private val DRAFT_KEY = stringPreferencesKey("draft_sequence")
private val DRAFT_ID_KEY = stringPreferencesKey("draft_id")
private val SAVED_KEY = stringPreferencesKey("saved_sequences")
private val json = Json { ignoreUnknownKeys = true }

const val MAX_SAVED_SEQUENCES = 12

@Serializable
data class SavedSequence(
    val id: String,
    val name: String,
    val sequence: Sequence,
    val filename: String,
    val updatedAt: Long,
)

// v1 persists two separate things. The "draft" is an anonymous scratch buffer — whatever's
// currently on the grid — that only exists to survive process death while Composer is open; it
// carries no identity of its own. A SavedSequence only comes into being when Export commits a
// named draft to the list below, and further Composer edits after that point stay in the draft
// slot (not the saved entry) until the user re-exports — Home always reflects the last *exported*
// version of something, not every keystroke. See CLAUDE.md's M2/M3 notes for why NEW no longer
// resumes an old draft now that this list gives saved work a permanent home.
//
// Every method below rethrows CancellationException before its catch-all: a bare catch(Exception)
// would also swallow cancellation (e.g. a suspend edit{} cancelled mid-flight by a screen
// teardown), letting a cancelled coroutine's caller believe a write succeeded when it never
// completed — the same class of bug M2's code review fixed once in togglePlay(); see CLAUDE.md.
class SequenceStore(private val dataStore: DataStore<Preferences>) {

    // Whole body guarded, not just the JSON decode — dataStore.data.first() itself can throw
    // (CorruptionException/IOException on a damaged preferences file) before any JSON is even
    // read, and the SDK's shared DataStore has no corruption handler tool code can install.
    suspend fun loadDraft(): Sequence = try {
        val raw = dataStore.data.first()[DRAFT_KEY]
        if (raw == null) Sequence() else json.decodeFromString(Sequence.serializer(), raw)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Sequence()
    }

    suspend fun saveDraft(sequence: Sequence) {
        try {
            dataStore.edit { it[DRAFT_KEY] = json.encodeToString(Sequence.serializer(), sequence) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
        }
    }

    // Which SavedSequence (if any) the current draft is an in-progress edit of. Null means the
    // draft is a brand new, not-yet-exported composition.
    suspend fun loadDraftId(): String? = try {
        dataStore.data.first()[DRAFT_ID_KEY]
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    suspend fun setDraftId(id: String?) {
        try {
            dataStore.edit {
                if (id == null) it.remove(DRAFT_ID_KEY) else it[DRAFT_ID_KEY] = id
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
        }
    }

    suspend fun loadSaved(): List<SavedSequence> = try {
        val raw = dataStore.data.first()[SAVED_KEY]
        if (raw == null) emptyList() else json.decodeFromString(ListSerializer(SavedSequence.serializer()), raw)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyList()
    }

    // Upserts by id. Returns false without writing anything if this would add a *new* entry
    // past the cap (CLAUDE.md: "cap saved sequences at 12 ... oldest must be deleted first,
    // deletion is explicit") — updating an existing id is always allowed regardless of cap,
    // since it doesn't grow the list. Also returns false (distinguishable only by the caller
    // already knowing the cap wasn't the reason) if the underlying write itself fails.
    suspend fun saveSequence(entry: SavedSequence): Boolean {
        val current = loadSaved()
        val existingIndex = current.indexOfFirst { it.id == entry.id }
        if (existingIndex == -1 && current.size >= MAX_SAVED_SEQUENCES) return false
        val updated = if (existingIndex >= 0) {
            current.toMutableList().apply { set(existingIndex, entry) }
        } else {
            current + entry
        }
        return persistSaved(updated)
    }

    suspend fun deleteSequence(id: String): Boolean = persistSaved(loadSaved().filterNot { it.id == id })

    private suspend fun persistSaved(list: List<SavedSequence>): Boolean {
        return try {
            dataStore.edit { it[SAVED_KEY] = json.encodeToString(ListSerializer(SavedSequence.serializer()), list) }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }
}
