package com.github.zaksingh.pgmgjetbrains.startup

import com.intellij.database.psi.DbDataSource
import com.intellij.database.psi.DbPsiFacade
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.github.zaksingh.pgmgjetbrains.services.PostgresNotifyService
import com.github.zaksingh.pgmgjetbrains.services.PgmgConfigReader
import com.github.zaksingh.pgmgjetbrains.services.DatabaseMatcher
import com.github.zaksingh.pgmgjetbrains.services.StatusNotificationService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class PlpgsqlCheckStartupActivity : ProjectActivity {
    private val logger = logger<PlpgsqlCheckStartupActivity>()

    override suspend fun execute(project: Project) = withContext(Dispatchers.Main) {
        logger.info("PL/pgSQL Check plugin starting up for project: ${project.name}")
        
        val notifyService = project.getService(PostgresNotifyService::class.java)
        val statusNotificationService = project.service<StatusNotificationService>()
        
        val dbPsiFacade = DbPsiFacade.getInstance(project)
        val dataSources = dbPsiFacade.dataSources
        
        logger.info("Found ${dataSources.size} data source(s) in project")
        
        // Check for pgmg.toml configuration
        val config = PgmgConfigReader.readConfig(project)
        if (config == null) {
            logger.warn("No pgmg.toml found in project root. Please create one with:")
            logger.warn("connection_string = \"postgresql://username:password@host:port/database\"")
            statusNotificationService.notifyFirstTimeSetup()
            return@withContext
        }
        
        var matchingDataSourceFound = false
        
        for (dataSource in dataSources) {
            if (isPostgreSQLDataSource(dataSource)) {
                logger.info("Found PostgreSQL data source: ${dataSource.name}")
                
                // Check if this data source matches pgmg.toml
                if (DatabaseMatcher.matches(dataSource, config.connectionString)) {
                    logger.info("Data source ${dataSource.name} matches pgmg.toml configuration")
                    notifyService.startListening(dataSource)
                    matchingDataSourceFound = true
                } else {
                    logger.info("Data source ${dataSource.name} does not match pgmg.toml - will not use for notifications")
                }
            } else {
                logger.debug("Skipping non-PostgreSQL data source: ${dataSource.name}")
            }
        }
        
        if (!matchingDataSourceFound) {
            logger.warn("No PostgreSQL data sources match the pgmg.toml configuration")
            logger.warn("Please ensure your Database Tools connection matches the connectionString in pgmg.toml")
            statusNotificationService.notifyConfigurationIssue(
                "No PostgreSQL data sources match the pgmg.toml configuration"
            )
        }
        
        // Monitor for data source changes
        // Note: The DataSourceManagerListener API has changed in recent versions
        // For now, we only handle data sources that exist at startup
    }

    private fun isPostgreSQLDataSource(dataSource: DbDataSource): Boolean {
        val dbms = dataSource.dbms ?: return false
        return dbms.isPostgres
    }
}