package com.github.zaksingh.pgmgjetbrains.services

import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import java.util.concurrent.ConcurrentHashMap

@Service(Service.Level.PROJECT)
class FileMappingService(private val project: Project) {
    private val logger = logger<FileMappingService>()
    private val checkResults = ConcurrentHashMap<VirtualFile, FileCheckData>()

    data class FileCheckData(
        val checkResult: PlpgsqlCheckService.CheckResult,
        val span: PostgresNotifyService.Span,
        val timestamp: Long = System.currentTimeMillis()
    )

    data class MappedIssue(
        val issue: PlpgsqlCheckService.Issue,
        val absoluteLine: Int
    )

    fun updateCheckResults(
        file: VirtualFile,
        checkResult: PlpgsqlCheckService.CheckResult,
        span: PostgresNotifyService.Span
    ) {
        checkResults[file] = FileCheckData(checkResult, span)
        logger.info("Updated check results for ${file.path}: ${checkResult.issues.size} issues")
    }

    fun getCheckResults(file: VirtualFile): FileCheckData? {
        return checkResults[file]
    }

    fun getMappedIssues(file: VirtualFile): List<MappedIssue> {
        val data = checkResults[file] ?: return emptyList()
        return mapIssuesToFileLines(data.checkResult, data.span)
    }

    private fun mapIssuesToFileLines(
        checkResult: PlpgsqlCheckService.CheckResult,
        span: PostgresNotifyService.Span
    ): List<MappedIssue> {
        return checkResult.issues.mapNotNull { issue ->
            val functionLine = issue.statement?.lineNumber?.toIntOrNull() ?: return@mapNotNull null
            
            val absoluteLine = span.start_line + functionLine - 1
            
            if (absoluteLine in span.start_line..span.end_line) {
                MappedIssue(issue, absoluteLine)
            } else {
                logger.warn("Line $absoluteLine is outside span ${span.start_line}..${span.end_line}")
                null
            }
        }
    }

    fun clearResults(file: VirtualFile) {
        checkResults.remove(file)
    }

    fun clearAllResults() {
        checkResults.clear()
    }
}