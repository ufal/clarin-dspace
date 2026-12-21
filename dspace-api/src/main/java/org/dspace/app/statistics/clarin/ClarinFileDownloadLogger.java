/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.statistics.clarin;

import java.sql.SQLException;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.dspace.content.Bitstream;
import org.dspace.content.Item;
import org.dspace.core.Context;
import org.dspace.eperson.EPerson;

/**
 * Logs who downloaded which file. {@code log4j2.xml} sends these lines to {@code file_downloads.log}.
 * The lines have the format of CLARIN 7.x and do not depend on Matomo.
 */
public final class ClarinFileDownloadLogger {

    private static final Logger log = LogManager.getLogger(ClarinFileDownloadLogger.class);

    private ClarinFileDownloadLogger() {
    }

    /**
     * Logs the download of a single file. A file outside an item, such as a logo, is not logged.
     *
     * @param context   DSpace context with the current user
     * @param bitstream the downloaded file
     * @throws SQLException if the item of the file cannot be read
     */
    public static void logFile(Context context, Bitstream bitstream) throws SQLException {
        if (bitstream.getBundles().stream().allMatch(bundle -> bundle.getItems().isEmpty())) {
            return;
        }
        EPerson user = context.getCurrentUser();
        log.info("The user name: {}, uuid: {} is downloading bitstream name: {}, uuid: {}.",
                 userName(user), userId(user), bitstream.getName(), bitstream.getID());
    }

    /**
     * Logs the download of all files of an item in one ZIP file.
     *
     * @param context DSpace context with the current user
     * @param item    the item the files belong to
     */
    public static void logZip(Context context, Item item) {
        EPerson user = context.getCurrentUser();
        log.info("The user name: {}, uuid: {} is downloading all bitstreams in a single ZIP file "
                     + "from the Item titled: {}, handle: {}.",
                 userName(user), userId(user), item.getName(), item.getHandle());
    }

    private static String userName(EPerson user) {
        return user == null ? "ANONYMOUS" : user.getFullName();
    }

    private static Object userId(EPerson user) {
        return user == null ? "null" : user.getID();
    }
}
