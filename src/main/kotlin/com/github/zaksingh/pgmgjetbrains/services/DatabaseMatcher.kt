package com.github.zaksingh.pgmgjetbrains.services

import com.intellij.database.psi.DbDataSource
import com.intellij.openapi.diagnostic.logger
import java.net.URI

/**
 * Matches Database Tools data sources with pgmg.toml connection string
 * to ensure we're using the correct database for plpgsql_check operations.
 */
object DatabaseMatcher {
    private val logger = logger<DatabaseMatcher>()
    
    data class ConnectionInfo(
        val host: String,
        val port: Int,
        val database: String,
        val username: String?
    )
    
    /**
     * Parse a PostgreSQL connection string into components
     */
    fun parseConnectionString(connectionString: String): ConnectionInfo? {
        return try {
            val uri = URI(connectionString)
            
            val host = uri.host ?: "localhost"
            val port = if (uri.port != -1) uri.port else 5432
            val database = uri.path?.removePrefix("/") ?: "postgres"
            val username = uri.userInfo?.split(":")?.firstOrNull()
            
            ConnectionInfo(host, port, database, username)
            
        } catch (e: Exception) {
            logger.error("Failed to parse connection string: $connectionString", e)
            null
        }
    }
    
    /**
     * Check if a DbDataSource matches the pgmg.toml connection configuration
     */
    fun matches(dataSource: DbDataSource, connectionString: String): Boolean {
        return try {
            val configInfo = parseConnectionString(connectionString) ?: return false
            val dataSourceInfo = extractDataSourceInfo(dataSource) ?: return false
            
            val matches = dataSourceInfo.host == configInfo.host &&
                    dataSourceInfo.port == configInfo.port &&
                    dataSourceInfo.database == configInfo.database
            
            if (matches) {
                logger.info("Found matching data source: ${dataSource.name} -> ${configInfo.host}:${configInfo.port}/${configInfo.database}")
            } else {
                logger.debug("Data source ${dataSource.name} does not match pgmg.toml: " +
                        "${dataSourceInfo.host}:${dataSourceInfo.port}/${dataSourceInfo.database} != " +
                        "${configInfo.host}:${configInfo.port}/${configInfo.database}")
            }
            
            matches
            
        } catch (e: Exception) {
            logger.error("Error matching data source ${dataSource.name} with connection string", e)
            false
        }
    }
    
    /**
     * Extract connection information from a DbDataSource
     */
    private fun extractDataSourceInfo(dataSource: DbDataSource): ConnectionInfo? {
        return try {
            val delegate = dataSource.delegate
            if (delegate == null) {
                logger.debug("No delegate available for data source ${dataSource.name}")
                return null
            }
            
            // Try to get connection information from the data source
            // This is a simplified approach - in practice, you might need to access
            // the actual connection configuration differently depending on IntelliJ version
            val connectionConfig = when {
                delegate.hasProperty("url") -> {
                    val url = delegate.getProperty("url")?.toString()
                    if (url != null) parseConnectionString(url) else null
                }
                delegate.hasProperty("host") && delegate.hasProperty("port") && delegate.hasProperty("database") -> {
                    val host = delegate.getProperty("host")?.toString() ?: "localhost"
                    val port = delegate.getProperty("port")?.toString()?.toIntOrNull() ?: 5432
                    val database = delegate.getProperty("database")?.toString() ?: "postgres"
                    val username = delegate.getProperty("user")?.toString()
                    ConnectionInfo(host, port, database, username)
                }
                else -> {
                    logger.debug("Cannot extract connection info from data source ${dataSource.name}")
                    null
                }
            }
            
            connectionConfig
            
        } catch (e: Exception) {
            logger.error("Error extracting connection info from data source ${dataSource.name}", e)
            null
        }
    }
    
    /**
     * Helper extension to check if an object has a property
     */
    private fun Any.hasProperty(name: String): Boolean {
        return try {
            val method = this.javaClass.getMethod("get${name.capitalize()}")
            method != null
        } catch (e: Exception) {
            false
        }
    }
    
    /**
     * Helper extension to get a property value
     */
    private fun Any.getProperty(name: String): Any? {
        return try {
            val method = this.javaClass.getMethod("get${name.capitalize()}")
            method.invoke(this)
        } catch (e: Exception) {
            try {
                // Try alternative naming convention
                val field = this.javaClass.getDeclaredField(name)
                field.isAccessible = true
                field.get(this)
            } catch (e2: Exception) {
                null
            }
        }
    }
    
    /**
     * Find the data source that matches the pgmg.toml configuration
     */
    fun findMatchingDataSource(dataSources: List<DbDataSource>, connectionString: String): DbDataSource? {
        for (dataSource in dataSources) {
            if (matches(dataSource, connectionString)) {
                return dataSource
            }
        }
        return null
    }
}