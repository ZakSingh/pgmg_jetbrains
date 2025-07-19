package com.github.zaksingh.pgmgjetbrains.annotator

import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.ExternalAnnotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiFile
import com.github.zaksingh.pgmgjetbrains.services.FileMappingService
import com.github.zaksingh.pgmgjetbrains.services.PlpgsqlCheckService
import com.intellij.codeInspection.ProblemHighlightType

class PlpgsqlAnnotator : ExternalAnnotator<PlpgsqlAnnotator.FileInfo, List<PlpgsqlAnnotator.AnnotationInfo>>() {
    private val logger = logger<PlpgsqlAnnotator>()

    data class FileInfo(
        val file: PsiFile,
        val document: Document
    )

    data class AnnotationInfo(
        val range: TextRange,
        val severity: HighlightSeverity,
        val message: String,
        val tooltip: String,
        val highlightType: ProblemHighlightType
    )

    override fun collectInformation(file: PsiFile, editor: Editor, hasErrors: Boolean): FileInfo? {
        val document = editor.document
        return FileInfo(file, document)
    }

    override fun collectInformation(file: PsiFile): FileInfo? {
        val document = file.viewProvider.document ?: return null
        return FileInfo(file, document)
    }

    override fun doAnnotate(collectedInfo: FileInfo): List<AnnotationInfo>? {
        val project = collectedInfo.file.project
        val virtualFile = collectedInfo.file.virtualFile ?: return null
        
        val fileMappingService = project.getService(FileMappingService::class.java)
        val mappedIssues = fileMappingService.getMappedIssues(virtualFile)
        
        if (mappedIssues.isEmpty()) {
            return null
        }
        
        return mappedIssues.mapNotNull { mappedIssue ->
            createAnnotationInfo(mappedIssue, collectedInfo.document)
        }
    }

    override fun apply(file: PsiFile, annotationResult: List<AnnotationInfo>?, holder: AnnotationHolder) {
        if (annotationResult == null) return
        
        for (info in annotationResult) {
            val builder = when (info.severity) {
                HighlightSeverity.ERROR -> holder.newAnnotation(HighlightSeverity.ERROR, info.message)
                HighlightSeverity.WARNING -> holder.newAnnotation(HighlightSeverity.WARNING, info.message)
                else -> holder.newAnnotation(HighlightSeverity.INFORMATION, info.message)
            }
            
            builder
                .range(info.range)
                .tooltip(info.tooltip)
                .highlightType(info.highlightType)
                .create()
        }
    }

    private fun createAnnotationInfo(
        mappedIssue: FileMappingService.MappedIssue,
        document: Document
    ): AnnotationInfo? {
        val issue = mappedIssue.issue
        val lineNumber = mappedIssue.absoluteLine - 1
        
        if (lineNumber < 0 || lineNumber >= document.lineCount) {
            logger.warn("Line number $lineNumber is out of bounds for document with ${document.lineCount} lines")
            return null
        }
        
        val lineStartOffset = document.getLineStartOffset(lineNumber)
        val lineEndOffset = document.getLineEndOffset(lineNumber)
        val lineText = document.getText(TextRange(lineStartOffset, lineEndOffset))
        
        val trimmedText = lineText.trim()
        val trimStart = lineText.indexOf(trimmedText)
        
        val range = if (trimStart >= 0 && trimmedText.isNotEmpty()) {
            TextRange(lineStartOffset + trimStart, lineStartOffset + trimStart + trimmedText.length)
        } else {
            TextRange(lineStartOffset, lineEndOffset)
        }
        
        val severity = when (issue.level.lowercase()) {
            "error" -> HighlightSeverity.ERROR
            "warning" -> HighlightSeverity.WARNING
            else -> HighlightSeverity.INFORMATION
        }
        
        val highlightType = when (issue.level.lowercase()) {
            "error" -> ProblemHighlightType.ERROR
            "warning" -> ProblemHighlightType.WARNING
            else -> ProblemHighlightType.INFORMATION
        }
        
        val tooltip = buildTooltip(issue)
        
        return AnnotationInfo(
            range = range,
            severity = severity,
            message = issue.message,
            tooltip = tooltip,
            highlightType = highlightType
        )
    }

    private fun buildTooltip(issue: PlpgsqlCheckService.Issue): String {
        val parts = mutableListOf<String>()
        
        parts.add("<b>${issue.level.uppercase()}: ${issue.message}</b>")
        
        issue.context?.let {
            parts.add("<br/>Context: $it")
        }
        
        issue.query?.let {
            parts.add("<br/>Query: <code>${it.text}</code>")
        }
        
        issue.sqlState?.let {
            parts.add("<br/>SQL State: $it")
        }
        
        return parts.joinToString("")
    }
}