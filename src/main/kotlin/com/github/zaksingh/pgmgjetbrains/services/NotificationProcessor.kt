package com.github.zaksingh.pgmgjetbrains.services

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.intellij.database.psi.DbDataSource
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import org.postgresql.PGNotification

/**
 * Processes PostgreSQL notifications and dispatches them to appropriate handlers.
 * Follows the command processing pattern from idea-plpgdebugger.
 */
class NotificationProcessor(
    private val project: Project,
    private val scope: CoroutineScope
) {
    private val logger = logger<NotificationProcessor>()
    private val mapper = jacksonObjectMapper()
    
    data class NotifyPayload(
        val type: String,
        val oid: Long,
        val schema: String,
        val name: String,
        val file: String,
        val span: Span
    )
    
    data class Span(
        val start_line: Int,
        val end_line: Int
    )
    
    /**
     * Process a notification from PostgreSQL.
     * Following the pattern from idea-plpgdebugger's command processing.
     */
    fun processNotification(notification: PGNotification, dataSource: DbDataSource) {
        logger.warn("Processing notification: channel='${notification.name}', payload='${notification.parameter}'")
        scope.launch {
            try {
                when (notification.name) {
                    "pgmg.object_loaded" -> handleObjectLoaded(notification, dataSource)
                    else -> {
                        logger.warn("Ignoring unknown notification channel: ${notification.name}")
                    }
                }
            } catch (e: Exception) {
                logger.error("Error processing notification from ${notification.name}", e)
            }
        }
    }
    
    private suspend fun handleObjectLoaded(notification: PGNotification, dataSource: DbDataSource) {
        try {
            val payload = mapper.readValue<NotifyPayload>(notification.parameter)
            logger.info("Received object_loaded notification: $payload")
            
            when (payload.type) {
                "function" -> handleFunctionLoaded(payload, dataSource)
                "view" -> handleViewLoaded(payload, dataSource)
                "type" -> handleTypeLoaded(payload, dataSource)
                else -> {
                    logger.debug("Ignoring unknown object type: ${payload.type}")
                }
            }
        } catch (e: Exception) {
            logger.error("Error parsing notification payload: ${notification.parameter}", e)
        }
    }
    
    private suspend fun handleFunctionLoaded(payload: NotifyPayload, dataSource: DbDataSource) {
        logger.info("Function loaded: ${payload.schema}.${payload.name} in ${payload.file}")
        
        try {
            val checkService = project.getService(PlpgsqlCheckService::class.java)
            checkService.checkFunction(
                dataSource = dataSource,
                functionOid = payload.oid,
                functionName = payload.name, // Keep for logging
                filePath = payload.file,
                span = PostgresNotifyService.Span(payload.span.start_line, payload.span.end_line)
            )
        } catch (e: Exception) {
            logger.error("Error checking function ${payload.schema}.${payload.name}", e)
        }
    }
    
    private suspend fun handleViewLoaded(payload: NotifyPayload, dataSource: DbDataSource) {
        logger.info("View loaded: ${payload.schema}.${payload.name} in ${payload.file}")
        // TODO: Implement view validation if needed
    }
    
    private suspend fun handleTypeLoaded(payload: NotifyPayload, dataSource: DbDataSource) {
        logger.info("Type loaded: ${payload.schema}.${payload.name} in ${payload.file}")
        // TODO: Implement type validation if needed
    }
}