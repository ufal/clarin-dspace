/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import javax.xml.parsers.DocumentBuilder;

import org.apache.commons.io.FileUtils;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.w3c.dom.Document;
import org.xml.sax.SAXException;

/**
 * Unit tests for {@link XMLUtils#getTrustedDocumentBuilder(String...)}. They parse through the returned builder,
 * so dtdOutsideAllowedDir_isRejected fails if the builder comes back without the path-restricted entity resolver.
 * No database is needed, so this does not extend AbstractUnitTest.
 */
public class XMLUtils_TrustedDocumentBuilderTest {

    private static final String DTD = "<!ENTITY greeting \"hello\">";

    @Rule
    public TemporaryFolder allowedFolder = new TemporaryFolder();

    @Rule
    public TemporaryFolder disallowedFolder = new TemporaryFolder();

    @Test
    public void dtdInAllowedDir_isLoaded() throws Exception {
        writeFile(allowedFolder.newFile("entities.dtd"), DTD);
        File xml = allowedFolder.newFile("doc.xml");
        writeFile(xml, "<!DOCTYPE doc SYSTEM \"entities.dtd\"><doc>&greeting;</doc>");

        Document doc = trustedBuilder().parse(xml);

        assertEquals("hello", doc.getDocumentElement().getTextContent());
    }

    @Test
    public void dtdOutsideAllowedDir_isRejected() throws Exception {
        File dtd = disallowedFolder.newFile("entities.dtd");
        writeFile(dtd, DTD);
        File xml = allowedFolder.newFile("doc.xml");
        writeFile(xml, "<!DOCTYPE doc SYSTEM \"" + dtd.toURI() + "\"><doc>&greeting;</doc>");
        DocumentBuilder builder = trustedBuilder();

        SAXException ex = assertThrows(SAXException.class, () -> builder.parse(xml));

        assertTrue(ex.getMessage(), ex.getMessage().contains("Access denied"));
    }

    private DocumentBuilder trustedBuilder() throws Exception {
        return XMLUtils.getTrustedDocumentBuilder(allowedFolder.getRoot().getAbsolutePath());
    }

    private static void writeFile(File file, String content) throws IOException {
        FileUtils.writeStringToFile(file, content, StandardCharsets.UTF_8);
    }
}
