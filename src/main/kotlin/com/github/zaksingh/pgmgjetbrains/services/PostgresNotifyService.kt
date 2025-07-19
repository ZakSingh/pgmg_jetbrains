package com.github.zaksingh.pgmgjetbrains.services

import com.intellij.database.psi.DbDataSource
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.github.zaksingh.pgmgjetbrains.ui.ConnectionStatus
import kotlinx.coroutines.*

@Service(Service.Level.PROJECT)
class PostgresNotifyService(private val project: Project) : Disposable {
    private val logger = logger<PostgresNotifyService>()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    
    // Manage notification listeners per data source
    private val activeListeners = mutableMapOf<DbDataSource, PostgreSQLNotificationListener>()
    private val notificationProcessor = NotificationProcessor(project, scope)
    private val statusNotificationService = project.service<StatusNotificationService>()
    
    private var lastOverallStatus: ConnectionStatus? = null

    // Data classes for compatibility with existing code
    data class NotifyPayload(
        val type: String,
        val schema: String,
        val name: String,
        val file: String,
        val span: Span
    )

    data class Span(
        val start_line: Int,
        val end_line: Int
    )

    fun startListening(dataSource: DbDataSource) {
        stopListening(dataSource)
        
        // Check if this data source matches the pgmg.toml configuration
        val config = PgmgConfigReader.readConfig(project)
        if (config == null) {
            logger.info("No pgmg.toml found - skipping notification listener for ${dataSource.name}")
            return
        }
        
        if (!DatabaseMatcher.matches(dataSource, config.connectionString)) {
            logger.info("Data source ${dataSource.name} does not match pgmg.toml configuration - skipping")
            return
        }
        
        logger.info("Starting PostgreSQL notification listener for ${dataSource.name} (matches pgmg.toml)")
        
        // Create notification listener with pgmg.object_loaded channel
        val listener = PostgreSQLNotificationListener(
            project = project,
            dataSource = dataSource,
            channels = listOf("pgmg.object_loaded")
        )
        
        // Set up notification callback
        listener.onNotification = { notification ->
            logger.debug("Received notification on ${notification.name}: ${notification.parameter}")
            notificationProcessor.processNotification(notification, dataSource)
        }
        
        // Start the listener
        val success = listener.start()
        if (success) {
            activeListeners[dataSource] = listener
            logger.info("Successfully started notification listener for ${dataSource.name}")
            statusNotificationService.notifyConnectionEstablished(dataSource.name)
            checkAndNotifyStatusChange()
        } else {
            logger.error("Failed to start notification listener for ${dataSource.name}")
            statusNotificationService.notifyConnectionLost(dataSource.name, willRetry = false)
            listener.dispose()
            checkAndNotifyStatusChange()
        }
    }

    fun stopListening(dataSource: DbDataSource) {
        activeListeners[dataSource]?.let { listener ->
            logger.info("Stopping notification listener for ${dataSource.name}")
            listener.stop()
            listener.dispose()
            activeListeners.remove(dataSource)
            statusNotificationService.notifyConnectionLost(dataSource.name, willRetry = false)
            checkAndNotifyStatusChange()
        }
    }
    
    fun isListening(dataSource: DbDataSource): Boolean {
        return activeListeners[dataSource]?.isRunning() == true
    }
    
    fun getListenerStatus(dataSource: DbDataSource): String {
        val listener = activeListeners[dataSource] ?: return "Not running"
        return when {
            !listener.isRunning() -> "Stopped"
            !listener.isConnected() -> "Starting/Reconnecting"
            listener.isWaiting() -> "Connected and listening"
            else -> "Connected but not listening"
        }
    }
    
    /**
     * Get detailed connection status for monitoring
     */
    fun getDetailedStatus(dataSource: DbDataSource): String {
        val listener = activeListeners[dataSource] ?: return "Not configured"
        return listener.getConnectionStatus()
    }
    
    /**
     * Get all active listeners for debugging/monitoring purposes
     */
    fun getActiveListeners(): Map<DbDataSource, PostgreSQLNotificationListener> {
        return activeListeners.toMap()
    }
    
    /**
     * Get overall connection status for status bar widget
     */
    fun getOverallStatus(): ConnectionStatus {
        if (activeListeners.isEmpty()) {
            return ConnectionStatus.DISCONNECTED
        }
        
        val statuses = activeListeners.values.map { listener ->
            when {
                !listener.isRunning() -> ConnectionStatus.DISCONNECTED
                !listener.isConnected() -> ConnectionStatus.CONNECTING
                listener.isWaiting() -> ConnectionStatus.CONNECTED
                else -> ConnectionStatus.ERROR
            }
        }
        
        return when {
            statuses.all { it == ConnectionStatus.CONNECTED } -> ConnectionStatus.CONNECTED
            statuses.any { it == ConnectionStatus.ERROR } -> ConnectionStatus.ERROR
            statuses.any { it == ConnectionStatus.CONNECTING } -> ConnectionStatus.CONNECTING
            else -> ConnectionStatus.DISCONNECTED
        }
    }
    
    /**
     * Get number of active connections
     */
    fun getActiveConnectionCount(): Int {
        return activeListeners.values.count { it.isRunning() && it.isConnected() }
    }
    
    /**
     * Get connection details for status popup
     */
    fun getConnectionDetails(): Map<String, ConnectionStatus> {
        return activeListeners.mapKeys { (dataSource, _) -> dataSource.name }
            .mapValues { (_, listener) ->
                when {
                    !listener.isRunning() -> ConnectionStatus.DISCONNECTED
                    !listener.isConnected() -> ConnectionStatus.CONNECTING
                    listener.isWaiting() -> ConnectionStatus.CONNECTED
                    else -> ConnectionStatus.ERROR
                }
            }
    }
    
    /**
     * Check if overall status has changed and notify if needed
     */
    private fun checkAndNotifyStatusChange() {
        val currentStatus = getOverallStatus()
        if (currentStatus != lastOverallStatus) {
            statusNotificationService.notifyStatusChange(currentStatus)
            lastOverallStatus = currentStatus
        }
    }

    override fun dispose() {
        logger.info("Disposing PostgresNotifyService")
        
        // Stop all listeners
        activeListeners.values.forEach { listener ->
            try {
                listener.stop()
                listener.dispose()
            } catch (e: Exception) {
                logger.error("Error disposing listener", e)
            }
        }
        activeListeners.clear()
        
        // Cancel the scope
        scope.cancel()
    }
}