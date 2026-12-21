/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.xoai.tests.stylesheets;

import static org.dspace.xoai.tests.support.XmlMatcherBuilder.xml;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.core.Is.is;
import static org.hamcrest.core.IsEqual.equalTo;

import org.junit.Test;

public class DataciteOpenaireXslTest extends AbstractXSLTest {

    /** OAI-PMH validators check a record against the schema its root element names. */
    @Test
    public void recordNamesItsSchema() throws Exception {
        String result = apply("datacite_openaire.xsl").to(resource("xoai-test1.xml"));

        assertThat(result, is(xml()
            .withNamespace("odc", "http://schema.datacite.org/oai/oai-1.1/")
            .withNamespace("xsi", "http://www.w3.org/2001/XMLSchema-instance")
            .withXPath("/odc:oai_datacite/@xsi:schemaLocation",
                equalTo("http://schema.datacite.org/oai/oai-1.1/ http://schema.datacite.org/oai/oai-1.1/oai.xsd"))));
    }
}
