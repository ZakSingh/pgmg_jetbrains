package com.github.zaksingh.pgmgjetbrains.services

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFileManager
import java.io.File
import java.util.*

/**
 * Reads pgmg.toml configuration file from the project root.
 */
object PgmgConfigReader {
    private val logger = logger<PgmgConfigReader>()
    
    data class PgmgConfig(
        val connectionString: String
    )
    
    fun readConfig(project: Project): PgmgConfig? {
        return try {
            val projectBasePath = project.basePath ?: return null
            val configFile = File(projectBasePath, "pgmg.toml")
            
            if (!configFile.exists()) {
                logger.info("pgmg.toml not found at ${configFile.absolutePath}")
                return null
            }
            
            val content = configFile.readText()
            parseTomlConfig(content)
            
        } catch (e: Exception) {
            logger.error("Error reading pgmg.toml", e)
            null
        }
    }
    
    private fun parseTomlConfig(content: String): PgmgConfig? {
        return try {
            // Simple TOML parser for connectionString field
            val lines = content.lines()
            var connectionString: String? = null
            
            for (line in lines) {
                val trimmed = line.trim()
                if (trimmed.startsWith("connection_string")) {
                    // Parse: connection_string = "postgresql://..."
                    val parts = trimmed.split("=", limit = 2)
                    if (parts.size == 2) {
                        connectionString = parts[1].trim()
                            .removeSurrounding("\"")
                            .removeSurrounding("'")
                    }
                }
            }
            
            if (connectionString != null) {
                PgmgConfig(connectionString)
            } else {
                logger.warn("connection_string not found in pgmg.toml")
                null
            }
            
        } catch (e: Exception) {
            logger.error("Error parsing pgmg.toml", e)
            null
        }
    }
}