package com.salt.video

import java.io.IOException
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class FileOperationsTest {
    private val clip = Clip("content://media/external/video/media/13", "演示.mp4", "Movies", 125, 456, 789)

    @Test fun savedOperationKeepsTheOriginalTarget() {
        for (action in FileAction.entries) {
            val request = FileRequest(action, clip, "Movies/样片", "content://docs/tree/13")
            assertEquals(request, FileRequest.restore(request.saved()))
            for (result in FilePrompt.entries) {
                assertEquals(result == request.prompt, request.accepts(result, clip.uri))
                // Android already deleted the original on confirmation. Only reconcile its row.
                assertEquals(result == FilePrompt.Delete && action == FileAction.Delete,
                    request.accepts(result, "content://media/external/video/media/42"))
            }
            assertNull(FileRequest.restore(request.saved().dropLast(1)))
        }
    }

    @Test fun errorsDoNotLeakPrivatePathsOrSwallowCancellation() {
        assertFalse(fileProblem(IOException("/private/name")).contains("private"))
        assertFalse(fileProblem(SecurityException("/private/name")).contains("private"))
        assertThrows(CancellationException::class.java) { fileProblem(CancellationException()) }
    }
}
