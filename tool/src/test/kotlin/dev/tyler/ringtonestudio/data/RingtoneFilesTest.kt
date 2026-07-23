package dev.tyler.ringtonestudio.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RingtoneFilesTest {

    @Test
    fun slugifyLowercasesAndReplacesNonAlphanumerics() {
        assertEquals("my-cool-ringtone", slugify("My Cool Ringtone!"))
    }

    @Test
    fun slugifyCollapsesRepeatedSeparatorsAndTrimsEdges() {
        assertEquals("a-b", slugify("  --a___b--  "))
    }

    @Test
    fun slugifyFallsBackToRingtoneWhenNothingAlphanumericSurvives() {
        assertEquals("ringtone", slugify("!!!"))
        assertEquals("ringtone", slugify("   "))
        assertEquals("ringtone", slugify(""))
    }

    @Test
    fun slugifyLeavesAnAlreadyValidSlugUnchanged() {
        assertEquals("already-valid-123", slugify("already-valid-123"))
    }

    @Test
    fun slugifyTruncatesAnOverlongNameAndDropsAnyTrailingSeparator() {
        val slug = slugify("a".repeat(58) + " - " + "b".repeat(10))
        assertTrue(slug.length <= 60)
        assertFalse(slug.endsWith("-"))
    }

    @Test
    fun filenameForUsesTheBaseSlugWhenNothingCollides() {
        assertEquals("song.wav", filenameFor("song", reuse = null, exists = { false }))
    }

    @Test
    fun filenameForAppendsASuffixOnCollisionAndKeepsIncrementing() {
        val taken = setOf("song.wav", "song-2.wav", "song-3.wav")
        assertEquals("song-4.wav", filenameFor("song", reuse = null, exists = { it in taken }))
    }

    @Test
    fun filenameForReusesItsOwnUnsuffixedNameInsteadOfTreatingItAsATaken() {
        // Simulates re-exporting an entry under an unchanged name: reuse == the base candidate.
        // Without the `candidate != reuse` bypass, this would spuriously mint "song-2.wav" even
        // though "song.wav" belongs to this same entry, not a different one.
        assertEquals("song.wav", filenameFor("song", reuse = "song.wav", exists = { it == "song.wav" }))
    }

    @Test
    fun filenameForReusesItsOwnSuffixedNameInsteadOfTreatingItAsATaken() {
        // Same as above, but this entry's existing filename already carries a "-2" suffix
        // (it was created while "song.wav" belonged to a different entry).
        val exists = setOf("song.wav", "song-2.wav")
        assertEquals("song-2.wav", filenameFor("song", reuse = "song-2.wav", exists = { it in exists }))
    }

    @Test
    fun filenameForSkipsOverAnOrphanedFilenameThatBlocksTheBaseSlug() {
        // A different entry's write previously failed but it still claims "song.wav" (per
        // ExportViewModel: existence is checked against the saved list, not just disk) — a
        // brand-new, unrelated entry with the same name must not collide with it.
        assertEquals("song-2.wav", filenameFor("song", reuse = null, exists = { it == "song.wav" }))
    }

    @Test
    fun filenameForPicksAFreshNameWhenRevertingAwayFromAPreviouslyRenamedSlug() {
        // This entry is currently "song-2.wav" (from an earlier rename) but the user has now
        // renamed it to something whose fresh slug is "other", which nothing currently claims.
        assertEquals("other.wav", filenameFor("other", reuse = "song-2.wav", exists = { it == "song.wav" }))
    }
}
