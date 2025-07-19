package com.github.zaksingh.pgmgjetbrains.toolWindow

import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.JBColor
import com.github.zaksingh.pgmgjetbrains.services.PostgresNotifyService
import com.github.zaksingh.pgmgjetbrains.ui.ConnectionStatus
import java.awt.BorderLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import javax.swing.*
import javax.swing.border.EmptyBorder
import java.awt.Font

class PgmgToolWindowFactory : ToolWindowFactory {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val pgmgToolWindow = PgmgToolWindow(project)
        val content = ContentFactory.getInstance().createContent(pgmgToolWindow.getContent(), null, false)
        toolWindow.contentManager.addContent(content)
    }
}

class PgmgToolWindow(private val project: Project) {
    private val postgresNotifyService = project.service<PostgresNotifyService>()
    
    private val statusLabel = JLabel("Status: Checking...")
    private val connectionCountLabel = JLabel("Active Connections: 0")
    private val connectionDetailsArea = JBTextArea()
    private val refreshButton = JButton("Refresh")
    
    init {
        setupUI()
        refreshStatus()
        
        // Set up refresh button
        refreshButton.addActionListener { refreshStatus() }
        
        // Auto-refresh every 5 seconds
        Timer(5000) { refreshStatus() }.start()
    }
    
    fun getContent(): JComponent {
        val panel = JPanel(BorderLayout())
        panel.border = EmptyBorder(10, 10, 10, 10)
        
        // Header panel
        val headerPanel = JPanel(GridBagLayout())
        val gbc = GridBagConstraints()
        
        // Status section
        gbc.gridx = 0; gbc.gridy = 0; gbc.anchor = GridBagConstraints.WEST
        gbc.insets = Insets(0, 0, 5, 0)
        headerPanel.add(JLabel("PL/pgSQL Check Extension").apply {
            font = font.deriveFont(Font.BOLD, 16f)
        }, gbc)
        
        gbc.gridy++
        headerPanel.add(statusLabel, gbc)
        
        gbc.gridy++
        headerPanel.add(connectionCountLabel, gbc)
        
        gbc.gridy++; gbc.fill = GridBagConstraints.NONE
        gbc.insets = Insets(10, 0, 0, 0)
        headerPanel.add(refreshButton, gbc)
        
        panel.add(headerPanel, BorderLayout.NORTH)
        
        // Connection details section
        val detailsPanel = JPanel(BorderLayout())
        detailsPanel.border = BorderFactory.createTitledBorder("Connection Details")
        
        connectionDetailsArea.isEditable = false
        connectionDetailsArea.font = Font(Font.MONOSPACED, Font.PLAIN, 12)
        connectionDetailsArea.background = JBColor.background()
        
        detailsPanel.add(JBScrollPane(connectionDetailsArea), BorderLayout.CENTER)
        panel.add(detailsPanel, BorderLayout.CENTER)
        
        return panel
    }
    
    private fun setupUI() {
        statusLabel.font = statusLabel.font.deriveFont(Font.BOLD)
        connectionCountLabel.font = connectionCountLabel.font.deriveFont(Font.PLAIN)
    }
    
    private fun refreshStatus() {
        SwingUtilities.invokeLater {
            updateStatus()
        }
    }
    
    private fun updateStatus() {
        val overallStatus = postgresNotifyService.getOverallStatus()
        val activeCount = postgresNotifyService.getActiveConnectionCount()
        val connectionDetails = postgresNotifyService.getConnectionDetails()
        
        // Update status label with color
        statusLabel.text = "Status: ${overallStatus.displayName}"
        statusLabel.foreground = when (overallStatus) {
            ConnectionStatus.CONNECTED -> JBColor.GREEN
            ConnectionStatus.CONNECTING -> JBColor.YELLOW
            ConnectionStatus.DISCONNECTED -> JBColor.GRAY
            ConnectionStatus.ERROR -> JBColor.RED
        }
        
        // Update connection count
        connectionCountLabel.text = "Active Connections: $activeCount"
        
        // Update connection details
        val detailsText = buildString {
            if (connectionDetails.isEmpty()) {
                append("No database connections configured.\n\n")
                append("To get started:\n")
                append("1. Create a pgmg.toml file in your project root\n")
                append("2. Configure your PostgreSQL connection\n")
                append("3. Add matching data sources in Database Tools\n")
            } else {
                append("Database Connections:\n")
                append("=" + "=".repeat(50) + "\n\n")
                
                connectionDetails.forEach { (dataSourceName, status) ->
                    append("• $dataSourceName\n")
                    append("  Status: ${status.displayName}\n")
                    
                    // Get detailed status from the service
                    val activeListeners = postgresNotifyService.getActiveListeners()
                    val dataSource = activeListeners.keys.find { it.name == dataSourceName }
                    if (dataSource != null) {
                        val detailedStatus = postgresNotifyService.getDetailedStatus(dataSource)
                        append("  Details: $detailedStatus\n")
                    }
                    append("\n")
                }
                
                // Add summary
                append("Summary:\n")
                append("-".repeat(20) + "\n")
                append("Total configured: ${connectionDetails.size}\n")
                append("Currently active: $activeCount\n")
                
                val connectedCount = connectionDetails.values.count { it == ConnectionStatus.CONNECTED }
                val connectingCount = connectionDetails.values.count { it == ConnectionStatus.CONNECTING }
                val errorCount = connectionDetails.values.count { it == ConnectionStatus.ERROR }
                
                if (connectedCount > 0) append("Connected: $connectedCount\n")
                if (connectingCount > 0) append("Connecting: $connectingCount\n")
                if (errorCount > 0) append("Errors: $errorCount\n")
            }
        }
        
        connectionDetailsArea.text = detailsText
        connectionDetailsArea.caretPosition = 0
    }
}