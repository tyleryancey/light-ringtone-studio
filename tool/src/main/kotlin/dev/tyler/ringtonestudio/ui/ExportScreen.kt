package dev.tyler.ringtonestudio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.callRemoteServiceMethod
import com.thelightphone.sdk.rememberKeyboardOptions
import com.thelightphone.sdk.shared.LightServiceMethod
import com.thelightphone.sdk.shared.error
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextInputEditor
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.lightClickable
import dev.tyler.ringtonestudio.data.MAX_SAVED_SEQUENCES
import dev.tyler.ringtonestudio.data.RingtoneFiles
import dev.tyler.ringtonestudio.data.SavedSequence
import dev.tyler.ringtonestudio.data.SequenceStore
import dev.tyler.ringtonestudio.data.filenameFor
import dev.tyler.ringtonestudio.engine.Sequence
import dev.tyler.ringtonestudio.engine.Synth
import dev.tyler.ringtonestudio.engine.WavCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.UUID

sealed interface ExportUiState {
    data object Loading : ExportUiState
    data class Naming(val initialName: String) : ExportUiState
    data object Rendering : ExportUiState
    data class Saved(val name: String) : ExportUiState
    data class WriteFailed(val name: String) : ExportUiState
    data object SettingRingtone : ExportUiState
    data object RingtoneSet : ExportUiState
    data class RingtoneFailed(val message: String) : ExportUiState
    data class SaveFailed(val message: String) : ExportUiState
}

