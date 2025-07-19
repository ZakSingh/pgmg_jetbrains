package com.github.zaksingh.pgmgjetbrains.actions

import com.intellij.openapi.project.Project
import com.intellij.database.psi.DbDataSource
import com.intellij.database.psi.DbPsiFacade
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.github.zaksingh.pgmgjetbrains.services.PlpgsqlCheckService
import com.github.zaksingh.pgmgjetbrains.services.PostgresNotifyService
import com.github.zaksingh.pgmgjetbrains.services.DatabaseConnectionHelper
import com.github.zaksingh.pgmgjetbrains.services.DatabaseMatcher
import com.github.zaksingh.pgmgjetbrains.services.PgmgConfigReader
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.database.util.GuardedRef
import com.intellij.database.dataSource.DatabaseConnection
import kotlinx.coroutines.runBlocking

/**
 * Action to check the current PostgreSQL function at cursor position.
 * This is a simplified version that searches for function names without full PSI parsing.
 */
class CheckCurrentFunctionAction : AnAction() {
    private val logger = logger<CheckCurrentFunctionAction>()

    data class FunctionInfo(
        val name: String,
        val startOffset: Int,
        val endOffset: Int
    )

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val psiFile = e.getData(CommonDataKeys.PSI_FILE) ?: return
        
        // Find the function at the current cursor position
        val offset = editor.caretModel.offset
        val document = editor.document
        val text = document.text
        
        // Find CREATE FUNCTION boundaries
        val functionInfo = findFunctionAtOffset(text, offset)
        if (functionInfo == null) {
            showNotification(project, "No function found at cursor position", NotificationType.WARNING)
            return
        }
        
        // Get the matching data source
        val dataSource = findMatchingDataSource(project) ?: run {
            showNotification(
                project,
                "No matching PostgreSQL data source found. Please configure pgmg.toml and ensure Database Tools connection matches.",
                NotificationType.ERROR
            )
            return
        }
        
        ProgressManager.getInstance().run(object : Task.Backgroundable(project, "Checking Function", true) {
            override fun run(indicator: ProgressIndicator) {
                try {
                    checkFunction(
                        project, 
                        functionInfo, 
                        dataSource, 
                        psiFile.virtualFile.path,
                        document
                    )
                } catch (e: Exception) {
                    logger.error("Error checking function", e)
                    showNotification(
                        project,
                        "Error checking function: ${e.message}",
                        NotificationType.ERROR
                    )
                }
            }
        })
    }
    
    override fun update(e: AnActionEvent) {
        val project = e.project
        val editor = e.getData(CommonDataKeys.EDITOR)
        val psiFile = e.getData(CommonDataKeys.PSI_FILE)
        
        val enabled = project != null && editor != null && psiFile != null &&
                psiFile.language.id.equals("SQL", ignoreCase = true)
        
        e.presentation.isEnabledAndVisible = enabled
    }
    
    private fun findFunctionAtOffset(text: String, offset: Int): FunctionInfo? {
        // Simple regex to find CREATE FUNCTION statements
        val pattern = Regex(
            """(?i)CREATE\s+(?:OR\s+REPLACE\s+)?FUNCTION\s+(\w+)\s*\([^)]*\)""",
            RegexOption.MULTILINE
        )
        
        val matches = pattern.findAll(text)
        for (match in matches) {
            val functionStart = match.range.first
            
            // Find the end of the function ($$...$$)
            val functionEnd = findFunctionEnd(text, functionStart)
            
            if (offset >= functionStart && offset <= functionEnd) {
                return FunctionInfo(
                    name = match.groupValues[1],
                    startOffset = functionStart,
                    endOffset = functionEnd
                )
            }
        }
        
        return null
    }
    
    private fun findFunctionEnd(text: String, startOffset: Int): Int {
        // Look for $$ LANGUAGE pattern to find end
        val endPattern = Regex("""(?i)\$\$\s+LANGUAGE\s+\w+\s*;""")
        val match = endPattern.find(text, startOffset)
        return match?.range?.last ?: (startOffset + 100) // fallback
    }
    
    private fun findMatchingDataSource(project: Project): DbDataSource? {
        val config = PgmgConfigReader.readConfig(project) ?: return null
        val dbPsiFacade = DbPsiFacade.getInstance(project)
        
        return dbPsiFacade.dataSources.firstOrNull { dataSource ->
            dataSource.dbms?.isPostgres == true &&
                    DatabaseMatcher.matches(dataSource, config.connectionString)
        }
    }
    
    private fun checkFunction(
        project: Project,
        functionInfo: FunctionInfo,
        dataSource: DbDataSource,
        filePath: String,
        document: com.intellij.openapi.editor.Document
    ) {
        // Get the function's OID from the database
        val functionOid = getFunctionOid(project, dataSource, functionInfo.name) ?: run {
            showNotification(
                project,
                "Function '${functionInfo.name}' not found in database. Please ensure it has been created.",
                NotificationType.WARNING
            )
            return
        }
        
        // Get line span of the function
        val startLine = document.getLineNumber(functionInfo.startOffset) + 1
        val endLine = document.getLineNumber(functionInfo.endOffset) + 1
        
        // Run the check
        val checkService = project.getService(PlpgsqlCheckService::class.java)
        runBlocking {
            checkService.checkFunction(
                dataSource = dataSource,
                functionOid = functionOid,
                functionName = functionInfo.name,
                filePath = filePath,
                span = PostgresNotifyService.Span(startLine, endLine)
            )
        }
        
        showNotification(
            project,
            "Check completed for function: ${functionInfo.name}",
            NotificationType.INFORMATION
        )
    }
    
    private fun getFunctionOid(
        project: Project,
        dataSource: DbDataSource,
        functionName: String
    ): Long? {
        var connectionRef: GuardedRef<DatabaseConnection>? = null
        
        try {
            connectionRef = DatabaseConnectionHelper.getConnection(project, dataSource)
            if (connectionRef == null) {
                logger.error("Failed to get database connection")
                return null
            }
            
            val connection = connectionRef.get()
            val remoteConnection = connection.remoteConnection
            
            // Query for function OID
            // Note: This is simplified - in reality we'd need to handle schemas and overloads
            val stmt = remoteConnection.prepareStatement(
                """
                SELECT oid 
                FROM pg_proc 
                WHERE proname = ? 
                LIMIT 1
                """.trimIndent()
            )
            
            try {
                stmt.setString(1, functionName)
                val rs = stmt.executeQuery()
                if (rs.next()) {
                    return rs.getLong("oid")
                }
            } finally {
                stmt.close()
            }
            
            return null
            
        } catch (e: Exception) {
            logger.error("Error getting function OID", e)
            return null
        } finally {
            connectionRef?.close()
        }
    }
    
    private fun showNotification(
        project: Project,
        content: String,
        type: NotificationType
    ) {
        NotificationGroupManager.getInstance()
            .getNotificationGroup("PL/pgSQL Check")
            .createNotification(content, type)
            .notify(project)
    }
}