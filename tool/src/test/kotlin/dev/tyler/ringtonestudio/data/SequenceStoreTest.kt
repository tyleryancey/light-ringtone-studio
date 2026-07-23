package dev.tyler.ringtonestudio.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import dev.tyler.ringtonestudio.engine.Sequence
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// A minimal in-memory DataStore<Preferences> — DataStore's contract (a Flow<T> plus a suspend
// updateData) has no Android dependency, so SequenceStore's actual persistence logic (upsert,
// cap enforcement, delete) is fully pure-JVM testable against this instead of a real on-device
// DataStore.
private class FakeDataStore(initial: Preferences = emptyPreferences()) : DataStore<Preferences> {
    private val state = MutableStateFlow(initial)
    override val data: Flow<Preferences> = state
    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
        val updated = transform(state.value)
        state.value = updated
        return updated
    }
}

private fun entry(id: String, name: String = id) = SavedSequence(
    id = id,
    name = name,
    sequence = Sequence(),
    filename = "$name.wav",
    updatedAt = 0L,
)

class SequenceStoreTest {

    @Test
    fun saveSequenceUpsertsExistingIdRegardlessOfCap() = runBlocking {
        val store = SequenceStore(FakeDataStore())
        repeat(MAX_SAVED_SEQUENCES) { i -> assertTrue(store.saveSequence(entry("id-$i"))) }
        assertEquals(MAX_SAVED_SEQUENCES, store.loadSaved().size)

        // Updating an existing id at a full list must still succeed — it isn't growing the list.
        assertTrue(store.saveSequence(entry("id-0", name = "renamed")))
        assertEquals(MAX_SAVED_SEQUENCES, store.loadSaved().size)
        assertEquals("renamed", store.loadSaved().first { it.id == "id-0" }.name)
    }

    @Test
    fun saveSequenceRejectsANewEntryPastTheCap() = runBlocking {
        val store = SequenceStore(FakeDataStore())
        repeat(MAX_SAVED_SEQUENCES) { i -> store.saveSequence(entry("id-$i")) }

        assertFalse(store.saveSequence(entry("id-new")))
        assertEquals(MAX_SAVED_SEQUENCES, store.loadSaved().size)
        assertTrue(store.loadSaved().none { it.id == "id-new" })
    }

    @Test
    fun deleteSequenceRemovesOnlyTheMatchingEntry() = runBlocking {
        val store = SequenceStore(FakeDataStore())
        store.saveSequence(entry("keep"))
        store.saveSequence(entry("gone"))

        store.deleteSequence("gone")

        val remaining = store.loadSaved()
        assertEquals(1, remaining.size)
        assertEquals("keep", remaining.single().id)
    }

    @Test
    fun draftIdRoundTripsAndClearsToNull() = runBlocking {
        val store = SequenceStore(FakeDataStore())
        assertNull(store.loadDraftId())

        store.setDraftId("some-id")
        assertEquals("some-id", store.loadDraftId())

        store.setDraftId(null)
        assertNull(store.loadDraftId())
    }
}
