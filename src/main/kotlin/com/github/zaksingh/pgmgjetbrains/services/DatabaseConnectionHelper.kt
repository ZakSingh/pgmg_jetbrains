package com.github.zaksingh.pgmgjetbrains.services

import com.intellij.database.console.session.DatabaseSessionManager
import com.intellij.database.dataSource.DatabaseConnection
import com.intellij.database.dataSource.connection.DGDepartment
import com.intellij.database.psi.DbDataSource
import com.intellij.database.util.DbImplUtilCore
import com.intellij.database.util.GuardedRef
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.database.util.ErrorHandler

object DatabaseConnectionHelper {
    private val logger = logger<DatabaseConnectionHelper>()

    fun getConnection(
        project: Project,
        dataSource: DbDataSource
    ): GuardedRef<DatabaseConnection>? {
        var connectionRef: GuardedRef<DatabaseConnection>? = null
        
        try {
            // Convert DbDataSource to LocalDataSource (which implements DatabaseConnectionPoint)
            val localDataSource = DbImplUtilCore.getMaybeLocalDataSource(dataSource)
            if (localDataSource == null) {
                logger.error("Could not get LocalDataSource from ${dataSource.name}")
                return null
            }
            
            ProgressManager.getInstance().run(
                object : Task.Modal(project, "Connecting to Database", true) {
                    override fun run(indicator: ProgressIndicator) {
                        try {
                            val facade = DatabaseSessionManager.getFacade(
                                project,
                                localDataSource, // LocalDataSource implements DatabaseConnectionPoint
                                null,
                                null,
                                true,
                                object : ErrorHandler() {},
                                DGDepartment.DEBUGGER
                            )
                            connectionRef = facade.runSync { facade.connect() }
                        } catch (e: Exception) {
                            logger.error("Failed to connect to database ${dataSource.name}", e)
                        }
                    }
                }
            )
        } catch (e: Exception) {
            logger.error("Error obtaining database connection", e)
        }
        
        return connectionRef
    }
}