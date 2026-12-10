/*
 * Based on IOSZhuyinIME.kt from Dynamic Zhuyin Keyboard v1.4.0
 * (commit f68e9e88a9f4cd27e21344e901505997ca58afde), © 2026 Rainbow Sky,
 * Apache License 2.0. Changed for zhuyin-engine: the typing state and rules
 * move out of the IME service into ZhuyinSession. Each call updates the session
 * and returns the text to commit instead of writing to an InputConnection.
 * Dynamic's editor tracking, reranker, candidate pages and expansion, haptics,
 * clipboard and keyboard modes are left out; the composing selection and caret
 * rules are ported, with the host applying every edit.
 */

package io.github.appleboblin.zhuyin

/**
 * One typing session over the Zhuyin composition, ported from Dynamic Zhuyin
 * Keyboard's IME service.
 *
 * Feed a Zhuyin symbol or tone mark with [type], a space with [space] and a
 * backspace with [backspace]. Each returns a [SessionEdit] when the session
 * handled the key, or `null` when the host should do its usual thing. Read
 * [composing], [convertedLength], [candidates], [selectedIndex], [nextWords] and
 * the selection after the call.
 *
 * [composing] is the converted text followed by the reading still being typed.
 * A pick that covers part of the reading converts it but keeps it in
 * [composing]; [convertedLength] says how much of it is converted. The pick
 * that leaves no reading commits all the converted text at once, and Backspace
 * right after a partial pick or at the start of the reading undoes that pick.
 * The first Backspace after a commit can take that commit's learning back with
 * [unlearnLastCommit]; any other call that changes state drops the record.
 *
 * [setSelection] and [moveCaret] move the caret inside the unconverted reading;
 * read [selectionStart] and [selectionEnd] afterwards. Moving into converted
 * text undoes the picks back to that point and returns the [SessionEdit] that
 * does it. The host translates absolute field offsets into these composition
 * offsets. When its selection leaves the composition it calls [commitRaw],
 * applies that edit, then moves; ◀ ▶ at an edge use the same path, so the
 * session never picks a candidate for a cursor move. See [SessionEdit] for the
 * selection mapping.
 *
 * The candidate column works on one syllable at a time through
 * [alternativeReadings], [chooseAlternative] and [singleCharactersOnly]. A pick
 * under an alternative replaces only that syllable's span and is not learned,
 * neither as a pick nor as a next-word pair.
 *
 * The session is not thread-safe: call it from one thread, as Dynamic did on
 * the input thread. [reset] starts a new field and clears the next-word context
 * and caches; [forgetContext] tells it that something outside moved the text or
 * cursor without dropping the composition.
 */
