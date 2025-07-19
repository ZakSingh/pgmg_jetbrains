package com.github.zaksingh.pgmgjetbrains.services

import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.logger
import kotlinx.coroutines.*
import org.postgresql.PGConnection
import org.postgresql.PGNotification
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds

/**
 * Direct JDBC connection to PostgreSQL for LISTEN/NOTIFY functionality.
 * This bypasses IntelliJ's Database Tools API to get full PostgreSQL driver access.
 * 
 * Note: Due to IntelliJ plugin classloader isolation, we must use direct driver
 * instantiation instead of DriverManager.getConnection(). The PostgreSQL driver
 * loaded in our plugin's classloader is not visible to the system DriverManager.
 */
class PostgreSQLListenConnection(
    private val connectionString: String,
    private val channels: List<String>
) : Disposable {
    
    private val logger = logger<PostgreSQLListenConnection>()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    
    // Connection state
    private var jdbcConnection: Connection? = null
    private var pgConnection: PGConnection? = null
    private val isConnected = AtomicBoolean(false)
    private val isListening = AtomicBoolean(false)
    
    // Jobs
    private var connectionJob: Job? = null
    private var listenerJob: Job? = null
    
    // Callbacks
    var onNotification: ((PGNotification) -> Unit)? = null
    var onConnectionStatusChanged: ((Boolean) -> Unit)? = null
    
    // Reconnection parameters
    private var reconnectAttempts = 0
    private val maxReconnectAttempts = 10
    private val baseReconnectDelay = 1.seconds
    
    fun start(): Boolean {
        if (isListening.get()) {
            logger.warn("PostgreSQL LISTEN connection is already active")
            return true
        }
        
        logger.warn("Starting PostgreSQL LISTEN connection to: ${maskConnectionString(connectionString)}")
        
        connectionJob = scope.launch {
            connectWithRetry()
        }
        
        return true
    }
    
    fun stop() {
        logger.info("Stopping PostgreSQL LISTEN connection")
        
        isListening.set(false)
        connectionJob?.cancel()
        listenerJob?.cancel()
        
        disconnectInternal()
    }
    
    private suspend fun connectWithRetry() {
        while (scope.isActive && reconnectAttempts < maxReconnectAttempts) {
            try {
                if (connectInternal()) {
                    reconnectAttempts = 0 // Reset on successful connection
                    startListening()
                    return
                }
            } catch (e: Exception) {
                logger.error("Connection attempt failed", e)
            }
            
            reconnectAttempts++
            val delay = baseReconnectDelay * (1 shl minOf(reconnectAttempts - 1, 6)) // Exponential backoff, max 64x
            logger.warn("Connection failed, retrying in ${delay.inWholeSeconds}s (attempt $reconnectAttempts/$maxReconnectAttempts)")
            
            try {
                delay(delay)
            } catch (e: CancellationException) {
                logger.info("Connection retry cancelled")
                return
            }
        }
        
        logger.error("Failed to connect after $maxReconnectAttempts attempts")
    }
    
    private fun connectInternal(): Boolean {
        return try {
            disconnectInternal() // Clean up any existing connection
            
            // Load PostgreSQL JDBC driver
            if (!loadPostgreSQLDriver()) {
                logger.error("Failed to load PostgreSQL JDBC driver")
                return false
            }
            
            // Normalize connection string format
            val normalizedConnectionString = normalizeConnectionString(connectionString)
            
            logger.warn("Establishing JDBC connection to: ${maskConnectionString(normalizedConnectionString)}")
            
            // Use direct driver instantiation (required for IntelliJ plugin environment)
            jdbcConnection = createDirectConnection(normalizedConnectionString)
            
            if (jdbcConnection == null) {
                logger.error("Failed to establish JDBC connection")
                return false
            }
            
            logger.warn("JDBC connection established successfully")
            
            // Unwrap to get PGConnection
            pgConnection = jdbcConnection?.unwrap(PGConnection::class.java)
            
            if (pgConnection == null) {
                logger.error("Failed to unwrap PostgreSQL connection")
                return false
            }
            
            // Set up LISTEN commands
            jdbcConnection?.createStatement()?.use { stmt ->
                channels.forEach { channel ->
                    stmt.execute("LISTEN \"$channel\"")
                    logger.warn("Successfully executed LISTEN for channel: $channel")
                }
            }
            
            isConnected.set(true)
            onConnectionStatusChanged?.invoke(true)
            logger.info("PostgreSQL LISTEN connection established successfully")
            true
            
        } catch (e: SQLException) {
            logger.error("Failed to establish PostgreSQL connection", e)
            disconnectInternal()
            false
        } catch (e: Exception) {
            logger.error("Unexpected error during connection", e)
            disconnectInternal()
            false
        }
    }
    
    private suspend fun startListening() {
        if (!isConnected.get()) {
            logger.warn("Cannot start listening - not connected")
            return
        }
        
        isListening.set(true)
        listenerJob = scope.launch {
            logger.warn("Starting NOTIFY polling loop")
            
            var pollCount = 0
            try {
                while (isListening.get() && isConnected.get() && scope.isActive) {
                    if (pollCount % 100 == 0) { // Log every 10 seconds (100 * 100ms)
                        logger.warn("NOTIFY polling active, checked ${pollCount} times")
                    }
                    pollCount++
                    try {
                        val currentPgConnection = pgConnection
                        val currentJdbcConnection = jdbcConnection
                        
                        if (currentPgConnection == null || currentJdbcConnection == null) {
                            logger.warn("Connection lost during listening")
                            break
                        }
                        
                        if (currentJdbcConnection.isClosed) {
                            logger.warn("JDBC connection closed, reconnecting...")
                            break
                        }
                        
                        // Poll for notifications
                        val notifications = currentPgConnection.notifications
                        if (notifications != null && notifications.isNotEmpty()) {
                            for (notification in notifications) {
                                logger.warn("Received NOTIFY: channel='${notification.name}', payload='${notification.parameter}'")
                                onNotification?.invoke(notification)
                            }
                        }
                        
                        // Small delay to prevent busy waiting
                        delay(100)
                        
                    } catch (e: SQLException) {
                        logger.warn("SQL error during notification polling", e)
                        break
                    } catch (e: Exception) {
                        logger.error("Unexpected error during notification polling", e)
                        delay(1000) // Wait a bit before retrying
                    }
                }
            } catch (e: CancellationException) {
                logger.info("Notification polling cancelled")
            } finally {
                logger.info("NOTIFY polling loop ended")
                
                // If we exit the loop due to connection issues and we're still supposed to be listening,
                // trigger reconnection
                if (isListening.get() && scope.isActive) {
                    logger.info("Connection lost, attempting to reconnect...")
                    isConnected.set(false)
                    onConnectionStatusChanged?.invoke(false)
                    
                    connectionJob = scope.launch {
                        connectWithRetry()
                    }
                }
            }
        }
    }
    
    private fun disconnectInternal() {
        try {
            // Send UNLISTEN commands
            if (jdbcConnection != null && !jdbcConnection!!.isClosed) {
                jdbcConnection!!.createStatement().use { stmt ->
                    channels.forEach { channel ->
                        try {
                            stmt.execute("UNLISTEN \"$channel\"")
                        } catch (e: SQLException) {
                            logger.debug("Error sending UNLISTEN for $channel", e)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            logger.debug("Error during UNLISTEN cleanup", e)
        }
        
        try {
            jdbcConnection?.close()
        } catch (e: Exception) {
            logger.debug("Error closing JDBC connection", e)
        }
        
        jdbcConnection = null
        pgConnection = null
        isConnected.set(false)
        onConnectionStatusChanged?.invoke(false)
    }
    
    private fun loadPostgreSQLDriver(): Boolean {
        return try {
            Class.forName("org.postgresql.Driver")
            logger.warn("PostgreSQL JDBC driver loaded successfully")
            true
        } catch (e: ClassNotFoundException) {
            logger.error("PostgreSQL JDBC driver not found in classpath", e)
            false
        }
    }
    
    private fun createDirectConnection(connectionString: String): Connection? {
        return try {
            // Instantiate the PostgreSQL driver directly (required for plugin classloader isolation)
            val driverClass = Class.forName("org.postgresql.Driver")
            val driver = driverClass.getDeclaredConstructor().newInstance() as java.sql.Driver
            
            // Parse connection string to get properties
            val uri = java.net.URI(connectionString)
            val props = java.util.Properties()
            
            // Extract username and password from URI
            uri.userInfo?.let { userInfo ->
                val parts = userInfo.split(":")
                if (parts.isNotEmpty()) {
                    props.setProperty("user", parts[0])
                }
                if (parts.size > 1) {
                    props.setProperty("password", parts[1])
                }
            }
            
            // Build JDBC URL without user info
            val jdbcUrl = "jdbc:postgresql://${uri.host}:${if (uri.port != -1) uri.port else 5432}${uri.path}"
            
            logger.warn("Attempting direct driver connection to: ${maskConnectionString(jdbcUrl)}")
            val connection = driver.connect(jdbcUrl, props)
            
            if (connection == null) {
                logger.error("PostgreSQL driver returned null connection - check connection string format")
            } else {
                logger.warn("Direct driver connection successful!")
            }
            
            connection
            
        } catch (e: Exception) {
            logger.error("Failed to create PostgreSQL connection", e)
            null
        }
    }
    
    private fun normalizeConnectionString(connectionString: String): String {
        // Convert postgres:// to postgresql:// for JDBC driver compatibility
        return connectionString.replace("^postgres://".toRegex(), "postgresql://")
    }
    
    private fun maskConnectionString(connectionString: String): String {
        // Mask password in connection string for logging
        return connectionString.replace(Regex("password=[^&\\s]*"), "password=***")
    }
    
    fun isConnected(): Boolean = isConnected.get()
    fun isListening(): Boolean = isListening.get()
    
    override fun dispose() {
        stop()
        scope.cancel()
    }
}