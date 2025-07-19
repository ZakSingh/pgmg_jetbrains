package com.github.zaksingh.pgmgjetbrains.actions

import com.intellij.database.psi.DbDataSource
import com.intellij.database.psi.DbPsiFacade
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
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
 * Action to check all PostgreSQL functions in the current file.
 * This is a simplified version that searches for function names without full PSI parsing.
 */
class CheckAllFunctionsInFileAction : AnAction() {
    private val logger = logger<CheckAllFunctionsInFileAction>()

    data class FunctionInfo(
        val name: String,
        val startOffset: Int,
        val endOffset: Int
    )

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val psiFile = e.getData(CommonDataKeys.PSI_FILE) ?: return
        val document = psiFile.viewProvider.document ?: return
        val text = document.text
        
        // Find all functions in the file
        val functions = findAllFunctions(text)
        
        if (functions.isEmpty()) {
            showNotification(project, "No functions found in this file", NotificationType.WARNING)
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
        
        ProgressManager.getInstance().run(object : Task.Backgroundable(
            project,
            "Checking ${functions.size} Functions",
            true
        ) {
            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = false
                var checked = 0
                var errors = 0
                
                for ((index, function) in functions.withIndex()) {
                    if (indicator.isCanceled) break
                    
                    indicator.fraction = index.toDouble() / functions.size
                    indicator.text = "Checking function ${index + 1} of ${functions.size}: ${function.name}"
                    
                    try {
                        checkFunction(
                            project, 
                            function, 
                            dataSource, 
                            psiFile.virtualFile.path,
                            document
                        )
                        checked++
                    } catch (e: Exception) {
                        logger.error("Error checking function ${function.name}", e)
                        errors++
                    }
                }
                
                val message = buildString {
                    append("Checked $checked function${if (checked != 1) "s" else ""}")
                    if (errors > 0) {
                        append(" ($errors error${if (errors != 1) "s" else ""})")
                    }
                }
                
                showNotification(
                    project,
                    message,
                    if (errors > 0) NotificationType.WARNING else NotificationType.INFORMATION
                )
            }
        })
    }
    
    override fun update(e: AnActionEvent) {
        val project = e.project
        val psiFile = e.getData(CommonDataKeys.PSI_FILE)
        
        val enabled = project != null && psiFile != null &&
                psiFile.language.id.equals("SQL", ignoreCase = true)
        
        e.presentation.isEnabledAndVisible = enabled
    }
    
    private fun findAllFunctions(text: String): List<FunctionInfo> {
        val functions = mutableListOf<FunctionInfo>()
        
        // Simple regex to find CREATE FUNCTION statements
        val pattern = Regex(
            """(?i)CREATE\s+(?:OR\s+REPLACE\s+)?FUNCTION\s+(\w+)\s*\([^)]*\)""",
            RegexOption.MULTILINE
        )
        
        val matches = pattern.findAll(text)
        for (match in matches) {
            val functionStart = match.range.first
            val functionEnd = findFunctionEnd(text, functionStart)
            
            functions.add(FunctionInfo(
                name = match.groupValues[1],
                startOffset = functionStart,
                endOffset = functionEnd
            ))
        }
        
        return functions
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
            logger.warn("Function '${functionInfo.name}' not found in database")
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
                return null
            }
            
            val connection = connectionRef.get()
            val remoteConnection = connection.remoteConnection
            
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
            logger.error("Error getting function OID for $functionName", e)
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