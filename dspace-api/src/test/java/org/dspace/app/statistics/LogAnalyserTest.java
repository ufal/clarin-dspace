/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.statistics;

import static org.junit.Assert.assertEquals;

import java.time.Instant;
import java.time.LocalDate;
import java.util.TimeZone;

import org.dspace.AbstractDSpaceTest;
import org.junit.Test;

/** Tests the local date bounds used for accession counts. */
public class LogAnalyserTest extends AbstractDSpaceTest {

    @Test
    public void endOfDayIncludesRepeatedLastHour() {
        TimeZone original = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/Santiago"));
            assertEquals(Instant.parse("2024-04-07T03:59:59.999999999Z"),
                         LogAnalyser.convertDate(LocalDate.of(2024, 4, 6), false));
            assertEquals(Instant.parse("2024-05-11T03:59:59.999999999Z"),
                         LogAnalyser.convertDate(LocalDate.of(2024, 5, 10), false));
        } finally {
            TimeZone.setDefault(original);
        }
    }
}
