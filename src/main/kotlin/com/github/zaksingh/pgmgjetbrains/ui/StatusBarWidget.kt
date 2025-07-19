package com.github.zaksingh.pgmgjetbrains.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.ui.awt.RelativePoint
import com.intellij.util.Consumer
import com.github.zaksingh.pgmgjetbrains.services.PostgresNotifyService
import java.awt.Component
import java.awt.event.MouseEvent
import javax.swing.Icon
import com.intellij.icons.AllIcons
import com.intellij.openapi.ui.Messages
import com.intellij.ui.JBColor
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Color
import javax.swing.JLabel

class PgmgStatusBarWidget(private val project: Project) : StatusBarWidget, StatusBarWidget.IconPresentation {
    
    companion object {
        const val ID = "PgmgStatus"
    }
    
    private val postgresNotifyService = project.service<PostgresNotifyService>()
    
    override fun ID(): String = ID
    
    override fun getPresentation(): StatusBarWidget.WidgetPresentation = this
    
    override fun install(statusBar: StatusBar) {}
    
    override fun dispose() {}
    
    override fun getIcon(): Icon {
        return when (getConnectionStatus()) {
            ConnectionStatus.CONNECTED -> createColoredIcon(JBColor.GREEN)
            ConnectionStatus.CONNECTING -> createColoredIcon(JBColor.YELLOW)
            ConnectionStatus.DISCONNECTED -> createColoredIcon(JBColor.RED)
            ConnectionStatus.ERROR -> createColoredIcon(JBColor.RED)
        }
    }
    
    override fun getTooltipText(): String {
        val status = getConnectionStatus()
        val activeConnections = postgresNotifyService.getActiveConnectionCount()
        
        return when (status) {
            ConnectionStatus.CONNECTED -> "PL/pgSQL Check: Connected ($activeConnections active)"
            ConnectionStatus.CONNECTING -> "PL/pgSQL Check: Connecting..."
            ConnectionStatus.DISCONNECTED -> "PL/pgSQL Check: Disconnected"
            ConnectionStatus.ERROR -> "PL/pgSQL Check: Connection Error"
        }
    }
    
    override fun getClickConsumer(): Consumer<MouseEvent>? {
        return Consumer { event ->
            showStatusPopup(event.component, event.point)
        }
    }
    
    private fun getConnectionStatus(): ConnectionStatus {
        return postgresNotifyService.getOverallStatus()
    }
    
    private fun createColoredIcon(color: Color): Icon {
        return object : Icon {
            override fun paintIcon(c: Component?, g: Graphics?, x: Int, y: Int) {
                val g2 = g as Graphics2D
                g2.color = color
                g2.fillOval(x + 2, y + 2, iconWidth - 4, iconHeight - 4)
                g2.color = JBColor.GRAY
                g2.drawOval(x + 2, y + 2, iconWidth - 4, iconHeight - 4)
            }
            
            override fun getIconWidth(): Int = 12
            override fun getIconHeight(): Int = 12
        }
    }
    
    private fun showStatusPopup(component: Component, point: java.awt.Point) {
        val status = getConnectionStatus()
        val connections = postgresNotifyService.getConnectionDetails()
        
        val content = buildString {
            appendLine("PL/pgSQL Check Status")
            appendLine("=" .repeat(20))
            appendLine("Overall Status: ${status.displayName}")
            appendLine("Active Connections: ${postgresNotifyService.getActiveConnectionCount()}")
            appendLine()
            
            if (connections.isNotEmpty()) {
                appendLine("Connection Details:")
                connections.forEach { (dataSourceName, connectionStatus) ->
                    appendLine("• $dataSourceName: ${connectionStatus.displayName}")
                }
            } else {
                appendLine("No database connections configured")
            }
        }
        
        val popup = JBPopupFactory.getInstance()
            .createComponentPopupBuilder(JLabel("<html><pre>$content</pre></html>"), null)
            .setTitle("PL/pgSQL Check Status")
            .setResizable(true)
            .setMovable(true)
            .setRequestFocus(false)
            .createPopup()
        
        popup.show(RelativePoint(component, point))
    }
}

enum class ConnectionStatus(val displayName: String) {
    CONNECTED("Connected"),
    CONNECTING("Connecting"),
    DISCONNECTED("Disconnected"),
    ERROR("Error")
}

class PgmgStatusBarWidgetFactory : StatusBarWidgetFactory {
    override fun getId(): String = PgmgStatusBarWidget.ID
    
    override fun getDisplayName(): String = "PL/pgSQL Check Status"
    
    override fun isAvailable(project: Project): Boolean = true
    
    override fun createWidget(project: Project): StatusBarWidget {
        return PgmgStatusBarWidget(project)
    }
    
    override fun disposeWidget(widget: StatusBarWidget) {
        Disposer.dispose(widget)
    }
    
    override fun canBeEnabledOn(statusBar: StatusBar): Boolean = true
}