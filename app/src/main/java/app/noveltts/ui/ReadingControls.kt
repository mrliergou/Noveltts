package app.noveltts.ui

internal enum class ReadingAction { START, PAUSE, RESUME, STOP_PREVIEW }

/** Shared by the workbench and mini-player. Preview cancellation must keep the reading session. */
internal data class ReadingControls(
    val primary: ReadingAction,
    val primaryEnabled: Boolean,
    val preparing: Boolean,
    val showStop: Boolean,
    val showSegments: Boolean,
    val previousEnabled: Boolean,
    val nextEnabled: Boolean,
    val showRestart: Boolean,
    val showResumeReading: Boolean,
)

internal fun MainUiState.readingControls(): ReadingControls {
    val reading = !isPreview && (isSpeaking || isPaused)
    val ready = reading && currentSegmentIndex in 0 until totalSegments
    val preparing = isSpeaking && !isPreview && !ready
    val action = when {
        isPreview -> ReadingAction.STOP_PREVIEW
        isSpeaking -> ReadingAction.PAUSE
        isPaused -> ReadingAction.RESUME
        else -> ReadingAction.START
    }
    return ReadingControls(
        primary = action,
        primaryEnabled = when (action) {
            ReadingAction.START -> text.isNotBlank()
            ReadingAction.PAUSE -> ready
            else -> true
        },
        preparing = preparing,
        showStop = reading,
        showSegments = reading && totalSegments > 0,
        previousEnabled = ready && currentSegmentIndex > 0,
        nextEnabled = ready && currentSegmentIndex < totalSegments - 1,
        showRestart = isPaused && !isPreview,
        showResumeReading = isPreview && isPaused,
    )
}
