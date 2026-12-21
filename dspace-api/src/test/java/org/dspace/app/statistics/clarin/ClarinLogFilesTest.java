/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.statistics.clarin;

import static org.junit.Assert.assertEquals;

import java.io.File;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathFactory;

import org.dspace.AbstractDSpaceTest;
import org.dspace.services.factory.DSpaceServicesFactory;
import org.junit.Test;
import org.w3c.dom.Document;

/**
 * Checks the log files both logging configurations write: old files are compressed and the file downloads
 * have their own log.
 */
public class ClarinLogFilesTest extends AbstractDSpaceTest {

    private static final String DOWNLOAD_LOGGER = "org.dspace.app.statistics.clarin.ClarinFileDownloadLogger";

    private final XPath xPath = XPathFactory.newDefaultInstance().newXPath();

    @Test
    public void serverLogFiles() throws Exception {
        assertLogFiles("log4j2.xml");
    }

    @Test
    public void containerLogFiles() throws Exception {
        assertLogFiles("log4j2-container.xml");
    }

    private void assertLogFiles(String configFile) throws Exception {
        File file = new File(DSpaceServicesFactory.getInstance().getConfigurationService().getProperty("dspace.dir"),
                             "config/" + configFile);
        Document config = DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().parse(file);

        assertRollsTo(config, "org.dspace", "${log.dir}/dspace.log");
        assertRollsTo(config, DOWNLOAD_LOGGER, "${log.dir}/file_downloads.log");
        // a name with a line break must stay on one line
        assertEquals("%d %enc{%m}{CRLF}%n",
                     xPath.evaluate("//Appender[contains(@fileName, 'file_downloads')]/Layout/@pattern", config));
    }

    private void assertRollsTo(Document config, String logger, String fileName) throws Exception {
        String appender = xPath.evaluate("//Logger[@name='" + logger + "']/AppenderRef[1]/@ref", config);

        assertEquals(fileName, xPath.evaluate("//Appender[@name='" + appender + "']/@fileName", config));
        assertEquals(fileName + "-%d{yyyy-MM-dd}.gz",
                     xPath.evaluate("//Appender[@name='" + appender + "']/@filePattern", config));
    }
}
