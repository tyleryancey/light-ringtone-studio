package dev.tyler.ringtonestudio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.lightClickable
import dev.tyler.ringtonestudio.audio.Preview
import dev.tyler.ringtonestudio.data.RingtoneFiles
import dev.tyler.ringtonestudio.data.SequenceStore
import dev.tyler.ringtonestudio.engine.ROWS
import dev.tyler.ringtonestudio.engine.SAMPLE_RATE
import dev.tyler.ringtonestudio.engine.STEPS
import dev.tyler.ringtonestudio.engine.Scale
import dev.tyler.ringtonestudio.engine.Sequence
import dev.tyler.ringtonestudio.engine.Synth
import dev.tyler.ringtonestudio.engine.VALID_BPMS
import dev.tyler.ringtonestudio.engine.Waveform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_CELL_SIZE_DP = 44

class ComposerViewModel(
    private val store: SequenceStore,
    private val ringtoneFiles: RingtoneFiles,
    private val entryId: String?,
) : LightViewModel<Unit>() {

    val sequence = MutableStateFlow(Sequence())
    val isPlaying = MutableStateFlow(false)
    private val preview = Preview()

    // True for the lifetime of this screen instance (entryId never changes after construction) —
    // whether we're editing a named entry from Home, or composing a brand-new one from NEW.
    val isExisting: Boolean = entryId != null

    // Bumped by every stop/hide/clear so a render that was already in flight can tell, once it
    // finishes, whether it's still wanted before touching Preview. Without this, Synth.render()
    // has no suspension point to be cooperatively cancelled at, so a stop tapped (or a screen
    // left) mid-render doesn't stop the eventual preview.play() — it just fires late, orphaned.
    private var playToken = 0

    // onScreenShow fires on more than just "screen first appears" — LightActivity.onResume()
    // calls notifyWillShow() unconditionally, so backgrounding the app (a call, the lock screen,
    // switching tools) and coming back re-fires it on this SAME surviving ViewModel. This guard
    // makes the load-starting-content-once-per-visit logic below run exactly once per screen
    // instance instead of on every resume — without it, resuming mid-edit silently overwrote
    // sequence.value back to blank/last-saved, wiping whatever was tapped out since opening.
    // (Kill/relaunch is a different, still-open gap: relaunch re-enters Composer via a fresh NEW
    // or row-tap, which deliberately starts from blank/saved — not from the draft slot. Only
    // backgrounding-and-resuming *within the same still-open Composer session* is covered here.)
    private var initialized = false

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        super.onScreenShow(screen)
        if (initialized) return
        initialized = true
        viewModelScope.launch {
            val entry = entryId?.let { id -> store.loadSaved().find { it.id == id } }
            sequence.value = entry?.sequence ?: Sequence()
            store.setDraftId(entryId)
            store.saveDraft(sequence.value)
        }
    }

    fun delete(onDeleted: () -> Unit) {
        val id = entryId ?: return
        viewModelScope.launch {
            // Read fresh rather than trust a load cached at onScreenShow — if the user renamed
            // this entry via Export earlier in the same session, its filename has since changed,
            // and deleting a stale cached name would strand the *current* WAV as an orphan while
            // wrongly deleting whatever the old, already-abandoned name pointed at.
            val current = store.loadSaved().find { it.id == id }
            // Remove from the list first: if that write fails, leave the file alone too, so a
            // still-listed entry never ends up pointing at an already-deleted file.
            if (store.deleteSequence(id)) {
                current?.let { entry ->
                    try {
                        ringtoneFiles.delete(entry.filename)
                    } catch (e: Exception) {
                    }
                }
            }
            store.setDraftId(null)
            onDeleted()
        }
    }

    fun toggleCell(row: Int, step: Int) {
        val index = row * STEPS + step
        val newCells = sequence.value.cells.mapIndexed { i, active -> if (i == index) !active else active }
        update(sequence.value.copy(cells = newCells))
    }

    fun cycleBpm() {
        val next = VALID_BPMS[(VALID_BPMS.indexOf(sequence.value.bpm) + 1) % VALID_BPMS.size]
        update(sequence.value.copy(bpm = next))
    }

    fun cycleScale() {
        val scales = Scale.entries
        val next = scales[(scales.indexOf(sequence.value.scale) + 1) % scales.size]
        update(sequence.value.copy(scale = next))
    }

    fun cycleWaveform() {
        val waveforms = Waveform.entries
        val next = waveforms[(waveforms.indexOf(sequence.value.waveform) + 1) % waveforms.size]
        update(sequence.value.copy(waveform = next))
    }

    // Save-on-every-edit rather than save-on-back: onBackPressed() is synchronous and can't
    // await a suspend save without racing viewModelScope's cancellation during screen teardown
    // (goBack() -> destroy() -> viewModelStore.clear() runs synchronously right after it
    // returns). Keeping the draft continuously current sidesteps that race entirely, and still
    // satisfies "back auto-saves the draft" since there's never unsaved state to lose.
    private fun update(newSequence: Sequence) {
        sequence.value = newSequence
        viewModelScope.launch { store.saveDraft(newSequence) }
    }

    fun togglePlay() {
        if (isPlaying.value) {
            stopPreview()
            return
        }
        val myToken = ++playToken
        isPlaying.value = true
        val toRender = sequence.value
        // launch() (no dispatcher arg) defaults to Main.immediate, so preview.play()/stop() are
        // always called from the same thread — Preview isn't internally synchronized, so mixing
        // threads here would be a real data race, not just a style choice. Only the render
        // itself hops to Default (CLAUDE.md: don't render on the main thread); withContext
        // returns to Main automatically once it completes.
        viewModelScope.launch {
            val pcm = try {
                withContext(Dispatchers.Default) { Synth.render(toRender) }
            } catch (e: CancellationException) {
                throw e // structured concurrency: cancellation must propagate, not be swallowed
            } catch (e: Exception) {
                null
            }
            if (myToken != playToken) return@launch // stopped/superseded while rendering
            if (pcm == null) {
                isPlaying.value = false
                return@launch
            }
            preview.play(pcm, SAMPLE_RATE) {
                if (myToken == playToken) isPlaying.value = false
            }
        }
    }

    private fun stopPreview() {
        playToken++
        preview.stop()
        isPlaying.value = false
    }

    override fun onScreenHide(screen: SimpleLightScreen<Unit>) {
        super.onScreenHide(screen)
        stopPreview()
    }

    override fun onAppPause() {
        super.onAppPause()
        stopPreview()
    }

    override fun onCleared() {
        super.onCleared()
        playToken++
        preview.stop()
    }
}

