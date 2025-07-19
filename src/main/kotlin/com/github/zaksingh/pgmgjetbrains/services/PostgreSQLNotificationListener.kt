package com.github.zaksingh.pgmgjetbrains.services

import com.intellij.database.psi.DbDataSource
import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.postgresql.PGNotification
import java.util.concurrent.atomic.AtomicBoolean

/**
 * PostgreSQL notification listener using hybrid approach:
 * - Direct JDBC connection for LISTEN/NOTIFY (via PostgreSQLListenConnection)
 * - Database Tools API for plpgsql_check queries (existing DatabaseConnectionHelper)
 */
class PostgreSQLNotificationListener(
    private val project: Project,
    private val dataSource: DbDataSource,
    private val channels: List<String>
) : Disposable {
    
    private val logger = logger<PostgreSQLNotificationListener>()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    
    // State management
    private val running = AtomicBoolean(false)
    
    // Direct connection for LISTEN/NOTIFY
    private var listenConnection: PostgreSQLListenConnection? = null
    
    // Event processing
    private val notificationChannel = Channel<PGNotification>(Channel.UNLIMITED)
    private var processorJob: Job? = null
    
    // Event callback
    var onNotification: ((PGNotification) -> Unit)? = null
    
    fun start(): Boolean {
        if (running.get()) {
            logger.warn("Notification listener is already running for ${dataSource.name}")
            return false
        }
        
        try {
            // Read pgmg.toml configuration
            val config = PgmgConfigReader.readConfig(project)
            if (config == null) {
                logger.error("Cannot start LISTEN connection: pgmg.toml not found or invalid")
                logger.info("Please create pgmg.toml in project root with: connectionString = \"postgresql://user:pass@host:port/db\"")
                return false
            }
            
            logger.info("Starting notification listener for ${dataSource.name} using connection: ${maskConnectionString(config.connectionString)}")
            
            // Create direct JDBC connection for LISTEN/NOTIFY
            listenConnection = PostgreSQLListenConnection(config.connectionString, channels)
            
            // Set up connection status monitoring
            var wasConnected = false
            listenConnection!!.onConnectionStatusChanged = { connected ->
                when {
                    connected && !wasConnected -> {
                        logger.warn("LISTEN connection established for ${dataSource.name}")
                        wasConnected = true
                    }
                    !connected && wasConnected -> {
                        logger.warn("LISTEN connection lost for ${dataSource.name}")
                        wasConnected = false
                    }
                    // Don't log anything for initial "not connected" state
                }
            }
            
            // Set up notification forwarding
            listenConnection!!.onNotification = { notification ->
                notificationChannel.trySend(notification)
            }
            
            // Start the processor and connection
            running.set(true)
            startProcessorJob()
            
            val success = listenConnection!!.start()
            if (!success) {
                logger.error("Failed to start LISTEN connection for ${dataSource.name}")
                cleanup()
                return false
            }
            
            logger.info("PostgreSQL notification listener started successfully for ${dataSource.name}")
            return true
            
        } catch (e: Exception) {
            logger.error("Failed to start notification listener for ${dataSource.name}", e)
            cleanup()
            return false
        }
    }
    
    fun stop() {
        if (!running.get()) {
            return
        }
        
        logger.info("Stopping notification listener for ${dataSource.name}")
        running.set(false)
        
        // Stop processor job
        processorJob?.cancel()
        
        // Close notification channel
        notificationChannel.close()
        
        cleanup()
        
        logger.info("PostgreSQL notification listener stopped for ${dataSource.name}")
    }
    
    private fun startProcessorJob() {
        processorJob = scope.launch {
            logger.info("Starting notification processor for ${dataSource.name}")
            
            try {
                for (notification in notificationChannel) {
                    try {
                        logger.debug("Processing notification: ${notification.name} = ${notification.parameter}")
                        onNotification?.invoke(notification)
                    } catch (e: Exception) {
                        logger.error("Error processing notification", e)
                    }
                }
            } catch (e: Exception) {
                logger.error("Error in notification processor", e)
            } finally {
                logger.info("Notification processor ended for ${dataSource.name}")
            }
        }
    }
    
    private fun cleanup() {
        listenConnection?.stop()
        listenConnection?.dispose()
        listenConnection = null
    }
    
    private fun maskConnectionString(connectionString: String): String {
        return connectionString.replace(Regex("password=[^&\\s]*"), "password=***")
            .replace(Regex("://[^:]*:[^@]*@"), "://user:***@")
    }
    
    override fun dispose() {
        stop()
        scope.cancel()
    }
    
    fun isRunning(): Boolean = running.get()
    fun isWaiting(): Boolean = listenConnection?.isListening() == true
    fun isConnected(): Boolean = listenConnection?.isConnected() == true
    
    fun getConnectionStatus(): String {
        val connection = listenConnection ?: return "Not started"
        return when {
            !connection.isConnected() -> "Disconnected"
            !connection.isListening() -> "Connected but not listening"
            else -> "Connected and listening"
        }
    }
}