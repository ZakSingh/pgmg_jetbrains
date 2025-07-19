package com.github.zaksingh.pgmgjetbrains.inspection

import com.intellij.codeInspection.*
import com.intellij.openapi.diagnostic.logger
import com.intellij.psi.PsiFile
import com.github.zaksingh.pgmgjetbrains.services.FileMappingService
import com.github.zaksingh.pgmgjetbrains.services.PlpgsqlCheckService

/**
 * Local inspection that integrates plpgsql_check results with the Problems View.
 */
class PlpgsqlCheckInspection : LocalInspectionTool() {
    private val logger = logger<PlpgsqlCheckInspection>()

    override fun getDisplayName(): String = "PL/pgSQL Check"
    
    override fun getShortName(): String = "PlpgsqlCheck"
    
    override fun getGroupDisplayName(): String = "PostgreSQL"
    
    override fun isEnabledByDefault(): Boolean = true
    
    override fun getStaticDescription(): String? {
        return "Reports errors and warnings from plpgsql_check PostgreSQL extension"
    }

    override fun checkFile(
        file: PsiFile,
        manager: InspectionManager,
        isOnTheFly: Boolean
    ): Array<ProblemDescriptor>? {
        val virtualFile = file.virtualFile ?: return null
        
        val fileMappingService = file.project.getService(FileMappingService::class.java)
        val mappedIssues = fileMappingService.getMappedIssues(virtualFile)
        
        if (mappedIssues.isEmpty()) {
            return null
        }
        
        val problems = mutableListOf<ProblemDescriptor>()
        
        for (mappedIssue in mappedIssues) {
            val issue = mappedIssue.issue
            val lineNumber = mappedIssue.absoluteLine - 1
            
            if (lineNumber < 0 || lineNumber >= file.textLength) {
                continue
            }
            
            // Find the element at the line
            val document = file.viewProvider.document ?: continue
            val lineStartOffset = document.getLineStartOffset(lineNumber)
            val lineEndOffset = document.getLineEndOffset(lineNumber)
            
            val elementAtLine = file.findElementAt(lineStartOffset) ?: continue
            
            val highlightType = when (issue.level.lowercase()) {
                "error" -> ProblemHighlightType.ERROR
                "warning" -> ProblemHighlightType.WARNING
                else -> ProblemHighlightType.WEAK_WARNING
            }
            
            val description = buildProblemDescription(issue)
            
            val problemDescriptor = manager.createProblemDescriptor(
                elementAtLine,
                description,
                isOnTheFly,
                emptyArray<LocalQuickFix>(),
                highlightType
            )
            
            problems.add(problemDescriptor)
        }
        
        return problems.toTypedArray()
    }
    
    private fun buildProblemDescription(issue: PlpgsqlCheckService.Issue): String {
        val parts = mutableListOf<String>()
        
        parts.add(issue.message)
        
        issue.context?.let {
            parts.add("Context: $it")
        }
        
        issue.sqlState?.let {
            parts.add("(SQL State: $it)")
        }
        
        return parts.joinToString(" ")
    }
}