class ComposerScreen(
    sealedActivity: SealedLightActivity,
    private val entryId: String? = null,
) : LightScreen<Unit, ComposerViewModel>(sealedActivity) {

    override val viewModelClass: Class<ComposerViewModel>
        get() = ComposerViewModel::class.java

    override fun createViewModel(): ComposerViewModel {
        return ComposerViewModel(
            SequenceStore(lightContext.dataStore),
            RingtoneFiles(lightContext.filesDir, lightContext.fileShare),
            entryId,
        )
    }

    @Composable
    override fun Content() {
        val sequence by viewModel.sequence.collectAsState()
        val isPlaying by viewModel.isPlaying.collectAsState()
        val themeColors by LightThemeController.colors.collectAsState()

        LightTheme(colors = themeColors) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background),
            ) {
                LightTopBar(
                    leftButton = LightBarButton.Text(text = "Back", onClick = { goBack() }),
                    center = LightTopBarCenter.Text("Ringtone Studio"),
                    rightButton = if (viewModel.isExisting) {
                        LightBarButton.LightIcon(
                            icon = LightIcons.TRASH,
                            onClick = { viewModel.delete { goBack() } },
                        )
                    } else {
                        null
                    },
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Grid(sequence = sequence, onToggle = viewModel::toggleCell)

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 24.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LightIcon(
                            icon = if (isPlaying) LightIcons.PAUSE else LightIcons.PLAY,
                            modifier = Modifier.lightClickable {
                                viewModel.togglePlay()
                            },
                            contentDescription = if (isPlaying) "Pause" else "Play",
                        )
                        TransportChip("${sequence.bpm} BPM", onClick = viewModel::cycleBpm)
                        TransportChip(sequence.scale.name, onClick = viewModel::cycleScale)
                        TransportChip(sequence.waveform.name, onClick = viewModel::cycleWaveform)
                    }
                }

                LightBottomBar(
                    items = listOf(
                        LightBarButton.Text(
                            text = "EXPORT",
                            onClick = { navigateTo({ sa -> ExportScreen(sa) }) },
                        ),
                    ),
                )
            }
        }
    }
}

@Composable
private fun TransportChip(label: String, onClick: () -> Unit) {
    LightText(
        text = label,
        variant = LightTextVariant.Detail,
        modifier = Modifier.lightClickable(onClick = onClick),
    )
}

@Composable
private fun Grid(sequence: Sequence, onToggle: (row: Int, step: Int) -> Unit) {
    // 16 cells at a literal 44dp would need ~704dp of width — well past the LP3's ~411dp
    // screen (1080px @ 420dpi, confirmed against the AVD). Cells compute to fill the
    // available width instead, capped at 44dp as a ceiling on larger screens.
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val cellSize = (maxWidth / STEPS).coerceAtMost(MAX_CELL_SIZE_DP.dp)
        Column {
            for (row in ROWS - 1 downTo 0) {
                Row {
                    for (step in 0 until STEPS) {
                        val active = sequence.isActive(row, step)
                        Box(
                            modifier = Modifier
                                .size(cellSize)
                                .padding(1.dp)
                                .background(
                                    if (active) LightThemeTokens.colors.content else LightThemeTokens.colors.background,
                                )
                                .border(1.dp, LightThemeTokens.colors.content)
                                .lightClickable { onToggle(row, step) },
                        )
                    }
                }
            }
        }
    }
}
