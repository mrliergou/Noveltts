package app.noveltts.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsLogVerbosityTest {

    @Test
    fun offBasicAndVerboseFilterLevelsAndApplyDistinctCapacities() {
        val logger = DiagnosticsLogger()

        logger.setVerbosity(LogVerbosity.OFF)
        logger.debug(Category.ENGINE, "d")
        logger.info(Category.ENGINE, "i")
        logger.warn(Category.ENGINE, "w")
        logger.error(Category.ENGINE, "e")
        assertTrue(logger.entries().isEmpty())

        logger.setVerbosity(LogVerbosity.BASIC)
        logger.debug(Category.ENGINE, "d")
        logger.info(Category.ENGINE, "i")
        logger.warn(Category.ENGINE, "w")
        logger.error(Category.ENGINE, "e")
        assertEquals(listOf(Level.WARN, Level.ERROR), logger.entries().map { it.level })

        logger.setVerbosity(LogVerbosity.VERBOSE)
        repeat(600) { idx -> logger.debug(Category.SPEECH, "msg-$idx") }
        assertTrue("VERBOSE should retain >500 entries", logger.entries().size > 500)
        assertTrue(LogVerbosity.VERBOSE.maxMemoryEntries > LogVerbosity.BASIC.maxMemoryEntries)
        assertTrue(LogVerbosity.VERBOSE.maxHistoryFiles > LogVerbosity.BASIC.maxHistoryFiles)
    }
}
