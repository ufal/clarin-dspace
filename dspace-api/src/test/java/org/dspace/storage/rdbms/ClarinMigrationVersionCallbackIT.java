/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.storage.rdbms;

import static org.junit.Assert.assertEquals;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import javax.sql.DataSource;

import org.dspace.AbstractIntegrationTestWithDatabase;
import org.flywaydb.core.Flyway;
import org.junit.Test;

/**
 * Tests for {@link ClarinMigrationVersionCallback} on a history recorded by CLARIN-DSpace 7.6.
 */
public class ClarinMigrationVersionCallbackIT extends AbstractIntegrationTestWithDatabase {

    private static final String TABLE = "\"" + DatabaseUtils.FLYWAY_TABLE + "\"";
    private static final String NEW_VERSION = "7.6.2024.03.07";
    private static final String NEW_SCRIPT = "V7.6_2024.03.07__set_eperson_process_nullable.sql";
    private static final String OLD_VERSION = "7.6.2025.11.01";
    private static final String OLD_SCRIPT = "V7.6_2025.11.01__set_eperson_process_nullable.sql";

    @Test
    public void infoReadsAndMigrateRenames() throws Exception {
        DataSource dataSource = DatabaseUtils.getDataSource();
        try (Connection connection = dataSource.getConnection()) {
            rename(connection, NEW_VERSION, NEW_SCRIPT, OLD_VERSION, OLD_SCRIPT);
            try {
                Flyway.configure().dataSource(dataSource).table(DatabaseUtils.FLYWAY_TABLE)
                      .callbacks(new ClarinMigrationVersionCallback()).load().info();
                assertEquals(1, count(connection, OLD_VERSION, OLD_SCRIPT));
                assertEquals(0, count(connection, NEW_VERSION, NEW_SCRIPT));

                DatabaseUtils.updateDatabase(dataSource, connection);
                assertEquals(0, count(connection, OLD_VERSION, OLD_SCRIPT));
                assertEquals(1, count(connection, NEW_VERSION, NEW_SCRIPT));
            } finally {
                rename(connection, OLD_VERSION, OLD_SCRIPT, NEW_VERSION, NEW_SCRIPT);
            }
        }
    }

    private void rename(Connection connection, String fromVersion, String fromScript,
                        String toVersion, String toScript) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("UPDATE " + TABLE
            + " SET \"version\" = ?, \"script\" = ? WHERE \"version\" = ? AND \"script\" = ?")) {
            statement.setString(1, toVersion);
            statement.setString(2, toScript);
            statement.setString(3, fromVersion);
            statement.setString(4, fromScript);
            statement.executeUpdate();
        }
        if (!connection.getAutoCommit()) {
            connection.commit();
        }
    }

    private int count(Connection connection, String version, String script) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM " + TABLE
            + " WHERE \"version\" = ? AND \"script\" = ?")) {
            statement.setString(1, version);
            statement.setString(2, script);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getInt(1);
            }
        }
    }
}
