package com.evgenltd.financemanager.common.service

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.mock.web.MockMultipartFile
import java.nio.file.Files
import java.nio.file.Path

class FileServiceTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `store - preserves a safe extension and load returns unchanged bytes`() {
        val service = FileService(tempDir.toString())
        val content = "date,amount\n2026-01-01,10".toByteArray()

        val filename = service.store(MockMultipartFile("file", "bank.Export.CSV", "text/csv", content))
        val loaded = service.load(filename) { it.readAllBytes() }

        assertThat(filename).endsWith(".csv")
        assertThat(loaded).isEqualTo(content)
    }

    @Test
    fun `store - creates a missing files directory`() {
        val directory = tempDir.resolve("missing").resolve("files")
        val service = FileService(directory.toString())

        val filename = service.store(MockMultipartFile("file", "bank.csv", "text/csv", "x".toByteArray()))

        assertThat(directory.resolve(filename)).exists()
    }

    @Test
    fun `cleanup - creates a missing files directory instead of failing`() {
        val directory = tempDir.resolve("missing")
        val service = FileService(directory.toString())

        service.cleanup()

        assertThat(Files.isDirectory(directory)).isTrue()
    }
}
