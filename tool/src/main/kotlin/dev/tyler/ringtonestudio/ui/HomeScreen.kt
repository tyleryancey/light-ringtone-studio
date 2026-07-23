package dev.tyler.ringtonestudio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.lightClickable
import dev.tyler.ringtonestudio.data.SavedSequence
import dev.tyler.ringtonestudio.data.SequenceStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

// The real saved-sequences list, now that Export (M3) gives compositions an identity — see
// CLAUDE.md's M2 notes for why this was a thin shell before. Rows are tap-to-edit only; delete
// lives on Composer's top bar instead (LightIcons.TRASH, shown only when editing an existing
// entry), mirroring the one inline-delete precedent in the monorepo — Ledger's transaction detail
// screen puts TRASH in the edit/detail screen's top bar, not inline in the list row.
class HomeScreenViewModel(private val store: SequenceStore) : LightViewModel<Unit>() {

    val saved = MutableStateFlow<List<SavedSequence>>(emptyList())

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        super.onScreenShow(screen)
        viewModelScope.launch {
            saved.value = store.loadSaved().sortedByDescending { it.updatedAt }
        }
    }
}

@InitialScreen
class HomeScreen(sealedActivity: SealedLightActivity) : LightScreen<Unit, HomeScreenViewModel>(sealedActivity) {

    override val viewModelClass: Class<HomeScreenViewModel>
        get() = HomeScreenViewModel::class.java

    override fun createViewModel(): HomeScreenViewModel =
        HomeScreenViewModel(SequenceStore(lightContext.dataStore))

    @Composable
    override fun Content() {
        val saved by viewModel.saved.collectAsState()
        val themeColors by LightThemeController.colors.collectAsState()

        LightTheme(colors = themeColors) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background),
            ) {
                LightTopBar(center = LightTopBarCenter.Text("Ringtone Studio"))

                // 12 items max (MAX_SAVED_SEQUENCES) is cheap enough to compose in full — no need
                // for LazyColumn — but names wrap and 12 rows easily exceed the LP3's screen
                // height, so this still needs scroll: AVD-verified below, entries past the fold
                // were untappable before this was added.
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 32.dp, vertical = 16.dp),
                ) {
                    if (saved.isEmpty()) {
                        LightText(
                            text = "Tap NEW to start composing.",
                            variant = LightTextVariant.Copy,
                        )
                    } else {
                        saved.forEach { entry ->
                            LightText(
                                text = "${entry.name}  ·  ${entry.sequence.scale.name}  ·  ${entry.sequence.bpm} BPM",
                                variant = LightTextVariant.Copy,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .lightClickable {
                                        navigateTo({ sa -> ComposerScreen(sa, entryId = entry.id) })
                                    }
                                    .padding(vertical = 12.dp),
                            )
                        }
                    }
                }

                LightBottomBar(
                    items = listOf(
                        LightBarButton.Text(
                            text = "NEW",
                            onClick = { navigateTo({ sa -> ComposerScreen(sa) }) },
                        ),
                    ),
                )
            }
        }
    }
}
