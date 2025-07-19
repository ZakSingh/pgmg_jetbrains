# PL/pgSQL Check JetBrains Plugin Implementation

## Overview
This plugin integrates `plpgsql_check` errors into JetBrains IDEs by listening to PostgreSQL NOTIFY events and displaying validation results inline.

## Architecture

### Core Services

1. **DatabaseConnectionHelper**
   - Uses the pattern from idea-plpgdebugger for proper Database Tools integration
   - Converts DbDataSource to LocalDataSource using `DbImplUtilCore.getMaybeLocalDataSource()`
   - Uses `DatabaseSessionManager.getFacade()` with proper error handling
   - Returns `GuardedRef<DatabaseConnection>` for automatic resource management

2. **PostgresNotifyService**
   - Listens for `pgmg.object_loaded` NOTIFY events
   - Manages connection lifecycle with coroutines
   - Parses JSON payloads and triggers function checks
   - Note: Full NOTIFY/LISTEN support requires access to PGConnection which may need additional work

3. **PlpgsqlCheckService**
   - Executes `plpgsql_check_function` with JSON format
   - Uses remoteConnection for database operations
   - Parses JSON results containing errors and warnings

4. **FileMappingService**
   - Maps database function line numbers to file line numbers
   - Uses span information from NOTIFY events for precise positioning
   - Caches results per file

5. **PlpgsqlAnnotator**
   - External annotator for displaying errors/warnings
   - Creates red squiggly lines for errors, yellow for warnings
   - Provides detailed hover tooltips

### Database Connection Pattern

Based on analysis of idea-plpgdebugger, the correct pattern is:

```kotlin
// Get LocalDataSource from DbDataSource
val localDataSource = DbImplUtilCore.getMaybeLocalDataSource(dataSource)

// Use DatabaseSessionManager to get connection
val facade = DatabaseSessionManager.getFacade(
    project,
    localDataSource,  // LocalDataSource implements DatabaseConnectionPoint
    null,
    null,
    true,
    object : ErrorHandler() {},
    DGDepartment.DEBUGGER
)

// Get connection with automatic resource management
val connectionRef: GuardedRef<DatabaseConnection> = facade.runSync { facade.connect() }

// Use remoteConnection for JDBC-like operations
val stmt = connectionRef.get().remoteConnection.createStatement()
```

## Key Dependencies

- Platform type: IU (IntelliJ IDEA Ultimate)
- Bundled plugins: com.intellij.database
- External: PostgreSQL JDBC driver, Jackson for JSON

## Current Limitations

1. **NOTIFY/LISTEN**: The remoteConnection API may not provide full access to PostgreSQL's PGConnection interface needed for NOTIFY/LISTEN. This might require alternative approaches or custom connection handling.

2. **Database Tools API**: The API has evolved significantly, and some features may work differently across IntelliJ versions.

## Usage

1. Install the plugin in IntelliJ IDEA Ultimate or DataGrip
2. Configure a PostgreSQL data source with `plpgsql_check` extension
3. Ensure your database sends `pgmg.object_loaded` NOTIFY events
4. Open SQL files - the plugin will automatically validate functions when notified

## Development Notes

- The Database Tools API requires careful handling of connections and proper cleanup
- Use `GuardedRef<DatabaseConnection>` for automatic resource management
- Always close statements and connections in finally blocks
- The remoteConnection provides JDBC-like methods but is not a standard java.sql.Connection