class ZhuyinSession(
    private val lexicon: ZhuyinLexicon,
    private val store: UserDictionaryStore?,
    /** Called when the store fails; the session then behaves as if it were empty. */
    private val onError: (Throwable) -> Unit = {}
) {

    /**
     * False in password and incognito fields. While off, the user's own words,
     * learning and next-word suggestions are neither read nor written.
     * Changing it clears the context so nothing learned in another field leaks
     * into this one.
     */
    var personalized: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            clearLastCommitLearning()
            clearSortedCandidateCaches()
            userCandidateCache.clear()
            clearNextWordContext()
            if (composingText.isNotEmpty()) refreshCandidates(resetSelection = false)
        }

    /**
     * The host's learning switch. Off stops new picks being recorded, but
     * stored learning still ranks candidates, as in Dynamic.
     */
    var learning: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            clearLastCommitLearning()
        }

    private val composingText = StringBuilder()
    // Picks whose converted text stays in the composition until the whole
    // reading is committed, newest last, so Backspace can undo them.
    private val convertedText = StringBuilder()
    private val pendingPicks = mutableListOf<PendingPick>()
    private var lastActionWasPick = false
    // UTF-16 offsets inside the reading; -1 follows its end, as in Dynamic.
    private var composingSelectionStart = -1
    private var composingSelectionEnd = -1
    private var correctingWordByWord = false
    private var candidateChoices: List<CandidateChoice> = emptyList()
    private var selectedCandidateIndex: Int = -1
    private var showFinalPage: Boolean = false
    private var lastCommittedWord = ""
    private var nextWordSuggestions: List<String> = emptyList()
    // What the last commit recorded, so the first Backspace after it can take
    // that learning back. Any later key, pick, caret move or reset drops it.
    private var lastCommitLearning: LastCommitLearning? = null

    // The syllable alternative whose candidates are shown, tied to the exact
    // reading it was chosen for. A key that changes the reading drops it.
    private data class AlternativeChoice(
        val raw: String,
        val start: Int,
        val end: Int,
        val reading: String
    )
    private var alternativeChoice: AlternativeChoice? = null

    private data class LastCommitLearning(
        // The store calls made by the commit, in order, including next-word pairs.
        val selections: List<Pair<String, String>>,
        // The next-word context before the commit, restored by unlearnLastCommit.
        val previousContext: String,
        // The last word the commit learned; only this context is put back.
        val lastLearnedWord: String
    )

    private data class PendingPick(
        val reading: String,
        val start: Int,
        val text: String,
        val provisional: Boolean,
        val recordLearning: Boolean,
        // Whether personalized and learning were both on when it was picked.
        val learnAllowed: Boolean,
        // Whether personalized was on when it was picked; a private pick never
        // becomes the next-word context.
        val personalizedAtPick: Boolean
    )

    // Both caches are Dynamic's; picking a candidate clears the sorted one so
    // the pick changes the order the next time the same reading is looked up.
    private val sortedCandidateCache = object : LinkedHashMap<String, List<String>>(
        CANDIDATE_CACHE_CAPACITY,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, List<String>>?
        ): Boolean = size > CANDIDATE_CACHE_CAPACITY
    }
    private val userCandidateCache = object : LinkedHashMap<String, List<String>>(
        CANDIDATE_CACHE_CAPACITY,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, List<String>>?
        ): Boolean = size > CANDIDATE_CACHE_CAPACITY
    }
    private val sortedPrefixCache = object : LinkedHashMap<String, List<String>>(
        CANDIDATE_CACHE_CAPACITY,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, List<String>>?
        ): Boolean = size > CANDIDATE_CACHE_CAPACITY
    }

    /** The converted text followed by the raw Zhuyin reading, with tone marks. */
    val composing: String
        get() = convertedText.toString() + composingText

    /** How many characters at the start of [composing] are converted. */
    val convertedLength: Int
        get() = convertedText.length

    /** The selection start inside [composing], clamped and ordered. */
    val selectionStart: Int
        get() = composingSelectionInComposing().first

    /** The selection end inside [composing], clamped and ordered. */
    val selectionEnd: Int
        get() = composingSelectionInComposing().second

    /**
     * Sets the selection inside the composition, clamped to its bounds and
     * ordered. The caret stays in the unconverted reading: moving it into
     * converted text undoes the picks back to that point and returns the edit
     * that did it, otherwise this returns `null` and changes no text. It does
     * not refresh the leading candidates unless picks were undone; only the
     * first-tone state is recomputed from the prefix before the new caret.
     */
    fun setSelection(start: Int, end: Int): SessionEdit? {
        clearLastCommitLearning()
        val total = composing.length
        val safeStart = start.coerceIn(0, total)
        val safeEnd = end.coerceIn(0, total)
        var from = minOf(safeStart, safeEnd)
        val to = maxOf(safeStart, safeEnd)
        var changed = false
        while (from < convertedText.length && pendingPicks.isNotEmpty()) {
            undoLastPick()
            changed = true
        }
        val previousStart =
            if (composingSelectionStart < 0) composingText.length else composingSelectionStart
        val previousEnd =
            if (composingSelectionEnd < 0) composingText.length else composingSelectionEnd
        val newTotal = composing.length
        from = from.coerceIn(0, newTotal)
        val clampedEnd = to.coerceIn(0, newTotal)
        val readingStart = (from - convertedText.length).coerceIn(0, composingText.length)
        val readingEnd = (clampedEnd - convertedText.length).coerceIn(0, composingText.length)
        composingSelectionStart = minOf(readingStart, readingEnd)
        composingSelectionEnd = maxOf(readingStart, readingEnd)
        if (changed) {
            lastActionWasPick = false
            recomputePageFromComposing()
            refreshCandidates(resetSelection = true)
            return currentEdit()
        }
        if (readingStart != previousStart || readingEnd != previousEnd) {
            // A user move, not the host echoing the selection of a pick.
            lastActionWasPick = false
        }
        recomputePageFromComposing()
        return null
    }

    /**
     * Moves the caret [steps] characters inside the unconverted reading and
     * clamps it to the composition. A range collapses to its start for a
     * negative step and to its end for a positive one before the remaining
     * steps apply. Moving into converted text undoes picks, like
     * [setSelection], and returns that edit; otherwise this returns `null`.
     *
     * This never leaves the composition. At an edge the host calls [commitRaw]
     * and moves its own field caret, as Dynamic's `moveEditingCursor` does.
     */
    fun moveCaret(steps: Int): SessionEdit? {
        clearLastCommitLearning()
        if (steps == 0) return null
        val (start, end) = composingSelectionInComposing()
        val anchor = if (steps > 0) end else start
        val remaining = steps.toLong() - when {
            start == end -> 0L
            steps > 0 -> 1L
            else -> -1L
        }
        val target = (anchor.toLong() + remaining)
            .coerceIn(0L, composing.length.toLong())
            .toInt()
        return setSelection(target, target)
    }

    /** The composition candidates, best first. Empty when nothing is composing. */
    val candidates: List<Candidate>
        get() = candidateChoices.map { choice ->
            Candidate(
                text = choice.text,
                reading = choice.reading,
                start = convertedText.length + choice.start,
                end = convertedText.length + choice.end,
                provisional = choice.isProvisional,
                nearMatch = choice.isNearMatch,
                alternative = choice.isAlternative
            )
        }

    /** The highlighted candidate, or -1 when there are none. */
    val selectedIndex: Int
        get() = selectedCandidateIndex

    /**
     * The readings the candidate column offers for the syllable at
     * [syllableIndex] of the unconverted reading, or `null` when there is no
     * such syllable. Index 0 is the first syllable not yet converted, which is
     * the column's default; pass another index to work on a later syllable.
     *
     * [SyllableAlternatives.readings] starts with the syllable as typed, then
     * up to [SyllableAlternatives.MAX_ALTERNATIVES] readings: a neighbouring
     * key on the Da Qian layout swapped in for the syllable's last symbol,
     * another tone, or the last symbol dropped. Each alternative is kept only
     * when the session has candidates for it.
     */
    fun alternativeReadings(syllableIndex: Int = 0): SyllableAlternatives? {
        val segments = splitSegments(composingText.toString())
        val segment = segments.getOrNull(syllableIndex) ?: return null
        if (segment.text.length == 1 && segment.text[0] in TONE_CHARS) return null
        val offset = convertedText.length
        return SyllableAlternatives(
            reading = segment.text,
            start = offset + segment.start,
            end = offset + segment.end,
            readings = alternativesFor(segment.text)
        )
    }

    /**
     * Shows the candidates for [reading], one of [alternativeReadings] for the
     * syllable at [syllableIndex]. The syllable as typed clears the choice, and
     * so does [clearAlternative]. Returns false when [reading] is not offered.
     *
     * A pick under the choice replaces only that syllable's span and is never
     * learned, neither as a pick nor as a next-word pair.
     */
    fun chooseAlternative(syllableIndex: Int, reading: String): Boolean {
        clearLastCommitLearning()
        val alternatives = alternativeReadings(syllableIndex) ?: return false
        if (reading !in alternatives.readings) return false
        if (reading == alternatives.reading) {
            clearAlternative()
            return true
        }
        val segment = splitSegments(composingText.toString()).getOrNull(syllableIndex)
            ?: return false
        alternativeChoice = AlternativeChoice(
            raw = composingText.toString(),
            start = segment.start,
            end = segment.end,
            reading = reading
        )
        refreshCandidates(resetSelection = true)
        return true
    }

    /** Goes back to the normal candidate list. */
    fun clearAlternative() {
        if (alternativeChoice == null) return
        clearLastCommitLearning()
        alternativeChoice = null
        if (composingText.isNotEmpty()) refreshCandidates(resetSelection = true)
    }

    /** The reading chosen for the column, or `null` while the normal list shows. */
    val chosenAlternative: String?
        get() = alternativeChoice?.reading

    /**
     * True shows only single-character candidates, as the column's 單字 does.
     * Changing it refreshes [candidates]. It combines with [chooseAlternative].
     */
    var singleCharactersOnly: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (composingText.isNotEmpty()) refreshCandidates(resetSelection = true)
        }

    /**
     * Suggestions for the word just committed, shown while nothing is
     * composing. The punctuation fallback stands in until the bundled table or
     * the learning store has a continuation. While the cache is empty it is
     * looked up again on each read, so a table that finishes loading after the
     * commit is picked up without another key.
     */
    val nextWords: List<String>
        get() {
            if (composing.isNotEmpty()) return emptyList()
            if (nextWordSuggestions.isEmpty() &&
                personalized &&
                lastCommittedWord.isNotEmpty()
            ) {
                showNextWordSuggestions()
            }
            return if (nextWordSuggestions.isEmpty()) {
                if (personalized && lastCommittedWord.isNotEmpty()) {
                    NextWordSuggestions.PUNCTUATION_FALLBACK
                } else {
                    emptyList()
                }
            } else {
                nextWordSuggestions
            }
        }

    /**
     * Types one Zhuyin symbol or tone mark. A symbol replaces the selection and
     * leaves the caret after it. A tone mark applies to the syllable before the
     * caret and replaces a tone it already has.
     *
     * Returns `null` for anything that is not a Zhuyin symbol or tone mark, and
     * for a tone mark while nothing is composing, which Dynamic ignores.
     */
    fun type(symbol: String): SessionEdit? {
        clearLastCommitLearning()
        if (symbol.length != 1 || (symbol[0] !in ZHUYIN_SYMBOLS && symbol[0] !in TONE_CHARS)) {
            return null
        }
        if (symbol[0] in TONE_CHARS) {
            if (composing.isEmpty()) return null
            correctingWordByWord = false
            lastActionWasPick = false
            applyToneAtCaret(symbol)
            showFinalPage = false
            refreshCandidates(resetSelection = true)
            return currentEdit()
        }
        val (start, end) = composingSelection()
        composingText.replace(start, end, symbol)
        composingSelectionStart = start + symbol.length
        composingSelectionEnd = composingSelectionStart
        correctingWordByWord = false
        lastActionWasPick = false
        showFinalPage = true
        refreshCandidates(resetSelection = true)
        return currentEdit()
    }

    /**
     * First tone while the syllable before the caret has none, otherwise the
     * next candidate, wrapping round. The first-tone state comes from the
     * prefix before the caret, so a caret moved back changes it. With only
     * converted text left it commits that text and records its picks, as
     * [confirm] does. With nothing composing it clears the last committed word
     * and returns `null`, so the host types a space and any outside-change
     * handling starts clean.
     */
    fun space(): SessionEdit? {
        clearLastCommitLearning()
        if (composing.isEmpty()) {
            composingSelectionStart = 0
            composingSelectionEnd = 0
            clearNextWordContext()
            return null
        }
        if (composingText.isEmpty()) return commitPending()
        lastActionWasPick = false
        if (showFinalPage) {
            applyToneAtCaret(FIRST_TONE)
            showFinalPage = false
            refreshCandidates(resetSelection = true)
        } else {
            cycleCandidate()
        }
        return currentEdit()
    }

    /**
     * Deletes the selection, or the character before the caret. With picks
     * pending, Backspace undoes the newest pick instead when it comes right
     * after a pick or the caret is at the start of the reading, which includes
     * an empty reading. At the start of a non-empty composition this is
     * otherwise a no-op edit, so the host never deletes text before the
     * preedit. `null` with nothing composing.
     */
    fun backspace(): SessionEdit? {
        clearLastCommitLearning()
        if (composing.isEmpty()) return null
        val (start, end) = composingSelection()
        val atReadingStart = start == 0 && end == 0
        if (pendingPicks.isNotEmpty() && (lastActionWasPick || atReadingStart)) {
            undoLastPick()
            composingSelectionStart = composingText.length
            composingSelectionEnd = composingText.length
            // A Backspace right after a pick keeps undoing the older picks.
            // One at the reading start does not, so the next press deletes a
            // reading symbol from the end of the restored text.
            recomputePageFromComposing()
            refreshCandidates(resetSelection = true)
            return currentEdit()
        }
        lastActionWasPick = false
        if (atReadingStart) return currentEdit()
        val deleteStart = if (start == end) start - 1 else start
        composingText.delete(deleteStart, end)
        composingSelectionStart = deleteStart
        composingSelectionEnd = deleteStart
        recomputePageFromComposing()
        refreshCandidates(resetSelection = true)
        return currentEdit()
    }

    /**
     * Picks a composition candidate. A pick that covers only part of the
     * reading converts it but keeps it in [composing], with [commit] empty, and
     * the next candidates come word by word for the rest. The pick that leaves
     * no reading commits all the converted text at once.
     *
     * An index outside [candidates] changes nothing.
     */
    fun pick(index: Int): SessionEdit {
        clearLastCommitLearning()
        return pickInternal(index, recordLearning = true)
    }

    /**
     * Confirms the highlighted candidate, or commits the raw Zhuyin when there
     * is none. With converted text pending it commits that plus the highlighted
     * candidate for the rest, like [finish]. With nothing composing it clears
     * the last committed word, as [space] does, so a next-word pick after the
     * newline cannot be learned across it, and returns `null`.
     */
    fun confirm(): SessionEdit? {
        clearLastCommitLearning()
        if (composing.isEmpty()) {
            composingSelectionStart = 0
            composingSelectionEnd = 0
            clearNextWordContext()
            return null
        }
        if (convertedText.isNotEmpty()) return finish()
        if (selectedCandidateIndex in candidateChoices.indices) {
            return pickInternal(selectedCandidateIndex, recordLearning = true)
        }
        return commitRaw()
    }

    /**
     * Commits the converted text and the raw Zhuyin exactly as typed, never
     * picking a candidate for what is still a reading. The host calls this when
     * its field selection leaves the composition; it applies the edit and then
     * moves the field caret. `null` with nothing composing.
     */
    fun commitRaw(): SessionEdit? {
        clearLastCommitLearning()
        if (composing.isEmpty()) return null
        return commitRawEdit()
    }

    /**
     * Commits everything still composing: the pending converted text, then
     * picks the highlighted candidate until nothing is left, falling back to
     * the raw Zhuyin only when there is none. A provisional candidate is
     * committed like any other, as [confirm] does. With only converted text
     * left, it commits that and records its picks, as [commitRaw] does. The
     * host calls this before a symbol, digit or punctuation, and with
     * `learn = false` when the field loses focus. `null` with nothing composing.
     */
    fun finish(learn: Boolean = true): SessionEdit? {
        clearLastCommitLearning()
        if (composing.isEmpty()) return null
        if (composingText.isEmpty()) return commitPending()
        val commit = StringBuilder()
        while (composingText.isNotEmpty()) {
            val choice = candidateChoices.getOrNull(selectedCandidateIndex)
            if (choice != null) {
                val previousLength = composingText.length
                val edit = pickInternal(selectedCandidateIndex, recordLearning = learn)
                commit.append(edit.commit)
                if (composingText.length >= previousLength) {
                    // Cannot happen with a real candidate span, but never loop.
                    commit.append(commitRawEdit().commit)
                }
                continue
            }
            commit.append(commitRawEdit().commit)
        }
        return currentEdit(commit.toString())
    }

    /**
     * Picks one of [nextWords]. Punctuation ends the context; another word
     * becomes the context for the next suggestions. An index outside
     * [nextWords] changes nothing.
     */
    fun pickNextWord(index: Int): SessionEdit {
        clearLastCommitLearning()
        val word = nextWords.getOrNull(index) ?: return currentEdit()
        if (word in NextWordSuggestions.PUNCTUATION_FALLBACK) {
            lastCommittedWord = ""
        } else if (personalized) {
            val current = store
            if (learning && current != null) {
                try {
                    learnContinuation(word, current)
                } catch (error: Throwable) {
                    onError(error)
                }
            }
            lastCommittedWord = word
        } else {
            lastCommittedWord = ""
        }
        showNextWordSuggestions()
        return SessionEdit(word, "")
    }

    /**
     * The text around the cursor changed outside the session, so the last
     * committed word is no longer adjacent and no continuation is learned
     * across the change. The displayed next words go with it.
     */
    fun forgetContext() {
        clearLastCommitLearning()
        clearNextWordContext()
    }

    /**
     * Takes back the learning of the last commit by one count for each
     * (reading, word) and each next-word pair it recorded, removing the rows
     * that reach zero. The last committed word goes back to the context from
     * before the commit, so the word just unlearned does not start the next
     * pair; a commit that ended the run (raw text, or a provisional or
     * ineligible word) leaves the context empty.
     *
     * The record lasts until the next key, pick, caret move, reset or other
     * call that changes state, so this returns false and changes nothing when
     * that has happened or when the commit learned nothing (private, learning
     * off, provisional or raw). Calling it twice undoes once.
     */
    fun unlearnLastCommit(): Boolean {
        val record = lastCommitLearning ?: return false
        lastCommitLearning = null
        val current = store
        if (current != null) {
            for ((reading, word) in record.selections.asReversed()) {
                try {
                    current.unrecordSelection(reading, word)
                } catch (error: Throwable) {
                    onError(error)
                }
            }
        }
        clearSortedCandidateCaches()
        if (lastCommittedWord.isNotEmpty() && lastCommittedWord == record.lastLearnedWord) {
            lastCommittedWord = record.previousContext
        }
        showNextWordSuggestions()
        return true
    }

    /** The word list or learning changed elsewhere; refresh what is shown. */
    fun invalidateCaches() {
        clearLastCommitLearning()
        clearSortedCandidateCaches()
        userCandidateCache.clear()
        if (composingText.isNotEmpty()) {
            refreshCandidates(resetSelection = false)
        } else if (lastCommittedWord.isNotEmpty()) {
            showNextWordSuggestions()
        }
    }

    private fun clearNextWordContext() {
        lastCommittedWord = ""
        nextWordSuggestions = emptyList()
    }

    private fun clearSortedCandidateCaches() {
        sortedCandidateCache.clear()
        sortedPrefixCache.clear()
    }

    private fun clearLastCommitLearning() {
        lastCommitLearning = null
    }

    /**
     * Starts a new field: drops the composition and its candidates, forgets the
     * last committed word and its suggestions, and clears the candidate
     * caches, as Dynamic's `onStartInput` does. A pick in the new field is not
     * learned as a continuation of the old one.
     */
    fun reset() {
        clearLastCommitLearning()
        resetToInitial()
        clearNextWordContext()
        clearSortedCandidateCaches()
        userCandidateCache.clear()
    }

    private fun pickInternal(index: Int, recordLearning: Boolean): SessionEdit {
        val choice = candidateChoices.getOrNull(index) ?: return currentEdit()
        // A normal pick converts a prefix of the reading. An alternative for a
        // later syllable is not a prefix, so it commits the reading before it.
        if (choice.isAlternative && choice.start > 0) {
            return pickAlternativeAfterPrefix(choice)
        }
        val selection = CompositionEditing.candidateSelection(
            raw = composingText.toString(),
            start = choice.start,
            end = choice.end,
            candidate = choice.text
        )
        convertedText.append(selection.committedText)
        pendingPicks.add(
            PendingPick(
                reading = selection.reading,
                start = choice.start,
                text = selection.committedText,
                provisional = choice.isProvisional,
                // A near match or an alternative is a mistype correction: it is
                // never learned, neither as a pick nor as the word before a
                // next-word pair.
                recordLearning = recordLearning && !choice.isNearMatch && !choice.isAlternative,
                learnAllowed = personalized && learning,
                personalizedAtPick = personalized
            )
        )
        composingText.clear()
        composingText.append(selection.remainingText)
        composingSelectionStart = composingText.length
        composingSelectionEnd = composingText.length
        if (composingText.isEmpty()) return commitPending()
        // Picking part of the reading means the sentence was wrong: offer the
        // rest word by word instead of as another sentence.
        correctingWordByWord = true
        lastActionWasPick = true
        recomputePageFromComposing()
        refreshCandidates(resetSelection = true)
        return currentEdit()
    }

    /**
     * Picks an alternative for a syllable after the reading's start. The
     * composition keeps converted text only as a prefix, so the reading before
     * the syllable commits as typed and the candidate replaces just the chosen
     * span; the reading after it stays composing. The alternative itself is
     * never learned and clears the next-word context, so it starts no pair.
     */
    private fun pickAlternativeAfterPrefix(choice: CandidateChoice): SessionEdit {
        val raw = composingText.toString()
        val prefix = raw.substring(0, choice.start)
        val suffix = raw.substring(choice.end)
        val commit = convertedText.toString() + prefix + choice.text
        val picks = pendingPicks.toList()
        resetToInitial()
        recordPicks(picks)
        clearNextWordContext()
        composingText.append(suffix)
        composingSelectionStart = composingText.length
        composingSelectionEnd = composingText.length
        if (composingText.isEmpty()) return currentEdit(commit)
        correctingWordByWord = true
        recomputePageFromComposing()
        refreshCandidates(resetSelection = true)
        return currentEdit(commit)
    }

    private fun commitPending(): SessionEdit {
        val commit = convertedText.toString()
        val picks = pendingPicks.toList()
        resetToInitial()
        recordPicks(picks)
        showNextWordSuggestions()
        return currentEdit(commit)
    }

    private fun commitRawEdit(): SessionEdit {
        val raw = composingText.toString()
        val commit = convertedText.toString() + raw
        val picks = pendingPicks.toList()
        resetToInitial()
        recordPicks(picks)
        // Raw Zhuyin is not a recorded word, so it cannot anchor a continuation.
        if (raw.isNotEmpty()) clearNextWordContext()
        showNextWordSuggestions()
        return currentEdit(commit)
    }

    /**
     * Records the picks together, in the order they were made, only once the
     * composition is committed. An undone pick is no longer in the list. A pick
     * is learned only if the flags allowed it when it was made and still allow
     * it now, so turning private or learning off before the commit wins. A pick
     * made while private is never learned and never becomes the next-word
     * context, even if personalization turns on before the commit.
     *
     * The store calls that succeeded are kept as the last commit's learning
     * until the next session call, so [unlearnLastCommit] can take them back.
     */
    private fun recordPicks(picks: List<PendingPick>) {
        val learned = mutableListOf<Pair<String, String>>()
        // The context just before the first pick that actually recorded
        // something; a private or unlearned pick clears the context first, so
        // an older word is not brought back across it.
        var previousContext: String? = null
        var lastLearnedWord = ""
        for (pick in picks) {
            if (pick.recordLearning && !pick.provisional && pick.personalizedAtPick) {
                val context = wordSelected(
                    pick.reading,
                    pick.text,
                    learnAllowed = pick.learnAllowed,
                    learned
                )
                if (previousContext == null) previousContext = context
                if (context != null) lastLearnedWord = pick.text
            } else {
                // A provisional, unrecorded or private commit is not a context
                // word, so the word before it must not suggest continuations
                // across it.
                clearNextWordContext()
            }
        }
        lastCommitLearning = if (learned.isEmpty()) {
            null
        } else {
            LastCommitLearning(learned, previousContext.orEmpty(), lastLearnedWord)
        }
    }

    private fun undoLastPick() {
        val pick = pendingPicks.removeAt(pendingPicks.lastIndex)
        convertedText.delete(convertedText.length - pick.text.length, convertedText.length)
        composingText.insert(pick.start.coerceIn(0, composingText.length), pick.reading)
        correctingWordByWord = convertedText.isNotEmpty()
    }

    private fun refreshCandidates(resetSelection: Boolean) {
        val raw = composingText.toString()
        if (raw.isEmpty()) {
            alternativeChoice = null
            candidateChoices = emptyList()
            selectedCandidateIndex = -1
            nextWordSuggestions = emptyList()
            return
        }
        // Keep the column's choice only while the reading is exactly the one it
        // was made for; any key that changes the reading drops it.
        val choice = alternativeChoice?.takeIf {
            it.raw == raw && it.start in 0 until it.end && it.end <= raw.length
        }
        alternativeChoice = choice
        val choices = if (choice != null) {
            alternativeCandidates(choice)
        } else {
            val match = ZhuyinComposition.resolveLeadingCandidates(
                raw = raw,
                segments = splitSegments(raw),
                preferredPrefixCandidatesForReading = ::userCandidatesForKey,
                prefixCandidatesForReading = ::prefixCandidatesForKey,
                wordByWord = correctingWordByWord,
                candidatesForReading = ::getSortedCandidates
            )
            expandedCandidates(match?.choices.orEmpty(), raw)
        }
        candidateChoices = if (singleCharactersOnly) {
            choices.filter { isSingleCharacter(it.text) }
        } else {
            choices
        }
        selectedCandidateIndex = when {
            candidateChoices.isEmpty() -> -1
            resetSelection || selectedCandidateIndex !in candidateChoices.indices -> 0
            else -> selectedCandidateIndex
        }
    }

    /**
     * The candidates for the chosen alternative's reading, each covering only
     * the chosen syllable's span.
     */
    private fun alternativeCandidates(choice: AlternativeChoice): List<CandidateChoice> =
        getSortedCandidates(choice.reading).map { word ->
            CandidateChoice(
                text = word,
                reading = choice.reading,
                start = choice.start,
                end = choice.end,
                isAlternative = true
            )
        }

    /**
     * The typed syllable and up to [SyllableAlternatives.MAX_ALTERNATIVES]
     * alternatives that have candidates: neighbouring keys for the last symbol
     * in the Da Qian layout, then the last symbol dropped, then the other
     * tones in tone order. The order is the order the column shows them.
     */
    private fun alternativesFor(syllable: String): List<String> {
        val readings = linkedSetOf(syllable)
        val tone = syllable.lastOrNull()?.takeIf { it in TONE_CHARS }
        val base = if (tone != null) syllable.dropLast(1) else syllable
        if (base.isEmpty()) return readings.toList()

        val prefix = base.dropLast(1)
        for (neighbour in DaQianLayout.neighboursOf(base.last())) {
            if (readings.size > SyllableAlternatives.MAX_ALTERNATIVES) break
            addAlternative(readings, prefix + neighbour + tone?.toString().orEmpty())
        }
        // Dropping the last symbol drops its tone too, so ㄨㄛˇ gives ㄨ.
        if (readings.size <= SyllableAlternatives.MAX_ALTERNATIVES && base.length > 1) {
            addAlternative(readings, prefix)
        }
        if (tone != null) {
            val index = TONE_ORDER.indexOf(tone)
            for (step in 1 until TONE_ORDER.size) {
                if (readings.size > SyllableAlternatives.MAX_ALTERNATIVES) break
                addAlternative(readings, base + TONE_ORDER[(index + step) % TONE_ORDER.size])
            }
        }
        return readings.toList()
    }

    private fun addAlternative(readings: MutableSet<String>, reading: String) {
        if (reading in readings) return
        // A real syllable's key has characters. A toneless key can also hold
        // whole phrases (ㄨㄧ is 無意/五億), so require a single character; that
        // still keeps ㄏㄟˇ, whose only candidates come from its toneless ㄏㄟ.
        if (getSortedCandidates(reading).any(::isSingleCharacter)) readings.add(reading)
    }

    private fun isSingleCharacter(value: String): Boolean =
        value.isNotEmpty() && value.codePointCount(0, value.length) == 1

    /**
     * Adds Gboard's later candidate groups after the ones the composition
     * found: more words whose reading starts with [raw], then every character
     * for the first syllable, then the first syllable's words, and finally the
     * near matches whose reading starts like the first symbol typed but not
     * like the whole first syllable. Each entry stays at its first place and
     * the list is capped. Every added entry's span covers only the first
     * syllable, so picking it leaves the rest of the reading composing; the
     * words for the whole reading cover [raw]. A near match is a mistype
     * correction, so picking one never learns it.
     */
    private fun expandedCandidates(
        base: List<CandidateChoice>,
        raw: String
    ): List<CandidateChoice> {
        val choices = base.distinctBy { it.text }.toMutableList()
        val seen = choices.mapTo(mutableSetOf()) { it.text }
        val segments = splitSegments(raw)
        if (segments.size > 1 && choices.size < MAX_CANDIDATE_COUNT) {
            for (word in lexicon.prefixCandidates(raw, MAX_CANDIDATE_COUNT)) {
                if (choices.size >= MAX_CANDIDATE_COUNT) break
                if (seen.add(word)) {
                    choices.add(CandidateChoice(word, raw, 0, raw.length))
                }
            }
            val first = segments.first()
            val firstReading = raw.substring(0, first.end)
            if (choices.size < MAX_CANDIDATE_COUNT) {
                for (word in getSortedCandidates(firstReading)) {
                    if (choices.size >= MAX_CANDIDATE_COUNT) break
                    if (word.codePointCount(0, word.length) != 1) continue
                    if (seen.add(word)) {
                        choices.add(CandidateChoice(word, firstReading, 0, first.end))
                    }
                }
            }
            if (choices.size < MAX_CANDIDATE_COUNT) {
                for (word in getSortedPrefixCandidates(firstReading)) {
                    if (choices.size >= MAX_CANDIDATE_COUNT) break
                    if (word.codePointCount(0, word.length) == 1) continue
                    if (seen.add(word)) {
                        choices.add(CandidateChoice(word, firstReading, 0, first.end))
                    }
                }
            }
            if (choices.size < MAX_CANDIDATE_COUNT) {
                val firstSymbol = firstReading.substring(0, 1)
                for (word in getSortedPrefixCandidates(firstSymbol)) {
                    if (choices.size >= MAX_CANDIDATE_COUNT) break
                    if (seen.add(word)) {
                        choices.add(
                            CandidateChoice(
                                word,
                                firstReading,
                                0,
                                first.end,
                                isNearMatch = true
                            )
                        )
                    }
                }
            }
        }
        return choices.take(MAX_CANDIDATE_COUNT)
    }

    private fun getSortedCandidates(raw: String): List<String> {
        sortedCandidateCache[raw]?.let { return it }
        val dictionaryCandidates = candidatesForKey(raw)
        if (!personalized) {
            sortedCandidateCache[raw] = dictionaryCandidates
            return dictionaryCandidates
        }

        val userCandidates = userCandidatesForKey(raw)
        val lookupReadings = lookupVariants(raw)
        val learnedCounts = storeOrDefault<Map<String, Int>>(emptyMap()) {
            it.getLearningCounts(lookupReadings)
        }
        val learnedCandidates = storeOrDefault<List<String>>(emptyList()) {
            it.getLearnedCandidates(lookupReadings)
        }
        if (dictionaryCandidates.isEmpty() &&
            userCandidates.isEmpty() &&
            learnedCandidates.isEmpty()
        ) {
            sortedCandidateCache[raw] = emptyList()
            return emptyList()
        }
        return CandidateRanking.order(
            manualCandidates = userCandidates,
            dictionaryCandidates = dictionaryCandidates,
            learnedCounts = learnedCounts,
            learnedCandidates = learnedCandidates
        ).also {
            sortedCandidateCache[raw] = it
        }
    }

    /**
     * The strip's ranking for words whose reading starts with [prefix]: the
     * user's own entries and learned words first, then the dictionary's prefix
     * order. Learning can sit on any longer reading that starts with the
     * prefix, as when the word was picked as a whole phrase elsewhere.
     */
    private fun getSortedPrefixCandidates(prefix: String): List<String> {
        sortedPrefixCache[prefix]?.let { return it }
        val dictionaryCandidates = lexicon.prefixCandidates(prefix, MAX_CANDIDATE_COUNT)
        if (!personalized) {
            sortedPrefixCache[prefix] = dictionaryCandidates
            return dictionaryCandidates
        }

        val userCandidates = userCandidatesForKey(prefix)
        val learned = learnedCandidatesForPrefix(prefix)
        if (dictionaryCandidates.isEmpty() &&
            userCandidates.isEmpty() &&
            learned.second.isEmpty()
        ) {
            sortedPrefixCache[prefix] = emptyList()
            return emptyList()
        }
        return CandidateRanking.order(
            manualCandidates = userCandidates,
            dictionaryCandidates = dictionaryCandidates,
            learnedCounts = learned.first,
            learnedCandidates = learned.second
        ).also {
            sortedPrefixCache[prefix] = it
        }
    }

    /**
     * The learned words on readings that start with [prefix], with the same
     * counts and order the store gives an exact-reading lookup: the count
     * first, then the newest, then the word.
     */
    private fun learnedCandidatesForPrefix(
        prefix: String
    ): Pair<Map<String, Int>, List<String>> {
        val entries = storeOrDefault<List<CandidateLearningEntry>>(emptyList()) {
            it.getLearningForReadingPrefix(prefix)
        }
        if (entries.isEmpty()) return emptyMap<String, Int>() to emptyList()

        val counts = mutableMapOf<String, Int>()
        val updatedAt = mutableMapOf<String, Long>()
        for (entry in entries) {
            counts[entry.word] = ((counts[entry.word] ?: 0).toLong() + entry.count)
                .coerceAtMost(Int.MAX_VALUE.toLong())
                .toInt()
            updatedAt[entry.word] = maxOf(updatedAt[entry.word] ?: 0L, entry.updatedAt)
        }
        val words = counts.keys.sortedWith(
            compareByDescending<String> { counts[it] ?: 0 }
                .thenByDescending { updatedAt[it] ?: 0L }
                .thenBy { it }
        )
        return counts to words
    }

    private fun userCandidatesForKey(raw: String): List<String> {
        if (!personalized || store == null) return emptyList()
        userCandidateCache[raw]?.let { return it }
        val candidates = storeOrDefault<List<String>>(emptyList()) {
            it.getCandidates(lookupVariants(raw))
        }
        userCandidateCache[raw] = candidates
        return candidates
    }

    private fun candidatesForKey(raw: String): List<String> {
        val merged = mutableListOf<String>()
        for (key in lookupVariants(raw)) {
            lexicon.candidates(key)?.forEach { candidate ->
                if (candidate !in merged) merged.add(candidate)
            }
        }
        // A single syllable typed with a tone no character has (ㄖㄢˋ) still
        // offers its other tones, so one slip does not empty the whole sentence.
        if (merged.isEmpty() && splitSegments(raw).size == 1) {
            lexicon.candidates(stripTones(raw))?.let(merged::addAll)
        }
        promoteNeutralToneParticles(raw, merged)
        return merged
    }

    /**
     * Particles such as 嗎, 個, 的, 了 are often typed with whatever tone is
     * nearest (ㄇㄚˋ, ㄍㄜˊ). For a single toned syllable, move its two most
     * common neutral-tone characters up to the third and fourth slots so they
     * are on screen.
     */
    private fun promoteNeutralToneParticles(raw: String, merged: MutableList<String>) {
        val segments = splitSegments(raw)
        if (segments.size != 1 || !raw.endsWith(segments[0].text)) return
        val mark = raw.lastOrNull()
        if (mark == null || mark !in TONE_CHARS || mark == NEUTRAL_TONE_CHAR) return
        val base = raw.dropLast(1)
        val particles = (
            COMMON_PARTICLES[base].orEmpty() +
                lexicon.candidates("$base$NEUTRAL_TONE_CHAR").orEmpty()
            )
            .filter { it.codePointCount(0, it.length) == 1 }
            .distinct()
            .take(NEUTRAL_PARTICLES)
        if (particles.isEmpty() || merged.isEmpty()) return
        var slot = minOf(NEUTRAL_PARTICLE_SLOT, merged.size)
        for (particle in particles) {
            val existing = merged.indexOf(particle)
            if (existing in 0 until slot) continue
            if (existing >= 0) merged.removeAt(existing)
            merged.add(minOf(slot, merged.size), particle)
            slot++
        }
    }

    private fun prefixCandidatesForKey(raw: String): List<String> =
        lexicon.prefixCandidates(raw, PREFIX_CANDIDATE_LIMIT)

    private fun splitSegments(text: String): List<ZhuyinSegment> =
        ZhuyinComposition.splitSegments(text, ::isKnownUntonedSyllable)

    private fun isKnownUntonedSyllable(value: String): Boolean =
        value in STANDALONE_FINALS || lexicon.candidates(value) != null

    private fun recomputePageFromComposing() {
        val prefix = composingText.substring(0, composingSelection().first)
        val last = splitSegments(prefix).lastOrNull()
        showFinalPage = prefix.isNotEmpty() && last?.hasTone != true
    }

    private fun cycleCandidate() {
        if (candidateChoices.isEmpty()) return
        selectedCandidateIndex = (selectedCandidateIndex + 1).floorMod(candidateChoices.size)
    }

    private fun applyToneAtCaret(tone: String) {
        val segments = splitSegments(composingText.toString())
        val cursor = composingSelection().first
        val last = segments.firstOrNull { cursor > it.start && cursor <= it.end }
            ?: segments.firstOrNull() ?: return

        // The dictionary may read "ㄔㄕ" as one untoned run; a caret right after a
        // complete syllable such as ㄔ means the tone belongs to that syllable.
        val baseEnd = if (last.hasTone) last.end - 1 else last.end
        if (cursor in last.start + 1 until baseEnd &&
            lexicon.isLegalBaseSyllable(composingText.substring(last.start, cursor))
        ) {
            composingText.insert(cursor, tone)
            composingSelectionStart = cursor + tone.length
            composingSelectionEnd = composingSelectionStart
            return
        }

        if (last.hasTone && last.end > last.start) {
            composingText.deleteCharAt(last.end - 1)
        }
        composingText.insert(if (last.hasTone) last.end - 1 else last.end, tone)
        composingSelectionStart = last.end + if (last.hasTone) 0 else tone.length
        composingSelectionEnd = composingSelectionStart
    }

    /**
     * Records the pick and its continuation, returning the next-word context
     * from just before the first store call that succeeded, or `null` when
     * nothing was recorded.
     */
    private fun wordSelected(
        reading: String,
        word: String,
        learnAllowed: Boolean,
        learned: MutableList<Pair<String, String>>
    ): String? {
        if (!personalized) {
            clearNextWordContext()
            return null
        }
        val current = store
        var recordedFrom: String? = null
        if (learnAllowed && learning && current != null) {
            val contextBefore = lastCommittedWord
            try {
                current.recordSelection(reading, word)
                learned.add(reading to word)
                recordedFrom = contextBefore
                learnContinuation(word, current)?.let(learned::add)
                clearSortedCandidateCaches()
            } catch (error: Throwable) {
                onError(error)
            }
        }
        lastCommittedWord = word.takeIf(NextWordSuggestions::eligible).orEmpty()
        return recordedFrom
    }

    private fun learnContinuation(
        word: String,
        current: UserDictionaryStore
    ): Pair<String, String>? {
        val previous = lastCommittedWord
        if (!NextWordSuggestions.eligible(previous) || !NextWordSuggestions.eligible(word)) {
            return null
        }
        val reading = NextWordSuggestions.learningKey(previous)
        current.recordSelection(reading, word)
        return reading to word
    }

    private fun showNextWordSuggestions() {
        if (composingText.isNotEmpty()) return
        val previous = lastCommittedWord
        nextWordSuggestions = if (personalized && previous.isNotEmpty()) {
            val learned = storeOrDefault<List<String>>(emptyList()) {
                it.getLearnedCandidates(listOf(NextWordSuggestions.learningKey(previous)))
            }
            NextWordSuggestions.suggest(previous, learned, lexicon.nextWords(previous))
        } else {
            emptyList()
        }
    }

    private fun resetToInitial() {
        correctingWordByWord = false
        convertedText.clear()
        pendingPicks.clear()
        lastActionWasPick = false
        composingText.clear()
        composingSelectionStart = 0
        composingSelectionEnd = 0
        nextWordSuggestions = emptyList()
        candidateChoices = emptyList()
        selectedCandidateIndex = -1
        showFinalPage = false
        alternativeChoice = null
        singleCharactersOnly = false
    }

    private fun lookupVariants(raw: String): List<String> {
        val variants = linkedSetOf<String>()
        variants.add(raw)
        variants.add(markLastSegmentAsNeutralTone(raw))
        // Toneless lookup is for readings with a syllable typed without a
        // tone. When every syllable has a tone it would match words with other
        // tones, such as 泥污 for ㄋㄧˇㄨˋ, and let them outrank the words
        // actually typed. A run such as ㄞㄋㄧ can hide an untoned syllable:
        // splitBaseRun joins it as one known key, and the tone after it then
        // covers the join.
        if (hasUntonedSyllable(raw)) variants.add(stripTones(raw))
        variants.add(markUntonedSegmentsAsFirstTone(raw))
        return variants.filter { it.isNotEmpty() }
    }

    /**
     * Whether [raw] has a syllable typed without a tone. Besides a segment
     * with no tone, a toned segment can cover a joined run: splitBaseRun
     * matches the longest known untoned key, so ㄞㄋㄧ stays one segment until
     * the tone after its last syllable arrives. Such a base is not a single
     * syllable, so the run held an untoned one.
     */
    private fun hasUntonedSyllable(raw: String): Boolean =
        splitSegments(raw).any { segment ->
            if (!segment.hasTone) return@any true
            val base = segment.text.dropLast(1)
            base.isNotEmpty() && !isSingleSyllable(base)
        }

    /** Whether [base] can be one untoned syllable, as initial, medial, final. */
    private fun isSingleSyllable(base: String): Boolean {
        var index = 0
        if (index < base.length && base[index] in INITIALS) index++
        if (index < base.length && base[index] in MEDIALS) index++
        if (index < base.length && base[index] in FINALS) index++
        return index == base.length
    }

    private fun stripTones(raw: String): String =
        raw.filter { it !in TONE_CHARS }

    private fun markUntonedSegmentsAsFirstTone(raw: String): String {
        val segments = splitSegments(raw)
        if (segments.isEmpty()) return raw
        val builder = StringBuilder()
        var cursor = 0
        for (segment in segments) {
            if (cursor < segment.start) builder.append(raw.substring(cursor, segment.start))
            builder.append(segment.text)
            if (!segment.hasTone) builder.append(FIRST_TONE)
            cursor = segment.end
        }
        if (cursor < raw.length) builder.append(raw.substring(cursor))
        return builder.toString()
    }

    private fun markLastSegmentAsNeutralTone(raw: String): String {
        val segments = splitSegments(raw)
        val last = segments.lastOrNull() ?: return raw
        val builder = StringBuilder(raw)
        if (last.hasTone && last.end > last.start) {
            builder.deleteCharAt(last.end - 1)
            builder.insert(last.end - 1, NEUTRAL_TONE_CHAR)
        } else {
            builder.insert(last.end, NEUTRAL_TONE_CHAR)
        }
        return builder.toString()
    }

    private fun <T> storeOrDefault(default: T, block: (UserDictionaryStore) -> T): T {
        val current = store ?: return default
        return try {
            block(current)
        } catch (error: Throwable) {
            onError(error)
            default
        }
    }

    private fun composingSelection(): Pair<Int, Int> {
        val start = if (composingSelectionStart < 0) composingText.length
        else composingSelectionStart.coerceIn(0, composingText.length)
        val end = if (composingSelectionEnd < 0) composingText.length
        else composingSelectionEnd.coerceIn(0, composingText.length)
        return minOf(start, end) to maxOf(start, end)
    }

    private fun composingSelectionInComposing(): Pair<Int, Int> {
        val (start, end) = composingSelection()
        val offset = convertedText.length
        return offset + start to offset + end
    }

    private fun currentEdit(commit: String = ""): SessionEdit {
        val (start, end) = composingSelectionInComposing()
        return SessionEdit(commit, composing, start, end, convertedText.length)
    }

    private fun Int.floorMod(modulus: Int): Int =
        ((this % modulus) + modulus) % modulus

    private companion object {
        private const val PREFIX_CANDIDATE_LIMIT = 18
        private const val MAX_CANDIDATE_COUNT = 200
        private const val CANDIDATE_CACHE_CAPACITY = 128
        private const val NEUTRAL_PARTICLES = 2
        private const val NEUTRAL_PARTICLE_SLOT = 2
        private const val FIRST_TONE = "ˉ"
        private const val NEUTRAL_TONE_CHAR = '˙'
        private val TONE_ORDER = listOf('ˉ', 'ˊ', 'ˇ', 'ˋ', '˙')
        private val TONE_CHARS = TONE_ORDER.toSet()
        private val STANDALONE_FINALS = setOf(
            "ㄚ", "ㄛ", "ㄜ", "ㄝ", "ㄞ", "ㄟ", "ㄠ", "ㄡ",
            "ㄢ", "ㄣ", "ㄤ", "ㄥ", "ㄦ", "ㄧ", "ㄨ", "ㄩ"
        )
        private val INITIALS = setOf(
            'ㄅ', 'ㄆ', 'ㄇ', 'ㄈ', 'ㄉ', 'ㄊ', 'ㄋ', 'ㄌ',
            'ㄍ', 'ㄎ', 'ㄏ', 'ㄐ', 'ㄑ', 'ㄒ',
            'ㄓ', 'ㄔ', 'ㄕ', 'ㄖ', 'ㄗ', 'ㄘ', 'ㄙ'
        )
        private val MEDIALS = setOf('ㄧ', 'ㄨ', 'ㄩ')
        private val FINALS = setOf(
            'ㄚ', 'ㄛ', 'ㄜ', 'ㄝ', 'ㄞ', 'ㄟ', 'ㄠ', 'ㄡ',
            'ㄢ', 'ㄣ', 'ㄤ', 'ㄥ', 'ㄦ'
        )
        private val ZHUYIN_SYMBOLS = INITIALS + MEDIALS + FINALS

        /**
         * Everyday particles and measure words, ahead of the dictionary's
         * neutral-tone order, plus 一 and 不, whose tone changes with the next
         * syllable (一個 ㄧˊ, 一天 ㄧˋ, 不是 ㄅㄨˊ).
         */
        private val COMMON_PARTICLES = mapOf(
            "ㄧ" to listOf("一"), "ㄅㄨ" to listOf("不"),
            "ㄇㄚ" to listOf("嗎"), "ㄍㄜ" to listOf("個"), "ㄉㄜ" to listOf("的"),
            "ㄌㄜ" to listOf("了"), "ㄅㄚ" to listOf("吧"), "ㄋㄜ" to listOf("呢"), "ㄌㄚ" to listOf("啦")
        )
    }
}
