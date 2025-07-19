-- Test script for PostgreSQL NOTIFY events with plpgsql_check plugin
-- Run this in your PostgreSQL database to test the notification system

-- 1. First, make sure plpgsql_check extension is installed
CREATE EXTENSION IF NOT EXISTS plpgsql_check;

-- 2. Create a test function with intentional errors/warnings
CREATE OR REPLACE FUNCTION test_function_with_errors()
RETURNS void AS $$
DECLARE
    v_unused INTEGER;
    v_number INTEGER;
    v_text TEXT;
BEGIN
    -- This will cause an error: assigning string to integer
    v_number := 'not a number';
    
    -- This will cause a warning: unused variable v_unused
    
    -- This will cause another error: division by zero
    v_number := 10 / 0;
    
    RAISE NOTICE 'Function executed with errors';
END;
$$ LANGUAGE plpgsql;

-- 3. Test plpgsql_check manually to see what errors it finds
SELECT plpgsql_check_function('test_function_with_errors', format := 'json');

-- 4. Send a NOTIFY event that should trigger the plugin
-- This simulates what pgmg would send when a function is loaded
-- First get the OID of the function:
-- SELECT oid FROM pg_proc WHERE proname = 'test_function_with_errors';
NOTIFY "pgmg.object_loaded", '{
    "type": "function",
    "oid": 16384,
    "schema": "public", 
    "name": "test_function_with_errors",
    "file": "test_function.sql",
    "span": {
        "start_line": 1,
        "end_line": 20
    }
}';

-- 5. Create another test function with just warnings
CREATE OR REPLACE FUNCTION test_function_with_warnings()
RETURNS void AS $$
DECLARE
    v_unused1 INTEGER;
    v_unused2 TEXT;
    v_used INTEGER;
BEGIN
    v_used := 42;
    RAISE NOTICE 'Used value: %', v_used;
    -- v_unused1 and v_unused2 will generate warnings
END;
$$ LANGUAGE plpgsql;

-- Send notification for the warnings function
-- SELECT oid FROM pg_proc WHERE proname = 'test_function_with_warnings';
NOTIFY "pgmg.object_loaded", '{
    "type": "function",
    "oid": 16385,
    "schema": "public",
    "name": "test_function_with_warnings", 
    "file": "test_warnings.sql",
    "span": {
        "start_line": 1,
        "end_line": 15
    }
}';

-- 6. Test with a clean function (no errors/warnings)
CREATE OR REPLACE FUNCTION test_clean_function()
RETURNS INTEGER AS $$
DECLARE
    result INTEGER;
BEGIN
    result := 42;
    RETURN result;
END;
$$ LANGUAGE plpgsql;

-- Send notification for the clean function
-- SELECT oid FROM pg_proc WHERE proname = 'test_clean_function';
NOTIFY "pgmg.object_loaded", '{
    "type": "function",
    "oid": 16386,
    "schema": "public",
    "name": "test_clean_function",
    "file": "test_clean.sql", 
    "span": {
        "start_line": 1,
        "end_line": 10
    }
}';

-- 7. Check if anyone is listening (this should show active LISTEN sessions)
SELECT pid, application_name, usename, client_addr, state, query
FROM pg_stat_activity 
WHERE application_name LIKE '%IntelliJ%' OR application_name LIKE '%pgmg%'
   OR query LIKE '%LISTEN%'
   OR query LIKE '%plpgsql_check%';

-- 8. Test the pgmg.toml configuration
-- Make sure you have created pgmg.toml in your project root with:
-- connectionString = "postgresql://postgres:password@localhost:5432/postgres"

-- 9. Monitor for NOTIFY/LISTEN activity
-- You can run this query to see if LISTEN commands are being executed:
SELECT now() as timestamp, 'LISTEN check' as message;

-- Send a test notification after setting up the plugin
NOTIFY "pgmg.object_loaded", '{
    "type": "function",
    "oid": 16386,
    "schema": "public",
    "name": "test_clean_function",
    "file": "test.sql",
    "span": {
        "start_line": 1,
        "end_line": 10
    }
}';

-- 10. Verify the plpgsql_check function works correctly
SELECT 'Testing plpgsql_check direct execution:' as info;
SELECT plpgsql_check_function('test_function_with_errors', format := 'json');