class ExportViewModel(
    private val store: SequenceStore,
    private val ringtoneFiles: RingtoneFiles,
) : LightViewModel<Unit>() {

    val state = MutableStateFlow<ExportUiState>(ExportUiState.Loading)

    private lateinit var sequence: Sequence
    private var entryId: String? = null
    private var existingEntry: SavedSequence? = null
    private var savedFilename: String? = null

    // See ComposerViewModel's identical guard for why this is needed: onScreenShow re-fires on
    // every app resume (LightActivity.onResume -> notifyWillShow), not just on first entry. Left
    // unguarded, resuming mid-flow (e.g. right after tapping SET AS RINGTONE) would reset state
    // back to Naming, discarding a Saved/SettingRingtone/RingtoneSet/RingtoneFailed the user was
    // already looking at — and could race the very coroutine that's mid-flight for that state.
    private var initialized = false

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        super.onScreenShow(screen)
        if (initialized) return
        initialized = true
        viewModelScope.launch {
            sequence = store.loadDraft()
            entryId = store.loadDraftId()
            existingEntry = entryId?.let { id -> store.loadSaved().find { it.id == id } }
            state.value = ExportUiState.Naming(existingEntry?.name.orEmpty())
        }
    }

    fun submitName(rawName: String) {
        val name = rawName.trim()
        if (name.isEmpty()) return // stay on the naming screen — an empty name has nowhere good to go
        if (sequence.cells.none { it }) {
            state.value = ExportUiState.SaveFailed("Add at least one note to the grid before exporting.")
            return
        }
        viewModelScope.launch {
            val id = entryId ?: UUID.randomUUID().toString()
            val savedList = store.loadSaved()

            // Checked up front, before spending a render on a save that's doomed either way —
            // saveSequence() below re-checks the same condition authoritatively (this peek and
            // that check aren't atomic), but the common case of an already-full list now costs
            // nothing instead of a wasted render.
            if (entryId == null && savedList.size >= MAX_SAVED_SEQUENCES) {
                state.value = ExportUiState.SaveFailed(
                    "Saved list is full (12/12) — delete one from Home before saving a new composition.",
                )
                return@launch
            }

            state.value = ExportUiState.Rendering
            val bytes = try {
                withContext(Dispatchers.Default) { WavCodec.encode(Synth.render(sequence)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (bytes == null) {
                state.value = ExportUiState.SaveFailed("Unable to render this composition.")
                return@launch
            }

            // A filename is "taken" if it's on disk OR already claimed by a different saved
            // entry — checking disk alone would let an entry whose WAV write previously failed
            // (see below) get its filename silently reassigned to some later, unrelated entry.
            val filename = filenameFor(name, reuse = existingEntry?.filename) { candidate ->
                ringtoneFiles.exists(candidate) || savedList.any { it.id != id && it.filename == candidate }
            }
            val entry = SavedSequence(
                id = id,
                name = name,
                sequence = sequence,
                filename = filename,
                updatedAt = Instant.now().toEpochMilli(),
            )

            if (!store.saveSequence(entry)) {
                state.value = ExportUiState.SaveFailed(
                    "Saved list is full (12/12) — delete one from Home before saving a new composition.",
                )
                return@launch
            }

            entryId = id
            existingEntry = entry
            savedFilename = filename
            store.setDraftId(id)

            val writeOk = try {
                withContext(Dispatchers.IO) { ringtoneFiles.write(filename, bytes) }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }

            // The list entry is saved either way (house style: never lose the composition itself
            // over an I/O hiccup) — but unlike a rendering/cap failure, this one IS retryable in
            // place (WriteFailed's retry just re-runs submitName, which re-renders and re-writes
            // under the same id/filename), so it gets its own state rather than folding into the
            // dead-end SaveFailed.
            state.value = if (writeOk) ExportUiState.Saved(name) else ExportUiState.WriteFailed(name)
        }
    }

    fun setAsRingtone() {
        val filename = savedFilename ?: return
        viewModelScope.launch {
            state.value = ExportUiState.SettingRingtone
            val result = try {
                callRemoteServiceMethod(
                    LightServiceMethod.SetRingtone,
                    LightServiceMethod.SetRingtone.Request(type = 1, uri = ringtoneFiles.uriFor(filename)),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            val error = result?.error
            state.value = if (result == null || error != null) {
                ExportUiState.RingtoneFailed("Unable to set ringtone (${error?.code ?: "connection failed"})")
            } else {
                ExportUiState.RingtoneSet
            }
        }
    }
}

class ExportScreen(sealedActivity: SealedLightActivity) : LightScreen<Unit, ExportViewModel>(sealedActivity) {

    override val viewModelClass: Class<ExportViewModel>
        get() = ExportViewModel::class.java

    override fun createViewModel(): ExportViewModel = ExportViewModel(
        SequenceStore(lightContext.dataStore),
        RingtoneFiles(lightContext.filesDir, lightContext.fileShare),
    )

    @Composable
    override fun Content() {
        val state by viewModel.state.collectAsState()
        val themeColors by LightThemeController.colors.collectAsState()

        LightTheme(colors = themeColors) {
            val current = state
            if (current is ExportUiState.Naming) {
                // Gated behind Loading first (see ExportViewModel.onScreenShow), so this branch
                // only ever composes once existingEntry's name has actually been read — no race
                // between an async prefill and rememberTextFieldState's one-time initial seed.
                val textFieldState = rememberTextFieldState(current.initialName)
                val keyboardOptionsFlow = rememberKeyboardOptions()
                LightTextInputEditor(
                    title = "Name this ringtone",
                    state = textFieldState,
                    onSubmit = { viewModel.submitName(it.toString()) },
                    onBack = { goBack() },
                    keyboardOptionsFlow = keyboardOptionsFlow,
                    submitLabel = "NEXT",
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(LightThemeTokens.colors.background),
                ) {
                    LightTopBar(
                        leftButton = LightBarButton.Text(text = "Back", onClick = { goBack() }),
                        center = LightTopBarCenter.Text("Ringtone Studio"),
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        StatusBody(
                            state = current,
                            onSetAsRingtone = viewModel::setAsRingtone,
                            onRetryWrite = viewModel::submitName,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusBody(
    state: ExportUiState,
    onSetAsRingtone: () -> Unit,
    onRetryWrite: (String) -> Unit,
) {
    when (state) {
        ExportUiState.Loading -> LightText("Loading…", variant = LightTextVariant.Copy)
        ExportUiState.Rendering -> LightText("Rendering…", variant = LightTextVariant.Copy)
        is ExportUiState.Saved -> {
            LightText("Saved \"${state.name}\".", variant = LightTextVariant.Copy)
            LightText(
                text = "SET AS RINGTONE",
                variant = LightTextVariant.Button,
                modifier = Modifier
                    .lightClickable(onClick = onSetAsRingtone)
                    .padding(top = 24.dp),
            )
        }
        is ExportUiState.WriteFailed -> {
            LightText("Unable to save \"${state.name}\" to disk.", variant = LightTextVariant.Copy)
            LightText(
                text = "RETRY",
                variant = LightTextVariant.Button,
                modifier = Modifier
                    .lightClickable(onClick = { onRetryWrite(state.name) })
                    .padding(top = 24.dp),
            )
        }
        ExportUiState.SettingRingtone -> LightText("Setting ringtone…", variant = LightTextVariant.Copy)
        ExportUiState.RingtoneSet -> LightText("Ringtone set.", variant = LightTextVariant.Copy)
        is ExportUiState.RingtoneFailed -> {
            LightText(state.message, variant = LightTextVariant.Copy)
            LightText(
                text = "RETRY",
                variant = LightTextVariant.Button,
                modifier = Modifier
                    .lightClickable(onClick = onSetAsRingtone)
                    .padding(top = 24.dp),
            )
        }
        is ExportUiState.SaveFailed -> LightText(state.message, variant = LightTextVariant.Copy)
        is ExportUiState.Naming -> Unit // handled in Content(), not reached here
    }
}
