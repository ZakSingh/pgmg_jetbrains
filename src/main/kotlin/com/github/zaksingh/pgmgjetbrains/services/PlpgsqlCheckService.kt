package com.github.zaksingh.pgmgjetbrains.services

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.intellij.database.dataSource.DatabaseConnection
import com.intellij.database.psi.DbDataSource
import com.intellij.database.util.GuardedRef
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFileManager

@Service(Service.Level.PROJECT)
class PlpgsqlCheckService(private val project: Project) {
    private val logger = logger<PlpgsqlCheckService>()
    private val mapper = jacksonObjectMapper()

    data class CheckResult(
        val function: String,
        val issues: List<Issue>
    )

    data class Issue(
        val level: String,
        val message: String,
        val statement: Statement?,
        val query: Query?,
        val context: String?,
        val sqlState: String?
    )

    data class Statement(
        val lineNumber: String,
        val text: String
    )

    data class Query(
        val position: String,
        val text: String
    )

    suspend fun checkFunction(
        dataSource: DbDataSource,
        functionOid: Long,
        functionName: String, // For logging only
        filePath: String,
        span: PostgresNotifyService.Span
    ) {
        var connectionRef: GuardedRef<DatabaseConnection>? = null
        
        try {
            connectionRef = DatabaseConnectionHelper.getConnection(project, dataSource)
            if (connectionRef == null) {
                logger.error("Failed to get database connection for ${dataSource.name}")
                return
            }
            
            val dbConnection = connectionRef.get()
            val remoteConnection = dbConnection.remoteConnection
            
            val stmt = remoteConnection.prepareStatement(
                "SELECT plpgsql_check_function(?::oid, format := 'json')"
            )
            
            try {
                stmt.setLong(1, functionOid)
                val rs = stmt.executeQuery()
                
                if (rs.next()) {
                    val jsonResult = rs.getString(1)
                    val checkResult = mapper.readValue<CheckResult>(jsonResult)
                    
                    logger.info("Check result for $functionName (OID: $functionOid): ${checkResult.issues.size} issues found")
                    
                    ApplicationManager.getApplication().invokeLater {
                        updateAnnotations(filePath, checkResult, span)
                    }
                }
            } finally {
                stmt.close()
            }
        } catch (e: Exception) {
            logger.error("Error checking function $functionName (OID: $functionOid)", e)
        } finally {
            connectionRef?.close()
        }
    }

    private fun updateAnnotations(filePath: String, checkResult: CheckResult, span: PostgresNotifyService.Span) {
        // Resolve relative paths against project base path
        val absolutePath = if (filePath.startsWith("/") || filePath.matches(Regex("^[A-Za-z]:[/\\\\].*"))) {
            // Already absolute (Unix or Windows)
            filePath
        } else {
            // Relative path - resolve against project base
            val basePath = project.basePath ?: run {
                logger.error("Project base path is null")
                return
            }
            "$basePath/$filePath"
        }
        
        val virtualFile = VirtualFileManager.getInstance().findFileByUrl("file://$absolutePath") ?: run {
            logger.warn("Could not find file: $absolutePath (original: $filePath)")
            return
        }

        val fileMappingService = project.getService(FileMappingService::class.java)
        fileMappingService.updateCheckResults(virtualFile, checkResult, span)
        
        ApplicationManager.getApplication().runReadAction {
            val psiFile = com.intellij.psi.PsiManager.getInstance(project).findFile(virtualFile)
            psiFile?.let {
                com.intellij.codeInsight.daemon.DaemonCodeAnalyzer.getInstance(project).restart(it)
            }
        }
    }
}