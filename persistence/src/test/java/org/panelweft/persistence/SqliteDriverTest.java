package org.panelweft.persistence;

import org.junit.jupiter.api.Test;

import java.sql.DriverManager;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.*;

class SqliteDriverTest {
    @Test
    void driverLoadsAndRollsBackAnInMemoryWrite() throws SQLException {
        try (var db = DriverManager.getConnection("jdbc:sqlite::memory:");
             var statement = db.createStatement()) {
            statement.executeUpdate("CREATE TEMP TABLE probe (id INTEGER PRIMARY KEY)");
            db.setAutoCommit(false);
            statement.executeUpdate("INSERT INTO probe VALUES (1)");
            db.rollback();
            try (var rows = statement.executeQuery("SELECT count(*) FROM probe")) {
                assertTrue(rows.next());
                assertEquals(0, rows.getInt(1));
            }
        }
    }
}
