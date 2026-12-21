/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.statistics.clarin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;

import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.RollingFileAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.ConfigurationFactory;
import org.dspace.AbstractDSpaceTest;
import org.dspace.services.factory.DSpaceServicesFactory;
import org.junit.Test;

/**
 * Checks the log files both logging configurations write: old files are compressed and the file downloads
 * have their own log.
 */
public class ClarinLogFilesTest extends AbstractDSpaceTest {

    private static final String DOWNLOAD_LOGGER = "org.dspace.app.statistics.clarin.ClarinFileDownloadLogger";

    @Test
    public void serverLogFiles() {
        assertLogFiles("log4j2.xml");
    }

    @Test
    public void containerLogFiles() {
        assertLogFiles("log4j2-container.xml");
    }

    private void assertLogFiles(String configFile) {
        File file = new File(DSpaceServicesFactory.getInstance().getConfigurationService().getProperty("dspace.dir"),
                             "config/" + configFile);
        Configuration configuration = ConfigurationFactory.getInstance()
            .getConfiguration(new LoggerContext(configFile), configFile, file.toURI());
        configuration.initialize();

        assertRollsTo(configuration, "org.dspace.content.ItemServiceImpl", "A1", "dspace.log");
        assertRollsTo(configuration, DOWNLOAD_LOGGER, "A3", "file_downloads.log");
    }

    private void assertRollsTo(Configuration configuration, String logger, String appender, String fileName) {
        RollingFileAppender rollingFile =
            (RollingFileAppender) configuration.getLoggerConfig(logger).getAppenders().get(appender);

        assertEquals(fileName, new File(rollingFile.getFileName()).getName());
        assertTrue(rollingFile.getFilePattern(), rollingFile.getFilePattern().endsWith(fileName + "-%d{yyyy-MM-dd}.gz"));
    }
}
