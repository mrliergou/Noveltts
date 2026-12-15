package app.noveltts.ui

import app.noveltts.data.online.OnlineService
import app.noveltts.data.voicepack.voiceDescriptor
import app.noveltts.ui.online.OnlineServicesState
import app.noveltts.ui.online.ServiceVoiceDraft
import org.junit.Assert.*
import org.junit.Test

class OnlineServicesViewModelTest {
    @Test fun draftPreviewUsesUnsavedParametersWithoutPublishingToSavedService() {
        val service = OnlineService(id = "service-preview")
        val original = service.voices.first()
        val current = service.voiceDescriptor(original, "account-generation", null)
        val draftVoice = original.copy(speed = 1.45f, volume = .65f, instruction = "轻声且缓慢")
        val draft = ServiceVoiceDraft(service, draftVoice)
        val preview = draft.preview(listOf(current), 1.2f)

        assertTrue(preview.draftPreview)
        assertEquals(1.45f, preview.defaultSpeed / 1.2f, .002f)
        assertEquals(.65f, preview.defaultVolume, .001f)
        assertEquals("轻声且缓慢", preview.speechInstruction)
        assertEquals(original, service.voices.first())
        assertEquals(original.remoteId, service.voices.first().remoteId)
        assertNull(preview.onlineStatus)
        assertFalse(OnlineServicesState(original = service, draft = service).dirty)
        assertTrue(OnlineServicesState(original = service, draft = service.copy(model = "other")).dirty)
    }

    @Test fun draftPreviewBlocksDisabledServiceAndAllowsTestingDisabledVoice() {
        val service = OnlineService(id = "service-disabled", enabled = false)
        val original = service.voices.first()
        val current = service.copy(enabled = true).voiceDescriptor(original, "account-generation", null)
        assertTrue(runCatching { ServiceVoiceDraft(service, original).preview(listOf(current), 1f) }
            .exceptionOrNull()?.message.orEmpty().contains("停用"))

        val hiddenService = OnlineService(id = "service-hidden", voices = listOf(original.copy(enabled = false)))
        val hiddenCurrent = hiddenService.voiceDescriptor(hiddenService.voices.single(), "account-generation", null)
        val hiddenPreview = ServiceVoiceDraft(hiddenService, hiddenService.voices.single().copy(enabled = false))
            .preview(listOf(hiddenCurrent), 1f)
        assertTrue(hiddenPreview.usable)
        assertTrue(hiddenPreview.userEnabled)
        assertFalse(hiddenService.voices.single().enabled)
    }
}