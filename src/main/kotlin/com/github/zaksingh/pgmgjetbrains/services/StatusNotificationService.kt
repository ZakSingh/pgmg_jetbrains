package com.github.zaksingh.pgmgjetbrains.services

import com.intellij.notification.*
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.intellij.openapi.diagnostic.logger
import com.github.zaksingh.pgmgjetbrains.ui.ConnectionStatus

@Service(Service.Level.PROJECT)
class StatusNotificationService(private val project: Project) {
    
    private val logger = logger<StatusNotificationService>()
    
    companion object {
        private val NOTIFICATION_GROUP = NotificationGroupManager.getInstance()
            .getNotificationGroup("PL/pgSQL Check Status")
    }
    
    private var lastNotifiedStatus: ConnectionStatus? = null
    private var lastErrorTime: Long = 0
    private val ERROR_NOTIFICATION_COOLDOWN = 60000 // 1 minute
    
    fun notifyStatusChange(newStatus: ConnectionStatus, details: String = "") {
        // Only notify on actual status changes
        if (newStatus == lastNotifiedStatus) {
            return
        }
        
        lastNotifiedStatus = newStatus
        
        when (newStatus) {
            ConnectionStatus.CONNECTED -> {
                showNotification(
                    "PL/pgSQL Check Connected",
                    "Extension is now actively listening for database changes",
                    NotificationType.INFORMATION
                )
            }
            ConnectionStatus.DISCONNECTED -> {
                showNotification(
                    "PL/pgSQL Check Disconnected",
                    "Extension is no longer listening for database changes. Check your pgmg.toml configuration.",
                    NotificationType.WARNING
                )
            }
            ConnectionStatus.ERROR -> {
                // Rate limit error notifications
                val currentTime = System.currentTimeMillis()
                if (currentTime - lastErrorTime > ERROR_NOTIFICATION_COOLDOWN) {
                    showNotification(
                        "PL/pgSQL Check Connection Error",
                        "Failed to connect to database. $details",
                        NotificationType.ERROR
                    )
                    lastErrorTime = currentTime
                }
            }
            ConnectionStatus.CONNECTING -> {
                // Don't spam connecting notifications
                logger.info("PL/pgSQL Check is connecting to database")
            }
        }
    }
    
    fun notifyConfigurationIssue(message: String, actionable: Boolean = true) {
        val content = if (actionable) {
            "$message\n\nPlease check your pgmg.toml configuration file."
        } else {
            message
        }
        
        showNotification(
            "PL/pgSQL Check Configuration",
            content,
            NotificationType.WARNING
        )
    }
    
    fun notifyConnectionEstablished(dataSourceName: String) {
        showNotification(
            "Database Connection Established",
            "Now listening for changes on: $dataSourceName",
            NotificationType.INFORMATION
        )
    }
    
    fun notifyConnectionLost(dataSourceName: String, willRetry: Boolean = true) {
        val message = if (willRetry) {
            "Connection lost to: $dataSourceName. Will attempt to reconnect..."
        } else {
            "Connection lost to: $dataSourceName"
        }
        
        showNotification(
            "Database Connection Lost",
            message,
            NotificationType.WARNING
        )
    }
    
    fun notifyFirstTimeSetup() {
        val notification = NOTIFICATION_GROUP.createNotification(
            "PL/pgSQL Check Setup Required",
            "Welcome to PL/pgSQL Check! To get started, create a pgmg.toml file in your project root.",
            NotificationType.INFORMATION
        )
        
        notification.addAction(object : NotificationAction("View Documentation") {
            override fun actionPerformed(e: com.intellij.openapi.actionSystem.AnActionEvent, notification: Notification) {
                // Could open documentation or show setup wizard
                notification.expire()
            }
        })
        
        notification.addAction(object : NotificationAction("Create pgmg.toml") {
            override fun actionPerformed(e: com.intellij.openapi.actionSystem.AnActionEvent, notification: Notification) {
                // Could create a sample pgmg.toml file
                notification.expire()
            }
        })
        
        notification.notify(project)
    }
    
    private fun showNotification(title: String, content: String, type: NotificationType) {
        val notification = NOTIFICATION_GROUP.createNotification(title, content, type)
        notification.notify(project)
        
        logger.info("Notification sent: [$type] $title - $content")
    }
    
    fun reset() {
        lastNotifiedStatus = null
        lastErrorTime = 0
    }
}